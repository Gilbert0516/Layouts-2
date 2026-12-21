package com.common.corekit.billing;

import android.content.Context;

import com.common.corekit.CoreKit;
import com.common.corekit.CoreKitConfig;
import com.common.corekit.config.RemoteConfigHelper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Pro 权益门面：解锁标记、限时折扣窗口计时、debug 模拟身份。
 * 解锁标记存于 CoreKit 自有 SharedPreferences，启动时由 {@link BillingManager} 静默校正
 * （换机还原/退款收回）；状态变化通过 {@link CoreKitConfig.ProStateListener} 回调宿主。
 */
public class ProManager {

    private static final String KEY_PRO_UNLOCKED = "pro_unlocked";
    private static final String KEY_DISCOUNT_START_TIME = "pro_discount_start_time";
    private static final String KEY_DEBUG_IDENTITY = "debug_identity";
    private static final String KEY_PRO_PRODUCT_ID = "pro_product_id";
    private static final String KEY_PRO_ORDER_ID = "pro_order_id";
    private static final String KEY_PRO_PURCHASE_TIME = "pro_purchase_time";

    /**
     * debug 模拟身份，仅 CoreKitConfig.debuggable 为 true 时生效
     */
    public static final int IDENTITY_REAL = 0;
    public static final int IDENTITY_FREE = 1;
    public static final int IDENTITY_PRO = 2;
    /**
     * 模拟 billing 不可用的免费用户（部分国家/地区不支持 Google Play 支付）
     */
    public static final int IDENTITY_BILLING_UNAVAILABLE = 3;

    public static boolean isPro(@NonNull Context context) {
        int identity = getDebugIdentity(context);
        if (identity == IDENTITY_PRO) return true;
        if (identity == IDENTITY_FREE || identity == IDENTITY_BILLING_UNAVAILABLE) return false;
        try {
            return CoreKit.getPrefs(context).getBoolean(KEY_PRO_UNLOCKED, false);
        } catch (Exception e) {
            e.printStackTrace();
        }
        return false;
    }

    public static void setPro(@NonNull Context context, boolean pro) {
        CoreKit.getPrefs(context).edit()
                .putBoolean(KEY_PRO_UNLOCKED, pro)
                .apply();
        notifyProState(context);
    }

    /**
     * 记录解锁 Pro 的那笔购买（商品ID / Play 订单号 / 购买时间），供宿主的反馈信、客服排查使用。
     * 只由 {@link BillingManager} 在校验到 PURCHASED 状态时写入；退款收回时不清除——
     * 「曾经买过、现在被收回」对客服而言比「没有记录」更有用，是否仍解锁一律以 {@link #isPro} 为准。
     */
    public static void recordPurchase(@NonNull Context context, @NonNull String productId,
                                      @Nullable String orderId, long purchaseTime) {
        CoreKit.getPrefs(context).edit()
                .putString(KEY_PRO_PRODUCT_ID, productId)
                .putString(KEY_PRO_ORDER_ID, orderId)
                .putLong(KEY_PRO_PURCHASE_TIME, purchaseTime)
                .apply();
    }

    /**
     * 最近一笔 Pro 购买的商品ID；从未记录过时返回 null
     */
    @Nullable
    public static String getProProductId(@NonNull Context context) {
        return CoreKit.getPrefs(context).getString(KEY_PRO_PRODUCT_ID, null);
    }

    /**
     * 最近一笔 Pro 购买的 Play 订单号（GPA.xxxx）；License 测试购买或未记录时可能为 null
     */
    @Nullable
    public static String getProOrderId(@NonNull Context context) {
        return CoreKit.getPrefs(context).getString(KEY_PRO_ORDER_ID, null);
    }

    /**
     * 最近一笔 Pro 购买的时间（epoch ms）；未记录时返回 0
     */
    public static long getProPurchaseTime(@NonNull Context context) {
        return CoreKit.getPrefs(context).getLong(KEY_PRO_PURCHASE_TIME, 0L);
    }

    /**
     * 以当前 Pro 状态回调宿主（init、购买、退款、身份切换时触发）
     */
    public static void notifyProState(@NonNull Context context) {
        CoreKitConfig.ProStateListener listener = CoreKit.getConfig().getProStateListener();
        if (listener != null) {
            listener.onProStateChanged(isPro(context));
        }
    }

    /**
     * debug 模拟身份：仅 debuggable 配置下生效，release 恒为真实身份
     */
    public static int getDebugIdentity(@NonNull Context context) {
        if (!CoreKit.getConfig().isDebuggable()) return IDENTITY_REAL;
        try {
            return CoreKit.getPrefs(context).getInt(KEY_DEBUG_IDENTITY, IDENTITY_REAL);
        } catch (Exception e) {
            e.printStackTrace();
        }
        return IDENTITY_REAL;
    }

    public static void setDebugIdentity(@NonNull Context context, int identity) {
        // release 一律不寫：以前只有「讀取端過濾 + 入口包在 BuildConfig.DEBUG」這兩個分散的
        // 約定，若日後有人在 release 路徑呼叫，SharedPreferences 會留下無法從 UI 清除的殘值
        if (!CoreKit.getConfig().isDebuggable()) return;
        CoreKit.getPrefs(context).edit()
                .putInt(KEY_DEBUG_IDENTITY, identity)
                .apply();
        notifyProState(context);
    }

    /**
     * 模拟 billing 不可用（如不支持 Google Play 支付的地区）：无法拉取价格、无法发起购买/还原
     */
    public static boolean isDebugBillingUnavailable(@NonNull Context context) {
        return getDebugIdentity(context) == IDENTITY_BILLING_UNAVAILABLE;
    }

    /**
     * 折扣窗口时长（ms）：取 Remote Config（分钟，本地默认值由宿主 assets/remote_config_defaults.xml 提供，
     * 线上可远端覆盖），两处均未配置或取值非法时按 corekit 兜底值处理
     */
    public static long getDiscountDurationMillis() {
        CoreKitConfig config = CoreKit.getConfig();
        long minutes = 0;
        String key = config.getDiscountRemoteConfigKey();
        if (key != null) {
            minutes = RemoteConfigHelper.getLong(key, 0);
        }
        if (minutes <= 0) minutes = config.getDiscountDefaultMinutes();
        return minutes * 60_000L;
    }

    /**
     * 首次展示付费墙时记录折扣起始时间（仅记录一次，一次性折扣不重开）
     */
    public static void ensureDiscountStarted(@NonNull Context context) {
        long start = CoreKit.getPrefs(context).getLong(KEY_DISCOUNT_START_TIME, 0L);
        if (start <= 0) {
            CoreKit.getPrefs(context).edit()
                    .putLong(KEY_DISCOUNT_START_TIME, System.currentTimeMillis())
                    .apply();
        }
    }

    /**
     * 折扣剩余时间（ms）；从未展示过付费墙时返回完整时长
     */
    public static long getDiscountRemainingMillis(@NonNull Context context) {
        long duration = getDiscountDurationMillis();
        long start = CoreKit.getPrefs(context).getLong(KEY_DISCOUNT_START_TIME, 0L);
        if (start <= 0) return duration;
        long remaining = start + duration - System.currentTimeMillis();
        return Math.max(0L, remaining);
    }

    public static boolean isDiscountActive(@NonNull Context context) {
        return getDiscountRemainingMillis(context) > 0;
    }
}
