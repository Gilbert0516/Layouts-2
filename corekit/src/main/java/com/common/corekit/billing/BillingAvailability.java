package com.common.corekit.billing;

import java.util.List;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * 這台裝置／這個地區能不能透過 Google Play 購買（docs/38 A4），以及一次性商品要用哪個購買選項（A3）。
 * 只放純邏輯、不碰 BillingClient，JVM 單測直接覆蓋。
 *
 * 1.1.0 線上數據：俄羅斯 79 個活躍有 74 人報 {@code product_unfetched=2}（Play 在當地不提供付款，
 * 連得上但兩個商品都查不到）；墨西哥一位 {@code purchase_failed 3}（BILLING_UNAVAILABLE）連試兩次。
 * 以前付費牆在這兩種情況下照樣顯示兜底價、購買鈕也能按，按了只會失敗。
 */
public enum BillingAvailability {
    /** 還沒有結論：還沒連上 Play，或連上了但商品查詢還沒回來。付費牆照舊顯示兜底價。 */
    UNKNOWN,
    /** 至少查到一個 Pro 商品，可以購買。 */
    AVAILABLE,
    /** 確定買不了：Play 回 BILLING_UNAVAILABLE／FEATURE_NOT_SUPPORTED，或連上且查詢成功但兩個商品都查不到。 */
    UNAVAILABLE;

    // 與 BillingClient.BillingResponseCode 同值；寫成常數是為了讓這個類別不依賴 Billing 類別也能單測
    static final int CODE_OK = 0;
    static final int CODE_FEATURE_NOT_SUPPORTED = -2;
    static final int CODE_BILLING_UNAVAILABLE = 3;

    /**
     * Billing 連線結束（onBillingSetupFinished）後的狀態。
     * 只有「確定不支援」的兩個碼才判 UNAVAILABLE；OK 要等商品查詢決定，其他（網路、服務暫時不可用、
     * 斷線）都是暫時性的，維持原狀，免得一次網路抖動就把付費牆鎖死。
     */
    @NonNull
    public static BillingAvailability afterSetup(int responseCode, @NonNull BillingAvailability current) {
        if (isUnsupported(responseCode)) return UNAVAILABLE;
        return current;
    }

    /**
     * 商品詳情查詢回來後的狀態。
     *
     * @param fetchedCount 這次查到的 Pro 商品數（原價與折扣兩個，查到幾個算幾個）
     */
    @NonNull
    public static BillingAvailability afterProductQuery(int responseCode, int fetchedCount,
                                                        @NonNull BillingAvailability current) {
        if (responseCode == CODE_OK) return fetchedCount > 0 ? AVAILABLE : UNAVAILABLE;
        if (isUnsupported(responseCode)) return UNAVAILABLE;
        return current;
    }

    private static boolean isUnsupported(int responseCode) {
        return responseCode == CODE_BILLING_UNAVAILABLE || responseCode == CODE_FEATURE_NOT_SUPPORTED;
    }

    /**
     * 一次性商品有多個購買選項／優惠（Billing 8 的 {@code getOneTimePurchaseOfferDetailsList()}）時挑哪一個。
     *
     * 規則：優先挑第一個 {@code offerId == null} 的項目（購買選項本身的基本價，不是附加的折扣優惠，
     * 不會受優惠的資格、名額或時間窗限制）；全部都帶 offerId 時退回列表第一個。空列表回 -1。
     * Pro 兩個商品各只建了一個購買選項（{@code pro-live}／{@code pro-live-launch}）、沒有優惠，
     * 所以實際上永遠挑到第 0 個；規則是為了日後在後台加折扣優惠時，不會誤把優惠價當成主價格。
     *
     * @param offerIds 依列表順序的 offerId，沒有 offerId 的位置放 null
     */
    public static int pickOfferIndex(@Nullable List<String> offerIds) {
        if (offerIds == null || offerIds.isEmpty()) return -1;
        for (int i = 0; i < offerIds.size(); i++) {
            if (offerIds.get(i) == null) return i;
        }
        return 0;
    }
}
