package dev.ohealth.unlocker.features;

import dev.ohealth.unlocker.Xp;

import io.github.libxposed.api.XposedInterface;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Unlocks Fall Detection in OHealth 5.1.14 for OnePlus Watch 2R:
 * - at5#W0(): Devices tab bit 78 (Fall Detection -> FallDownFragment)
 *
 * Note: Cycle Tracker (at5#j5, stb#Y0, zok#y) was tested and pruned because
 * OnePlus Watch 2R firmware times out on BLE cid 126/129 and sid=5, cid=248.
 */
public final class SafetyAndCycleFeature {

    private static final String TAG = "OHealthUnlocker";
    private static final Class<?>[] NO_PARAMS = new Class<?>[0];

    private static final AtomicBoolean LOGGED_AT5_W0 = new AtomicBoolean();

    private SafetyAndCycleFeature() {
    }

    public static void install() {
        Xp.log(TAG, "SafetyAndCycleFeature.install()");
        hookTrue("com.oplus.aiunit.vision.at5", "W0", LOGGED_AT5_W0, "at5#W0 Fall Detection");
    }

    private static void hookTrue(final String className, final String methodName,
            final AtomicBoolean logged, final String label) {
        try {
            Xp.MethodHook hook = new Xp.MethodHook() {
                @Override
                public Object after(XposedInterface.Chain chain, Object result) {
                    if (logged.compareAndSet(false, true)) {
                        Xp.log(TAG, label + " -> TRUE (orig=" + result + ")");
                    }
                    return Boolean.TRUE;
                }
            };
            boolean ok = Xp.hookMethod(Xp.findClass(className), methodName, NO_PARAMS, hook);
            Xp.log(TAG, "hook " + className + "#" + methodName + ": " + (ok ? "OK" : "FAILED"));
        } catch (Throwable t) {
            Xp.log(TAG, "hook " + className + "#" + methodName + ": FAILED", t);
        }
    }
}
