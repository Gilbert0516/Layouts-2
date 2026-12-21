package com.common.corekit;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * CoreKit 的 app 侧配置：商品ID、折扣、付费墙跳转、Pro 状态回调等全部在此注入，
 * module 本身不依赖任何宿主 app 的类。
 */
public class CoreKitConfig {

    /**
     * ProGate 拦截未解锁用户时跳转付费墙的方式（付费墙 UI 由宿主 app 实现）
     */
    public interface PaywallLauncher {
        void launch(@NonNull Context context, @NonNull String source);
    }

    /**
     * Pro 状态变化回调（购买成功/还原/退款收回/debug 身份切换），
     * 宿主 app 在这里衔接去广告等自身行为；init 时也会以当前状态回调一次。
     */
    public interface ProStateListener {
        void onProStateChanged(boolean isPro);
    }

    private final boolean billingEnabled;
    private final boolean prefetchProductDetails;
    private final boolean debuggable;
    private final String productIdOriginal;
    private final String productIdSale;
    private final List<String> retiredProductIds;
    private final String fallbackPriceOriginal;
    private final String fallbackPriceSale;
    private final int fallbackDiscountPercent;
    private final long discountDefaultMinutes;
    private final String discountRemoteConfigKey;
    private final String softPaywallRemoteConfigKey;
    private final PaywallLauncher paywallLauncher;
    private final ProStateListener proStateListener;

    private CoreKitConfig(Builder builder) {
        this.billingEnabled = builder.billingEnabled;
        this.prefetchProductDetails = builder.prefetchProductDetails;
        this.debuggable = builder.debuggable;
        this.productIdOriginal = builder.productIdOriginal;
        this.productIdSale = builder.productIdSale;
        this.retiredProductIds = builder.retiredProductIds;
        this.fallbackPriceOriginal = builder.fallbackPriceOriginal;
        this.fallbackPriceSale = builder.fallbackPriceSale;
        this.fallbackDiscountPercent = builder.fallbackDiscountPercent;
        this.discountDefaultMinutes = builder.discountDefaultMinutes;
        this.discountRemoteConfigKey = builder.discountRemoteConfigKey;
        this.softPaywallRemoteConfigKey = builder.softPaywallRemoteConfigKey;
        this.paywallLauncher = builder.paywallLauncher;
        this.proStateListener = builder.proStateListener;
    }

    public boolean isBillingEnabled() {
        return billingEnabled;
    }

    public boolean isPrefetchProductDetails() {
        return prefetchProductDetails;
    }

    public boolean isDebuggable() {
        return debuggable;
    }

    public String getProductIdOriginal() {
        return productIdOriginal;
    }

    public String getProductIdSale() {
        return productIdSale;
    }

    /**
     * 不再售卖、但已购记录仍算 Pro 的旧商品ID；未配置时为空列表
     */
    @NonNull
    public List<String> getRetiredProductIds() {
        return retiredProductIds;
    }

    public String getFallbackPriceOriginal() {
        return fallbackPriceOriginal;
    }

    public String getFallbackPriceSale() {
        return fallbackPriceSale;
    }

    public int getFallbackDiscountPercent() {
        return fallbackDiscountPercent;
    }

    public long getDiscountDefaultMinutes() {
        return discountDefaultMinutes;
    }

    @Nullable
    public String getDiscountRemoteConfigKey() {
        return discountRemoteConfigKey;
    }

    @Nullable
    public String getSoftPaywallRemoteConfigKey() {
        return softPaywallRemoteConfigKey;
    }

    @Nullable
    public PaywallLauncher getPaywallLauncher() {
        return paywallLauncher;
    }

    @Nullable
    public ProStateListener getProStateListener() {
        return proStateListener;
    }

