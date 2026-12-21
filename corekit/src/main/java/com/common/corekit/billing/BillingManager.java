package com.common.corekit.billing;

import android.app.Activity;
import android.content.Context;

import com.android.billingclient.api.AcknowledgePurchaseParams;
import com.android.billingclient.api.BillingClient;
import com.android.billingclient.api.BillingClientStateListener;
import com.android.billingclient.api.BillingFlowParams;
import com.android.billingclient.api.BillingResult;
import com.android.billingclient.api.PendingPurchasesParams;
import com.android.billingclient.api.ProductDetails;
import com.android.billingclient.api.Purchase;
import com.android.billingclient.api.PurchasesUpdatedListener;
import com.android.billingclient.api.QueryProductDetailsParams;
import com.android.billingclient.api.QueryPurchasesParams;
import com.common.corekit.CoreKit;
import com.common.corekit.report.ReportManager;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Play Billing 封装（一次性买断双商品）：连接、商品详情查询、购买、确认、已购校正。
 * 商品ID等配置来自 {@link CoreKit#getConfig()}；仅 billingEnabled 时由 CoreKit.init 初始化。
 */
public class BillingManager {

    private static BillingManager instance;

    public static BillingManager getInstance() {
        if (instance == null) {
            instance = new BillingManager();
        }
        return instance;
    }

    public interface Listener {
        /**
         * 商品详情已就绪，可刷新价格展示
         */
        void onProductDetailsReady();

        /**
         * Pro 已解锁（购买成功或恢复成功）
         */
        void onProUnlocked();

        /**
         * 购买未完成：用户取消或出错
         */
        void onPurchaseFailed(boolean userCanceled);

        /**
         * 购买流程返回但付款仍在处理中（便利店代码、银行转账等）。Pro 尚未解锁，付清后会走
         * {@link #onProUnlocked()}。default 实现让既有宿主不必改（19 D2）
         */
        default void onPurchasePending() {
        }

        /**
         * {@link #hasPendingPurchase()} 的值变了：新出现 pending 订单、付清或被取消。
         * 后台校正（进付费墙重查、启动校正）也会触发，宿主据此刷新常驻说明（19 D2）
         */
        default void onPendingPurchaseChanged(boolean pending) {
        }

        /**
         * 購買失敗，帶 Play 的回應碼（docs/38 A4）。default 轉給 {@link #onPurchaseFailed(boolean)}，
         * 既有宿主不必改；要依回應碼換文案（例如 BILLING_UNAVAILABLE＝3 講「此地區或裝置無法購買」）的覆寫這個
         */
        default void onPurchaseFailed(boolean userCanceled, int responseCode) {
            onPurchaseFailed(userCanceled);
        }

        /**
         * {@link #getAvailability()} 的值變了（docs/38 A4）：宿主據此切換價格區文案與購買鈕。在主執行緒
         */
        default void onAvailabilityChanged(@NonNull BillingAvailability availability) {
        }
    }

    public interface RestoreCallback {
        /**
         * 每次 {@link #restore} 保证只回调一次，在主线程（19 D3）
         */
        void onRestoreFinished(@NonNull RestoreResult result);
    }

    /**
     * 还原超时：连线或查询卡住时也要给用户一个结果，不能按了没反应（19 D3）
     */
    private static final long RESTORE_TIMEOUT_MS = 10_000L;

    private BillingClient billingClient;
    private Context appContext;
    private boolean connecting = false;
    private final Map<String, ProductDetails> productDetailsMap = new HashMap<>();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Object restoreLock = new Object();
    private RestoreCallback pendingRestoreCallback;
    private final Runnable restoreTimeout = () -> deliverRestoreResult(RestoreResult.error(RestoreResult.CODE_TIMEOUT));
    /**
     * 当前是否有 Pro 商品的 pending 订单。只存内存：每次连上 Play 都会重查，不怕重启后失真
     */
    private volatile boolean hasPendingPurchase = false;
    /**
     * 连上 Play 时要不要查商品详情。初值取 {@link com.common.corekit.CoreKitConfig#isPrefetchProductDetails()}；
     * 关了预查时，第一次进付费墙或发起购买会把它打开，之后断线重连也会照常补查
     */
    private volatile boolean productDetailsWanted = true;
    /**
     * 能不能在這台裝置／地區購買（docs/38 A4）。只存記憶體：每次連上 Play、查完商品都會重算
     */
    private volatile BillingAvailability availability = BillingAvailability.UNKNOWN;

    private final PurchasesUpdatedListener purchasesUpdatedListener = (billingResult, purchases) -> {
        if (billingResult.getResponseCode() == BillingClient.BillingResponseCode.OK && purchases != null) {
            boolean unlocked = false;
            boolean pending = false;
            for (Purchase purchase : purchases) {
                if (handlePurchase(purchase)) {
                    unlocked = true;
                } else if (isPendingProPurchase(purchase)) {
                    pending = true;
                }
            }
            if (unlocked) {
                ReportManager.reportEvent("purchase_success");
                setHasPendingPurchase(false);
                notifyProUnlocked();
            } else if (pending) {
                //回应 OK 但全是 PENDING：以前既不报事件也不通知，用户以为没反应又去重复购买（19 D2）
                ReportManager.reportEvent("purchase_pending");
                setHasPendingPurchase(true);
                notifyPurchasePending();
            }
        } else if (billingResult.getResponseCode() == BillingClient.BillingResponseCode.USER_CANCELED) {
            ReportManager.reportEvent("purchase_canceled");
            notifyPurchaseFailed(true, billingResult.getResponseCode());
        } else {
            //launchBillingFlow 同步失敗時 Billing 庫也會把同一個結果 post 到這裡（BillingClientImpl 的錯誤出口
            //都會回呼 PurchasesUpdatedListener），所以 purchase_failed 只在這裡報一次，launchPurchase 不重報
            ReportManager.reportEvent("purchase_failed", String.valueOf(billingResult.getResponseCode()));
            //1.1.0 線上的 purchase_failed 5（DEVELOPER_ERROR）只靠回應碼看不出是哪一種：Play 的 debugMessage
            //會寫原因（例如簽章不符、找不到購買選項）。它是 Play 的固定說明文字、不含使用者資料，截斷後另報一筆
            String debug = billingResult.getDebugMessage();
            if (debug != null && !debug.isEmpty()) {
                ReportManager.reportEvent("purchase_failed_debug", billingResult.getResponseCode() + ":"
                        + (debug.length() > DEBUG_MESSAGE_MAX ? debug.substring(0, DEBUG_MESSAGE_MAX) : debug));
            }
            notifyPurchaseFailed(false, billingResult.getResponseCode());
        }
    };

    /**
     * purchase_failed_debug 的說明文字上限：Firebase 事件參數值最長 100 字元，留位置給前面的回應碼
     */
    private static final int DEBUG_MESSAGE_MAX = 90;

    public void init(@NonNull Context context) {
        if (billingClient != null) return;
        appContext = context.getApplicationContext();
        productDetailsWanted = CoreKit.getConfig().isPrefetchProductDetails();
        billingClient = BillingClient.newBuilder(appContext)
                .setListener(purchasesUpdatedListener)
                .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
                .build();
        startConnection();
    }

    private void startConnection() {
        if (billingClient == null || connecting || billingClient.isReady()) return;
        connecting = true;
        billingClient.startConnection(new BillingClientStateListener() {
            @Override
            public void onBillingSetupFinished(@NonNull BillingResult billingResult) {
                connecting = false;
                //BILLING_UNAVAILABLE／FEATURE_NOT_SUPPORTED 直接判買不了；OK 等商品查詢決定，其他暫時性錯誤維持原狀
                setAvailability(BillingAvailability.afterSetup(billingResult.getResponseCode(), availability));
                if (billingResult.getResponseCode() == BillingClient.BillingResponseCode.OK) {
                    //关了预查时只校正已购；商品详情等到付费墙或购买真的要用时再查
                    if (productDetailsWanted) queryProductDetails();
                    reconcilePurchases();
                } else {
                    //连线失败时等着的还原不会再有查询结果，直接以 ERROR 交回（19 D3）
                    deliverRestoreResult(RestoreResult.error(billingResult.getResponseCode()));
                }
            }

            @Override
            public void onBillingServiceDisconnected() {
                connecting = false;
                deliverRestoreResult(RestoreResult.error(BillingClient.BillingResponseCode.SERVICE_DISCONNECTED));
                //断线延迟重连，避免频繁循环
                CoreKit.getMainHandler().postDelayed(BillingManager.this::startConnection, 3000);
            }
        });
    }

    private void queryProductDetails() {
        List<QueryProductDetailsParams.Product> products = new ArrayList<>();
        products.add(QueryProductDetailsParams.Product.newBuilder()
                .setProductId(CoreKit.getConfig().getProductIdOriginal())
                .setProductType(BillingClient.ProductType.INAPP)
                .build());
        products.add(QueryProductDetailsParams.Product.newBuilder()
                .setProductId(CoreKit.getConfig().getProductIdSale())
                .setProductType(BillingClient.ProductType.INAPP)
                .build());
        QueryProductDetailsParams params = QueryProductDetailsParams.newBuilder()
                .setProductList(products)
                .build();
        //Billing 8 起回调第二参数为 QueryProductDetailsResult，未取到的商品单独归入 unfetched 列表
        billingClient.queryProductDetailsAsync(params, (billingResult, queryResult) -> {
            List<ProductDetails> fetched = billingResult.getResponseCode() == BillingClient.BillingResponseCode.OK
                    ? queryResult.getProductDetailsList() : null;
            //連上且 OK 但兩個商品都查不到（俄羅斯等 Play 不提供付款的地區就是這樣）＝買不了（docs/38 A4）
            setAvailability(BillingAvailability.afterProductQuery(billingResult.getResponseCode(),
                    fetched == null ? 0 : fetched.size(), availability));
            if (billingResult.getResponseCode() != BillingClient.BillingResponseCode.OK) return;
            //商品ID配置错误或未上架时上报，便于线上排查价格不显示的问题
            if (queryResult.getUnfetchedProductList() != null && !queryResult.getUnfetchedProductList().isEmpty()) {
                ReportManager.reportEvent("product_unfetched", String.valueOf(queryResult.getUnfetchedProductList().size()));
            }
            List<ProductDetails> productDetailsList = queryResult.getProductDetailsList();
            if (productDetailsList == null || productDetailsList.isEmpty()) return;
            synchronized (productDetailsMap) {
                for (ProductDetails details : productDetailsList) {
                    productDetailsMap.put(details.getProductId(), details);
                }
            }
            CoreKit.getMainHandler().post(() -> {
                for (Listener listener : listeners) listener.onProductDetailsReady();
            });
        });
    }

    /**
     * 静默校正本地解锁标记：查询到已购则解锁（换机还原），查询成功但无记录则收回（退款）；
     * 同时校正 pending 旗标（19 D2），并把结果交给等着的还原回调（19 D3）
     */
    private void reconcilePurchases() {
        billingClient.queryPurchasesAsync(
                QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build(),
                (billingResult, purchases) -> {
                    int code = billingResult.getResponseCode();
                    if (code != BillingClient.BillingResponseCode.OK) {
                        deliverRestoreResult(RestoreResult.fromQuery(code, false, false));
                        return;
                    }
                    //必须在循环前读：handlePurchase 会先 setPro(true)，循环后再读永远是 true，
                    //校正时解锁（换机还原、pending 在后台付清）就不会通知 Listener
                    boolean wasPro = ProManager.isPro(appContext);
                    boolean owned = false;
                    boolean pending = false;
                    for (Purchase purchase : purchases) {
                        if (handlePurchase(purchase)) {
                            owned = true;
                        } else if (isPendingProPurchase(purchase)) {
                            pending = true;
                        }
                    }
                    if (owned && !wasPro) {
                        notifyProUnlocked();
                    } else if (!owned && wasPro) {
                        ProManager.setPro(appContext, false);
                    }
                    setHasPendingPurchase(RestoreResult.pendingAfterQuery(code, owned, pending, hasPendingPurchase));
                    deliverRestoreResult(RestoreResult.fromQuery(code, owned, pending));
                });
    }

    /**
     * 把结果交给等着的还原回调；取走即清空，超时、断线、查询结果谁先到算谁，保证只回一次
     */
    private void deliverRestoreResult(@NonNull RestoreResult result) {
        final RestoreCallback callback;
        synchronized (restoreLock) {
            callback = pendingRestoreCallback;
            pendingRestoreCallback = null;
        }
        if (callback == null) return;
        CoreKit.getMainHandler().removeCallbacks(restoreTimeout);
        ReportManager.reportEvent("restore_result", result.toReportValue());
        CoreKit.getMainHandler().post(() -> callback.onRestoreFinished(result));
    }

    /**
     * @return true - 该笔购买对应配置的 Pro 商品且状态为已购买
     */
    private boolean handlePurchase(@NonNull Purchase purchase) {
        String productId = matchProProduct(purchase);
        if (productId == null) return false;
        if (purchase.getPurchaseState() != Purchase.PurchaseState.PURCHASED) return false;
        //先落购买记录再翻解锁标记：ProStateListener 回调时宿主若顺手读记录，读到的已是这笔
        ProManager.recordPurchase(appContext, productId,
                purchase.getOrderId(), purchase.getPurchaseTime());
        ProManager.setPro(appContext, true);
        if (!purchase.isAcknowledged()) {
            billingClient.acknowledgePurchase(
                    AcknowledgePurchaseParams.newBuilder().setPurchaseToken(purchase.getPurchaseToken()).build(),
                    result -> ReportManager.reportEvent("purchase_acknowledged", String.valueOf(result.getResponseCode())));
        }
        return true;
    }

    /**
     * @return true - 该笔购买对应配置的 Pro 商品且付款仍在处理中
     */
    private boolean isPendingProPurchase(@NonNull Purchase purchase) {
        return matchProProduct(purchase) != null && purchase.getPurchaseState() == Purchase.PurchaseState.PENDING;
    }

    /**
     * 这笔购买对应哪个 Pro 商品：原价、折扣，或已停售但仍认的旧商品；都不是返回 null
     */
    @Nullable
    private String matchProProduct(@NonNull Purchase purchase) {
        List<String> products = purchase.getProducts();
        String original = CoreKit.getConfig().getProductIdOriginal();
        if (products.contains(original)) return original;
        String sale = CoreKit.getConfig().getProductIdSale();
        if (products.contains(sale)) return sale;
        for (String retired : CoreKit.getConfig().getRetiredProductIds()) {
            if (products.contains(retired)) return retired;
        }
        return null;
    }

    private void setHasPendingPurchase(boolean pending) {
        if (hasPendingPurchase == pending) return;
        hasPendingPurchase = pending;
        CoreKit.getMainHandler().post(() -> {
            for (Listener listener : listeners) listener.onPendingPurchaseChanged(pending);
        });
    }

    /**
     * 是否有 Pro 商品的付款还在处理中（19 D2）。宿主据此显示常驻说明并停用购买按钮，避免重复下单。
     * 只反映最近一次连上 Play 的结果；要最新值先调用 {@link #refreshPurchases()}
     */
    public boolean hasPendingPurchase() {
        return hasPendingPurchase;
    }

    /**
     * 主动重查一次已购（进付费墙时调用）：付清的 pending 订单在这里解锁，被取消的在这里清掉旗标。
     * 结果经 {@link Listener#onProUnlocked()}／{@link Listener#onPendingPurchaseChanged(boolean)} 回来
     */
    public void refreshPurchases() {
        if (isSimulatedUnavailable() || billingClient == null) return;
        //关了预查时，进付费墙就是要显示价格的时候：补查一次商品详情。开着预查时 wanted 恒为 true，行为不变
        boolean fetchDetails = !productDetailsWanted;
        productDetailsWanted = true;
        if (!billingClient.isReady()) {
            //连上后 onBillingSetupFinished 会自己 reconcile（wanted 已打开，也会查商品详情）
            startConnection();
            return;
        }
        if (fetchDetails) queryProductDetails();
        reconcilePurchases();
    }

    /**
     * Billing 服务当前是否已连接（可查价/可发起购买）。给宿主的诊断信息用，不代表商品详情已就绪
     */
    public boolean isReady() {
        return billingClient != null && billingClient.isReady();
    }

    @Nullable
    public ProductDetails getProductDetails(@NonNull String productId) {
        synchronized (productDetailsMap) {
            return productDetailsMap.get(productId);
        }
    }

    private boolean isSimulatedUnavailable() {
        return appContext != null && ProManager.isDebugBillingUnavailable(appContext);
    }

    /**
     * 获取商品的本地化展示价格；详情未就绪时返回 null（由调用方使用占位价）
     */
    @Nullable
    public String getFormattedPrice(@NonNull String productId) {
        if (isSimulatedUnavailable()) return null;
        ProductDetails.OneTimePurchaseOfferDetails offer = selectOffer(getProductDetails(productId));
        return offer == null ? null : offer.getFormattedPrice();
    }

    /**
     * 一次性商品這次要用的購買選項／優惠：價格顯示與發起購買用同一個，顯示的價錢就是 Play 收的價錢。
     * 挑選規則見 {@link BillingAvailability#pickOfferIndex}（優先沒有 offerId 的基本價，否則第一個）。
     * 列表拿不到時退回舊的單數 getter（Billing 8.3 裡它就是列表第一個）
     */
    @Nullable
    static ProductDetails.OneTimePurchaseOfferDetails selectOffer(@Nullable ProductDetails details) {
        if (details == null) return null;
        List<ProductDetails.OneTimePurchaseOfferDetails> offers = details.getOneTimePurchaseOfferDetailsList();
        if (offers != null && !offers.isEmpty()) {
            List<String> offerIds = new ArrayList<>(offers.size());
            for (ProductDetails.OneTimePurchaseOfferDetails offer : offers) offerIds.add(offer.getOfferId());
            int index = BillingAvailability.pickOfferIndex(offerIds);
            if (index >= 0) return offers.get(index);
        }
        return details.getOneTimePurchaseOfferDetails();
    }

    /**
     * 由线上实际配置的两档价格计算折扣百分比（如 50 表示 -50%）；价格未就绪时返回占位值
     */
    public int getDiscountPercent() {
        if (isSimulatedUnavailable()) return CoreKit.getConfig().getFallbackDiscountPercent();
        ProductDetails original = getProductDetails(CoreKit.getConfig().getProductIdOriginal());
        ProductDetails sale = getProductDetails(CoreKit.getConfig().getProductIdSale());
        ProductDetails.OneTimePurchaseOfferDetails originalOffer = selectOffer(original);
        ProductDetails.OneTimePurchaseOfferDetails saleOffer = selectOffer(sale);
        if (originalOffer != null && saleOffer != null) {
            long originalMicros = originalOffer.getPriceAmountMicros();
            long saleMicros = saleOffer.getPriceAmountMicros();
            if (originalMicros > 0 && saleMicros > 0 && saleMicros < originalMicros) {
                return (int) Math.round((originalMicros - saleMicros) * 100.0 / originalMicros);
            }
        }
        return CoreKit.getConfig().getFallbackDiscountPercent();
    }

    /**
     * 發起購買；商品詳情未就緒（或未連上、模擬不可用）時返回 false 並觸發一次重查。
     * 返回 true 表示已交給 Play：成功、取消或失敗（含 launchBillingFlow 同步失敗）都經 {@link Listener} 回來
     */
    public boolean launchPurchase(@NonNull Activity activity, @NonNull String productId) {
        if (ProManager.isDebugBillingUnavailable(activity)) return false;
        //关了预查时也要让这次连线顺便查商品详情，下次点购买才拿得到
        productDetailsWanted = true;
        if (billingClient == null || !billingClient.isReady()) {
            startConnection();
            return false;
        }
        ProductDetails details = getProductDetails(productId);
        if (details == null) {
            queryProductDetails();
            return false;
        }
        //明確帶上購買選項的 offerToken（docs/38 A3）。
        //起因：1.1.0 線上一位使用者 paywall_buy_click pro_live 後 purchase_failed 5（DEVELOPER_ERROR）。pro_live／
        //pro_live_launch 是 2026-11-18 經 Play Developer API 建的新式一次性商品，各帶一個購買選項
        //（pro-live／pro-live-launch）；新式商品要用購買選項的 offerToken 下單，推論是沒帶 token 被 Play 拒。
        //但反編譯 Billing 8.3.0 的 ProductDetailsParams.Builder.setProductDetails 可見：它本來就會自動填入
        //getOneTimePurchaseOfferDetails()（即列表第一個）的 offerToken，所以在單一購買選項下這裡顯式設定與原本等價，
        //不是 code 5 的確定修法；顯式設定的意義是「顯示的價格與下單的選項是同一個」，並在日後加優惠時照規則挑選。
        //code 5 的其他可能（非 Play 安裝／簽章不符、版本沒上任何測試軌、帳號切換後詳情過期）靠
        //purchase_failed_debug 的 debugMessage 再判斷
        BillingFlowParams.ProductDetailsParams.Builder productParams =
                BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(details);
        ProductDetails.OneTimePurchaseOfferDetails offer = selectOffer(details);
        if (offer != null && offer.getOfferToken() != null && !offer.getOfferToken().isEmpty()) {
            productParams.setOfferToken(offer.getOfferToken());
        }
        List<BillingFlowParams.ProductDetailsParams> paramsList = new ArrayList<>();
        paramsList.add(productParams.build());
        BillingResult result = billingClient.launchBillingFlow(activity,
                BillingFlowParams.newBuilder().setProductDetailsParamsList(paramsList).build());
        //非 OK 時 Billing 庫會把同一個結果 post 給 PurchasesUpdatedListener，purchase_failed 與失敗提示都在那邊發；
        //這裡回 true（已交給 Play），宿主就不會再疊一句「價格未就緒」
        return true;
    }

    /**
     * 手动恢复购买（付费墙「还原购买」入口）。结果区分已还原／没买过／pending／连不上（19 D3），
     * 回调保证只来一次：查询结果、连线失败、断线、10 秒超时谁先到算谁。
     * 连按时后一次的回调取代前一次，前一次不再回调（同一个页面，不需要两条提示）
     */
    public void restore(@NonNull RestoreCallback callback) {
        synchronized (restoreLock) {
            pendingRestoreCallback = callback;
        }
        CoreKit.getMainHandler().removeCallbacks(restoreTimeout);
        CoreKit.getMainHandler().postDelayed(restoreTimeout, RESTORE_TIMEOUT_MS);
        if (isSimulatedUnavailable() || billingClient == null) {
            //模拟不可用与真的连不上同一个口径，才测得到付费墙的 ERROR 提示
            deliverRestoreResult(RestoreResult.error(BillingClient.BillingResponseCode.BILLING_UNAVAILABLE));
            return;
        }
        if (!billingClient.isReady()) {
            //已在连线中时 startConnection 直接返回，等 onBillingSetupFinished／断线／超时交回结果
            startConnection();
            return;
        }
        reconcilePurchases();
    }

    /**
     * 能不能在這台裝置／地區購買（docs/38 A4）。UNKNOWN＝還沒結論（付費牆照舊顯示兜底價）；
     * UNAVAILABLE＝確定買不了（付費牆改顯示「此地區或裝置無法購買」並停用購買鍵）。
     * debug 模擬 billing 不可用時恆為 UNAVAILABLE，才測得到這條路徑
     */
    @NonNull
    public BillingAvailability getAvailability() {
        if (isSimulatedUnavailable()) return BillingAvailability.UNAVAILABLE;
        return availability;
    }

    private void setAvailability(@NonNull BillingAvailability next) {
        if (availability == next) return;
        availability = next;
        CoreKit.getMainHandler().post(() -> {
            for (Listener listener : listeners) listener.onAvailabilityChanged(next);
        });
    }

    public void addListener(@NonNull Listener listener) {
        if (!listeners.contains(listener)) listeners.add(listener);
    }

    public void removeListener(@NonNull Listener listener) {
        listeners.remove(listener);
    }

    private void notifyProUnlocked() {
        CoreKit.getMainHandler().post(() -> {
            for (Listener listener : listeners) listener.onProUnlocked();
        });
    }

    private void notifyPurchasePending() {
        CoreKit.getMainHandler().post(() -> {
            for (Listener listener : listeners) listener.onPurchasePending();
        });
    }

    private void notifyPurchaseFailed(boolean userCanceled, int responseCode) {
        CoreKit.getMainHandler().post(() -> {
            for (Listener listener : listeners) listener.onPurchaseFailed(userCanceled, responseCode);
        });
    }
}
