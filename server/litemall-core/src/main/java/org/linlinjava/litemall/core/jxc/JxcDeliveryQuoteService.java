package org.linlinjava.litemall.core.jxc;

import org.linlinjava.litemall.db.dao.JxcDeliveryQuoteMapper;
import org.linlinjava.litemall.db.domain.JxcDeliveryQuote;
import org.linlinjava.litemall.db.domain.LitemallAddress;
import org.linlinjava.litemall.db.domain.LitemallCart;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** 外送由店员手动安排。报价按门店运费生成，继续校验用户、地址、购物车和有效期。 */
@Service
public class JxcDeliveryQuoteService {

    private static final Logger logger = LoggerFactory.getLogger(JxcDeliveryQuoteService.class);

    public static final String STATUS_VALID = "VALID";
    public static final String STATUS_EXPIRED = "EXPIRED";
    public static final String STATUS_USED = "USED";
    /** 报价有效期（分钟）：运费时效短，过期必须重新取价。 */
    public static final int QUOTE_VALID_MINUTES = 10;

    @Autowired
    private JxcDeliveryQuoteMapper quoteMapper;
    @Autowired
    private JxcBicycleRoute bicycleRoute;
    @Autowired
    private JxcShopPolicy shopPolicy;
    @org.springframework.beans.factory.annotation.Value("${jxc.order.revised-flow:false}")
    private boolean revisedFlow;

    private Clock clock = Clock.systemDefaultZone();

    public void setClock(Clock clock) {
        this.clock = clock;
    }

    /** 创建报价；渠道不可用/不可达/拒单时抛异常，调用方转为接口错误。 */
    public JxcDeliveryQuote createQuote(Integer userId, LitemallAddress address, List<LitemallCart> carts, String storeCode) {
        String addressFp = addressFingerprint(userId, address, storeCode);
        String cartFp = cartFingerprint(carts);
        JxcBicycleRoute.Quote route = revisedFlow ? bicycleRoute.quote(address, storeCode) : null;
        if (route == null) bicycleRoute.requireUrbanDestination(address);
        int freightFen = route == null ? shopPolicy.getFreight().movePointRight(2).intValueExact()
                : route.freightFen();

        LocalDateTime now = LocalDateTime.now(clock);
        // 同指纹旧报价作废，避免同一内容多份 VALID 报价
        quoteMapper.expireValidByFingerprint(userId, addressFp, cartFp, now);

        JxcDeliveryQuote quote = new JxcDeliveryQuote();
        quote.setId("DQ" + UUID.randomUUID().toString().replace("-", "").substring(0, 24).toUpperCase());
        quote.setUserId(userId);
        quote.setAddressId(address.getId());
        quote.setAddressFingerprint(addressFp);
        quote.setCartFingerprint(cartFp);
        quote.setAmountFen(freightFen);
        if (route != null) quote.setDistanceMeters(route.distanceMeters());
        quote.setProvider(revisedFlow ? "MAP_BICYCLE" : "MANUAL");
        quote.setEnvironment("STORE");
        quote.setStatus(STATUS_VALID);
        quote.setExpiresAt(now.plusMinutes(QUOTE_VALID_MINUTES));
        quote.setCreatedAt(now);
        quote.setUpdatedAt(now);
        quoteMapper.insert(quote);
        logger.info("配送报价创建 userId=" + userId + " quoteId=" + quote.getId()
                + " amountFen=" + quote.getAmountFen());
        return quote;
    }

