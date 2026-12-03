package dev.ohealth.unlocker.features;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;

import dev.ohealth.unlocker.Xp;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.LocalDate;
import java.time.Period;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Synthesizes a 60s Wellness Overview (AssessmentRecord, table 1051, version 3)
 * from real OnePlus Watch 2R database tables (1008, 1009, 1014, 1052, 1073, 1074 / 1017).
 */
public final class WellnessOverviewGenerator {

    private static final String TAG = "OHealthUnlocker";
    private static final long ONE_DAY_MS = 24L * 60L * 60L * 1000L;
    private static final long SEVEN_DAYS_MS = 7L * ONE_DAY_MS;
    private static final long QUERY_TIMEOUT_SEC = 12L;

    private static final AtomicBoolean sGenerating = new AtomicBoolean(false);
    private static final AtomicBoolean sAutoChecked = new AtomicBoolean(false);

    private WellnessOverviewGenerator() {
    }

    public static void ensureTodayRecordAsync(final WeakReference<Object> cardVmRef) {
        if (!sAutoChecked.compareAndSet(false, true)) {
            return;
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String ssoid = resolveSsoid();
                    if (ssoid == null || ssoid.isEmpty()) {
                        sAutoChecked.set(false);
                        return;
                    }
                    long now = System.currentTimeMillis();
                    long todayStart = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
                    List<?> existing = readTable(ssoid, 1051, todayStart, now, 1, 1);
                    if (existing != null && !existing.isEmpty()) {
                        String sleepJson = strOrNull(Xp.callMethod(existing.get(0), "getSingleSleepInfo"));
                        if (sleepJson != null && !sleepJson.isEmpty()) {
                            Xp.log(TAG, "WellnessOverviewGenerator: today already has an AssessmentRecord with sleepScore");
                            return;
                        }
                        Xp.log(TAG, "WellnessOverviewGenerator: today's AssessmentRecord missing sleepScore, re-synthesizing");
                    } else {
                        Xp.log(TAG, "WellnessOverviewGenerator: no AssessmentRecord for today, auto-synthesizing");
                    }
                    generateAndSaveSync(null, cardVmRef);
                } catch (Throwable tr) {
                    Xp.log(TAG, "WellnessOverviewGenerator.ensureTodayRecordAsync failed", tr);
                }
            }
        }, "OHealthUnlocker-60sAuto");
        t.setDaemon(true);
        t.start();
    }

    public static void generateAndSaveAsync(final WeakReference<Activity> recordsActivityRef,
                                            final WeakReference<Object> cardVmRef) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                generateAndSaveSync(recordsActivityRef, cardVmRef);
            }
        }, "OHealthUnlocker-60sGen");
        t.setDaemon(true);
        t.start();
    }

    private static void generateAndSaveSync(WeakReference<Activity> recordsActivityRef,
                                            WeakReference<Object> cardVmRef) {
        if (!sGenerating.compareAndSet(false, true)) {
            Xp.log(TAG, "WellnessOverviewGenerator: generation already in progress");
            return;
        }
        try {
            String ssoid = resolveSsoid();
            if (ssoid == null || ssoid.isEmpty()) {
                Xp.log(TAG, "WellnessOverviewGenerator: empty ssoid, aborting");
                return;
            }

            String[] dev = resolveDevice();
            String deviceUniqueId = dev[0];
            String deviceName = dev[1];

            long now = System.currentTimeMillis();
            long dayAgo = now - ONE_DAY_MS;
            long sevenDaysAgo = LocalDate.now().minusDays(6).atStartOfDay(ZoneId.systemDefault())
                    .toInstant().toEpochMilli();

            // 1. Latest Heart Rate (table 1008)
            int latestHr = 0;
            List<?> hrRows = readTable(ssoid, 1008, dayAgo, now, 1, 1);
            if (!hrRows.isEmpty()) {
                latestHr = toInt(Xp.callMethod(hrRows.get(0), "getHeartRateValue"));
            }

            // 2. Resting HR & Sleep Base HR 7-day history (table 1009)
            List<?> hrStatRows = readTable(ssoid, 1009, sevenDaysAgo, now, 14, 0);
            LinkedHashMap<Integer, int[]> hrStatByDate = new LinkedHashMap<>();
            for (Object row : hrStatRows) {
                int dateInt = toInt(Xp.callMethod(row, "getDate"));
                if (dateInt <= 0) {
                    continue;
                }
                int rhr = toInt(Xp.callMethod(row, "getRestHeartRate"));
                int sleepBaseHr = toInt(Xp.callMethod(row, "getSleepBaseHeartRate"));
                if (sleepBaseHr <= 0) {
                    sleepBaseHr = toInt(Xp.callMethod(row, "getMinHeartRate"));
                }
                hrStatByDate.put(dateInt, new int[]{rhr, sleepBaseHr});
            }

            JSONArray restHrArr = new JSONArray();
            JSONArray sleepHrArr = new JSONArray();
            for (Map.Entry<Integer, int[]> entry : hrStatByDate.entrySet()) {
                int sec = dateIntToSec(entry.getKey());
                if (sec <= 0) {
                    continue;
                }
                int rhr = entry.getValue()[0];
                int sleepHr = entry.getValue()[1];
                if (rhr > 0) {
                    JSONObject item = new JSONObject();
                    item.put("time", sec);
                    item.put("value", rhr);
                    item.put("lowLine", 50);
                    item.put("highLine", 100);
                    restHrArr.put(item);
                }
                if (sleepHr > 0) {
                    JSONObject item = new JSONObject();
                    item.put("time", sec);
                    item.put("value", sleepHr);
                    item.put("lowLine", 40);
                    item.put("highLine", 90);
                    sleepHrArr.put(item);
                }
            }
            JSONObject cardioHistoryJson = new JSONObject();
            cardioHistoryJson.put("ecgAbnormalHistoryList", new JSONArray());
            cardioHistoryJson.put("restHeartRateHistoryList", restHrArr);
            cardioHistoryJson.put("pwvHistoryAvgList", new JSONArray());
            cardioHistoryJson.put("sleepHeartRateHistoryList", sleepHrArr);

            // 3. Latest SpO2 (table 1014)
            int latestSpo2 = 0;
            List<?> spo2Rows = readTable(ssoid, 1014, dayAgo, now, 1, 1);
            if (!spo2Rows.isEmpty()) {
                int v = toInt(Xp.callMethod(spo2Rows.get(0), "getBloodOxygenSaturationValue"));
                if (v >= 50 && v <= 100) {
                    latestSpo2 = v;
                }
            }

            // 4. Mind & Body / HRV (tables 1073 & 1074, with fallback to 1017 Stress)
            int latestHrv = 0;
            int latestWellness = 0;
            int latestHrvState = 0;
            List<?> pmRows = readTable(ssoid, 1073, dayAgo, now, 50, 1);
            for (Object pm : pmRows) {
                int w = toInt(Xp.callMethod(pm, "getStress"));
                int st = toInt(Xp.callMethod(pm, "getStressState"));
                int h = toInt(Xp.callMethod(pm, "getValue"));
                if (latestWellness <= 0 && w > 0) {
                    latestWellness = w;
                    latestHrvState = st > 0 ? st : wellnessToState(w);
                }
                if (latestHrv <= 0 && h > 0) {
                    latestHrv = h;
                }
                if (latestWellness > 0 && latestHrv > 0) {
                    break;
                }
            }
            if (latestHrv <= 0 || latestWellness <= 0) {
                List<?> stressRows = readTable(ssoid, 1017, dayAgo, now, 50, 1);
                for (Object st : stressRows) {
                    int s = toInt(Xp.callMethod(st, "getStressValue"));
                    int rmssd = toInt(Xp.callMethod(st, "getRmssd"));
                    int sdnn = toInt(Xp.callMethod(st, "getSdnn"));
                    if (latestWellness <= 0 && s > 0 && s <= 100) {
                        latestWellness = Math.max(1, Math.min(100, 100 - s));
                        latestHrvState = wellnessToState(latestWellness);
                    }
                    int h = rmssd > 0 ? rmssd : (sdnn > 0 ? sdnn : 0);
                    if (latestHrv <= 0 && h > 0) {
                        latestHrv = h;
                    }
                    if (latestWellness > 0 && latestHrv > 0) {
                        break;
                    }
                }
            }

            List<?> pmStatRows = readTable(ssoid, 1074, sevenDaysAgo, now, 14, 0);
            LinkedHashMap<Integer, int[]> hrvByDate = new LinkedHashMap<>();
            for (Object row : pmStatRows) {
                int dateInt = toInt(Xp.callMethod(row, "getDate"));
                if (dateInt <= 0) {
                    continue;
                }
                int avgHrv = toInt(Xp.callMethod(row, "getAvgHrv"));
                int stState = toInt(Xp.callMethod(row, "getStressState"));
                if (avgHrv > 0) {
                    hrvByDate.put(dateInt, new int[]{avgHrv, stState});
                }
            }
            if (latestHrv <= 0 && !hrvByDate.isEmpty()) {
                for (int[] vals : hrvByDate.values()) {
                    if (vals[0] > 0) {
                        latestHrv = vals[0];
                    }
                }
            }
            int todayDateInt = toDateInt(LocalDate.now());
            if (latestHrv > 0 && !hrvByDate.containsKey(todayDateInt)) {
                hrvByDate.put(todayDateInt, new int[]{latestHrv, latestHrvState});
            }
            JSONArray hrvListArr = new JSONArray();
            int hrvWeekState = latestHrvState;
            for (Map.Entry<Integer, int[]> entry : hrvByDate.entrySet()) {
                int sec = dateIntToSec(entry.getKey());
                if (sec <= 0) {
                    continue;
                }
                JSONObject item = new JSONObject();
                item.put("time", sec);
                item.put("value", entry.getValue()[0]);
                hrvListArr.put(item);
                if (entry.getValue()[1] > 0) {
                    hrvWeekState = entry.getValue()[1];
                }
            }
            JSONObject hrvInfoJson = new JSONObject();
            hrvInfoJson.put("hrvValueList", hrvListArr);
            hrvInfoJson.put("hrvState", latestHrvState);
            hrvInfoJson.put("hrvWeekState", hrvWeekState);
            hrvInfoJson.put("hrvFocusBehaviorList", new JSONArray());
            hrvInfoJson.put("hrvLatestValue", latestHrv);

            // 5. Sleep Score (table 1011 SleepDataStat, fallback table 1052 SleepDayStat)
            List<?> sleepRows = readTable(ssoid, 1011, sevenDaysAgo, now, 14, 0, 4, 2);
            LinkedHashMap<Integer, Integer> sleepByDate = new LinkedHashMap<>();
            for (Object row : sleepRows) {
                int dateInt = toInt(Xp.callMethod(row, "getDate"));
                int checked = toInt(Xp.callMethod(row, "getCheckedSleepScore"));
                int raw = toInt(Xp.callMethod(row, "getSleepScore"));
                int score = checked > 0 ? checked : raw;
                if (dateInt > 0 && score > 0) {
                    sleepByDate.put(dateInt, score);
                }
            }
            if (sleepByDate.isEmpty()) {
                List<?> sleepDayRows = readTable(ssoid, 1052, sevenDaysAgo, now, 14, 0, 4, 0);
                if (sleepDayRows.isEmpty()) {
                    sleepDayRows = readTable(ssoid, 1052, sevenDaysAgo, now, 14, 0, 0, 0);
                }
                for (Object row : sleepDayRows) {
                    int dateInt = toInt(Xp.callMethod(row, "getDate"));
                    int score = toInt(Xp.callMethod(row, "getScore"));
                    if (dateInt > 0 && score > 0) {
                        sleepByDate.put(dateInt, score);
                    }
                }
            }
            JSONArray sleepDetailsArr = new JSONArray();
            int latestSleepScore = 0;
            int prevSleepScore = 0;
            int latestSleepSec = 0;
            int sleepSum = 0;
            int sleepCount = 0;
            for (Map.Entry<Integer, Integer> entry : sleepByDate.entrySet()) {
                int sec = dateIntToSec(entry.getKey());
                if (sec <= 0) {
                    continue;
                }
                prevSleepScore = latestSleepScore;
                latestSleepScore = entry.getValue();
                latestSleepSec = sec;
                sleepSum += latestSleepScore;
                sleepCount++;
                JSONObject item = new JSONObject();
                item.put("timestamp", sec);
                item.put("score", latestSleepScore);
                sleepDetailsArr.put(item);
            }

            // 6. User Body Info
            String userBodyJsonStr = buildUserBodyInfoJson(ssoid, deviceName);

            // 7. Measurement item bitsets / lists ("4=HR, 1=SpO2, 2=Stress, 7=Sleep")
            List<String> validItems = new ArrayList<>();
            List<String> focusItems = new ArrayList<>();
            if (latestHr > 0) {
                validItems.add("4");
                if (latestHr <= 50 || latestHr >= 100) {
                    focusItems.add("4");
                }
            }
            if (latestSpo2 > 0) {
                validItems.add("1");
                if (latestSpo2 < 95) {
                    focusItems.add("1");
                }
            }
            if (latestHrv > 0 || latestWellness > 0) {
                validItems.add("2");
            }
            if (latestSleepScore > 0) {
                validItems.add("7");
                if (latestSleepScore < 60) {
                    focusItems.add("7");
                }
            }

            Class<?> recClass = Xp.findClass("com.heytap.databaseengine.model.AssessmentRecord");
            Constructor<?> recCtor = recClass.getDeclaredConstructor();
            recCtor.setAccessible(true);
            Object rec = recCtor.newInstance();

            Xp.callMethod(rec, "setSsoid", ssoid);
            Xp.callMethod(rec, "setDeviceUniqueId", deviceUniqueId);
            Xp.callMethod(rec, "setStartTimestamp", now - 60000L);
            Xp.callMethod(rec, "setEndTimestamp", now);
            Xp.callMethod(rec, "setEcgId", String.valueOf(now / 1000L));
            Xp.callMethod(rec, "setPwvId", "");
            Xp.callMethod(rec, "setPwv", Float.valueOf(0.0f));
            Xp.callMethod(rec, "setEcgDiagnosisResults", Integer.valueOf(0));
            Xp.callMethod(rec, "setDegreeVascularElasticity", Integer.valueOf(0));
            Xp.callMethod(rec, "setVersion", Integer.valueOf(3));
            Xp.callMethod(rec, "setDel", Integer.valueOf(0));

            if (latestHr > 0) {
                Xp.callMethod(rec, "setHeartRate", Integer.valueOf(latestHr));
            }
            if (latestSpo2 > 0) {
                Xp.callMethod(rec, "setSpo2", Integer.valueOf(latestSpo2));
            }
            if (latestWellness > 0) {
                Xp.callMethod(rec, "setStress", Integer.valueOf(latestWellness));
            }

            Xp.callMethod(rec, "setValidMeasurementItems", joinComma(validItems));
            Xp.callMethod(rec, "setTotalMeasurementItems", Integer.valueOf(validItems.size()));
            Xp.callMethod(rec, "setFocusMeasurementItems", joinComma(focusItems));
            Xp.callMethod(rec, "setExtra", "{\"disableEcg\":true,\"disablePwv\":true,\"disableOsa\":true}");
            Xp.callMethod(rec, "setUserBodyInfo", userBodyJsonStr);
            Xp.callMethod(rec, "setCardioHistoryInfo", cardioHistoryJson.toString());
            Xp.callMethod(rec, "setHrvInfo", hrvInfoJson.toString());

            if (latestSleepScore > 0) {
                JSONObject singleSleepJson = new JSONObject();
                singleSleepJson.put("state", 0);
                singleSleepJson.put("sleepScore", latestSleepScore);
                Xp.callMethod(rec, "setSingleSleepInfo", singleSleepJson.toString());
            }
            if (sleepDetailsArr.length() > 0) {
                JSONObject scoreAnalysisJson = new JSONObject();
                int curAvg = sleepCount > 0 ? Math.round((float) sleepSum / sleepCount) : latestSleepScore;
                scoreAnalysisJson.put("timestamp", latestSleepSec);
                scoreAnalysisJson.put("lastAvgScore", prevSleepScore > 0 ? prevSleepScore : latestSleepScore);
                scoreAnalysisJson.put("curAvgScore", curAvg);
                scoreAnalysisJson.put("details", sleepDetailsArr);
                Xp.callMethod(rec, "setScoreAnalysis", scoreAnalysisJson.toString());
            }

            boolean ok = insertAssessmentRecord(rec);
            Xp.log(TAG, "WellnessOverviewGenerator: saved AssessmentRecord ok=" + ok
                    + " dev=" + deviceUniqueId + " (" + deviceName + ")"
                    + " hr=" + latestHr + " spo2=" + latestSpo2
                    + " hrv=" + latestHrv + " hrvState=" + latestHrvState
                    + " sleep=" + latestSleepScore + " (sleep1011Rows=" + sleepRows.size() + ")"
                    + " rhrDays=" + restHrArr.length()
                    + " validItems=" + joinComma(validItems));

            if (ok) {
                notifyUiRefresh(recordsActivityRef, cardVmRef);
            }
        } catch (Throwable t) {
            Xp.log(TAG, "WellnessOverviewGenerator.generateAndSaveSync failed", t);
        } finally {
            sGenerating.set(false);
        }
    }

    private static void notifyUiRefresh(final WeakReference<Activity> recordsActivityRef,
                                        final WeakReference<Object> cardVmRef) {
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                if (recordsActivityRef != null) {
                    Activity act = recordsActivityRef.get();
                    if (act != null && !act.isFinishing() && !act.isDestroyed()) {
                        Xp.log(TAG, "WellnessOverviewGenerator: refreshing CardiovascularRecordsActivity");
                        Xp.callMethod(act, "Da");
                    }
                }
                if (cardVmRef != null) {
                    Object vm = cardVmRef.get();
                    if (vm != null) {
                        Xp.log(TAG, "WellnessOverviewGenerator: refreshing CardiovascularCardViewModel");
                        Xp.callMethod(vm, "p");
                    }
                }
            }
        });
    }

    private static String resolveSsoid() {
        try {
            Class<?> bmClass = Xp.findClass("com.oplus.aiunit.vision.bm");
            Object account = bmClass.getDeclaredMethod("a").invoke(null);
            if (account != null) {
                Object s = Xp.callMethod(account, "getSsoid");
                if (s != null && !String.valueOf(s).isEmpty()) {
                    return String.valueOf(s);
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Class<?> mz4Class = Xp.findClass("com.oplus.aiunit.vision.mz4");
            Method h = mz4Class.getDeclaredMethod("h");
            h.setAccessible(true);
            Object s = h.invoke(null);
            return s == null ? null : String.valueOf(s);
        } catch (Throwable t) {
            Xp.log(TAG, "resolveSsoid failed", t);
            return null;
        }
    }

    private static String[] resolveDevice() {
        String mac = "";
        String name = "OnePlus Watch 2R";
        try {
            Class<?> lo4Class = Xp.findClass("com.oplus.aiunit.vision.lo4");
            Field f = lo4Class.getDeclaredField("b");
            f.setAccessible(true);
            Object mgr = f.get(null);
            if (mgr != null) {
                Object macObj = Xp.callMethod(mgr, "getCurrActiveMac");
                if (macObj != null) {
                    mac = String.valueOf(macObj);
                }
                Object devInfo = Xp.callMethod(mgr, "h");
                if (devInfo != null) {
                    Object nameObj = Xp.callMethod(devInfo, "getName");
                    if (nameObj != null && !String.valueOf(nameObj).isEmpty()) {
                        name = String.valueOf(nameObj);
                    }
                    if (mac.isEmpty()) {
                        Object m2 = Xp.callMethod(devInfo, "getMac");
                        if (m2 != null) {
                            mac = String.valueOf(m2);
                        }
                    }
                }
            }
        } catch (Throwable t) {
            Xp.log(TAG, "resolveDevice failed", t);
        }
        return new String[]{mac, name};
    }

    private static List<?> readTable(String ssoid, int table, long startMs, long endMs, int count, int sortOrder) {
        return readTable(ssoid, table, startMs, endMs, count, sortOrder, 0, 0);
    }

    private static List<?> readTable(String ssoid, int table, long startMs, long endMs, int count, int sortOrder,
                                     int groupUnitType) {
        return readTable(ssoid, table, startMs, endMs, count, sortOrder, groupUnitType, 0);
    }

    private static List<?> readTable(String ssoid, int table, long startMs, long endMs, int count, int sortOrder,
                                     int groupUnitType, int isParse) {
        try {
            Class<?> optClass = Xp.findClass("com.heytap.databaseengine.option.DataReadOption");
            Constructor<?> ctor = optClass.getDeclaredConstructor();
            ctor.setAccessible(true);
            Object opt = ctor.newInstance();
            Xp.callMethod(opt, "setSsoid", ssoid);
            Xp.callMethod(opt, "setDataTable", Integer.valueOf(table));
            Xp.callMethod(opt, "setStartTime", Long.valueOf(startMs));
            Xp.callMethod(opt, "setEndTime", Long.valueOf(endMs));
            Xp.callMethod(opt, "setSortOrder", Integer.valueOf(sortOrder));
            if (groupUnitType > 0) {
                Xp.callMethod(opt, "setGroupUnitType", Integer.valueOf(groupUnitType));
            }
            if (isParse > 0) {
                Xp.callMethod(opt, "setIsParse", Integer.valueOf(isParse));
            }
            if (count > 0) {
                Xp.callMethod(opt, "setCount", Integer.valueOf(count));
            }

            Class<?> apiClass = Xp.findClass("com.heytap.databaseengine.api.SportHealthDataAPI");
            Object api = apiClass.getDeclaredMethod("getInstance").invoke(null);
            Method readMethod = apiClass.getDeclaredMethod("readSportHealthData", optClass);
            Object ocd = readMethod.invoke(api, opt);

            Object bean = awaitOcd(ocd);
            if (bean == null) {
                return Collections.emptyList();
            }
            int errorCode = toInt(Xp.callMethod(bean, "getErrorCode"));
            if (errorCode != 0) {
                return Collections.emptyList();
            }
            Object obj = Xp.callMethod(bean, "getObj");
            if (obj instanceof List<?>) {
                return (List<?>) obj;
            }
        } catch (Throwable t) {
            Xp.log(TAG, "readTable(" + table + ") failed", t);
        }
        return Collections.emptyList();
    }

    private static String buildUserBodyInfoJson(String ssoid, String deviceName) {
        JSONObject j = new JSONObject();
        try {
            j.put("deviceName", deviceName);
            Class<?> apiClass = Xp.findClass("com.heytap.databaseengine.api.SportHealthDataAPI");
            Object api = apiClass.getDeclaredMethod("getInstance").invoke(null);
            Object ocd = apiClass.getDeclaredMethod("getUserInfo", String.class).invoke(api, ssoid);
            Object bean = awaitOcd(ocd);
            if (bean != null && toInt(Xp.callMethod(bean, "getErrorCode")) == 0) {
                Object obj = Xp.callMethod(bean, "getObj");
                if (obj instanceof List<?> && !((List<?>) obj).isEmpty()) {
                    Object u = ((List<?>) obj).get(0);
                    String sexStr = strOrNull(Xp.callMethod(u, "getSex"));
                    int sexInt = "M".equals(sexStr) ? 1 : ("F".equals(sexStr) ? 2 : 0);
                    j.put("sex", sexInt);

                    String hStr = strOrNull(Xp.callMethod(u, "getHeight"));
                    if (hStr != null) {
                        j.put("height", (double) (Integer.parseInt(hStr) / 10.0f));
                    }
                    String wStr = strOrNull(Xp.callMethod(u, "getWeight"));
                    if (wStr != null) {
                        j.put("weight", (double) (Integer.parseInt(wStr) / 1000.0f));
                    }
                    int age = toInt(Xp.callMethod(u, "getAge"));
                    if (age <= 0) {
                        String birth = strOrNull(Xp.callMethod(u, "getBirthday"));
                        if (birth != null) {
                            LocalDate bDate = LocalDate.parse(birth, DateTimeFormatter.ofPattern("yyyy-MM-dd"));
                            age = Period.between(bDate, LocalDate.now()).getYears();
                        }
                    }
                    if (age > 0) {
                        j.put("age", age);
                    }
                }
            }
        } catch (Throwable t) {
            Xp.log(TAG, "buildUserBodyInfoJson partial/failed: " + t.getMessage());
        }
        return j.toString();
    }

    private static Object awaitOcd(Object ocd) throws Exception {
        if (ocd == null) {
            return null;
        }
        ClassLoader cl = Xp.getAppClassLoader();
        Class<?> ocdClass = Xp.findClass("com.oplus.aiunit.vision.ocd");
        Class<?> bedClass = Xp.findClass("com.oplus.aiunit.vision.bed");

        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<Object> resultRef = new AtomicReference<>(null);
        final AtomicReference<Object> dispRef = new AtomicReference<>(null);

        Object observer = Proxy.newProxyInstance(cl, new Class<?>[]{bedClass}, new InvocationHandler() {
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
            Object disposed = Xp.callMethod(disposable, "isDisposed");
            if (!Boolean.TRUE.equals(disposed)) {
                Xp.callMethod(disposable, "dispose");
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean insertAssessmentRecord(Object rec) throws Exception {
        Class<?> insertOptClass = Xp.findClass("com.heytap.databaseengine.option.DataInsertOption");
        Constructor<?> optCtor = insertOptClass.getDeclaredConstructor();
        optCtor.setAccessible(true);
        Object opt = optCtor.newInstance();
        insertOptClass.getDeclaredMethod("setDataTable", int.class).invoke(opt, Integer.valueOf(1051));
        insertOptClass.getDeclaredMethod("setDatas", List.class).invoke(opt, Collections.singletonList(rec));

        Class<?> apiClass = Xp.findClass("com.heytap.databaseengine.api.SportHealthDataAPI");
        Object api = apiClass.getDeclaredMethod("getInstance").invoke(null);
        Object ocd = apiClass.getDeclaredMethod("insertSportHealthData", insertOptClass).invoke(api, opt);

        Object bean = awaitOcd(ocd);
        if (bean == null) {
            Xp.log(TAG, "WellnessOverviewGenerator.insertAssessmentRecord: null CommonBackBean");
            return false;
        }
        int errorCode = toInt(Xp.callMethod(bean, "getErrorCode"));
        if (errorCode != 0) {
            Xp.log(TAG, "WellnessOverviewGenerator.insertAssessmentRecord failed: " + bean);
            return false;
        }
        return true;
    }

    private static int wellnessToState(int wellness) {
        if (wellness <= 25) return 1;
        if (wellness <= 50) return 2;
        if (wellness <= 75) return 3;
        return 4;
    }

    private static int toDateInt(LocalDate d) {
        return d.getYear() * 10000 + d.getMonthValue() * 100 + d.getDayOfMonth();
    }

    private static long dateIntToMs(int dateInt) {
        try {
            LocalDate d = LocalDate.of(dateInt / 10000, (dateInt / 100) % 100, dateInt % 100);
            return d.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static int dateIntToSec(int dateInt) {
        long ms = dateIntToMs(dateInt);
        return ms > 0 ? (int) (ms / 1000L) : 0;
    }

    private static int toInt(Object val) {
        return val instanceof Number ? ((Number) val).intValue() : 0;
    }

    private static String strOrNull(Object val) {
        if (val == null) return null;
        String s = String.valueOf(val);
        return s.isEmpty() ? null : s;
    }

    private static String joinComma(List<String> items) {
        if (items.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(items.get(i));
        }
        return sb.toString();
    }
}