    public static class Builder {
        private boolean billingEnabled = true;
        private boolean prefetchProductDetails = true;
        private boolean debuggable = false;
        private String productIdOriginal;
        private String productIdSale;
        private List<String> retiredProductIds = Collections.emptyList();
        private String fallbackPriceOriginal = "";
        private String fallbackPriceSale = "";
        private int fallbackDiscountPercent = 50;
        // 折扣时长兜底值（分钟）：仅当线上与宿主默认 XML 均未配置时生效，宿主不可配
        private long discountDefaultMinutes = 6 * 60;
        private String discountRemoteConfigKey;
        private String softPaywallRemoteConfigKey;
        private PaywallLauncher paywallLauncher;
        private ProStateListener proStateListener;

        public Builder billingEnabled(boolean enabled) {
            this.billingEnabled = enabled;
            return this;
        }

        /**
         * Billing 连上时是否预查商品详情（默认 true，行为与旧版一致）。
         * <p>
         * 关掉后连上只做已购校正，商品详情改为按需查询：进付费墙（{@code refreshPurchases}）、
         * 发起购买（{@code launchPurchase}）时才查。适合商品暂时不卖、后台已下架的阶段，
         * 不必每次启动都查一次查不到的商品、白报 product_unfetched。还原购买与已购校正不受影响。
         */
        public Builder prefetchProductDetails(boolean prefetch) {
            this.prefetchProductDetails = prefetch;
            return this;
        }

        public Builder debuggable(boolean debuggable) {
            this.debuggable = debuggable;
            return this;
        }

        /**
         * 一次性买断双商品：原价商品 + 限时折扣商品（购买任一解锁同一 Pro 权益）
         */
        public Builder proProducts(@NonNull String originalId, @NonNull String saleId) {
            this.productIdOriginal = originalId;
            this.productIdSale = saleId;
            return this;
        }

        /**
         * 换了新商品之后，旧商品的已购记录仍算 Pro（不查价、不可再买，只在已购校正时认）。
         * 不登记的话，已购校正查不到「配置的商品」就会把 Pro 收回，买过旧商品或用旧商品促销码兑换的人会掉权益
         */
        public Builder retiredProProducts(@NonNull String... productIds) {
            this.retiredProductIds = Collections.unmodifiableList(Arrays.asList(productIds));
            return this;
        }

        /**
         * 价格未从 Play 加载完成前的占位展示与占位折扣比例
         */
        public Builder fallbackPrices(@NonNull String original, @NonNull String sale, int discountPercent) {
            this.fallbackPriceOriginal = original;
            this.fallbackPriceSale = sale;
            this.fallbackDiscountPercent = discountPercent;
            return this;
        }

        /**
         * 折扣窗口时长的 Remote Config key（值为分钟）。
         * <p>
         * 本地默认值在宿主的 assets/remote_config_defaults.xml 中以同名 key 配置；
         * 线上与默认 XML 均未配置（或取值 &lt;=0）时，corekit 按 6 小时兜底。
         */
        public Builder discountDuration(@Nullable String remoteConfigKey) {
            this.discountRemoteConfigKey = remoteConfigKey;
            return this;
        }

        /**
         * 软阻断付费墙的 Remote Config key（布尔值）：true 时 Pro 功能入口放行（可进功能页浏览），
         * 仅在实际执行动作处拦截；false 为入口即拦的硬阻断。
         * <p>
         * 本地默认值在宿主的 assets/remote_config_defaults.xml 中以同名 key 配置；
         * 线上与默认 XML 均未配置（或传 null 不启用）时按硬阻断处理。
         */
        public Builder softPaywall(@Nullable String remoteConfigKey) {
            this.softPaywallRemoteConfigKey = remoteConfigKey;
            return this;
        }

        public Builder paywallLauncher(@NonNull PaywallLauncher launcher) {
            this.paywallLauncher = launcher;
            return this;
        }

        public Builder proStateListener(@NonNull ProStateListener listener) {
            this.proStateListener = listener;
            return this;
        }

        public CoreKitConfig build() {
            if (billingEnabled && (productIdOriginal == null || productIdSale == null)) {
                throw new IllegalStateException("proProducts must be set when billing is enabled");
            }
            return new CoreKitConfig(this);
        }
    }
}
