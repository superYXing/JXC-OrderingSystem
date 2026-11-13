package org.linlinjava.litemall.core.jxc;

import java.math.BigDecimal;

/**
 * 单价报价：同一普通价在某个身份下的三种价格。
 *
 * 普通价 listPrice 是唯一可编辑的价格；memberPrice 是派生只读值；unitPrice 是当前身份真正成交的单价。
 * 契约见 docs/superpowers/specs/2026-11-02-catalog-sku-memberprice-contract.md 第 4 节。
 */
public class PriceQuote {

    private final BigDecimal listPrice;
    private final BigDecimal memberPrice;
    private final BigDecimal unitPrice;
    private final String priceType;
    private final boolean memberApplied;

    public PriceQuote(BigDecimal listPrice, BigDecimal memberPrice, BigDecimal unitPrice,
                      String priceType, boolean memberApplied) {
        this.listPrice = listPrice;
        this.memberPrice = memberPrice;
        this.unitPrice = unitPrice;
        this.priceType = priceType;
        this.memberApplied = memberApplied;
    }

    /** 普通价（最低普通价口径，不混入会员价）。 */
    public BigDecimal getListPrice() {
        return listPrice;
    }

    /** 派生会员价：普通价 × 0.88，四舍五入到分。非会员也返回值，供前端展示“会员价”标签。 */
    public BigDecimal getMemberPrice() {
        return memberPrice;
    }

    /** 当前身份成交单价：有效会员取 memberPrice，其余取 listPrice。 */
    public BigDecimal getUnitPrice() {
        return unitPrice;
    }

    /** NORMAL 或 MEMBER_88，订单快照直接使用该值。 */
    public String getPriceType() {
        return priceType;
    }

    public boolean isMemberApplied() {
        return memberApplied;
    }
}
