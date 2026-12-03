package dev.ohealth.unlocker.features;

import android.app.Activity;

import dev.ohealth.unlocker.Xp;

import io.github.libxposed.api.XposedInterface;

import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Unlocks 60s Wellness Overview (Cardiovascular / QuicklyCheckup V2) on OnePlus Watch 2R
 * and routes the "Measure on watch" action through a phone-side synthesizer backed by
 * real Watch 2R database records.
 */
public final class WellnessOverviewFeature {

    private static final String TAG = "OHealthUnlocker";
    private static final Class<?>[] NO_PARAMS = new Class<?>[0];

    private static final AtomicBoolean LOGGED_FY2_M0 = new AtomicBoolean();
    private static final AtomicBoolean LOGGED_FY2_O = new AtomicBoolean();
    private static final AtomicBoolean LOGGED_FY2_Z = new AtomicBoolean();
    private static final AtomicBoolean LOGGED_FY2_T3 = new AtomicBoolean();
    private static final AtomicBoolean LOGGED_ECG_ENABLE = new AtomicBoolean();
    private static final AtomicBoolean LOGGED_BOTTOM_STATE = new AtomicBoolean();

    private static volatile WeakReference<Activity> sActiveRecordsActivity = new WeakReference<>(null);

    private WellnessOverviewFeature() {
    }

    public static void install() {
        Xp.log(TAG, "WellnessOverviewFeature.install()");

        hookFy2Boolean("M0", LOGGED_FY2_M0, "fy2.M0() -> TRUE (60s feature support)");
        hookFy2Boolean("o", LOGGED_FY2_O, "fy2.o() -> TRUE (60s V2 support)");
        hookFy2Boolean("z", LOGGED_FY2_Z, "fy2.z() -> TRUE (no-ECG 60s support)");
        hookFy2Boolean("t3", LOGGED_FY2_T3, "fy2.t3() -> TRUE (bypass watch appId=15 check)");
        hookDisableEcgModule();
        hookBottomUiStateMeasure();
        hookRecordsActivityLifecycle();
        hookMeasureAction();
        hookCardViewModelRefresh();
    }

    private static void hookFy2Boolean(final String methodName, final AtomicBoolean logged, final String logMsg) {
        try {
            Xp.MethodHook hook = new Xp.MethodHook() {
                @Override
                public Object after(XposedInterface.Chain chain, Object result) {
                    if (logged.compareAndSet(false, true)) {
                        Xp.log(TAG, logMsg);
                    }
                    return Boolean.TRUE;
                }
            };
            boolean ok = Xp.hookMethod(Xp.findClass("com.oplus.aiunit.vision.fy2"), methodName, NO_PARAMS, hook);
            Xp.log(TAG, "hook fy2#" + methodName + ": " + (ok ? "OK" : "FAILED"));
        } catch (Throwable t) {
            Xp.log(TAG, "hook fy2#" + methodName + ": FAILED", t);
        }
    }

    /** Watch 2R has no ECG hardware; prevent "Turn on ECG" prompts in 60s Wellness Overview. */
    private static void hookDisableEcgModule() {
        try {
            Xp.MethodHook hook = new Xp.MethodHook() {
                @Override
                public Object after(XposedInterface.Chain chain, Object result) {
                    if (LOGGED_ECG_ENABLE.compareAndSet(false, true)) {
                        Xp.log(TAG, "CardiovascularUtil.e() -> FALSE (Watch 2R has no ECG)");
                    }
                    return Boolean.FALSE;
                }
            };
            boolean ok = Xp.hookMethod(
                    Xp.findClass("com.heytap.health.cardiovascular.util.CardiovascularUtil"),
                    "e",
                    NO_PARAMS,
                    hook
            );
            Xp.log(TAG, "hook CardiovascularUtil#e: " + (ok ? "OK" : "FAILED"));
        } catch (Throwable t) {
            Xp.log(TAG, "hook CardiovascularUtil#e: FAILED", t);
        }
    }

