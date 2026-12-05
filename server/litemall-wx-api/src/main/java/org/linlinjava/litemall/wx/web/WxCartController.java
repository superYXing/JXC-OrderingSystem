package org.linlinjava.litemall.wx.web;

import org.apache.commons.lang3.ObjectUtils;
import org.linlinjava.litemall.core.jxc.JxcCartOptions;
import org.linlinjava.litemall.db.dao.JxcOrderMapper;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.linlinjava.litemall.core.jxc.JxcPriceCode;
import org.linlinjava.litemall.core.jxc.JxcPricingService;
import org.linlinjava.litemall.core.jxc.MemberProfile;
import org.linlinjava.litemall.core.jxc.PriceQuote;
import org.linlinjava.litemall.core.jxc.PricedCartLine;
import org.linlinjava.litemall.core.system.SystemConfig;
import org.linlinjava.litemall.core.util.JacksonUtil;
import org.linlinjava.litemall.core.util.ResponseUtil;
import org.linlinjava.litemall.db.domain.*;
import org.linlinjava.litemall.db.service.*;
import org.linlinjava.litemall.wx.annotation.LoginUser;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.*;

import static org.linlinjava.litemall.wx.util.WxResponseCode.GOODS_NO_STOCK;
import static org.linlinjava.litemall.wx.util.WxResponseCode.GOODS_UNSHELVE;

/**
 * 用户购物车服务
 */
@RestController
@RequestMapping("/wx/cart")
@Validated
public class WxCartController {
    private final Log logger = LogFactory.getLog(WxCartController.class);

    @Autowired
    private LitemallCartService cartService;
    @Autowired
    private LitemallGoodsService goodsService;
    @Autowired
    private LitemallGoodsProductService productService;
    @Autowired
    private LitemallAddressService addressService;
    @Autowired
    private LitemallGrouponRulesService grouponRulesService;
    @Autowired
    private LitemallCouponService couponService;
    @Autowired
    private LitemallCouponUserService couponUserService;
    @Autowired
    private CouponVerifyService couponVerifyService;
    @Autowired
    private JxcPricingService pricingService;
    @Autowired
    private JxcOrderMapper orderMapper;
    @Autowired
    private LitemallOrderService orderService;
    @Autowired
    private LitemallOrderGoodsService orderGoodsService;