    /**
     * 提交/结算前校验报价（只读校验，无副作用）；失败抛 {@link JxcSubmitException}(9032)。
     * 返回校验通过的报价。
     */
    public JxcDeliveryQuote validateUsable(Integer userId, String quoteId,
                                           LitemallAddress address, List<LitemallCart> carts, String storeCode) {
        JxcDeliveryQuote quote = quoteId == null ? null : quoteMapper.findById(quoteId);
        if (quote == null) {
            throw new JxcSubmitException(JxcOrderCode.QUOTE_INVALID, "配送报价不存在，请重新获取");
        }
        if (!quote.getUserId().equals(userId)) {
            throw new JxcSubmitException(JxcOrderCode.QUOTE_INVALID, "配送报价不属于当前用户");
        }
        if (!STATUS_VALID.equals(quote.getStatus()) || (revisedFlow && !"MAP_BICYCLE".equals(quote.getProvider()))) {
            throw new JxcSubmitException(JxcOrderCode.QUOTE_INVALID, "配送报价已使用或已失效，请重新获取");
        }
        if (LocalDateTime.now(clock).isAfter(quote.getExpiresAt())) {
            throw new JxcSubmitException(JxcOrderCode.QUOTE_INVALID, "配送报价已过期，请重新获取");
        }
        if (!quote.getAddressId().equals(address.getId())
                || !quote.getAddressFingerprint().equals(addressFingerprint(userId, address, storeCode))) {
            throw new JxcSubmitException(JxcOrderCode.QUOTE_INVALID, "收货地址或门店已变化，请重新获取报价");
        }
        if (!quote.getCartFingerprint().equals(cartFingerprint(carts))) {
            throw new JxcSubmitException(JxcOrderCode.QUOTE_INVALID, "购物车内容已变化，请重新获取报价");
        }
        return quote;
    }

    /** 事务内重校验（FOR UPDATE）并转 USED；CAS 失败整体回滚。 */
    public JxcDeliveryQuote lockAndConsume(Integer userId, String quoteId,
                                           LitemallAddress address, List<LitemallCart> carts,
                                           LocalDateTime now, String storeCode) {
        JxcDeliveryQuote quote = quoteMapper.findByIdForUpdate(quoteId);
        if (quote == null || !STATUS_VALID.equals(quote.getStatus())
                || (revisedFlow && !"MAP_BICYCLE".equals(quote.getProvider()))
                || !quote.getUserId().equals(userId)
                || LocalDateTime.now(clock).isAfter(quote.getExpiresAt())
                || !quote.getAddressFingerprint().equals(addressFingerprint(userId, address, storeCode))
                || !quote.getCartFingerprint().equals(cartFingerprint(carts))) {
            throw new JxcSubmitException(JxcOrderCode.QUOTE_INVALID, "配送报价已失效，请重新获取");
        }
        if (quoteMapper.markUsed(quote.getId(), now) != 1) {
            throw new JxcSubmitException(JxcOrderCode.QUOTE_INVALID, "配送报价已被使用，请重新获取");
        }
        return quote;
    }

    // ------------------------------------------------------------------ 指纹

    /** 地址指纹：用户 + 地址关键字段 + 坐标；任一变化即拒绝旧报价。 */
    public static String addressFingerprint(Integer userId, LitemallAddress address) {
        return addressFingerprint(userId, address, JxcStores.ZHENGYUAN);
    }

    public static String addressFingerprint(Integer userId, LitemallAddress address, String storeCode) {
        String lat = address.getLatitude() == null ? "" : address.getLatitude().toPlainString();
        String lng = address.getLongitude() == null ? "" : address.getLongitude().toPlainString();
        return sha256("baodi-urban-v1|" + storeCode + "|" + userId + "|" + address.getId() + "|" + nz(address.getName()) + "|" + nz(address.getTel())
                + "|" + nz(address.getProvince()) + "|" + nz(address.getCity()) + "|" + nz(address.getCounty())
                + "|" + nz(address.getAreaCode()) + "|" + nz(address.getAddressDetail()) + "|" + lat + "|" + lng);
    }

    /** 购物车指纹：skuId:number 升序；商品或数量变化即拒绝旧报价。 */
    public static String cartFingerprint(List<LitemallCart> carts) {
        return carts.stream()
                .sorted(Comparator.comparing(LitemallCart::getProductId))
                .map(c -> c.getProductId() + ":" + c.getNumber())
                .reduce((a, b) -> a + "|" + b)
                .map(JxcDeliveryQuoteService::sha256)
                .orElse(sha256("empty"));
    }

    private static String nz(String v) {
        return v == null ? "" : v;
    }

    static String sha256(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
