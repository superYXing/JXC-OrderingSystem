package org.linlinjava.litemall.core.jxc;

import org.linlinjava.litemall.db.domain.LitemallCart;

import java.math.BigDecimal;

/**
 * 购物车行输出：price 是当前成交单价（缓存值会被这里覆盖成实时价），另补计价与行小计。
 */
public class PricedCartLine extends LitemallCart {

    /** 普通价（只读）。 */
    private BigDecimal listPrice;
    /** 派生会员价（只读）。 */
    private BigDecimal memberPrice;
    /** 本次是否已按会员价计价。 */
    private Boolean memberApplied;
    /** 行小计 = 单价 × 数量，单价已按分取整。 */
    private BigDecimal amount;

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

    public BigDecimal getAmount() {
        return amount;
    }

    public void setAmount(BigDecimal amount) {
        this.amount = amount;
    }
}