    /**
     * 用户购物车信息
     *
     * @param userId 用户ID
     * @return 用户购物车信息
     */
    @GetMapping("index")
    public Object index(@LoginUser Integer userId) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }

        List<LitemallCart> list = cartService.queryByUid(userId);
        // 会员身份只从库里读；激活/停用不会清空购物车，只影响这里的实时报价
        MemberProfile profile = pricingService.currentProfile(userId);
        List<PricedCartLine> cartList = new ArrayList<>();
        // TODO
        // 如果系统检查商品已删除或已下架，则系统自动删除。
        // 更好的效果应该是告知用户商品失效，允许用户点击按钮来清除失效商品。
        for (LitemallCart cart : list) {
            LitemallGoods goods = goodsService.findById(cart.getGoodsId());
            LitemallGoodsProduct product = cart.getProductId() == null
                    ? null : productService.findById(cart.getProductId());
            if (goods == null || !goods.getIsOnSale() || product == null) {
                cartService.deleteById(cart.getId());
                logger.debug("系统自动删除失效购物车商品 goodsId=" + cart.getGoodsId() + " productId=" + cart.getProductId());
                continue;
            }

            // 购物车里的 price 只是缓存：每次按当前商品价与当前会员资格重算，并回写缓存供下单锁价
            PriceQuote quote = pricingService.resolveGoodsPrice(goods.getGoodsSn(), product.getPrice(), profile);
            if (cart.getPrice() == null || cart.getPrice().compareTo(quote.getUnitPrice()) != 0) {
                cartService.updateCachedPrice(cart.getId(), quote.getUnitPrice());
            }
            if (!JxcCartOptions.allowsCut(goods.getGoodsSn(), goods.getCutEnabled())) {
                cart.setSpecifications(JxcCartOptions.withoutCutOption(cart.getSpecifications()));
            }
            cartList.add(pricingService.priceCartLine(cart, quote));
        }

        Integer goodsCount = 0;
        BigDecimal goodsAmount = new BigDecimal("0.00");
        Integer checkedGoodsCount = 0;
        BigDecimal checkedGoodsAmount = new BigDecimal("0.00");
        for (PricedCartLine cart : cartList) {
            goodsCount += cart.getNumber();
            goodsAmount = goodsAmount.add(cart.getAmount());
            if (Boolean.TRUE.equals(cart.getChecked())) {
                checkedGoodsCount += cart.getNumber();
                checkedGoodsAmount = checkedGoodsAmount.add(cart.getAmount());
            }
        }
        Map<String, Object> cartTotal = new HashMap<>();
        cartTotal.put("goodsCount", goodsCount);
        cartTotal.put("goodsAmount", goodsAmount);
        cartTotal.put("checkedGoodsCount", checkedGoodsCount);
        cartTotal.put("checkedGoodsAmount", checkedGoodsAmount);

        Map<String, Object> result = new HashMap<>();
        result.put("cartList", cartList);
        result.put("cartTotal", cartTotal);

        return ResponseUtil.ok(result);
    }

    /**
     * 加入商品到购物车
     * <p>
     * 如果已经存在购物车货品，则增加数量；
     * 否则添加新的购物车货品项。
     *
     * @param userId 用户ID
     * @param cart   购物车商品信息， { goodsId: xxx, productId: xxx, number: xxx }
     * @return 加入购物车操作结果
     */
    @Transactional
    @PostMapping("add")
    public Object add(@LoginUser Integer userId, @RequestBody LitemallCart cart) {
        return addToCart(userId, cart, false);
    }

    @Transactional
    @PostMapping("fastadd")
    public Object fastadd(@LoginUser Integer userId, @RequestBody LitemallCart cart) {
        return addToCart(userId, cart, true);
    }

    public record ReorderRequest(Integer orderId) {}

    @Transactional(isolation = Isolation.READ_COMMITTED)
    @PostMapping("reorder")
    public Object reorder(@LoginUser Integer userId, @RequestBody ReorderRequest request) {
        if (userId == null) return ResponseUtil.unlogin();
        if (request == null || request.orderId() == null) return ResponseUtil.badArgument();
        if (orderService.findById(userId, request.orderId()) == null) {
            return ResponseUtil.badArgumentValue();
        }

        // Keep SKU lock order consistent when two orders contain the same items.
        var lines = orderGoodsService.queryByOid(request.orderId()).stream()
                .sorted(Comparator.comparing(LitemallOrderGoods::getProductId, Comparator.nullsLast(Integer::compareTo)))
                .toList();
        int added = 0;
        var skipped = new ArrayList<Map<String, String>>();
        for (var line : lines) {
            var cart = new LitemallCart();
            cart.setGoodsId(line.getGoodsId());
            cart.setProductId(line.getProductId());
            cart.setNumber(line.getNumber());
            cart.setCutRequested(JxcCartOptions.cutRequested(line.getSpecifications()));
            var result = addToCart(userId, cart, false, true);
            if (result instanceof Map<?, ?> response && Integer.valueOf(0).equals(response.get("errno"))) {
                added += line.getNumber();
            } else {
                var message = result instanceof Map<?, ?> response ? response.get("errmsg") : null;
                skipped.add(Map.of("name", Objects.toString(line.getGoodsName(), "商品"),
                        "reason", Objects.toString(message, "加购失败")));
            }
        }
        return ResponseUtil.ok(Map.of("added", added, "skipped", skipped));
    }

    private Object addToCart(Integer userId, LitemallCart cart, boolean replaceQuantity) {
        return addToCart(userId, cart, replaceQuantity, false);
    }

    private Object addToCart(Integer userId, LitemallCart cart, boolean replaceQuantity, boolean fromOrder) {
        if (userId == null) return ResponseUtil.unlogin();
        if (cart == null) return ResponseUtil.badArgument();
        if (cart.getPrice() != null) return JxcPriceCode.readonlyPriceField();
        Integer productId = cart.getProductId();
        Integer goodsId = cart.getGoodsId();
        Short number = cart.getNumber();
        if (!ObjectUtils.allNotNull(goodsId, productId, number) || number <= 0) {
            return ResponseUtil.badArgument();
        }

        // 同 SKU 的两种切开选项共享库存。先取 SKU 锁，再读取购物车各行。
        JxcSkuSaleRow sku = orderMapper.lockSkuForSale(productId);
        if (sku == null || Boolean.TRUE.equals(sku.getDeleted()) || !goodsId.equals(sku.getGoodsId())) {
            return ResponseUtil.fail(GOODS_NO_STOCK, "商品规格已失效");
        }
        LitemallGoods goods = goodsService.findById(goodsId);
        if (goods == null || !Boolean.TRUE.equals(goods.getIsOnSale())) {
            return ResponseUtil.fail(GOODS_UNSHELVE, "商品已下架");
        }

        boolean chili = JxcCartOptions.isChili(goods.getGoodsSn());
        Boolean cutRequested = JxcCartOptions.allowsCut(goods.getGoodsSn(), goods.getCutEnabled())
                ? cart.getCutRequested() : null;
        List<LitemallCart> matchingSku = cartService.queryBySku(goodsId, productId, userId);
        LitemallCart existing = matchingSku.stream()
                .filter(line -> Objects.equals(JxcCartOptions.cutRequested(line.getSpecifications()), cutRequested))
                .findFirst().orElse(null);
        int existingQuantity = existing == null ? 0 : existing.getNumber();
        int newQuantity = replaceQuantity ? number : existingQuantity + number;
        int total = matchingSku.stream().mapToInt(LitemallCart::getNumber).sum() - existingQuantity + newQuantity;
        if (chili && total > JxcCartOptions.CHILI_LIMIT) {
            return ResponseUtil.fail(GOODS_NO_STOCK, "辣椒面每单最多 5 包");
        }
        if (total > sku.getNumber() || total > Short.MAX_VALUE) {
            return ResponseUtil.fail(GOODS_NO_STOCK, "库存不足");
        }

        if (existing == null) {
            LitemallGoodsProduct product = productService.findById(productId);
            cart.setId(null);
            cart.setGoodsSn(goods.getGoodsSn());
            cart.setGoodsName(goods.getName());
            cart.setPicUrl(StringUtils.defaultIfEmpty(sku.getUrl(), goods.getPicUrl()));
            cart.setPrice(pricingService.resolveGoodsPrice(goods.getGoodsSn(), sku.getPrice(),
                    pricingService.currentProfile(userId)).getUnitPrice());
            cart.setSpecifications(JxcCartOptions.withCutOption(product.getSpecifications(), cutRequested));
            cart.setUserId(userId);
            cart.setChecked(true);
            cartService.add(cart);
        } else {
            existing.setNumber((short) newQuantity);
            if (fromOrder) existing.setChecked(true);
            if (cartService.updateById(existing) == 0) return ResponseUtil.updatedDataFailed();
        }
        if (fromOrder) return ResponseUtil.ok();
        return replaceQuantity ? ResponseUtil.ok(existing == null ? cart.getId() : existing.getId()) : goodscount(userId);
    }

    /**
     * 修改购物车商品货品数量
     *
     * @param userId 用户ID
     * @param cart   购物车商品信息， { id: xxx, goodsId: xxx, productId: xxx, number: xxx }
     * @return 修改结果
     */
    @Transactional
    @PostMapping("update")
    public Object update(@LoginUser Integer userId, @RequestBody LitemallCart cart) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }
        if (cart == null) return ResponseUtil.badArgument();
        Integer productId = cart.getProductId();
        Short number = cart.getNumber();
        Integer goodsId = cart.getGoodsId();
        Integer id = cart.getId();
        if (!ObjectUtils.allNotNull(id, productId, number, goodsId)) {
            return ResponseUtil.badArgument();
        }
        if(number <= 0){
            return ResponseUtil.badArgument();
        }

        JxcSkuSaleRow sku = orderMapper.lockSkuForSale(productId);

        //判断是否存在该订单
        // 如果不存在，直接返回错误
        LitemallCart existCart = cartService.findById(userId, id);
        if (existCart == null) {
            return ResponseUtil.badArgumentValue();
        }

        // 判断goodsId和productId是否与当前cart里的值一致
        if (!existCart.getGoodsId().equals(goodsId)) {
            return ResponseUtil.badArgumentValue();
        }
        if (!existCart.getProductId().equals(productId)) {
            return ResponseUtil.badArgumentValue();
        }

        //判断商品是否可以购买
        LitemallGoods goods = goodsService.findById(goodsId);
        if (goods == null || !goods.getIsOnSale()) {
            return ResponseUtil.fail(GOODS_UNSHELVE, "商品已下架");
        }

        int total = cartService.queryBySku(goodsId, productId, userId).stream()
                .mapToInt(LitemallCart::getNumber).sum() - existCart.getNumber() + number;
        if (JxcCartOptions.isChili(goods.getGoodsSn()) && total > JxcCartOptions.CHILI_LIMIT) {
            return ResponseUtil.fail(GOODS_NO_STOCK, "辣椒面每单最多 5 包");
        }
        if (sku == null || Boolean.TRUE.equals(sku.getDeleted()) || !goodsId.equals(sku.getGoodsId())
                || total > sku.getNumber() || total > Short.MAX_VALUE) {
            return ResponseUtil.fail(GOODS_UNSHELVE, "库存不足");
        }

        existCart.setNumber(number);
        if (cartService.updateById(existCart) == 0) {
            return ResponseUtil.updatedDataFailed();
        }
        return ResponseUtil.ok();
    }

    /**
     * 购物车商品货品勾选状态
     * <p>
     * 如果原来没有勾选，则设置勾选状态；如果商品已经勾选，则设置非勾选状态。
     *
     * @param userId 用户ID
     * @param body   购物车商品信息， { productIds: xxx, isChecked: 1/0 }
     * @return 购物车信息
     */
    @PostMapping("checked")
    public Object checked(@LoginUser Integer userId, @RequestBody String body) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }
        if (body == null) {
            return ResponseUtil.badArgument();
        }

        List<Integer> productIds = JacksonUtil.parseIntegerList(body, "productIds");
        if (productIds == null) {
            return ResponseUtil.badArgument();
        }

        Integer checkValue = JacksonUtil.parseInteger(body, "isChecked");
        if (checkValue == null) {
            return ResponseUtil.badArgument();
        }
        Boolean isChecked = (checkValue == 1);

        cartService.updateCheck(userId, productIds, isChecked);
        return index(userId);
    }

    /**
     * 购物车商品删除
     *
     * @param userId 用户ID
     * @param body   购物车商品信息， { productIds: xxx }
     * @return 购物车信息
     * 成功则
     * {
     * errno: 0,
     * errmsg: '成功',
     * data: xxx
     * }
     * 失败则 { errno: XXX, errmsg: XXX }
     */
    @PostMapping("delete")
    public Object delete(@LoginUser Integer userId, @RequestBody String body) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }
        if (body == null) {
            return ResponseUtil.badArgument();
        }

        List<Integer> cartIds = JacksonUtil.parseIntegerList(body, "cartIds");
        if (cartIds != null && !cartIds.isEmpty()) {
            cartService.deleteLines(userId, cartIds);
            return index(userId);
        }
        List<Integer> productIds = JacksonUtil.parseIntegerList(body, "productIds");

        if (productIds == null || productIds.size() == 0) {
            return ResponseUtil.badArgument();
        }

        cartService.delete(productIds, userId);
        return index(userId);
    }

    /**
     * 购物车商品货品数量
     * <p>
     * 如果用户没有登录，则返回空数据。
     *
     * @param userId 用户ID
     * @return 购物车商品货品数量
     */
    @GetMapping("goodscount")
    public Object goodscount(@LoginUser Integer userId) {
        if (userId == null) {
            return ResponseUtil.ok(0);
        }

        int goodsCount = 0;
        List<LitemallCart> cartList = cartService.queryByUid(userId);
        for (LitemallCart cart : cartList) {
            goodsCount += cart.getNumber();
        }

        return ResponseUtil.ok(goodsCount);
    }

    /**
     * 购物车下单
     *
     * @param userId    用户ID
     * @param cartId    购物车商品ID：
     *                  如果购物车商品ID是空，则下单当前用户所有购物车商品；
     *                  如果购物车商品ID非空，则只下单当前购物车商品。
     * @param addressId 收货地址ID：
     *                  如果收货地址ID是空，则查询当前用户的默认地址。
     * @param couponId  优惠券ID：
     *                  如果优惠券ID是空，则自动选择合适的优惠券。
     * @return 购物车操作结果
     */
    @GetMapping("checkout")
    public Object checkout(@LoginUser Integer userId, Integer cartId, Integer addressId, Integer couponId, Integer userCouponId, Integer grouponRulesId) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }

        // 收货地址
        LitemallAddress checkedAddress = null;
        if (addressId != null && !addressId.equals(0)) {
            checkedAddress = addressService.query(userId, addressId);
        }
        if (checkedAddress == null) {
            checkedAddress = addressService.findDefault(userId);
            // 如果仍然没有地址，则是没有收货地址
            // 返回一个空的地址id=0，这样前端则会提醒添加地址
            if (checkedAddress == null) {
                checkedAddress = new LitemallAddress();
                checkedAddress.setId(0);
                addressId = 0;
            } else {
                addressId = checkedAddress.getId();
            }
        }

        // 团购优惠
        BigDecimal grouponPrice = new BigDecimal(0.00);
        LitemallGrouponRules grouponRules = grouponRulesService.findById(grouponRulesId);
        if (grouponRules != null) {
            grouponPrice = grouponRules.getDiscount();
        }

        // 商品价格
        List<LitemallCart> checkedGoodsList = null;
        if (cartId == null || cartId.equals(0)) {
            checkedGoodsList = cartService.queryByUidAndChecked(userId);
        } else {
            LitemallCart cart = cartService.findById(userId, cartId);
            if (cart == null) {
                return ResponseUtil.badArgumentValue();
            }
            checkedGoodsList = new ArrayList<>(1);
            checkedGoodsList.add(cart);
        }
        BigDecimal checkedGoodsPrice = new BigDecimal(0.00);
        for (LitemallCart cart : checkedGoodsList) {
            //  只有当团购规格商品ID符合才进行团购优惠
            if (grouponRules != null && grouponRules.getGoodsId().equals(cart.getGoodsId())) {
                checkedGoodsPrice = checkedGoodsPrice.add(cart.getPrice().subtract(grouponPrice).multiply(new BigDecimal(cart.getNumber())));
            } else {
                checkedGoodsPrice = checkedGoodsPrice.add(cart.getPrice().multiply(new BigDecimal(cart.getNumber())));
            }
        }

        // 计算优惠券可用情况
        BigDecimal tmpCouponPrice = new BigDecimal(0.00);
        Integer tmpCouponId = 0;
        Integer tmpUserCouponId = 0;
        int tmpCouponLength = 0;
        List<LitemallCouponUser> couponUserList = couponUserService.queryAll(userId);
        for(LitemallCouponUser couponUser : couponUserList){
            LitemallCoupon coupon = couponVerifyService.checkCoupon(userId, couponUser.getCouponId(), couponUser.getId(), checkedGoodsPrice, checkedGoodsList);
            if(coupon == null){
                continue;
            }

            tmpCouponLength++;
            if(tmpCouponPrice.compareTo(coupon.getDiscount()) == -1){
                tmpCouponPrice = coupon.getDiscount();
                tmpCouponId = coupon.getId();
                tmpUserCouponId = couponUser.getId();
            }
        }
        // 获取优惠券减免金额，优惠券可用数量
        int availableCouponLength = tmpCouponLength;
        BigDecimal couponPrice = new BigDecimal(0);
        // 这里存在三种情况
        // 1. 用户不想使用优惠券，则不处理
        // 2. 用户想自动使用优惠券，则选择合适优惠券
        // 3. 用户已选择优惠券，则测试优惠券是否合适
        if (couponId == null || couponId.equals(-1)){
            couponId = -1;
            userCouponId = -1;
        }
        else if (couponId.equals(0)) {
            couponPrice = tmpCouponPrice;
            couponId = tmpCouponId;
            userCouponId = tmpUserCouponId;
        }
        else {
            LitemallCoupon coupon = couponVerifyService.checkCoupon(userId, couponId, userCouponId, checkedGoodsPrice, checkedGoodsList);
            // 用户选择的优惠券有问题，则选择合适优惠券，否则使用用户选择的优惠券
            if(coupon == null){
                couponPrice = tmpCouponPrice;
                couponId = tmpCouponId;
                userCouponId = tmpUserCouponId;
            }
            else {
                couponPrice = coupon.getDiscount();
            }
        }

        // 根据订单商品总价计算运费，满88则免运费，否则8元；
        BigDecimal freightPrice = new BigDecimal(0.00);
        if (checkedGoodsPrice.compareTo(SystemConfig.getFreightLimit()) < 0) {
            freightPrice = SystemConfig.getFreight();
        }

        // 可以使用的其他钱，例如用户积分
        BigDecimal integralPrice = new BigDecimal(0.00);

        // 订单费用
        BigDecimal orderTotalPrice = checkedGoodsPrice.add(freightPrice).subtract(couponPrice).max(new BigDecimal(0.00));

        BigDecimal actualPrice = orderTotalPrice.subtract(integralPrice);

        Map<String, Object> data = new HashMap<>();
        data.put("addressId", addressId);
        data.put("couponId", couponId);
        data.put("userCouponId", userCouponId);
        data.put("cartId", cartId);
        data.put("grouponRulesId", grouponRulesId);
        data.put("grouponPrice", grouponPrice);
        data.put("checkedAddress", checkedAddress);
        data.put("availableCouponLength", availableCouponLength);
        data.put("goodsTotalPrice", checkedGoodsPrice);
        data.put("freightPrice", freightPrice);
        data.put("couponPrice", couponPrice);
        data.put("orderTotalPrice", orderTotalPrice);
        data.put("actualPrice", actualPrice);
        data.put("checkedGoodsList", checkedGoodsList);
        return ResponseUtil.ok(data);
    }
}
