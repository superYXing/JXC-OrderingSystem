package org.linlinjava.litemall.core.jxc;

import org.linlinjava.litemall.db.domain.LitemallCart;
import org.linlinjava.litemall.db.domain.LitemallGoods;
import org.linlinjava.litemall.db.domain.LitemallGoodsProduct;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;

/**
 * 全站唯一计价入口：商品列表、商品详情、购物车都调用这里的同一个函数。
 *
 * 规则（契约第 4 节）：
 * 1. 普通价是唯一可写价格，必须大于 0 且最多两位小数；
 * 2. 会员价 = 普通价 × 0.88，先四舍五入到分，再乘数量；
 * 3. 运费不参与折扣；
 * 4. 会员资格只看服务端读到的会员状态，客户端传什么都不算。
 */
@Service
public class JxcPricingService {

    public static final String TYPE_NORMAL = "NORMAL";
    public static final String TYPE_MEMBER_88 = "MEMBER_88";

    /** 会员折扣率，与 MemberProfile.DISCOUNT_RATE 同一个值。 */
    private static final BigDecimal MEMBER_RATE = MemberProfile.DISCOUNT_RATE;
    private static final int PRICE_SCALE = 2;

    @Autowired
    private JxcMemberService memberService;

    /**
     * 按普通价与已知会员身份生成报价。
     *
     * @param listPrice 普通价，null / 非正数 / 超过两位小数都会抛 IllegalArgumentException，
     *                  避免脏价被当成 0 元卖出去
     * @param profile   会员资料，null 视为未登录（普通价）
     */
    public PriceQuote resolvePrice(BigDecimal listPrice, MemberProfile profile) {
        if (listPrice == null || listPrice.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("普通价必须大于 0");
        }
        if (listPrice.stripTrailingZeros().scale() > PRICE_SCALE) {
            throw new IllegalArgumentException("普通价最多两位小数");
        }

        BigDecimal normalPrice = listPrice.setScale(PRICE_SCALE, RoundingMode.HALF_UP);
        BigDecimal memberPrice = normalPrice.multiply(MEMBER_RATE).setScale(PRICE_SCALE, RoundingMode.HALF_UP);
        boolean applied = profile != null && profile.isMember();
        return new PriceQuote(normalPrice, memberPrice,
                applied ? memberPrice : normalPrice,
                applied ? TYPE_MEMBER_88 : TYPE_NORMAL,
                applied);
    }

    /**
     * 按登录用户实时判定会员身份后报价。userId 为 null（未登录）按普通价。
     *
     * 这里不接受客户端传的 isMember/userLevel：身份只从库里读。
     */
    public PriceQuote resolvePrice(BigDecimal listPrice, Integer userId) {
        return resolvePrice(listPrice, currentProfile(userId));
    }

    public PriceQuote resolveGoodsPrice(String goodsSn, BigDecimal listPrice, MemberProfile profile) {
        if (JxcCartOptions.isChili(goodsSn)) {
            BigDecimal free = BigDecimal.ZERO.setScale(PRICE_SCALE);
            return new PriceQuote(free, free, free, TYPE_NORMAL, false);
        }
        return resolvePrice(listPrice, profile);
    }

    /** 当前会员资料；未登录返回 NORMAL 身份，便于统一处理。 */
    public MemberProfile currentProfile(Integer userId) {
        return memberService == null ? null : memberService.currentProfile(userId, Clock.systemDefaultZone());
    }

    /** 行小计：单价已按分取整，这里再乘数量，保证 0.04×3=0.12 这类边界正确。 */
    public BigDecimal lineAmount(PriceQuote quote, int number) {
        return quote.getUnitPrice().multiply(BigDecimal.valueOf(number)).setScale(PRICE_SCALE, RoundingMode.HALF_UP);
    }

    /** 合计与运费：运费原样相加，不参与折扣。 */
    public BigDecimal totalWithFreight(BigDecimal goodsAmount, BigDecimal freight) {
        BigDecimal goods = goodsAmount == null ? BigDecimal.ZERO : goodsAmount;
        BigDecimal fee = freight == null ? BigDecimal.ZERO : freight;
        return goods.add(fee).setScale(PRICE_SCALE, RoundingMode.HALF_UP);
    }

