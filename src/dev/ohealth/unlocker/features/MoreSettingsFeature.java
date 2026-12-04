package dev.ohealth.unlocker.features;

import dev.ohealth.unlocker.Xp;

import io.github.libxposed.api.XposedInterface;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Unlocks Live Alerts and More Settings entries in OHealth 5.1.14 for OnePlus Watch 2R:
 * - oec#C0() -> 2: Live Alerts UI row (NotificationFluidActivity, Android 16+)
 * - lwc#C0() -> 2: Live Alerts notification forwarding pipeline & fluid_tips preview
 * - ca3#W3() -> true: World Clock item 48 (ThirdWorldClock)
 */
public final class MoreSettingsFeature {

    private static final String TAG = "OHealthUnlocker";
    private static final String CLASS_OEC = "com.oplus.aiunit.vision.oec";
    private static final String CLASS_LWC = "com.oplus.aiunit.vision.lwc";
    private static final String CLASS_CA3 = "com.oplus.aiunit.vision.ca3";
    private static final Class<?>[] NO_PARAMS = new Class<?>[0];

    private MoreSettingsFeature() {
    }

    public static void install() {
        Xp.log(TAG, "MoreSettingsFeature.install()");
        hookFluidSupport(CLASS_OEC, "oec.C0() Live Alerts UI");
        hookFluidSupport(CLASS_LWC, "lwc.C0() Live Alerts forwarding");
        Xp.hookTrue(CLASS_CA3, "W3", NO_PARAMS, "ca3#W3 World Clock");
    }

    private static void hookFluidSupport(final String className, final String label) {
        try {
            final AtomicBoolean logged = new AtomicBoolean();
            Xp.MethodHook hook = new Xp.MethodHook() {
                @Override
                public Object after(XposedInterface.Chain chain, Object result) {
                    int val = result instanceof Integer ? ((Integer) result).intValue() : 0;
                    int ret = val > 0 ? val : 2;
                    if (logged.compareAndSet(false, true)) {
                        Xp.log(TAG, label + " -> " + ret + " (orig=" + result + ")");
                    }
                    return Integer.valueOf(ret);
                }
            };
            boolean ok = Xp.hookMethod(Xp.findClass(className), "C0", NO_PARAMS, hook);
            Xp.log(TAG, "hook " + className + "#C0: " + (ok ? "OK" : "FAILED"));
        } catch (Throwable t) {
            Xp.log(TAG, "hook " + className + "#C0: FAILED", t);
        }
    }
}
