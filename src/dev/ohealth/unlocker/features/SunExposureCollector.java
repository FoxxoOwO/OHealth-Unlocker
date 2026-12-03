package dev.ohealth.unlocker.features;

import android.app.Activity;
import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.Looper;

import dev.ohealth.unlocker.Xp;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Collects Sun Exposure data (table 1080 = DBSunshineDetail) on OnePlus Watch 2R:
 * 1) Daytime phone ambient light sensor (Sensor.TYPE_LIGHT >= OUTDOOR_LUX_THRESHOLD)
 *    sampled every 60s in :SportDaemonService and on card/detail opens.
 * 2) One-time 7-day backfill from outdoor Watch 2R SportRecords (table 1003).
 *
 * OHealth's own StatSunshine (s5l) + SunshineStatProcess (iwl) aggregate table 1080 into
 * DBSunshineStat (1081) and broadcast refresh events automatically.
 */
public final class SunExposureCollector {

    private static final String TAG = "OHealthUnlocker";
    private static final float OUTDOOR_LUX_THRESHOLD = 1000.0f;
    private static final int BACKFILL_LUX = 5000;
    private static final long ONE_MINUTE_MS = 60_000L;
    private static final long SEVEN_DAYS_MS = 7L * 24L * 60L * 60L * 1000L;
    private static final long QUERY_TIMEOUT_SEC = 10L;
    private static final long SENSOR_TIMEOUT_SEC = 3L;
    private static final int MAX_WORKOUT_MINUTES = 180;
    private static final int TABLE_SPORT_RECORD = 1003;
    private static final int TABLE_SUNSHINE_DETAIL = 1080;

    private static final AtomicBoolean sDaemonStarted = new AtomicBoolean(false);
    private static final AtomicBoolean sBackfilled = new AtomicBoolean(false);
    private static final AtomicBoolean sBusy = new AtomicBoolean(false);
    private static volatile long sLastRecordedMinuteMs = -1L;

    private SunExposureCollector() {
    }

    public static void startDaemonLightMonitor() {
        if (!sDaemonStarted.compareAndSet(false, true)) {
            return;
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                Xp.log(TAG, "SunExposureCollector: daemon light monitor started");
                try {
                    Thread.sleep(3000L);
                } catch (InterruptedException e) {
                    return;
                }
                while (true) {
                    try {
                        sampleLightOnceSync(true);
                    } catch (Throwable tr) {
                        Xp.log(TAG, "SunExposureCollector: daemon sample failed", tr);
                    }
                    try {
                        Thread.sleep(ONE_MINUTE_MS);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }
        }, "OHealthUnlocker-LightMon");
        t.setDaemon(true);
        t.start();
    }