    // ------------------------------------------------------------------ 视图包装

    /** 商品详情里的单个 SKU：原字段不动，补三个只读计价字段。 */
    public PricedProduct priceProduct(LitemallGoodsProduct product, String goodsSn, MemberProfile profile) {
        PriceQuote quote = resolveGoodsPrice(goodsSn, product.getPrice(), profile);
        PricedProduct view = new PricedProduct();
        view.setId(product.getId());
        view.setGoodsId(product.getGoodsId());
        view.setSpecifications(product.getSpecifications());
        view.setPrice(quote.getUnitPrice());
        view.setNumber(product.getNumber());
        view.setUrl(product.getUrl());
        view.setAddTime(product.getAddTime());
        view.setUpdateTime(product.getUpdateTime());
        view.setListPrice(quote.getListPrice());
        view.setMemberPrice(quote.getMemberPrice());
        view.setMemberApplied(quote.isMemberApplied());
        return view;
    }

    /** 商品列表项：以最低普通价作为起售价，补四个计价字段。 */
    public PricedGoods priceGoods(LitemallGoods goods, MemberProfile profile) {
        PriceQuote quote = resolveGoodsPrice(goods.getGoodsSn(), goods.getRetailPrice(), profile);
        PricedGoods view = new PricedGoods();
        view.setId(goods.getId());
        view.setGoodsSn(goods.getGoodsSn());
        view.setCutEnabled(JxcCartOptions.allowsCut(goods.getGoodsSn(), goods.getCutEnabled()));
        view.setName(goods.getName());
        view.setCategoryId(goods.getCategoryId());
        view.setBrandId(goods.getBrandId());
        view.setGallery(goods.getGallery());
        view.setKeywords(goods.getKeywords());
        view.setBrief(goods.getBrief());
        view.setIsOnSale(goods.getIsOnSale());
        view.setSortOrder(goods.getSortOrder());
        view.setPicUrl(goods.getPicUrl());
        view.setShareUrl(goods.getShareUrl());
        view.setIsNew(goods.getIsNew());
        view.setIsHot(goods.getIsHot());
        view.setUnit(goods.getUnit());
        view.setCounterPrice(goods.getCounterPrice());
        view.setRetailPrice(goods.getRetailPrice());
        view.setDetail(goods.getDetail());
        view.setAddTime(goods.getAddTime());
        view.setUpdateTime(goods.getUpdateTime());
        view.setPrice(quote.getUnitPrice());
        view.setListPrice(quote.getListPrice());
        view.setMemberPrice(quote.getMemberPrice());
        view.setMemberApplied(quote.isMemberApplied());
        return view;
    }

    /** 购物车行：price 字段写当前成交单价（缓存），并补列表展示需要的只读计价字段。 */
    public PricedCartLine priceCartLine(LitemallCart cart, PriceQuote quote) {
        PricedCartLine view = new PricedCartLine();
        view.setId(cart.getId());
        view.setUserId(cart.getUserId());
        view.setGoodsId(cart.getGoodsId());
        view.setGoodsSn(cart.getGoodsSn());
        view.setGoodsName(cart.getGoodsName());
        view.setProductId(cart.getProductId());
        view.setPrice(quote.getUnitPrice());
        view.setNumber(cart.getNumber());
        view.setSpecifications(cart.getSpecifications());
        view.setChecked(cart.getChecked());
        view.setPicUrl(cart.getPicUrl());
        view.setAddTime(cart.getAddTime());
        view.setUpdateTime(cart.getUpdateTime());
        view.setListPrice(quote.getListPrice());
        view.setMemberPrice(quote.getMemberPrice());
        view.setMemberApplied(quote.isMemberApplied());
        view.setAmount(lineAmount(quote, cart.getNumber() == null ? 0 : cart.getNumber()));
        return view;
    }
}
