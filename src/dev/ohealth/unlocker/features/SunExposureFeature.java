package dev.ohealth.unlocker.features;

import android.app.Activity;
import android.os.Bundle;

import dev.ohealth.unlocker.Xp;

import io.github.libxposed.api.XposedInterface;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Unlocks Sun Exposure on OnePlus Watch 2R:
 * 1) Keeps SUNSHINE card visible in legacy Health tab card caches.
 * 2) Triggers 7-day outdoor workout backfill + ambient light check when card/detail opens.
 * 3) Runs periodic daytime Sensor.TYPE_LIGHT monitoring in :SportDaemonService.
 */
public final class SunExposureFeature {

    private static final String TAG = "OHealthUnlocker";
    private static final String DAEMON_PROCESS = "com.heytap.health.international:SportDaemonService";
    private static final Class<?>[] NO_PARAMS = new Class<?>[0];

    private static final AtomicBoolean LOGGED_CARD_FOLLOW = new AtomicBoolean();
    private static final AtomicBoolean LOGGED_CARD_REFRESH = new AtomicBoolean();
    private static final AtomicBoolean LOGGED_DETAIL_OPEN = new AtomicBoolean();

    private SunExposureFeature() {
    }

    public static void install(String processName) {
        Xp.log(TAG, "SunExposureFeature.install() process=" + processName);

        hookAddMissingSunshineCard();
        hookSunshineCardRefresh();
        hookSunshineDetailCreate();

        if (DAEMON_PROCESS.equals(processName)) {
            SunExposureCollector.startDaemonLightMonitor();
        }
    }

    /** Ensure legacy cached Health tab card lists receive SUNSHINE as a followed (visible) card. */
    private static void hookAddMissingSunshineCard() {
        try {
            Class<?> helperClass = Xp.findClass("com.heytap.health.homecard.recycle.CardSerializeHelper");
            final Class<?> cardMsgClass = Xp.findClass("com.heytap.health.homecard.recycle.CardMsg");
            final Class<?> dataTypeClass = Xp.findClass("com.heytap.health.homecard.constant.HomeCardDataEnum$DataType");
            final Class<?> uiModeClass = Xp.findClass("com.heytap.health.homecard.constant.HomeCardDataEnum$CardUiMode");

            Xp.MethodHook hook = new Xp.MethodHook() {
                @SuppressWarnings({"unchecked", "rawtypes"})
                @Override
                public Object before(XposedInterface.Chain chain) throws Throwable {
                    Object arg0 = chain.getArg(0);
                    if (!(arg0 instanceof List)) {
                        return Boolean.FALSE;
                    }
                    List list = (List) arg0;
                    if (list.isEmpty()) {
                        return Boolean.FALSE;
                    }
                    Field dtField = dataTypeClass.getField("SUNSHINE");
                    Object sunshineType = dtField.get(null);
                    Constructor<?> ctor = cardMsgClass.getConstructor(dataTypeClass);
                    Object cardMsg = ctor.newInstance(sunshineType);
                    if (list.contains(cardMsg)) {
                        return Boolean.FALSE;
                    }
                    Field modeField = uiModeClass.getField("CARD_HALF_LINE_FOLLOWED");
                    Object followedMode = modeField.get(null);
                    Xp.callMethod(cardMsg, "setCardUiMode", followedMode);
                    list.add(cardMsg);
                    if (LOGGED_CARD_FOLLOW.compareAndSet(false, true)) {
                        Xp.log(TAG, "CardSerializeHelper.b -> added SUNSHINE as CARD_HALF_LINE_FOLLOWED");
                    }
                    return Boolean.TRUE;
                }
            };
            boolean ok = Xp.hookMethod(helperClass, "b", new Class<?>[]{List.class}, hook);
            Xp.log(TAG, "hook CardSerializeHelper#b: " + (ok ? "OK" : "FAILED"));
        } catch (Throwable t) {
            Xp.log(TAG, "hook CardSerializeHelper#b: FAILED", t);
        }
    }

    private static void hookSunshineCardRefresh() {
        try {
            Class<?> vmClass = Xp.findClass("com.heytap.health.sunshine.viewmodel.SunshineCardViewModel");
            Xp.MethodHook hook = new Xp.MethodHook() {
                @Override
                public Object after(XposedInterface.Chain chain, Object result) {
                    if (LOGGED_CARD_REFRESH.compareAndSet(false, true)) {
                        Xp.log(TAG, "SunshineCardViewModel.w() -> triggering SunExposureCollector");
                    }
                    SunExposureCollector.onCardOrDetailOpened(
                            false,
                            new WeakReference<>(chain.getThisObject()),
                            null
                    );
                    return result;
                }
            };
            boolean ok = Xp.hookMethod(vmClass, "w", NO_PARAMS, hook);
            Xp.log(TAG, "hook SunshineCardViewModel#w: " + (ok ? "OK" : "FAILED"));
        } catch (Throwable t) {
            Xp.log(TAG, "hook SunshineCardViewModel#w: FAILED", t);
        }
    }

    private static void hookSunshineDetailCreate() {
        try {
            Class<?> actClass = Xp.findClass("com.heytap.health.sunshine.ui.detail.SunshineDetailActivity");
            Xp.MethodHook hook = new Xp.MethodHook() {
                @Override
                public Object after(XposedInterface.Chain chain, Object result) {
                    Object self = chain.getThisObject();
                    if (self instanceof Activity) {
                        if (LOGGED_DETAIL_OPEN.compareAndSet(false, true)) {
                            Xp.log(TAG, "SunshineDetailActivity.onCreate -> triggering SunExposureCollector");
                        }
                        SunExposureCollector.onCardOrDetailOpened(
                                true,
                                null,
                                new WeakReference<>((Activity) self)
                        );
                    }
                    return result;
                }
            };
            boolean ok = Xp.hookMethod(actClass, "onCreate", new Class<?>[]{Bundle.class}, hook);
            Xp.log(TAG, "hook SunshineDetailActivity#onCreate: " + (ok ? "OK" : "FAILED"));
        } catch (Throwable t) {
            Xp.log(TAG, "hook SunshineDetailActivity#onCreate: FAILED", t);
        }
    }
}
