package com.common.corekit.billing;

import android.content.Context;

import com.common.corekit.CoreKit;
import com.common.corekit.CoreKitConfig;
import com.common.corekit.config.RemoteConfigHelper;
import com.common.corekit.report.ReportManager;

import androidx.annotation.NonNull;

/**
 * Pro 功能统一拦截：已解锁（或未启用 billing 的渠道）直接放行，
 * 否则通过宿主注入的 {@link CoreKitConfig.PaywallLauncher} 跳转付费墙。
 */
public class ProGate {

    /**
     * Pro 功能是否可用（未启用 billing 的渠道不做拦截）
     */
    public static boolean isFeatureUnlocked(@NonNull Context context) {
        if (!CoreKit.getConfig().isBillingEnabled()) return true;
        return ProManager.isPro(context);
    }

    /**
     * @return true - 已解锁可继续；false - 已跳转付费墙
     */
    public static boolean checkOrShowPaywall(@NonNull Context context, @NonNull String source) {
        if (isFeatureUnlocked(context)) return true;
        ReportManager.reportEvent("paywall_trigger", source);
        CoreKitConfig.PaywallLauncher launcher = CoreKit.getConfig().getPaywallLauncher();
        if (launcher != null) {
            launcher.launch(context, source);
        }
        return false;
    }

    /**
     * 是否软阻断模式：入口放行、动作处拦截。
     * 本地默认值由宿主 assets/remote_config_defaults.xml 配置，线上 Remote Config 可远端覆盖；
     * 两者均未配置（或未启用该配置）时按硬阻断兜底。
     */
    public static boolean isSoftPaywallMode() {
        String key = CoreKit.getConfig().getSoftPaywallRemoteConfigKey();
        if (key == null || key.isEmpty()) return false;
        return RemoteConfigHelper.getBoolean(key, false);
    }

    /**
     * 入口处拦截：软阻断模式下未解锁也放行（进入功能页后在动作处再拦），
     * 硬阻断模式下等同 {@link #checkOrShowPaywall}。
     *
     * @return true - 可进入功能页
     */
    public static boolean checkEntryOrShowPaywall(@NonNull Context context, @NonNull String source) {
        if (isFeatureUnlocked(context)) return true;
        if (isSoftPaywallMode()) {
            ReportManager.reportEvent("pro_soft_entry", source);
            return true;
        }
        return checkOrShowPaywall(context, source);
    }
}
