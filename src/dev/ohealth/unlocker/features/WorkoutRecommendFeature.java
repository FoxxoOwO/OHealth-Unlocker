package dev.ohealth.unlocker.features;

import dev.ohealth.unlocker.Xp;

import io.github.libxposed.api.XposedInterface;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Unlocks Workout / Running Recommendations (AI Trainer) in OHealth 5.1.14 for OnePlus Watch 2R.
 *
 * - com.oplus.aiunit.vision.buf (RecommendStateAbility): e3, d2, y4, i0, k2 -> true
 * - FeatureAvailabilityRuntime#v: skipped so unsupported sid=4, cid=92 is not sent to Watch 2R
 */
public final class WorkoutRecommendFeature {

    private static final String CLASS_BUF = "com.oplus.aiunit.vision.buf";
    private static final String CLASS_AVAILABILITY =
            "com.heytap.sports.recommend.service.FeatureAvailabilityRuntime";
    private static final String CLASS_AVAILABILITY_PROTO =
            "com.heytap.sportwatch.proto.RecommendProto$feature_availability_info";
    private static final Class<?>[] NO_PARAMS = new Class<?>[0];
    private static final String[] METHODS = {"e3", "d2", "y4", "i0", "k2"};

    private WorkoutRecommendFeature() {
    }

    public static void install() {
        Xp.log(Xp.TAG, "WorkoutRecommendFeature.install()");
        for (String m : METHODS) {
            Xp.hookTrue(CLASS_BUF, m, NO_PARAMS, "buf#" + m);
        }
        suppressFeatureAvailabilitySend();
    }

    private static void suppressFeatureAvailabilitySend() {
        try {
            final AtomicBoolean logged = new AtomicBoolean();
            Class<?> payloadCls = Xp.findClass(CLASS_AVAILABILITY_PROTO);
            Xp.MethodHook hook = new Xp.MethodHook() {
                @Override
                public Object before(XposedInterface.Chain chain) {
                    if (logged.compareAndSet(false, true)) {
                        Xp.log(Xp.TAG, "FeatureAvailabilityRuntime#v -> skipped (4#92 unsupported on Watch 2R)");
                    }
                    return null;
                }
            };
            boolean ok = Xp.hookMethod(
                    Xp.findClass(CLASS_AVAILABILITY),
                    "v",
                    new Class<?>[] {String.class, payloadCls},
                    hook);
            Xp.log(Xp.TAG, "hook FeatureAvailabilityRuntime#v: " + (ok ? "OK" : "FAILED"));
        } catch (Throwable t) {
            Xp.log(Xp.TAG, "hook FeatureAvailabilityRuntime#v: FAILED", t);
        }
    }
}
