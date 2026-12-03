package dev.ohealth.unlocker.features;

import android.app.Activity;
import android.os.Bundle;

import dev.ohealth.unlocker.Xp;

import io.github.libxposed.api.XposedInterface;

import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Mind and Body feature set for OHealth 5.1.14 on OnePlus Watch 2R.
 *
 * All hooks are installed reflectively so this file has no compile-time
 * dependency on the target app classes.
 */
public final class MindAndBodyFeature {

    private static final String TAG = "OHealthUnlocker";
    private static final Class<?>[] NO_PARAMS = new Class<?>[0];

    private static final AtomicBoolean LOGGED_AT5 = new AtomicBoolean();
    private static final AtomicBoolean LOGGED_ZOK_C = new AtomicBoolean();
    private static final AtomicBoolean LOGGED_ZOK_Z2 = new AtomicBoolean();
    private static final AtomicBoolean LOGGED_ZOK_B0 = new AtomicBoolean();
    private static final AtomicBoolean LOGGED_PK9_K0 = new AtomicBoolean();
    private static final AtomicBoolean LOGGED_HRV_TIPS = new AtomicBoolean();

    private MindAndBodyFeature() {
    }

    public static void install() {
        Xp.log(TAG, "MindAndBodyFeature.install()");

        // UI & Settings unlocks
        hookAt5C();
        hookZokC();
        hookZokZ2();
        hookZokB0();
        hookPk9K0();
        hookHideHrvTips();

        // Phone-side Stress (1017) -> PhysicalMentalStatus (1073) bridge & Achievements (1075)
        MindAndBodyBridge.install();
        hookStressDataAnalyzeVmA();
        hookAchievementHistoryActivity();
    }

    /** Devices tab: expose the Mind and Body entry (bit 64) instead of plain Stress. */
    private static void hookAt5C() {
        try {
            Xp.MethodHook hook = new Xp.MethodHook() {
                @Override
                public Object after(XposedInterface.Chain chain, Object result) {
                    if (LOGGED_AT5.compareAndSet(false, true)) {
                        Object info = Xp.callMethod(chain.getThisObject(), "getDeviceInfo");
                        String model = info == null ? "null" : String.valueOf(Xp.callMethod(info, "getModel"));
                        String firmware = info == null ? "null" : String.valueOf(Xp.callMethod(info, "getFirmwareVersion"));
                        Xp.log(TAG, "at5.c() -> TRUE (first hit), deviceInfo model=" + model
                                + ", firmwareVersion=" + firmware);
                    }
                    return Boolean.TRUE;
                }
            };
            boolean ok = Xp.hookMethod(Xp.findClass("com.oplus.aiunit.vision.at5"), "c", NO_PARAMS, hook);
            Xp.log(TAG, "hook at5#c: " + (ok ? "OK" : "FAILED"));
        } catch (Throwable t) {
            Xp.log(TAG, "hook at5#c: FAILED", t);
        }
    }

    /** Device settings UI: Mind and Body texts + Goal settings row. */
    private static void hookZokC() {
        try {
            Xp.MethodHook hook = new Xp.MethodHook() {
                @Override
                public Object after(XposedInterface.Chain chain, Object result) {
                    if (LOGGED_ZOK_C.compareAndSet(false, true)) {
                        Xp.log(TAG, "zok.c() -> TRUE (first hit)");
                    }
                    return Boolean.TRUE;
                }
            };
            boolean ok = Xp.hookMethod(Xp.findClass("com.oplus.aiunit.vision.zok"), "c", NO_PARAMS, hook);
            Xp.log(TAG, "hook zok#c: " + (ok ? "OK" : "FAILED"));
        } catch (Throwable t) {
            Xp.log(TAG, "hook zok#c: FAILED", t);
        }
    }

    /** Achievement reminders row. */
    private static void hookZokZ2() {
        try {
            Xp.MethodHook hook = new Xp.MethodHook() {
                @Override
                public Object after(XposedInterface.Chain chain, Object result) {
                    if (LOGGED_ZOK_Z2.compareAndSet(false, true)) {
                        Xp.log(TAG, "zok.z2() -> TRUE (first hit, Achievement reminders)");
                    }
                    return Boolean.TRUE;
                }
            };
            boolean ok = Xp.hookMethod(Xp.findClass("com.oplus.aiunit.vision.zok"), "z2", NO_PARAMS, hook);
            Xp.log(TAG, "hook zok#z2: " + (ok ? "OK" : "FAILED"));
        } catch (Throwable t) {
            Xp.log(TAG, "hook zok#z2: FAILED", t);
        }
    }

