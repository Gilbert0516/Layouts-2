package com.common.corekit.billing;

import androidx.annotation.NonNull;

/**
 * 还原购买的结果（19 D3）。
 *
 * 以前只回 boolean，「连不上 Google Play」和「确实没买过」同样是 false，付费墙只能说「找不到记录」，
 * 已付款的人会以为钱没了。这里把四种情况分开，ERROR 另带 Play 响应码便于线上排查。
 *
 * 刻意不依赖 BillingClient／Purchase 类型，判定逻辑是纯函数，可直接跑 JVM 单测。
 */
public final class RestoreResult {

    public enum Status {
        /** 查到已付清的 Pro 商品，已解锁 */
        RESTORED,
        /** 查询成功，确实没有 Pro 购买记录 */
        NONE,
        /** 有 Pro 订单但付款仍在处理中（如便利店代码、银行转账） */
        PENDING,
        /** 查不到：连不上 Google Play、未登录、超时等，不代表没买过 */
        ERROR,
    }

    /** Play 的 BillingResponseCode.OK；抄成本地常量，让纯函数不必碰 BillingClient */
    public static final int RESPONSE_OK = 0;

    /** Play 没有对应响应码的情况：corekit 自己的 10 秒超时 */
    public static final int CODE_TIMEOUT = -100;

    private final Status status;
    private final int responseCode;

    private RestoreResult(@NonNull Status status, int responseCode) {
        this.status = status;
        this.responseCode = responseCode;
    }

    public static RestoreResult restored() {
        return new RestoreResult(Status.RESTORED, RESPONSE_OK);
    }

    public static RestoreResult none() {
        return new RestoreResult(Status.NONE, RESPONSE_OK);
    }

    public static RestoreResult pending() {
        return new RestoreResult(Status.PENDING, RESPONSE_OK);
    }

    public static RestoreResult error(int responseCode) {
        return new RestoreResult(Status.ERROR, responseCode);
    }

    /**
     * 由一次「查询已购」的结果推出还原结果。
     *
     * 顺序有意义：响应非 OK 时 owned／pending 都不可信，一律 ERROR；
     * 同时有已付清与 pending 的订单（如旧单付清后又误买一次）算已还原。
     *
     * @param responseCode queryPurchasesAsync 的响应码
     * @param owned        是否有 PURCHASED 状态的 Pro 商品
     * @param pending      是否有 PENDING 状态的 Pro 商品
     */
    @NonNull
    public static RestoreResult fromQuery(int responseCode, boolean owned, boolean pending) {
        if (responseCode != RESPONSE_OK) return error(responseCode);
        if (owned) return restored();
        if (pending) return pending();
        return none();
    }

    /**
     * 一次「查询已购」之后，内存里的 pending 标记该是什么（19 D2）。
     *
     * 查询失败时保留原值：连不上不代表付款已取消，提前清掉会让付费墙又放行重复购买。
     * 已付清就清掉，否则如实反映有没有 pending 订单（付款被拒时 Play 会移除该订单）。
     */
    public static boolean pendingAfterQuery(int responseCode, boolean owned, boolean pending,
                                            boolean current) {
        if (responseCode != RESPONSE_OK) return current;
        return !owned && pending;
    }

    @NonNull
    public Status getStatus() {
        return status;
    }

    /** 只有 ERROR 有意义；其余固定为 {@link #RESPONSE_OK} */
    public int getResponseCode() {
        return responseCode;
    }

    /** restore_result 事件的值：restored／none／pending／error:&lt;响应码&gt; */
    @NonNull
    public String toReportValue() {
        switch (status) {
            case RESTORED:
                return "restored";
            case PENDING:
                return "pending";
            case ERROR:
                return "error:" + responseCode;
            case NONE:
            default:
                return "none";
        }
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof RestoreResult)) return false;
        RestoreResult that = (RestoreResult) o;
        return status == that.status && responseCode == that.responseCode;
    }

    @Override
    public int hashCode() {
        return 31 * status.hashCode() + responseCode;
    }

    @NonNull
    @Override
    public String toString() {
        return "RestoreResult{" + toReportValue() + "}";
    }
}