    public static void onCardOrDetailOpened(final boolean fromDetail,
                                            final WeakReference<Object> cardVmRef,
                                            final WeakReference<Activity> detailActivityRef) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                if (!sBusy.compareAndSet(false, true)) {
                    return;
                }
                try {
                    int totalInserted = 0;
                    if (sBackfilled.compareAndSet(false, true)) {
                        totalInserted += backfillOutdoorWorkoutsSync();
                    }
                    if (sampleLightOnceSync(fromDetail)) {
                        totalInserted++;
                    }
                    if (totalInserted > 0) {
                        notifyUiRefresh(cardVmRef, detailActivityRef);
                    }
                } catch (Throwable tr) {
                    Xp.log(TAG, "SunExposureCollector.onCardOrDetailOpened failed", tr);
                } finally {
                    sBusy.set(false);
                }
            }
        }, "OHealthUnlocker-SunSync");
        t.setDaemon(true);
        t.start();
    }

    private static boolean sampleLightOnceSync(boolean logReading) {
        Context ctx = getAppContext();
        if (ctx == null) {
            return false;
        }
        SensorManager sm = (SensorManager) ctx.getSystemService(Context.SENSOR_SERVICE);
        if (sm == null) {
            return false;
        }
        Sensor lightSensor = sm.getDefaultSensor(Sensor.TYPE_LIGHT);
        if (lightSensor == null) {
            if (logReading) {
                Xp.log(TAG, "SunExposureCollector: TYPE_LIGHT sensor not present");
            }
            return false;
        }

        final AtomicReference<Float> luxRef = new AtomicReference<>(null);
        final CountDownLatch latch = new CountDownLatch(1);
        SensorEventListener listener = new SensorEventListener() {
            @Override
            public void onSensorChanged(SensorEvent event) {
                if (event != null && event.values != null && event.values.length > 0) {
                    luxRef.compareAndSet(null, Float.valueOf(event.values[0]));
                    latch.countDown();
                }
            }

            @Override
            public void onAccuracyChanged(Sensor sensor, int accuracy) {
            }
        };

        try {
            sm.registerListener(listener, lightSensor, SensorManager.SENSOR_DELAY_NORMAL,
                    new Handler(Looper.getMainLooper()));
            latch.await(SENSOR_TIMEOUT_SEC, TimeUnit.SECONDS);
        } catch (Throwable tr) {
            Xp.log(TAG, "SunExposureCollector: registerListener failed", tr);
        } finally {
            try {
                sm.unregisterListener(listener);
            } catch (Throwable ignored) {
            }
        }

        Float luxObj = luxRef.get();
        if (luxObj == null) {
            if (logReading) {
                Xp.log(TAG, "SunExposureCollector: TYPE_LIGHT timeout (no event within " + SENSOR_TIMEOUT_SEC + "s)");
            }
            return false;
        }

        float lux = luxObj.floatValue();
        long now = System.currentTimeMillis();
        int hour = LocalDateTime.now().getHour();
        boolean daytime = hour >= 5 && hour < 21;
        if (logReading || lux >= OUTDOOR_LUX_THRESHOLD) {
            Xp.log(TAG, "SunExposureCollector: TYPE_LIGHT lux=" + lux + " hour=" + hour + " daytime=" + daytime);
        }

        if (!daytime || lux < OUTDOOR_LUX_THRESHOLD) {
            return false;
        }

        long minuteMs = now - (now % ONE_MINUTE_MS);
        if (minuteMs == sLastRecordedMinuteMs) {
            return false;
        }

        String ssoid = resolveSsoid();
        if (ssoid == null || ssoid.isEmpty()) {
            return false;
        }
        String[] dev = resolveDevice();
        Object detail = buildSunshineDetail(ssoid, minuteMs, dev[0], dev[1], 1, Math.round(lux));
        if (detail == null) {
            return false;
        }

        boolean ok = insertSunshineDetails(Collections.singletonList(detail));
        if (ok) {
            sLastRecordedMinuteMs = minuteMs;
            Xp.log(TAG, "SunExposureCollector: recorded 1 outdoor min from TYPE_LIGHT lux=" + Math.round(lux));
        }
        return ok;
    }

    private static int backfillOutdoorWorkoutsSync() {
        String ssoid = resolveSsoid();
        if (ssoid == null || ssoid.isEmpty()) {
            Xp.log(TAG, "SunExposureCollector: empty ssoid, skipping backfill");
            return 0;
        }

        long now = System.currentTimeMillis();
        long sevenDaysAgo = LocalDate.now().minusDays(6).atStartOfDay(ZoneId.systemDefault())
                .toInstant().toEpochMilli();
        if (now - sevenDaysAgo > SEVEN_DAYS_MS + 86_400_000L) {
            sevenDaysAgo = now - SEVEN_DAYS_MS;
        }

        List<?> sportRecords = readSportRecords(ssoid, sevenDaysAgo, now);
        if (sportRecords.isEmpty()) {
            Xp.log(TAG, "SunExposureCollector: 7-day SportRecord query empty");
            return 0;
        }

        String[] dev = resolveDevice();
        List<?> existingDetails = readExistingDetails(ssoid, sevenDaysAgo, now);
        long maxExistingTs = 0L;
        for (Object d : existingDetails) {
            long ts = toLong(Xp.callMethod(d, "getDataCreatedTimestamp"));
            if (ts > maxExistingTs) {
                maxExistingTs = ts;
            }
        }

        List<Object> toInsert = new ArrayList<>();
        int outdoorWorkouts = 0;

        for (Object rec : sportRecords) {
            if (rec == null) {
                continue;
            }
            long start = toLong(Xp.callMethod(rec, "getStartTime"));
            long end = toLong(Xp.callMethod(rec, "getEndTime"));
            int trackType = toInt(Xp.callMethod(rec, "getTrackType"));
            if (start <= 0 || end <= start || !isOutdoorTrackType(trackType)) {
                continue;
            }

            long firstMin = start - (start % ONE_MINUTE_MS);
            long lastMin = end - (end % ONE_MINUTE_MS);
            int minsAdded = 0;
            for (long ts = firstMin; ts < lastMin && minsAdded < MAX_WORKOUT_MINUTES; ts += ONE_MINUTE_MS) {
                if (ts <= maxExistingTs) {
                    continue;
                }
                int hour = Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()).getHour();
                if (hour < 6 || hour >= 20) {
                    continue;
                }
                Object detail = buildSunshineDetail(ssoid, ts, dev[0], dev[1], 1, BACKFILL_LUX);
                if (detail != null) {
                    toInsert.add(detail);
                    minsAdded++;
                }
            }
            if (minsAdded > 0) {
                outdoorWorkouts++;
            }
        }

        if (toInsert.isEmpty()) {
            Xp.log(TAG, "SunExposureCollector: scanned " + sportRecords.size() + " workouts, 0 new outdoor minutes");
            return 0;
        }

        boolean ok = insertSunshineDetails(toInsert);
        Xp.log(TAG, "SunExposureCollector: workout backfill ok=" + ok
                + " workouts=" + outdoorWorkouts + " minutes=" + toInsert.size());
        return ok ? toInsert.size() : 0;
    }

    private static boolean isOutdoorTrackType(int trackType) {
        switch (trackType) {
            case 1:   // WALK
            case 2:   // RUN
            case 3:   // RIDE
            case 8:   // GOLF
            case 13:  // OUTDOOR_PHYSICAL_RUN
            case 15:  // OUTDOOR_5KM_RELAX_RUN
            case 17:  // OUTDOOR_FAT_REDUCE_RUN
            case 22:  // MARATHON
            case 36:  // MOUNTAIN_CLIMBING
            case 37:  // CROSS_COUNTRY
            case 53:  // AUTO_DETECT_RUN
            case 54:  // AUTO_DETECT_WALK
            case 809: // OPEN_WATER_SWIMMING
                return true;
            default:
                return false;
        }
    }

    private static Object buildSunshineDetail(String ssoid, long timestampMs,
                                              String mac, String model,
                                              int sunBathingMin, int lightLux) {
        try {
            Class<?> cls = Xp.findClass("com.heytap.databaseengine.model.sunshine.SunshineDetail");
            Constructor<?> ctor = cls.getDeclaredConstructor();
            ctor.setAccessible(true);
            Object detail = ctor.newInstance();
            Xp.callMethod(detail, "setSsoid", ssoid);
            Xp.callMethod(detail, "setDataCreatedTimestamp", Long.valueOf(timestampMs));
            Xp.callMethod(detail, "setDataClient", mac);
            Xp.callMethod(detail, "setClientModel", model);
            Xp.callMethod(detail, "setSunBathing", Integer.valueOf(sunBathingMin));
            Xp.callMethod(detail, "setLightIntensity", Integer.valueOf(lightLux));
            Xp.callMethod(detail, "setVitaminDIngestion", Integer.valueOf(0));
            Xp.callMethod(detail, "setDisplay", Integer.valueOf(1));
            return detail;
        } catch (Throwable tr) {
            Xp.log(TAG, "SunExposureCollector.buildSunshineDetail failed", tr);
            return null;
        }
    }

    private static boolean insertSunshineDetails(List<Object> items) {
        try {
            Class<?> insertOptClass = Xp.findClass("com.heytap.databaseengine.option.DataInsertOption");
            Constructor<?> ctor = insertOptClass.getDeclaredConstructor();
            ctor.setAccessible(true);
            Object opt = ctor.newInstance();
            insertOptClass.getDeclaredMethod("setDataTable", int.class).invoke(opt, Integer.valueOf(TABLE_SUNSHINE_DETAIL));
            insertOptClass.getDeclaredMethod("setDatas", List.class).invoke(opt, items);

            Class<?> apiClass = Xp.findClass("com.heytap.databaseengine.api.SportHealthDataAPI");
            Object api = apiClass.getDeclaredMethod("getInstance").invoke(null);
            Object ocd = apiClass.getDeclaredMethod("insertSportHealthData", insertOptClass).invoke(api, opt);

            Object bean = awaitOcd(ocd);
            if (bean == null) {
                Xp.log(TAG, "SunExposureCollector.insertSunshineDetails: null CommonBackBean");
                return false;
            }
            int errorCode = toInt(Xp.callMethod(bean, "getErrorCode"));
            if (errorCode != 0) {
                Xp.log(TAG, "SunExposureCollector.insertSunshineDetails failed: " + bean);
                return false;
            }
            return true;
        } catch (Throwable tr) {
            Xp.log(TAG, "SunExposureCollector.insertSunshineDetails exception", tr);
            return false;
        }
    }

    private static List<?> readSportRecords(String ssoid, long startMs, long endMs) {
        try {
            Class<?> optClass = Xp.findClass("com.heytap.databaseengine.option.DataReadOption");
            Constructor<?> ctor = optClass.getDeclaredConstructor();
            ctor.setAccessible(true);
            Object opt = ctor.newInstance();
            Xp.callMethod(opt, "setSsoid", ssoid);
            Xp.callMethod(opt, "setDataTable", Integer.valueOf(TABLE_SPORT_RECORD));
            Xp.callMethod(opt, "setStartTime", Long.valueOf(startMs));
            Xp.callMethod(opt, "setEndTime", Long.valueOf(endMs));
            Xp.callMethod(opt, "setReadSportMode", Integer.valueOf(-2));
            return executeRead(optClass, opt);
        } catch (Throwable tr) {
            Xp.log(TAG, "SunExposureCollector.readSportRecords failed", tr);
            return Collections.emptyList();
        }
    }

    private static List<?> readExistingDetails(String ssoid, long startMs, long endMs) {
        try {
            Class<?> optClass = Xp.findClass("com.heytap.databaseengine.option.DataReadOption");
            Constructor<?> ctor = optClass.getDeclaredConstructor();
            ctor.setAccessible(true);
            Object opt = ctor.newInstance();
            Xp.callMethod(opt, "setSsoid", ssoid);
            Xp.callMethod(opt, "setDataTable", Integer.valueOf(TABLE_SUNSHINE_DETAIL));
            Xp.callMethod(opt, "setStartTime", Long.valueOf(startMs));
            Xp.callMethod(opt, "setEndTime", Long.valueOf(endMs));
            Xp.callMethod(opt, "setSortOrder", Integer.valueOf(1));
            Xp.callMethod(opt, "setCount", Integer.valueOf(50));
            return executeRead(optClass, opt);
        } catch (Throwable tr) {
            Xp.log(TAG, "SunExposureCollector.readExistingDetails failed", tr);
            return Collections.emptyList();
        }
    }

    private static List<?> executeRead(Class<?> optClass, Object opt) throws Exception {
        Class<?> apiClass = Xp.findClass("com.heytap.databaseengine.api.SportHealthDataAPI");
        Object api = apiClass.getDeclaredMethod("getInstance").invoke(null);
        Object ocd = apiClass.getDeclaredMethod("readSportHealthData", optClass).invoke(api, opt);
        Object bean = awaitOcd(ocd);
        if (bean == null || toInt(Xp.callMethod(bean, "getErrorCode")) != 0) {
            return Collections.emptyList();
        }
        Object obj = Xp.callMethod(bean, "getObj");
        return obj instanceof List<?> ? (List<?>) obj : Collections.emptyList();
    }

    private static Object awaitOcd(Object ocd) throws Exception {
        if (ocd == null) {
            return null;
        }
        Class<?> ocdClass = Xp.findClass("com.oplus.aiunit.vision.ocd");
        Class<?> bedClass = Xp.findClass("com.oplus.aiunit.vision.bed");
        final AtomicReference<Object> resultRef = new AtomicReference<>(null);
        final AtomicReference<Object> dispRef = new AtomicReference<>(null);
        final CountDownLatch latch = new CountDownLatch(1);

        Object observer = Proxy.newProxyInstance(bedClass.getClassLoader(), new Class<?>[]{bedClass}, new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) {
                String m = method.getName();
                if ("onSubscribe".equals(m) && args != null && args.length > 0) {
                    dispRef.set(args[0]);
                } else if ("onNext".equals(m)) {
                    if (args != null && args.length > 0) {
                        resultRef.set(args[0]);
                    }
                    disposeQuietly(dispRef.get());
                    latch.countDown();
                } else if ("onError".equals(m) || "onComplete".equals(m)) {
                    disposeQuietly(dispRef.get());
                    latch.countDown();
                }
                return null;
            }
        });

        ocdClass.getDeclaredMethod("subscribe", bedClass).invoke(ocd, observer);
        latch.await(QUERY_TIMEOUT_SEC, TimeUnit.SECONDS);
        return resultRef.get();
    }

    private static void disposeQuietly(Object disposable) {
        if (disposable == null) {
            return;
        }
        try {
            if (!Boolean.TRUE.equals(Xp.callMethod(disposable, "isDisposed"))) {
                Xp.callMethod(disposable, "dispose");
            }
        } catch (Throwable ignored) {
        }
    }

    private static void notifyUiRefresh(final WeakReference<Object> cardVmRef,
                                        final WeakReference<Activity> detailActivityRef) {
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                if (cardVmRef != null) {
                    Object vm = cardVmRef.get();
                    if (vm != null) {
                        Xp.log(TAG, "SunExposureCollector: refreshing SunshineCardViewModel");
                        Xp.callMethod(vm, "w");
                    }
                }
                if (detailActivityRef != null) {
                    Activity act = detailActivityRef.get();
                    if (act != null && !act.isFinishing() && !act.isDestroyed()) {
                        Object chartVm = Xp.callMethod(act, "Fa");
                        if (chartVm != null) {
                            Xp.log(TAG, "SunExposureCollector: refreshing SunshineStatChartVM");
                            Xp.callMethod(chartVm, "w", "unlocker_refresh", "");
                        }
                    }
                }
            }
        });
    }

    private static Context getAppContext() {
        try {
            Class<?> atClass = Class.forName("android.app.ActivityThread");
            Method currentApp = atClass.getDeclaredMethod("currentApplication");
            Object app = currentApp.invoke(null);
            return app instanceof Context ? (Context) app : null;
        } catch (Throwable tr) {
            Xp.log(TAG, "SunExposureCollector.getAppContext failed", tr);
            return null;
        }
    }

    private static String resolveSsoid() {
        try {
            Class<?> mz4Class = Xp.findClass("com.oplus.aiunit.vision.mz4");
            Method h = mz4Class.getDeclaredMethod("h");
            h.setAccessible(true);
            Object s = h.invoke(null);
            return s == null ? null : String.valueOf(s);
        } catch (Throwable t) {
            Xp.log(TAG, "SunExposureCollector.resolveSsoid failed", t);
            return null;
        }
    }

    private static String[] resolveDevice() {
        String mac = "00:00:00:00:00:00";
        String model = "OnePlus Watch 2R";
        try {
            Class<?> lo4Class = Xp.findClass("com.oplus.aiunit.vision.lo4");
            Field f = lo4Class.getDeclaredField("b");
            f.setAccessible(true);
            Object mgr = f.get(null);
            if (mgr != null) {
                Object macObj = Xp.callMethod(mgr, "getCurrActiveMac");
                if (macObj != null && !String.valueOf(macObj).isEmpty()) {
                    mac = String.valueOf(macObj);
                }
                Object devInfo = Xp.callMethod(mgr, "h");
                if (devInfo != null) {
                    if (mac.equals("00:00:00:00:00:00")) {
                        Object m2 = Xp.callMethod(devInfo, "getMac");
                        if (m2 != null && !String.valueOf(m2).isEmpty()) {
                            mac = String.valueOf(m2);
                        }
                    }
                    Object m3 = Xp.callMethod(devInfo, "getModel");
                    if (m3 != null && !String.valueOf(m3).isEmpty()) {
                        model = String.valueOf(m3);
                    }
                }
            }
        } catch (Throwable t) {
            Xp.log(TAG, "SunExposureCollector.resolveDevice failed", t);
        }
        return new String[]{mac, model};
    }

    private static int toInt(Object val) {
        return val instanceof Number ? ((Number) val).intValue() : 0;
    }

    private static long toLong(Object val) {
        return val instanceof Number ? ((Number) val).longValue() : 0L;
    }
}
