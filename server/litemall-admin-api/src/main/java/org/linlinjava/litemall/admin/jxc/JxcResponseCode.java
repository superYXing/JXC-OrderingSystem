package org.linlinjava.litemall.admin.jxc;

import org.linlinjava.litemall.core.jxc.JxcPriceCode;
import org.linlinjava.litemall.core.util.ResponseUtil;

/**
 * 本项目新增业务错误码（商品契约 v0.2 第 6.1 节，670 之后未占用区间）。
 *
 * 690 分类下仍有商品，不能删除
 * 691 分类名称重复
 * 692 SKU 不属于该商品
 * 693 只读计价字段被传入写接口
 * 694 SKU 规格值不在规格集合内
 */
public final class JxcResponseCode {

    public static final int CATEGORY_HAS_GOODS = 690;
    public static final int CATEGORY_NAME_DUPLICATE = 691;
    public static final int SKU_NOT_BELONG_TO_GOODS = 692;
    /** 与小程序侧共用同一个常量，避免 693 在两处各写一遍。 */
    public static final int READONLY_PRICE_FIELD = JxcPriceCode.READONLY_PRICE_FIELD;
    public static final int SKU_SPECIFICATION_MISMATCH = 694;

    private JxcResponseCode() {
    }

    public static Object categoryHasGoods() {
        return ResponseUtil.fail(CATEGORY_HAS_GOODS, "分类下仍有商品，请先移走或删除商品");
    }

    public static Object categoryNameDuplicate() {
        return ResponseUtil.fail(CATEGORY_NAME_DUPLICATE, "分类名称重复");
    }
}
