package dev.ohealth.unlocker.features;

import dev.ohealth.unlocker.Xp;

import io.github.libxposed.api.XposedInterface;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Phone-side bridge that converts OnePlus Watch 2R Stress sync batches
 * (dataType=8 -> jjl$a#a, table 1017) into PhysicalMentalStatus (table 1073),
 * letting OHealth's own StatPhysicalMental (n5l) populate table 1074.
 */
public final class MindAndBodyBridge {

    private static final String TAG = "OHealthUnlocker";

    private static volatile boolean sReflectReady;

    private static Method sMz4H;
    private static Method sItemGetStress;
    private static Method sItemGetMinuteOffset;
    private static Method sItemGetType;
    private static Method sItemGetSdnn;
    private static Method sItemGetRmssd;

    private static Constructor<?> sPmStatusCtor;
    private static Method sSetSsoid;
    private static Method sSetTimestamp;
    private static Method sSetDataClient;
    private static Method sSetType;
    private static Method sSetValue;
    private static Method sSetStress;
    private static Method sSetStressState;
    private static Method sSetDisplay;

    private static Constructor<?> sInsertOptCtor;
    private static Method sSetDataTable;
    private static Method sSetDatas;

    private static Method sGetApiInstance;
    private static Method sInsertSportHealthData;
    private static Method sOcdSubscribe;
    private static Constructor<?> sU8mCtor;
    private static Method sU8mAwait;

    private MindAndBodyBridge() {
    }

    public static void install() {
        try {
            Class<?> jjlCompanion = Xp.findClass("com.oplus.aiunit.vision.jjl$a");
            Class<?>[] params = new Class<?>[]{List.class, int.class, String.class};
            Xp.MethodHook hook = new Xp.MethodHook() {
                @Override
                public Object after(XposedInterface.Chain chain, Object result) {
                    try {
                        bridgeBatch(chain);
                    } catch (Throwable t) {
                        Xp.log(TAG, "MindAndBodyBridge failed", t);
                    }
                    return result;
                }
            };
            boolean ok = Xp.hookMethod(jjlCompanion, "a", params, hook);
            Xp.log(TAG, "hook jjl$a#a (Stress -> 1073 bridge): " + (ok ? "OK" : "FAILED"));
        } catch (Throwable t) {
            Xp.log(TAG, "hook jjl$a#a (Stress -> 1073 bridge): FAILED", t);
        }
    }

    private static void ensureReflect(Class<?> itemClass) throws Exception {
        if (sReflectReady) {
            return;
        }
        synchronized (MindAndBodyBridge.class) {
            if (sReflectReady) {
                return;
            }
            Class<?> mz4Class = Xp.findClass("com.oplus.aiunit.vision.mz4");
            sMz4H = mz4Class.getDeclaredMethod("h");
            sMz4H.setAccessible(true);

            sItemGetStress = itemClass.getMethod("getStress");
            sItemGetMinuteOffset = itemClass.getMethod("getMinuteOffset");
            sItemGetType = itemClass.getMethod("getType");
            sItemGetSdnn = itemClass.getMethod("getSdnn");
            sItemGetRmssd = itemClass.getMethod("getRmssd");

            Class<?> pmStatusClass = Xp.findClass("com.heytap.databaseengine.model.physicalMental.PhysicalMentalStatus");
            sPmStatusCtor = pmStatusClass.getDeclaredConstructor();
            sPmStatusCtor.setAccessible(true);
            sSetSsoid = pmStatusClass.getDeclaredMethod("setSsoid", String.class);
            sSetTimestamp = pmStatusClass.getDeclaredMethod("setDataCreatedTimestamp", long.class);
            sSetDataClient = pmStatusClass.getDeclaredMethod("setDataClient", String.class);
            sSetType = pmStatusClass.getDeclaredMethod("setType", int.class);
            sSetValue = pmStatusClass.getDeclaredMethod("setValue", int.class);
            sSetStress = pmStatusClass.getDeclaredMethod("setStress", int.class);
            sSetStressState = pmStatusClass.getDeclaredMethod("setStressState", int.class);
            sSetDisplay = pmStatusClass.getDeclaredMethod("setDisplay", int.class);

            Class<?> insertOptClass = Xp.findClass("com.heytap.databaseengine.option.DataInsertOption");
            sInsertOptCtor = insertOptClass.getDeclaredConstructor();
            sInsertOptCtor.setAccessible(true);
            sSetDataTable = insertOptClass.getDeclaredMethod("setDataTable", int.class);
            sSetDatas = insertOptClass.getDeclaredMethod("setDatas", List.class);

            Class<?> apiClass = Xp.findClass("com.heytap.databaseengine.api.SportHealthDataAPI");
            sGetApiInstance = apiClass.getDeclaredMethod("getInstance");
            sInsertSportHealthData = apiClass.getDeclaredMethod("insertSportHealthData", insertOptClass);

            Class<?> ocdClass = Xp.findClass("com.oplus.aiunit.vision.ocd");
            Class<?> bedClass = Xp.findClass("com.oplus.aiunit.vision.bed");
            sOcdSubscribe = ocdClass.getDeclaredMethod("subscribe", bedClass);

            Class<?> u8mClass = Xp.findClass("com.oplus.aiunit.vision.u8m");
            sU8mCtor = u8mClass.getDeclaredConstructor();
            sU8mCtor.setAccessible(true);
            sU8mAwait = u8mClass.getDeclaredMethod("a");

            sReflectReady = true;
        }
    }

    private static void bridgeBatch(XposedInterface.Chain chain) throws Exception {
        Object arg0 = chain.getArg(0);
        if (!(arg0 instanceof List<?>)) {
            return;
        }
        List<?> items = (List<?>) arg0;
        if (items.isEmpty()) {
            return;
        }

        int dataStartTime = ((Number) chain.getArg(1)).intValue();
        String deviceUniqueId = String.valueOf(chain.getArg(2));

        ensureReflect(items.get(0).getClass());

        Object ssoidObj = sMz4H.invoke(null);
        String ssoid = ssoidObj == null ? null : String.valueOf(ssoidObj);
        if (ssoid == null || ssoid.isEmpty()) {
            Xp.log(TAG, "MindAndBodyBridge: empty ssoid, skipping batch of " + items.size());
            return;
        }

        ArrayList<Object> converted = new ArrayList<>(items.size());
        int sampleWellness = -1;
        int sampleHrv = -1;

        for (int i = 0; i < items.size(); i++) {
            Object item = items.get(i);
            if (item == null) {
                continue;
            }
            int stress = ((Number) sItemGetStress.invoke(item)).intValue();
            int minuteOffset = ((Number) sItemGetMinuteOffset.invoke(item)).intValue();
            int type = ((Number) sItemGetType.invoke(item)).intValue();
            int sdnn = ((Number) sItemGetSdnn.invoke(item)).intValue();
            int rmssd = ((Number) sItemGetRmssd.invoke(item)).intValue();

            if (i < 3) {
                Xp.log(TAG, "MindAndBodyBridge sample[" + i + "] total=" + items.size()
                        + " stress=" + stress + " sdnn=" + sdnn + " rmssd=" + rmssd
                        + " type=" + type + " minOff=" + minuteOffset);
            }

            if (stress <= 0 || stress > 100) {
                continue;
            }

            long timestampMs = ((long) dataStartTime + ((long) minuteOffset) * 60L) * 1000L;
            int wellness = Math.max(1, Math.min(100, 100 - stress));
            int stressState;
            if (wellness <= 25) {
                stressState = 1;
            } else if (wellness <= 50) {
                stressState = 2;
            } else if (wellness <= 75) {
                stressState = 3;
            } else {
                stressState = 4;
            }
            int hrv = rmssd > 0 ? rmssd : (sdnn > 0 ? sdnn : 0);
            int pmType = type != 0 ? 1 : 0;

            Object pm = sPmStatusCtor.newInstance();
            sSetSsoid.invoke(pm, ssoid);
            sSetTimestamp.invoke(pm, timestampMs);
            sSetDataClient.invoke(pm, deviceUniqueId);
            sSetType.invoke(pm, pmType);
            sSetValue.invoke(pm, hrv);
            sSetStress.invoke(pm, wellness);
            sSetStressState.invoke(pm, stressState);
            sSetDisplay.invoke(pm, 1);
            converted.add(pm);

            if (sampleWellness < 0) {
                sampleWellness = wellness;
                sampleHrv = hrv;
            }
        }

        if (converted.isEmpty()) {
            Xp.log(TAG, "MindAndBodyBridge: 0 valid items in batch of " + items.size());
            return;
        }

        Object opt = sInsertOptCtor.newInstance();
        sSetDataTable.invoke(opt, 1073);
        sSetDatas.invoke(opt, converted);

        Object api = sGetApiInstance.invoke(null);
        Object ocd = sInsertSportHealthData.invoke(api, opt);
        Object u8m = sU8mCtor.newInstance();
        sOcdSubscribe.invoke(ocd, u8m);
        boolean ok = Boolean.TRUE.equals(sU8mAwait.invoke(u8m));

        Xp.log(TAG, "MindAndBodyBridge: bridged " + converted.size() + "/" + items.size()
                + " Stress items -> table 1073, ok=" + ok
                + ", sampleWellness=" + sampleWellness + ", sampleHrv=" + sampleHrv);
        if (ok) {
            MindAndBodyAchievementGenerator.syncAsync(false);
        }
    }
}
