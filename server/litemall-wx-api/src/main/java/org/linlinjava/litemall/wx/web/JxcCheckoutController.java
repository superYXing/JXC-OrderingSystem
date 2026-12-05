package org.linlinjava.litemall.wx.web;

import org.linlinjava.litemall.core.jxc.JxcStores;
import org.linlinjava.litemall.core.jxc.JxcSubmitException;
import org.linlinjava.litemall.core.jxc.JxcDeliveryQuoteService;
import org.linlinjava.litemall.core.jxc.JxcOrderCode;
import org.linlinjava.litemall.core.jxc.JxcCartOptions;
import org.linlinjava.litemall.core.jxc.JxcPricingService;
import org.linlinjava.litemall.core.util.ResponseUtil;
import org.linlinjava.litemall.db.dao.JxcDeliveryQuoteMapper;
import org.linlinjava.litemall.db.domain.JxcDeliveryQuote;
import org.linlinjava.litemall.db.domain.LitemallAddress;
import org.linlinjava.litemall.db.domain.LitemallCart;
import org.linlinjava.litemall.db.domain.LitemallGoods;
import org.linlinjava.litemall.db.domain.LitemallGoodsProduct;
import org.linlinjava.litemall.db.service.LitemallAddressService;
import org.linlinjava.litemall.db.service.LitemallCartService;
import org.linlinjava.litemall.db.service.LitemallGoodsProductService;
import org.linlinjava.litemall.db.service.LitemallGoodsService;
import org.linlinjava.litemall.wx.annotation.LoginUser;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * M4 结算选地址 + R04 配送报价接口。
 *
 * GET /wx/order/checkout?mode=&addressId= —— 只读结算视图：商品行（会员价）、
 *   goodsTotalFen/freightFen/payableFen、配送模式的可用报价（quoteId/expiresAt），不产生写副作用。
 * POST /wx/delivery/quote {addressId, cartIds?} —— 请求配送报价：绑定当前用户/地址指纹/
 *   购物车指纹/有效期；渠道不可用或不可达时拒绝（9033），缺坐标返回 9031（Q2-B 就地补选）。
 * 金额全部服务端整数分，不采信客户端。
 */
@RestController
@RequestMapping("/wx/order")
public class JxcCheckoutController {

    private static final DateTimeFormatter OFFSET_ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    @Autowired
    private LitemallCartService cartService;
    @Autowired
    private LitemallAddressService addressService;
    @Autowired
    private LitemallGoodsService goodsService;
    @Autowired
    private LitemallGoodsProductService productService;
    @Autowired
    private JxcPricingService pricingService;
    @Autowired
    private JxcDeliveryQuoteService quoteService;
    @Autowired
    private JxcDeliveryQuoteMapper quoteMapper;
    @Autowired
    private org.linlinjava.litemall.core.jxc.JxcMemberService memberService;
    @Autowired
    private org.linlinjava.litemall.db.dao.JxcAddressMapper jxcAddressMapper;

    @Autowired
    private JxcStores stores;

    @GetMapping("/stores")
    public Object stores() {
        return ResponseUtil.ok(Map.of("haibinPickupEnabled", stores.haibinPickupEnabled()));
    }

