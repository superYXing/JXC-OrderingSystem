package org.linlinjava.litemall.core.jxc;

import org.linlinjava.litemall.db.domain.LitemallGoodsProduct;

import java.math.BigDecimal;

/**
 * 商品详情里的 SKU：price 写当前身份成交单价，另补 listPrice / memberPrice / memberApplied。
 *
 * 后台的 expectedNumber 版本信息不在这里，后台详情用 admin 侧的 JxcProductView。
 */
public class PricedProduct extends LitemallGoodsProduct {

    /** 普通价（只读）。 */
    private BigDecimal listPrice;
    /** 派生会员价（只读）。 */
    private BigDecimal memberPrice;
    /** 本次是否已按会员价计价。 */
    private Boolean memberApplied;

    public BigDecimal getListPrice() {
        return listPrice;
    }

    public void setListPrice(BigDecimal listPrice) {
        this.listPrice = listPrice;
    }

    public BigDecimal getMemberPrice() {
        return memberPrice;
    }

    public void setMemberPrice(BigDecimal memberPrice) {
        this.memberPrice = memberPrice;
    }

    public Boolean getMemberApplied() {
        return memberApplied;
    }

    public void setMemberApplied(Boolean memberApplied) {
        this.memberApplied = memberApplied;
    }
}
