package org.linlinjava.litemall.core.jxc;

import org.linlinjava.litemall.db.domain.LitemallGoods;

import java.math.BigDecimal;

/**
 * 商品列表项：完整保留原商品字段，只补四个只读计价字段。
 *
 * 用继承而不是新建精简 DTO，是为了不悄悄丢掉商品既有字段（brief、gallery 等前端还在用）。
 */
public class PricedGoods extends LitemallGoods {

    /** 当前身份起售价（有效会员为会员价）。 */
    private BigDecimal price;
    /** 普通起售价，等于 retail_price。 */
    private BigDecimal listPrice;
    /** 派生会员价，恒为普通价 × 0.88。 */
    private BigDecimal memberPrice;
    /** 本次是否已按会员价计价。 */
    private Boolean memberApplied;

    public BigDecimal getPrice() {
        return price;
    }

    public void setPrice(BigDecimal price) {
        this.price = price;
    }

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