    /** WellbeingGoalSettingFragment instead of the plain GoalSettingFragment. */
    private static void hookZokB0() {
        try {
            Xp.MethodHook hook = new Xp.MethodHook() {
                @Override
                public Object after(XposedInterface.Chain chain, Object result) {
                    if (LOGGED_ZOK_B0.compareAndSet(false, true)) {
                        Xp.log(TAG, "zok.b0() -> TRUE (first hit, WellbeingGoalSettingFragment)");
                    }
                    return Boolean.TRUE;
                }
            };
            boolean ok = Xp.hookMethod(Xp.findClass("com.oplus.aiunit.vision.zok"), "b0", NO_PARAMS, hook);
            Xp.log(TAG, "hook zok#b0: " + (ok ? "OK" : "FAILED"));
        } catch (Throwable t) {
            Xp.log(TAG, "hook zok#b0: FAILED", t);
        }
    }

    /** Suppress the "OPPO Watch X2 and all future models" warning banner in StressDetailActivity. */
    private static void hookHideHrvTips() {
        try {
            Class<?>[] params = new Class<?>[]{String.class, boolean.class};
            Xp.MethodHook hook = new Xp.MethodHook() {
                @Override
                public Object after(XposedInterface.Chain chain, Object result) {
                    if ("SHOW_HRV_TIPS".equals(chain.getArg(0))) {
                        if (LOGGED_HRV_TIPS.compareAndSet(false, true)) {
                            Xp.log(TAG, "hnh.h(SHOW_HRV_TIPS) -> FALSE (hiding Watch X2 banner)");
                        }
                        return Boolean.FALSE;
                    }
                    return result;
                }
            };
            boolean ok = Xp.hookMethod(Xp.findClass("com.oplus.aiunit.vision.hnh"), "h", params, hook);
            Xp.log(TAG, "hook hnh#h (hide SHOW_HRV_TIPS): " + (ok ? "OK" : "FAILED"));
        } catch (Throwable t) {
            Xp.log(TAG, "hook hnh#h (hide SHOW_HRV_TIPS): FAILED", t);
        }
    }

    /** V1 achievement capability (Sun exposure / Exercise / Calories / Bedtime goals). */
    private static void hookPk9K0() {
        try {
            Xp.MethodHook hook = new Xp.MethodHook() {
                @Override
                public Object after(XposedInterface.Chain chain, Object result) {
                    if (LOGGED_PK9_K0.compareAndSet(false, true)) {
                        Xp.log(TAG, "pk9.K0() -> TRUE (first hit, V1 achievement goals)");
                    }
                    return Boolean.TRUE;
                }
            };
            boolean ok = Xp.hookMethod(Xp.findClass("com.oplus.aiunit.vision.pk9"), "K0", NO_PARAMS, hook);
            Xp.log(TAG, "hook pk9#K0: " + (ok ? "OK" : "FAILED"));
        } catch (Throwable t) {
            Xp.log(TAG, "hook pk9#K0: FAILED", t);
        }
    }

    /** Sync table 1075 achievements when Mind and Body detail ViewModel loads achievement card. */
    private static void hookStressDataAnalyzeVmA() {
        try {
            Class<?>[] params = new Class<?>[]{long.class, long.class};
            Xp.MethodHook hook = new Xp.MethodHook() {
                @Override
                public Object after(XposedInterface.Chain chain, Object result) {
                    long startMs = ((Number) chain.getArg(0)).longValue();
                    long endMs = ((Number) chain.getArg(1)).longValue();
                    MindAndBodyAchievementGenerator.syncAsync(
                            false,
                            new WeakReference<Object>(chain.getThisObject()),
                            startMs,
                            endMs,
                            null);
                    return result;
                }
            };
            boolean ok = Xp.hookMethod(
                    Xp.findClass("com.heytap.health.hrv.viewmodel.StressDataAnalyzeVM"),
                    "A",
                    params,
                    hook);
            Xp.log(TAG, "hook StressDataAnalyzeVM#A: " + (ok ? "OK" : "FAILED"));
        } catch (Throwable t) {
            Xp.log(TAG, "hook StressDataAnalyzeVM#A: FAILED", t);
        }
    }

    /** Sync table 1075 achievements when AchievementHistoryActivity opens. */
    private static void hookAchievementHistoryActivity() {
        try {
            Class<?>[] params = new Class<?>[]{Bundle.class};
            Xp.MethodHook hook = new Xp.MethodHook() {
                @Override
                public Object after(XposedInterface.Chain chain, Object result) {
                    Object self = chain.getThisObject();
                    if (self instanceof Activity) {
                        MindAndBodyAchievementGenerator.syncAsync(
                                false,
                                null,
                                0L,
                                0L,
                                new WeakReference<Activity>((Activity) self));
                    }
                    return result;
                }
            };
            boolean ok = Xp.hookMethod(
                    Xp.findClass("com.heytap.health.hrv.ui.achievement.AchievementHistoryActivity"),
                    "onCreate",
                    params,
                    hook);
            Xp.log(TAG, "hook AchievementHistoryActivity#onCreate: " + (ok ? "OK" : "FAILED"));
        } catch (Throwable t) {
            Xp.log(TAG, "hook AchievementHistoryActivity#onCreate: FAILED", t);
        }
    }
}
