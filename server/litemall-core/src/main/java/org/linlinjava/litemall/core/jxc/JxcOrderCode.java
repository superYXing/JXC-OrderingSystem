package org.linlinjava.litemall.core.jxc;

import org.linlinjava.litemall.core.util.ResponseUtil;

/**
 * 订单相关业务错误码（补充契约 2026-11-02-content-member-order-contract 第 20 行）。
 *
 * 9020 幂等键与原请求不符
 * 9021 报价失效需确认（商品下架、规格删除等）
 * 9022 状态不允许（闭店、订单状态不符、已关闭/超期订单付款）
 * 9024 库存不足
 * 9025 旧版下单入口已下线，必须携带 submitKey 走统一链路
 * 9030 本地模拟支付未启用
 * 9031 配送地址缺少坐标（需按 Q2-B 就地补选）
 * 9032 配送无有效报价（缺失/过期/跨用户/地址或购物车变更/已被使用）
 * 9033 本地模拟配送未启用（真实达达能力未配置，拒绝建单）
 * 9040 履约状态版本冲突（请求基于过期状态，请刷新后重试）
 * 9041 退款预算不足（并发退款保护，不能超实收）
 * 9042 取消费确认已失效（费用或任务已变化，需重新确认）
 * 9043 存在有效配送任务（不能转自取/重复叫骑手）
 */
public final class JxcOrderCode {

    public static final int SUBMIT_KEY_CONFLICT = 9020;
    public static final int QUOTE_STALE = 9021;
    public static final int STATE_NOT_ALLOWED = 9022;
    public static final int NO_STOCK = 9024;
    public static final int LEGACY_SUBMIT_REMOVED = 9025;
    public static final int MOCK_PAY_DISABLED = 9030;
    public static final int DELIVERY_LOCATION_REQUIRED = 9031;
    public static final int QUOTE_INVALID = 9032;
    public static final int MOCK_DELIVERY_DISABLED = 9033;
    public static final int VERSION_CONFLICT = 9040;
    public static final int REFUND_BUDGET_EXCEEDED = 9041;
    public static final int CANCEL_CONFIRMATION_STALE = 9042;
    public static final int DELIVERY_TASK_ACTIVE = 9043;
    /** 与 wx 层 WxResponseCode.ORDER_INVALID 对齐：不是当前用户的订单 */
    public static final int ORDER_NOT_OWNER = 721;

    private JxcOrderCode() {
    }

    public static Object legacySubmitRemoved() {
        return ResponseUtil.fail(LEGACY_SUBMIT_REMOVED, "下单接口已升级，请更新小程序后重试");
    }

    public static Object mockPayDisabled() {
        return ResponseUtil.fail(MOCK_PAY_DISABLED, "本地模拟支付未启用");
    }

    public static Object versionConflict() {
        return ResponseUtil.fail(VERSION_CONFLICT, "状态已变化，请刷新后重试");
    }

    public static Object submitKeyConflict() {
        return ResponseUtil.fail(SUBMIT_KEY_CONFLICT, "提交编号已用于另一张订单，请重新下单");
    }

    public static Object quoteStale(String detail) {
        return ResponseUtil.fail(QUOTE_STALE, (detail == null || detail.isEmpty()) ? "商品信息已变化，请刷新后重试" : detail);
    }

    public static Object stateNotAllowed(String detail) {
        return ResponseUtil.fail(STATE_NOT_ALLOWED, detail);
    }

    public static Object noStock(String goodsName) {
        return ResponseUtil.fail(NO_STOCK, "库存不足：" + goodsName);
    }

    public static Object deliveryLocationRequired() {
        return ResponseUtil.fail(DELIVERY_LOCATION_REQUIRED, "配送地址缺少地图坐标，请先选择位置");
    }

    public static Object quoteInvalid(String detail) {
        return ResponseUtil.fail(QUOTE_INVALID, detail == null || detail.isEmpty() ? "配送报价已失效，请重新获取" : detail);
    }

    public static Object mockDeliveryDisabled() {
        return ResponseUtil.fail(MOCK_DELIVERY_DISABLED, "配送渠道未配置，暂不能配送下单");
    }

    public static Object refundBudgetExceeded() {
        return ResponseUtil.fail(REFUND_BUDGET_EXCEEDED, "退款金额超过可退余额");
    }

    public static Object cancelConfirmationStale() {
        return ResponseUtil.fail(CANCEL_CONFIRMATION_STALE, "取消费用已变化，请重新确认");
    }

    public static Object deliveryTaskActive() {
        return ResponseUtil.fail(DELIVERY_TASK_ACTIVE, "存在有效配送任务，不能转自取");
    }
}
