package org.linlinjava.litemall.core.jxc;

import org.linlinjava.litemall.core.util.ResponseUtil;

/**
 * 计价相关的业务错误码（商品契约 v0.2 第 6.1 节）。
 *
 * 693：写接口出现只读计价字段（price/memberPrice/discount 等），价格只能由服务端算。
 */
public final class JxcPriceCode {

    public static final int READONLY_PRICE_FIELD = 693;
    public static final String READONLY_PRICE_MESSAGE = "价格由服务端计算，请勿提交价格字段";

    private JxcPriceCode() {
    }

    public static Object readonlyPriceField() {
        return ResponseUtil.fail(READONLY_PRICE_FIELD, READONLY_PRICE_MESSAGE);
    }
}
