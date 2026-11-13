package org.linlinjava.jxc;

import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.core.jxc.JxcPricingService;
import org.linlinjava.litemall.core.jxc.MemberProfile;
import org.linlinjava.litemall.core.jxc.PriceQuote;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 会员 88 折计价纯单测：不连库、不启 Spring，只校验算数与身份口径。
 *
 * 契约见 docs/superpowers/specs/2026-11-02-catalog-sku-memberprice-contract.md 第 4 节。
 */
public class JxcPricingTest {

    private final JxcPricingService pricing = new JxcPricingService();

    private static MemberProfile profile(String status) {
        return new MemberProfile(1, status, "CODE", null, null, null, 1);
    }

    private static BigDecimal yuan(String value) {
        return new BigDecimal(value);
    }

    @Test
    public void memberPriceRoundsToCent() {
        assertEquals(yuan("10.56"), pricing.resolvePrice(yuan("12.00"), profile("ACTIVE")).getMemberPrice(),
                "12.00 的会员价应为 10.56");
        assertEquals(yuan("12.72"), pricing.resolvePrice(yuan("14.45"), profile("ACTIVE")).getMemberPrice(),
                "14.45 的会员价应四舍五入为 12.72");
        assertEquals(yuan("25.43"), pricing.resolvePrice(yuan("28.90"), profile("ACTIVE")).getMemberPrice(),
                "28.90 的会员价应为 25.43");
    }

    @Test
    public void memberUnitPriceUsesMemberPrice() {
        PriceQuote quote = pricing.resolvePrice(yuan("22.00"), profile("ACTIVE"));
        assertEquals(yuan("22.00"), quote.getListPrice(), "listPrice 必须是普通价");
        assertEquals(yuan("19.36"), quote.getMemberPrice(), "memberPrice 恒为普通价乘 0.88");
        assertEquals(yuan("19.36"), quote.getUnitPrice(), "有效会员的成交单价取会员价");
        assertEquals(JxcPricingService.TYPE_MEMBER_88, quote.getPriceType(), "有效会员价类型为 MEMBER_88");
        assertTrue(quote.isMemberApplied(), "有效会员 memberApplied 应为 true");
    }

    @Test
    public void nonMemberPaysListPriceButSeesMemberPrice() {
        PriceQuote quote = pricing.resolvePrice(yuan("22.00"), profile("NORMAL"));
        assertEquals(yuan("22.00"), quote.getUnitPrice(), "非会员成交单价是普通价");
        assertEquals(yuan("19.36"), quote.getMemberPrice(), "非会员仍能看到派生会员价用于展示");
        assertEquals(JxcPricingService.TYPE_NORMAL, quote.getPriceType(), "非会员价类型为 NORMAL");
        assertFalse(quote.isMemberApplied(), "非会员 memberApplied 应为 false");
    }

    @Test
    public void disabledAndExpiredPayListPrice() {
        for (String status : new String[]{"DISABLED", "EXPIRED"}) {
            PriceQuote quote = pricing.resolvePrice(yuan("12.00"), profile(status));
            assertEquals(yuan("12.00"), quote.getUnitPrice(), status + " 应按普通价成交");
            assertFalse(quote.isMemberApplied(), status + " 不应标记已应用会员价");
        }
    }

    @Test
    public void nullProfileIsListPrice() {
        // 显式转型：null 同时匹配 MemberProfile 与 Integer 两个重载，不写死编译器无法判定
        PriceQuote quote = pricing.resolvePrice(yuan("12.00"), (MemberProfile) null);
        assertEquals(yuan("12.00"), quote.getUnitPrice(), "未登录按普通价");
        assertFalse(quote.isMemberApplied(), "未登录不应应用会员价");
    }

    @Test
    public void lineAmountRoundsUnitPriceBeforeMultiplying() {
        PriceQuote quote = pricing.resolvePrice(yuan("0.05"), profile("ACTIVE"));
        assertEquals(yuan("0.04"), quote.getUnitPrice(), "0.05 的会员单价四舍五入为 0.04");
        assertEquals(yuan("0.12"), pricing.lineAmount(quote, 3), "0.04 乘 3 件应为 0.12");
    }

    @Test
    public void freightIsNotDiscounted() {
        assertEquals(yuan("26.16"), pricing.totalWithFreight(yuan("19.36"), yuan("6.80")),
                "运费 6.80 不参与折扣，直接相加");
    }

    @Test
    public void invalidListPriceRejected() {
        assertThrows(IllegalArgumentException.class, () -> pricing.resolvePrice(null, profile("ACTIVE")),
                "缺少普通价必须报错，不能当成 0 元");
        assertThrows(IllegalArgumentException.class, () -> pricing.resolvePrice(yuan("0"), profile("ACTIVE")),
                "普通价为 0 必须报错");
        assertThrows(IllegalArgumentException.class, () -> pricing.resolvePrice(yuan("-1.00"), profile("ACTIVE")),
                "负价必须报错");
        assertThrows(IllegalArgumentException.class, () -> pricing.resolvePrice(yuan("12.345"), profile("ACTIVE")),
                "超过两位小数必须报错");
    }

    @Test
    public void discountRateOnlyForMember() {
        assertEquals(new BigDecimal("0.88"), profile("ACTIVE").getDiscountRate(), "有效会员折扣率为 0.88");
        assertEquals(null, profile("NORMAL").getDiscountRate(), "非会员折扣率为空");
    }
}