    @GetMapping("/checkout")
    public Object checkout(@LoginUser Integer userId,
                           @RequestParam String mode,
                           @RequestParam(required = false) Integer addressId,
                           @RequestParam(required = false) Integer[] cartIds,
                           @RequestParam(defaultValue = JxcStores.ZHENGYUAN) String storeCode) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }
        if (!validStore(storeCode)) return ResponseUtil.fail(401, "请选择有效门店");
        boolean delivery = "delivery".equals(mode);
        List<LitemallCart> carts = loadCarts(userId, cartIds);
        if (carts.isEmpty()) {
            return ResponseUtil.fail(402, "购物车为空或包含无效商品");
        }

        // 会员资格 + 逐行服务端计价（与提交同一函数）
        var profile = memberService.currentProfile(userId, java.time.Clock.systemDefaultZone());
        BigDecimal goodsAmount = BigDecimal.ZERO;
        int chiliQuantity = 0;
        List<Map<String, Object>> lines = new ArrayList<>(carts.size());
        for (LitemallCart cart : carts) {
            LitemallGoods goods = goodsService.findById(cart.getGoodsId());
            LitemallGoodsProduct product = productService.findById(cart.getProductId());
            if (goods == null || !Boolean.TRUE.equals(goods.getIsOnSale()) || product == null) {
                return ResponseUtil.fail(JxcOrderCode.QUOTE_STALE, "商品已下架或规格失效：" + cart.getGoodsName());
            }
            var quote = pricingService.resolveGoodsPrice(goods.getGoodsSn(), product.getPrice(), profile);
            int number = cart.getNumber() == null ? 0 : cart.getNumber();
            if (JxcCartOptions.isChili(goods.getGoodsSn())) chiliQuantity += number;
            BigDecimal lineAmount = pricingService.lineAmount(quote, number);
            goodsAmount = goodsAmount.add(lineAmount);
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("cartId", cart.getId());
            line.put("goodsId", goods.getId());
            line.put("productId", product.getId());
            line.put("goodsName", goods.getName());
            line.put("specifications", JxcCartOptions.withCutOption(product.getSpecifications(),
                    JxcCartOptions.allowsCut(goods.getGoodsSn(), goods.getCutEnabled())
                            ? JxcCartOptions.cutRequested(cart.getSpecifications()) : null));
            line.put("number", number);
            line.put("priceFen", toFen(quote.getUnitPrice()));
            line.put("listPriceFen", toFen(quote.getListPrice()));
            line.put("memberApplied", quote.isMemberApplied());
            line.put("amountFen", toFen(lineAmount));
            lines.add(line);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        String seasoningError = JxcCartOptions.seasoningError(chiliQuantity, goodsAmount.signum() > 0);
        if (seasoningError != null) return ResponseUtil.fail(JxcOrderCode.STATE_NOT_ALLOWED, seasoningError);
        data.put("mode", delivery ? "delivery" : "pickup");
        data.put("lines", lines);
        data.put("goodsTotalFen", toFen(goodsAmount));

        if (!delivery) {
            data.put("freightFen", 0);
            data.put("payableFen", toFen(goodsAmount));
            return ResponseUtil.ok(data);
        }

        // 配送：地址必须属于本人；报价只读展示（不新建）
        LitemallAddress address = addressId == null ? null : addressService.query(userId, addressId);
        if (address == null) {
            return ResponseUtil.badArgumentValue();
        }
        fillLocation(address);
        data.put("address", addressView(address));
        if (address.getLatitude() == null || address.getLongitude() == null) {
            data.put("needLocation", true);
            return ResponseUtil.ok(data);
        }
        JxcDeliveryQuote valid = findValidQuote(userId, address, carts, storeCode);
        if (valid == null) {
            data.put("freightFen", null);
            data.put("needQuote", true);
            return ResponseUtil.ok(data);
        }
        data.put("quoteId", valid.getId());
        data.put("freightFen", valid.getAmountFen());
        data.put("distanceMeters", valid.getDistanceMeters());
        data.put("quoteExpiresAt", toOffset(valid.getExpiresAt()));
        data.put("provider", valid.getProvider());
        data.put("payableFen", toFen(goodsAmount.add(BigDecimal.valueOf(valid.getAmountFen(), 2))));
        return ResponseUtil.ok(data);
    }

    private static boolean validStore(String code) {
        return JxcStores.ZHENGYUAN.equals(code) || JxcStores.HAIBIN.equals(code);
    }

    @PostMapping("/delivery/quote")
    public Object createQuote(@LoginUser Integer userId, @RequestBody String body) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }
        String requestedStore = org.linlinjava.litemall.core.util.JacksonUtil.parseString(body, "storeCode");
        String storeCode = requestedStore == null ? JxcStores.ZHENGYUAN : requestedStore;
        if (!validStore(storeCode)) return ResponseUtil.fail(401, "请选择有效门店");
        if (JxcStores.HAIBIN.equals(storeCode) && !stores.haibinPickupEnabled()) {
            return ResponseUtil.fail(401, "海滨便民菜市场店暂未开放线上接单");
        }
        Integer addressId = org.linlinjava.litemall.core.util.JacksonUtil.parseInteger(body, "addressId");
        List<Integer> cartIds = org.linlinjava.litemall.core.util.JacksonUtil.parseIntegerList(body, "cartIds");
        if (addressId == null) {
            return ResponseUtil.badArgument();
        }
        LitemallAddress address = addressService.query(userId, addressId);
        if (address == null) {
            return ResponseUtil.badArgumentValue();
        }
        fillLocation(address);
        List<LitemallCart> carts = loadCarts(userId, cartIds);
        if (carts.isEmpty()) {
            return ResponseUtil.fail(402, "购物车为空或包含无效商品");
        }
        try {
            JxcDeliveryQuote quote = quoteService.createQuote(userId, address, carts, storeCode);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("quoteId", quote.getId());
            data.put("freightFen", quote.getAmountFen());
            data.put("distanceMeters", quote.getDistanceMeters());
            data.put("quoteExpiresAt", toOffset(quote.getExpiresAt()));
            data.put("provider", quote.getProvider());
            data.put("addressFingerprint", quote.getAddressFingerprint());
            data.put("cartFingerprint", quote.getCartFingerprint());
            return ResponseUtil.ok(data);
        } catch (org.linlinjava.litemall.core.jxc.JxcSubmitException e) {
            return ResponseUtil.fail(e.getErrno(), e.getMessage());
        } catch (org.linlinjava.litemall.core.jxc.delivery.DeliveryGateway.DeliveryGatewayException e) {
            // 渠道不可达/拒单：真实能力未配置或服务范围外，拒绝报价
            return ResponseUtil.fail(JxcOrderCode.MOCK_DELIVERY_DISABLED, e.getMessage());
        } catch (IllegalStateException e) {
            if ("DELIVERY_UNAVAILABLE".equals(e.getMessage())) {
                return JxcOrderCode.mockDeliveryDisabled();
            }
            throw e;
        }
    }

    // ------------------------------------------------------------------ 内部

    @org.springframework.beans.factory.annotation.Value("${jxc.order.revised-flow:false}")
    private boolean revisedFlow;

    private JxcDeliveryQuote findValidQuote(Integer userId, LitemallAddress address, List<LitemallCart> carts, String storeCode) {
        String addressFp = JxcDeliveryQuoteService.addressFingerprint(userId, address, storeCode);
        String cartFp = JxcDeliveryQuoteService.cartFingerprint(carts);
        JxcDeliveryQuote quote = quoteMapper.selectLatestValid(userId);
        if (quote == null) {
            return null;
        }
        if (!"VALID".equals(quote.getStatus())
                || (revisedFlow && (!"MAP_BICYCLE".equals(quote.getProvider()) || quote.getDistanceMeters() == null))
                || LocalDateTime.now().isAfter(quote.getExpiresAt())
                || !addressFp.equals(quote.getAddressFingerprint())
                || !cartFp.equals(quote.getCartFingerprint())) {
            return null;
        }
        return quote;
    }

    private Map<String, Object> addressView(LitemallAddress address) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", address.getId());
        view.put("name", address.getName());
        view.put("tel", address.getTel());
        view.put("province", address.getProvince());
        view.put("city", address.getCity());
        view.put("county", address.getCounty());
        view.put("addressDetail", address.getAddressDetail());
        view.put("hasLocation", address.getLatitude() != null && address.getLongitude() != null);
        return view;
    }

    /** 合并 M1 地图选点坐标（存于地址扩展行）。 */
    private void fillLocation(LitemallAddress address) {
        var rows = jxcAddressMapper.selectLocationsByAddressIds(java.util.List.of(address.getId()));
        if (!rows.isEmpty()) {
            address.setLatitude(rows.get(0).getLatitude());
            address.setLongitude(rows.get(0).getLongitude());
        }
    }

    private List<LitemallCart> loadCarts(Integer userId, Integer[] cartIds) {
        return loadCarts(userId, cartIds == null ? null : java.util.Arrays.asList(cartIds));
    }

    private List<LitemallCart> loadCarts(Integer userId, List<Integer> cartIds) {
        List<LitemallCart> carts = new ArrayList<>();
        if (cartIds == null || cartIds.isEmpty()) {
            carts.addAll(cartService.queryByUidAndChecked(userId));
            return carts;
        }
        for (Integer id : cartIds) {
            LitemallCart cart = cartService.findById(userId, id);
            if (cart != null) {
                carts.add(cart);
            }
        }
        return carts;
    }

    private static int toFen(BigDecimal amount) {
        return amount.movePointRight(2).intValueExact();
    }

    private static String toOffset(LocalDateTime value) {
        return value.atOffset(ZoneId.of("Asia/Shanghai").getRules().getOffset(value)).format(OFFSET_ISO);
    }
}