    /**
     * Bypass the Watch X2/Watch 3 ECG+Vascular research Prepare flow and expose the
     * Measure bottom button directly in CardiovascularRecordsActivity.
     */
    private static void hookBottomUiStateMeasure() {
        try {
            Class<?> vmClass = Xp.findClass("com.heytap.health.cardiovascular.viewmodel.CardiovascularRecordsViewModel");
            Class<?> contClass = Xp.findClass("kotlin.coroutines.Continuation");
            final Class<?> stateClass = Xp.findClass("com.heytap.health.cardiovascular.bean.BottomUIState");

            Xp.MethodHook hook = new Xp.MethodHook() {
                @Override
                @SuppressWarnings({"unchecked", "rawtypes"})
                public Object before(XposedInterface.Chain chain) {
                    if (LOGGED_BOTTOM_STATE.compareAndSet(false, true)) {
                        Xp.log(TAG, "CardiovascularRecordsViewModel.u() -> BottomUIState.Measure");
                    }
                    return Enum.valueOf((Class) stateClass, "Measure");
                }
            };
            boolean ok = Xp.hookMethod(vmClass, "u", new Class<?>[]{contClass}, hook);
            Xp.log(TAG, "hook CardiovascularRecordsViewModel#u: " + (ok ? "OK" : "FAILED"));
        } catch (Throwable t) {
            Xp.log(TAG, "hook CardiovascularRecordsViewModel#u: FAILED", t);
        }
    }

    /** Track the active CardiovascularRecordsActivity so we can trigger Da() after synthesis. */
    private static void hookRecordsActivityLifecycle() {
        try {
            Class<?> actClass = Xp.findClass("com.heytap.health.cardiovascular.ui.CardiovascularRecordsActivity");
            Xp.MethodHook hook = new Xp.MethodHook() {
                @Override
                public Object after(XposedInterface.Chain chain, Object result) {
                    Object self = chain.getThisObject();
                    if (self instanceof Activity) {
                        sActiveRecordsActivity = new WeakReference<>((Activity) self);
                    }
                    return result;
                }
            };
            boolean ok = Xp.hookMethod(actClass, "onResume", NO_PARAMS, hook);
            Xp.log(TAG, "hook CardiovascularRecordsActivity#onResume: " + (ok ? "OK" : "FAILED"));
        } catch (Throwable t) {
            Xp.log(TAG, "hook CardiovascularRecordsActivity#onResume: FAILED", t);
        }
    }

    /**
     * Intercept CardiovascularUtil#m() ("Measure on watch") so it does not send an unsupported
     * Wear OS launch request to Watch 2R, and instead synthesizes a fresh 60s Wellness Overview.
     */
    private static void hookMeasureAction() {
        try {
            Class<?> utilClass = Xp.findClass("com.heytap.health.cardiovascular.util.CardiovascularUtil");
            Xp.MethodHook hook = new Xp.MethodHook() {
                @Override
                public Object before(XposedInterface.Chain chain) {
                    Xp.log(TAG, "CardiovascularUtil.m() intercepted -> generating phone-side 60s Wellness Overview");
                    WellnessOverviewGenerator.generateAndSaveAsync(sActiveRecordsActivity, null);
                    return null;
                }
            };
            boolean ok = Xp.hookMethod(utilClass, "m", NO_PARAMS, hook);
            Xp.log(TAG, "hook CardiovascularUtil#m: " + (ok ? "OK" : "FAILED"));
        } catch (Throwable t) {
            Xp.log(TAG, "hook CardiovascularUtil#m: FAILED", t);
        }
    }

    /** Ensure today's 60s Wellness Overview exists when the Health tab card loads (runs once per process). */
    private static void hookCardViewModelRefresh() {
        try {
            Class<?> cardVmClass = Xp.findClass("com.heytap.health.cardiovascular.viewmodel.CardiovascularCardViewModel");
            Xp.MethodHook hook = new Xp.MethodHook() {
                @Override
                public Object after(XposedInterface.Chain chain, Object result) {
                    WellnessOverviewGenerator.ensureTodayRecordAsync(new WeakReference<>(chain.getThisObject()));
                    return result;
                }
            };
            boolean ok = Xp.hookMethod(cardVmClass, "p", NO_PARAMS, hook);
            Xp.log(TAG, "hook CardiovascularCardViewModel#p: " + (ok ? "OK" : "FAILED"));
        } catch (Throwable t) {
            Xp.log(TAG, "hook CardiovascularCardViewModel#p: FAILED", t);
        }
    }
}
