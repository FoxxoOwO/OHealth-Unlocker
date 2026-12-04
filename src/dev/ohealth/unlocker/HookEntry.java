package dev.ohealth.unlocker;

import dev.ohealth.unlocker.features.MindAndBodyFeature;
import dev.ohealth.unlocker.features.MoreSettingsFeature;
import dev.ohealth.unlocker.features.RecommendRetryFeature;
import dev.ohealth.unlocker.features.SafetyAndCycleFeature;
import dev.ohealth.unlocker.features.SunExposureFeature;
import dev.ohealth.unlocker.features.WellnessOverviewFeature;
import dev.ohealth.unlocker.features.WorkoutRecommendFeature;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam;

/**
 * Module entry point (see META-INF/xposed/java_init.list).
 */
public class HookEntry extends XposedModule {

    public static final String TARGET_PKG = "com.heytap.health.international";
    public static final String TAG = "OHealthUnlocker";

    /** Static state is per-process; OHealth has :transport, :SportDaemonService, ... */
    private static volatile boolean sInstalled;
    private static volatile String sProcessName = "";

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        sProcessName = param.getProcessName();
        Xp.init(this, HookEntry.class.getClassLoader());

        String framework;
        try {
            framework = " api=" + getApiVersion()
                    + " framework=" + getFrameworkName() + "/" + getFrameworkVersion();
        } catch (Throwable t) {
            framework = " (framework info unavailable: " + t + ")";
        }
        Xp.log(TAG, "onModuleLoaded process=" + param.getProcessName() + framework);
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        Xp.log(TAG, "onPackageReady pkg=" + param.getPackageName());
        installIfTarget(param.getPackageName(), param.getClassLoader());
    }

    @Override
    public void onPackageLoaded(PackageLoadedParam param) {
        Xp.log(TAG, "onPackageLoaded pkg=" + param.getPackageName()
                + " first=" + param.isFirstPackage());
        installIfTarget(param.getPackageName(), param.getDefaultClassLoader());
    }

    private static synchronized void installIfTarget(String packageName, ClassLoader cl) {
        if (!TARGET_PKG.equals(packageName)) {
            return;
        }
        if (sInstalled) {
            return;
        }
        sInstalled = true;

        Xp.setAppClassLoader(cl);
        Xp.log(TAG, "installing features for " + packageName);
        MindAndBodyFeature.install();
        WellnessOverviewFeature.install();
        SunExposureFeature.install(sProcessName);
        MoreSettingsFeature.install();
        SafetyAndCycleFeature.install();
        WorkoutRecommendFeature.install();
        RecommendRetryFeature.install();
    }
}
