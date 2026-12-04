package dev.ohealth.unlocker.features;

import android.os.Handler;
import android.os.Looper;

import dev.ohealth.unlocker.Xp;

import io.github.libxposed.api.XposedInterface;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.WeakHashMap;

/**
 * AI Trainer: retry a failed analysis (GUIDE_NET_FAIL/GUIDE_CLOUD_FAIL) instead of
 * leaving the user on "No analyses". The HeyTap cloud endpoint sporadically answers
 * HTTP 504, while an immediate second attempt usually returns GUIDE_SUCCESS.
 */
public final class RecommendRetryFeature {

    private static final String CLASS_VM = "com.heytap.sports.recommend.viewmodel.RecommendDataVM";
    private static final String CLASS_RESULT = "com.heytap.sports.recommend.bean.AnalyzeResult";
    private static final String CLASS_EUF = "com.oplus.aiunit.vision.euf";
    private static final String CLASS_W0H = "com.oplus.aiunit.vision.w0h";
    private static final String CLASS_STRINGS = "com.heytap.sports.recommend.R$string";

    private static final int MAX_RETRIES = 2;
    private static final long RETRY_DELAY_MS = 8000L;

    /** Per-ViewModel retry counters; weak so a closed page can be collected. */
    private static final WeakHashMap<Object, int[]> sTries = new WeakHashMap<>();
    private static final Handler sMain = new Handler(Looper.getMainLooper());
    private static final SimpleDateFormat sTimeFormat =
            new SimpleDateFormat("HH:mm", Locale.getDefault());
    private static Object sLabelFor;
    private static String sLabel;

    private RecommendRetryFeature() {
    }

    public static void install() {
        try {
            Class<?> vm = Xp.findClass(CLASS_VM);
            Class<?> result = Xp.findClass(CLASS_RESULT);
            Xp.MethodHook hook = new Xp.MethodHook() {
                @Override
                public Object after(XposedInterface.Chain chain, Object value) {
                    int code = ((Number) chain.getArg(1)).intValue();
                    Object self = chain.getThisObject();
                    if (code == 1) {
                        synchronized (sTries) {
                            sTries.remove(self);
                        }
                        rememberResult(chain.getArg(0));
                        return value;
                    }
                    if (code == 5 || code == 6) {
                        scheduleRetry(self, code);
                    }
                    return value;
                }
            };
            boolean ok = Xp.hookMethod(
                    vm, "w", new Class<?>[] {result, int.class, boolean.class}, hook);
            Xp.log(Xp.TAG, "hook RecommendDataVM#w retry: " + (ok ? "OK" : "FAILED"));
        } catch (Throwable t) {
            Xp.log(Xp.TAG, "hook RecommendDataVM#w retry: FAILED", t);
        }
        installHeaderLabel();
    }

    /**
     * The header is "No analyses" whenever today's health data is missing, even when a cached
     * analysis is shown below it. Replace that text with the time of the displayed analysis.
     */
    private static void installHeaderLabel() {
        try {
            Object id = Xp.getStaticObjectField(CLASS_STRINGS, "recommend_no_data_analyze_current");
            if (!(id instanceof Integer)) {
                Xp.log(Xp.TAG, "hook w0h#j header label: FAILED (string id)");
                return;
            }
            final int noDataId = ((Integer) id).intValue();
            Xp.MethodHook hook = new Xp.MethodHook() {
                @Override
                public Object after(XposedInterface.Chain chain, Object value) {
                    if (((Number) chain.getArg(0)).intValue() != noDataId) {
                        return value;
                    }
                    String label = cachedLabel();
                    return label != null ? label : value;
                }
            };
            boolean ok = Xp.hookMethod(
                    Xp.findClass(CLASS_W0H), "j", new Class<?>[] {int.class}, hook);
            Xp.log(Xp.TAG, "hook w0h#j header label: " + (ok ? "OK" : "FAILED"));
        } catch (Throwable t) {
            Xp.log(Xp.TAG, "hook w0h#j header label: FAILED", t);
        }
    }

    private static String cachedLabel() {
        try {
            Object euf = Xp.getStaticObjectField(CLASS_EUF, "a");
            if (euf == null) {
                return null;
            }
            Object scope = Xp.callMethod(euf, "f");
            Object cached = scope == null ? null : Xp.callMethod(euf, "j", scope);
            if (cached == null) {
                return null;
            }
            synchronized (sTimeFormat) {
                if (cached != sLabelFor) {
                    int seconds = ((Number) Xp.callMethod(cached, "getRetTimestamp")).intValue();
                    if (seconds <= 0) {
                        seconds = ((Number) Xp.callMethod(cached, "getDeviceUpdateTime")).intValue();
                    }
                    sLabel = seconds > 0
                            ? "Analysis \u00b7 " + sTimeFormat.format(new Date(seconds * 1000L))
                            : null;
                    sLabelFor = cached;
                }
                return sLabel;
            }
        } catch (Throwable t) {
            Xp.log(Xp.TAG, "header label failed", t);
            return null;
        }
    }

    /** The app only persists a result after the watch ACK; the Watch 2R never ACKs, so cache it here. */
    private static void rememberResult(Object result) {
        if (result == null) {
            return;
        }
        try {
            Object euf = Xp.getStaticObjectField(CLASS_EUF, "a");
            if (euf == null) {
                return;
            }
            Object scope = Xp.callMethod(euf, "f");
            Xp.callMethod(euf, "B", result);
            if (scope != null) {
                Xp.callMethod(euf, "C", result, scope);
            }
            Xp.log(Xp.TAG, "analyze result cached, scope=" + scope);
        } catch (Throwable t) {
            Xp.log(Xp.TAG, "analyze result cache failed", t);
        }
    }

    private static void scheduleRetry(final Object vm, final int code) {
        final int attempt;
        synchronized (sTries) {
            int[] counter = sTries.get(vm);
            if (counter == null) {
                counter = new int[] {0};
                sTries.put(vm, counter);
            }
            if (counter[0] >= MAX_RETRIES) {
                Xp.log(Xp.TAG, "analyze retry: giving up after " + counter[0]
                        + " attempts (code=" + code + ")");
                return;
            }
            counter[0]++;
            attempt = counter[0];
        }
        Xp.log(Xp.TAG, "analyze retry #" + attempt + " in " + RETRY_DELAY_MS + " ms (code=" + code + ")");
        sMain.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    Object state = Xp.callMethod(vm, "o");
                    Object healthData = state == null ? null : Xp.callMethod(state, "getValue");
                    if (healthData != null) {
                        Xp.callMethod(vm, "y", healthData, Boolean.TRUE);
                    }
                } catch (Throwable t) {
                    Xp.log(Xp.TAG, "analyze retry #" + attempt + " failed", t);
                }
            }
        }, RETRY_DELAY_MS);
    }
}
