package org.linlinjava.litemall.core.jxc;

import org.apache.commons.lang3.StringUtils;
import org.linlinjava.litemall.core.util.JacksonUtil;
import org.linlinjava.litemall.core.util.ResponseUtil;
import org.linlinjava.litemall.db.dao.JxcOrderMapper;
import org.linlinjava.litemall.db.domain.JxcGoodsSaleRow;
import org.linlinjava.litemall.db.domain.JxcOrderSubmitRow;
import org.linlinjava.litemall.db.domain.JxcSkuSaleRow;
import org.linlinjava.litemall.db.domain.JxcDeliveryQuote;
import org.linlinjava.litemall.db.domain.LitemallAddress;
import org.linlinjava.litemall.db.domain.LitemallCart;
import org.linlinjava.litemall.db.domain.LitemallOrder;
import org.linlinjava.litemall.db.domain.LitemallOrderGoods;
import org.linlinjava.litemall.db.service.LitemallAddressService;
import org.linlinjava.litemall.db.service.LitemallCartService;
import org.linlinjava.litemall.db.service.LitemallOrderService;
import org.linlinjava.litemall.db.service.LitemallOrderGoodsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import jakarta.annotation.Resource;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 下单提交：服务端重算价格、占用库存、写价格快照、按 submitKey 幂等。
 *
 * 关键约束（补充契约 §订单；R01～R03、R08、R09 修复后口径）：
 * 1. 价格只认服务端：调用 {@link JxcPricingService} 按当前商品价与当前会员资格重算，
 *    客户端提交的金额一律忽略；会员价仍走统一计价服务；
 * 2. 同一用户 + 同一 submitKey 只产生一张单。身份与请求格式校验完成后**先**按用户和
 *    submitKey 识别已有请求，再执行创建新单所需的营业、地址、购物车与报价校验——
 *    已成功订单的原键重放即使遇到关店、地址删改、购物车清空、报价已消费或过期，
 *    仍恢复原订单，不扣库存、不消费报价；显式请求字段（mode/addressId/message/
 *    contactPhone/cartIds）变化的同键请求按契约返回 9020；
 * 3. 指纹 v2 含联系电话；历史幂等记录用旧格式指纹写入，恢复时按旧格式回退比对，
 *    旧记录在显式字段逐字一致时仍可恢复（旧指纹不含电话，电话变化对旧记录不可辨别）；
 * 4. R09：成交所用的商品归属、上下架、规格、价格、库存一律以取得相应行锁后的
 *    当前读为准。锁顺序 goods → SKU（各自按 id 升序），与后台编辑 guard → goods → SKU
 *    协议兼容（下单不取 guard，不会与编辑形成环）；
 * 5. 库存按锁后数量条件扣减，不足抛异常整体回滚（9024），不超卖、无半成品单；
 * 6. 订单与订单商品都留 price_type / list_price 快照，会员与商品后续变化不影响历史单。
 */
@Service
public class JxcOrderSubmitService {

    private static final Logger logger = LoggerFactory.getLogger(JxcOrderSubmitService.class);

    public static final String MODE_PICKUP = "pickup";
    public static final String MODE_DELIVERY = "delivery";

    @Resource
    private JxcStores stores;

    @Autowired
    private JxcOrderMapper orderMapper;
    @Autowired
    private org.linlinjava.litemall.db.service.LitemallGoodsProductService productService;
    @Autowired
    private JxcPricingService pricingService;
    @Autowired
    private JxcMemberService memberService;
    @Autowired
    private JxcShopPolicy shopPolicy;
    @Autowired
    private LitemallCartService cartService;
    @Autowired
    private LitemallAddressService addressService;
    @Autowired
    private LitemallOrderService orderService;
    @Autowired
    private LitemallOrderGoodsService orderGoodsService;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @Autowired
    private JxcDeliveryQuoteService quoteService;
    @Autowired
    private org.linlinjava.litemall.db.dao.JxcAddressMapper jxcAddressMapper;

    private Clock clock = Clock.systemDefaultZone();

    /** 测试注入固定时钟，避免用例依赖真实营业时间。 */
    public void setClock(Clock clock) {
        this.clock = clock;
    }

    /**
     * 测试专用（R09 确定性并发）：全部商品/SKU 行锁取得后调用一次并自动清空。
     * 用例借它在"下单已持锁"的确定时刻插入后台改价/下架竞争方。
     */
    private volatile Runnable postLockHook;

    public void setPostLockHookForTest(Runnable hook) {
        this.postLockHook = hook;
    }

    /**
     * 下单提交入口。
     *
     * 事务边界用 TransactionTemplate 显式控制（R01～R03 修复切片）：
     * - 幂等认领（唯一键 INSERT）前置到写单之前，同键并发在这里串行化；
     * - 认领之后的任何业务失败都抛 {@link JxcSubmitException}，整体回滚（含认领行），
     *   在事务外统一转换为接口错误码——事务内 return 错误对象不会回滚，是 R02 的根因；
     * - R08：身份/格式校验后先探测同键已有请求并尝试恢复，营业/地址/报价校验只拦新单。
     */
    public Object submit(Integer userId, String body) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }
        if (StringUtils.isBlank(body)) {
            return ResponseUtil.badArgument();
        }

        String submitKey = JacksonUtil.parseString(body, "submitKey");
        if (StringUtils.isBlank(submitKey)) {
            return ResponseUtil.badArgumentValue();
        }
        String mode = JacksonUtil.parseString(body, "mode");
        if (!MODE_DELIVERY.equals(mode)) {
            mode = MODE_PICKUP;
        }
        String requestedStore = JacksonUtil.parseString(body, "storeCode");
        String storeCode = requestedStore == null ? JxcStores.ZHENGYUAN : requestedStore;
        if (!JxcStores.ZHENGYUAN.equals(storeCode) && !JxcStores.HAIBIN.equals(storeCode)) {
            return ResponseUtil.fail(401, "请选择有效门店");
        }
        Integer addressId = JacksonUtil.parseInteger(body, "addressId");
        String message = JacksonUtil.parseString(body, "message");
        String contactPhone = JacksonUtil.parseString(body, "contactPhone");
        String quoteId = JacksonUtil.parseString(body, "quoteId");
        List<Integer> cartIds = JacksonUtil.parseIntegerList(body, "cartIds");

        // 重复 cartId 是客户端误用，属于请求格式校验，直接拒绝且不落任何数据（R02）
        if (cartIds != null && cartIds.size() > 1 && new HashSet<>(cartIds).size() < cartIds.size()) {
            return ResponseUtil.badArgumentValue();
        }

        // 1. R08：先按用户 + submitKey 识别已有请求。已成功的原键重放直接恢复原单，
        //    不再经过关店、地址、购物车、报价等创建新单校验（购物车已清空属预期，
        //    恢复判断只依赖显式请求字段与成交快照，不依赖当前购物车内容）。
        JxcOrderSubmitRow priorClaim = orderMapper.selectSubmit(userId, submitKey);
        if (priorClaim != null) {
            if (matchesExistingClaim(priorClaim, userId, mode, storeCode, addressId, message, contactPhone, cartIds)) {
                return recoverOriginalOrder(priorClaim);
            }
            return JxcOrderCode.submitKeyConflict();
        }

        if (JxcStores.HAIBIN.equals(storeCode) && !stores.haibinPickupEnabled()) {
            return ResponseUtil.fail(401, "海滨便民菜市场店暂未开放线上接单");
        }

        // 2. 营业时间（只拦新单；无副作用校验，失败无需回滚）
        if (!shopPolicy.isOpen(clock)) {
            return JxcOrderCode.stateNotAllowed("当前不在营业时间（" + shopPolicy.getHours() + "），暂不接单");
        }

        // 3. 地址与电话：配送必须有地址；自取可用 contactPhone
        LitemallAddress address = null;
        if (addressId != null && addressId > 0) {
            address = addressService.query(userId, addressId);
            if (address == null) {
                return ResponseUtil.badArgumentValue();
            }
            fillLocation(address);
        }
        if (MODE_DELIVERY.equals(mode) && address == null) {
            return ResponseUtil.badArgument();
        }
        String mobile = StringUtils.isNotBlank(contactPhone) ? contactPhone.trim()
                : (address == null ? null : address.getTel());
        if (StringUtils.isBlank(mobile)) {
            return ResponseUtil.badArgument();
        }

        // 4. R04：配送必须有有效报价 —— 校验放在幂等认领之前，
        //    无有效报价时不写订单、不扣库存、不清购物车、不留幂等占位（零写入副作用）。
        //    校验只读（不转 USED）；事务内 lockAndConsume 重新 FOR UPDATE 校验并 CAS 转 USED。
        List<LitemallCart> preCarts = null;
        JxcDeliveryQuote usableQuote = null;
        if (MODE_DELIVERY.equals(mode)) {
            preCarts = loadCarts(userId, cartIds);
            if (preCarts.isEmpty()) {
                return ResponseUtil.fail(402, "购物车为空或包含无效商品");
            }
            if (StringUtils.isBlank(quoteId)) {
                return JxcOrderCode.quoteInvalid("缺少配送报价，请先获取报价");
            }
            try {
                usableQuote = quoteService.validateUsable(userId, quoteId, address, preCarts, storeCode);
            } catch (JxcSubmitException e) {
                // 只读校验失败：无副作用直接转接口错误（事务外）
                return ResponseUtil.fail(e.getErrno(), e.getMessage());
            }
        }

        final String finalMode = mode;
        final Integer finalAddressId = addressId;
        final LitemallAddress finalAddress = address;
        final String finalMobile = mobile;
        final JxcDeliveryQuote finalQuote = usableQuote;
        try {
            return transactionTemplate.execute(
                    tx -> doSubmit(userId, submitKey, finalMode, storeCode, finalAddressId, finalAddress, finalMobile,
                            contactPhone, message, cartIds, finalQuote));
        } catch (JxcSubmitException e) {
            // 事务已整体回滚（含幂等认领），这里转为接口错误
            return ResponseUtil.fail(e.getErrno(), e.getMessage());
        }
    }

    /**
     * R08：判断重试请求是否与已存在的幂等记录匹配（显式字段逐字一致）。
     *
     * 可辨别性口径（写进复验报告）：
     * - 能从重试请求辨别的差异：mode、addressId、message、contactPhone、cartIds 列表。
     *   v2 指纹覆盖这些字段，任何不同都不匹配（返回 9020）；
     * - 不能从重试请求辨别的差异：同一 cartId 的数量变化、未传 cartIds 时勾选集合的
     *   成员变化（数量/勾选在服务端购物车行里，请求只带 ID 或 all-checked）。这类内容
     *   以**服务端成交快照**（订单行）为准；订单成功后对应购物车行已清，重试时能加载到
     *   的购物车都是成功之后新建的，不参与恢复判断，因此恢复原单而非误报 9020；
     * - 历史幂等记录（R08 修复前写入）的 request_hash 是旧格式（不含电话）：先按 v2 比，
     *   不命中再按旧格式比，逐字一致即恢复；旧记录对电话变化天然不可辨别，属已知边界。
     */
    private boolean matchesExistingClaim(JxcOrderSubmitRow prior, Integer userId, String mode,
                                         String storeCode, Integer addressId, String message, String contactPhone,
                                         List<Integer> cartIds) {
        if (prior.getRequestHash() == null || !storeCode.equals(JxcStores.orderStore(prior))) {
            return false;
        }
        String explicitHash = fingerprint(userId, mode, addressId, message, contactPhone, cartIds);
        if (prior.getRequestHash().equals(explicitHash)) {
            return true;
        }
        // 历史记录兼容：R08 修复前的行按旧格式指纹写入，按旧格式回退比对
        String legacyHash = legacyRequestHash(userId, mode, addressId, message, cartIds);
        return prior.getRequestHash().equals(legacyHash);
    }

    /** R08：按已存在的幂等记录返回原订单摘要（不校验营业/地址/购物车/报价，零副作用）。 */
    private Object recoverOriginalOrder(JxcOrderSubmitRow prior) {
        if (prior.getOrderId() == null || prior.getOrderId() == 0) {
            // 认领与写单同事务，可见的已提交行不会是 0；防御性拒绝，避免把半截单当成功返回
            return JxcOrderCode.submitKeyConflict();
        }
        return ResponseUtil.ok(summary(prior.getOrderId(), prior.getOrderSn(),
                deadlineText(orderMapper.selectPayDeadline(prior.getOrderId()))));
    }

    /** 事务内执行体：认领 → 锁商品/SKU → 校验计价 → 消费报价 → 写单 → 扣库 → 清车 → 回填认领行。 */
    private Object doSubmit(Integer userId, String submitKey, String mode, String storeCode, Integer addressId,
                            LitemallAddress address, String mobile, String contactPhone,
                            String message, List<Integer> cartIds, JxcDeliveryQuote deliveryQuote) {
        // 5. 幂等认领前置：先占唯一键再写单；并发同键请求在这里被唯一索引串行化（R01）。
        //    order_id/order_sn 先以占位值插入，写单成功后同事务回填，提交后对外原子可见。
        String explicitHash = fingerprint(userId, mode, addressId, message, contactPhone, cartIds);
        JxcOrderSubmitRow claim = new JxcOrderSubmitRow();
        claim.setUserId(userId);
        claim.setSubmitKey(submitKey);
        claim.setRequestHash(explicitHash);
        claim.setOrderId(0);
        claim.setOrderSn("");
        claim.setMode(mode);
        claim.setStoreCode(storeCode);
        claim.setAddTime(LocalDateTime.now(clock));
        try {
            orderMapper.insertSubmit(claim);
        } catch (DuplicateKeyException e) {
            // 认领方事务已结束（提交或回滚）。用当前读回查，普通一致性读受本事务
            // 快照影响可能看不到刚提交的行（R01 复现时"输家误报 9020"的根因）。
            JxcOrderSubmitRow existing = orderMapper.selectSubmitForUpdate(userId, submitKey);
            if (existing != null && matchesExistingClaim(existing, userId, mode, storeCode, addressId,
                    message, contactPhone, cartIds)) {
                return recoverOriginalOrder(existing);
            }
            return JxcOrderCode.submitKeyConflict();
        }

        try {
            // 6. 购物车行（只取本人物品；他人 cartId 查不到，整体按空购物车拒绝，R03）
            List<LitemallCart> carts = loadCarts(userId, cartIds);
            if (carts.isEmpty()) {
                throw new JxcSubmitException(402, "购物车为空或包含无效商品");
            }

            // 7. R09：先按 goodsId 升序锁商品行，再按 skuId 升序锁 SKU 行；
            //    成交所用的归属、上下架、规格、价格、库存一律取锁后的当前读，
            //    不使用锁前的一致性读（等待期间后台改价/下架必须可见）。
            carts.sort(Comparator.comparing(LitemallCart::getProductId));
            Map<Integer, JxcGoodsSaleRow> goodsRows = new LinkedHashMap<>();
            Map<Integer, JxcSkuSaleRow> skuRows = new LinkedHashMap<>();
            List<Integer> goodsIds = carts.stream().map(LitemallCart::getGoodsId)
                    .distinct().sorted().toList();
            for (Integer goodsId : goodsIds) {
                JxcGoodsSaleRow goods = orderMapper.lockGoodsForSale(goodsId);
                if (goods == null || Boolean.TRUE.equals(goods.getDeleted())
                        || !Boolean.TRUE.equals(goods.getIsOnSale())) {
                    throw new JxcSubmitException(JxcOrderCode.QUOTE_STALE,
                            "商品已下架：" + firstCartName(carts, goodsId));
                }
                goodsRows.put(goodsId, goods);
            }
            List<Integer> skuIds = carts.stream().map(LitemallCart::getProductId)
                    .distinct().sorted().toList();
            for (Integer skuId : skuIds) {
                JxcSkuSaleRow sku = orderMapper.lockSkuForSale(skuId);
                if (sku == null || Boolean.TRUE.equals(sku.getDeleted())) {
                    throw new JxcSubmitException(JxcOrderCode.QUOTE_STALE,
                            "规格已不存在：" + firstCartName(carts, ownerGoodsId(carts, skuId)));
                }
                Integer declaredGoodsId = ownerGoodsId(carts, skuId);
                if (declaredGoodsId == null || !declaredGoodsId.equals(sku.getGoodsId())) {
                    // 归属不符：购物车行指向的 goodsId 与 SKU 当前归属不一致，按失效拒绝
                    throw new JxcSubmitException(JxcOrderCode.QUOTE_STALE,
                            "规格已不存在：" + firstCartName(carts, declaredGoodsId));
                }
                skuRows.put(skuId, sku);
            }

            // R09 确定性并发测试钩子：锁全部取得后触发一次（一次性，自动清空）
            Runnable hook = postLockHook;
            postLockHook = null;
            if (hook != null) {
                hook.run();
            }

            MemberProfile profile = memberService.currentProfile(userId, clock);
            List<PreparedLine> lines = new ArrayList<>(carts.size());
            Map<Integer, Integer> qtyByProduct = new LinkedHashMap<>();
            Map<Integer, PriceQuote> quoteByProduct = new HashMap<>();
            BigDecimal goodsAmount = BigDecimal.ZERO;
            BigDecimal listAmount = BigDecimal.ZERO;
            boolean anyMember = false;
            int chiliQuantity = 0;

            for (LitemallCart cart : carts) {
                JxcSkuSaleRow sku = skuRows.get(cart.getProductId());
                JxcGoodsSaleRow goods = goodsRows.get(cart.getGoodsId());
                PriceQuote quote = quoteByProduct.computeIfAbsent(cart.getProductId(),
                        pid -> pricingService.resolveGoodsPrice(goods.getGoodsSn(), sku.getPrice(), profile));
                int number = cart.getNumber() == null ? 0 : cart.getNumber();
                if (JxcCartOptions.isChili(goods.getGoodsSn())) chiliQuantity += number;
                qtyByProduct.merge(cart.getProductId(), number, Integer::sum);
                BigDecimal lineAmount = pricingService.lineAmount(quote, number);
                goodsAmount = goodsAmount.add(lineAmount);
                listAmount = listAmount.add(quote.getListPrice().multiply(BigDecimal.valueOf(number)));
                anyMember = anyMember || quote.isMemberApplied();
                lines.add(new PreparedLine(cart, goodsRows.get(cart.getGoodsId()), sku, quote,
                        number, lineAmount));
            }

            String seasoningError = JxcCartOptions.seasoningError(chiliQuantity, goodsAmount.signum() > 0);
            if (seasoningError != null) throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, seasoningError);

            // 库存预检：以锁后数量为准，按合并后的总量判断（同一 SKU 多行合并）
            for (Map.Entry<Integer, Integer> en : qtyByProduct.entrySet()) {
                Integer stock = skuRows.get(en.getKey()).getNumber();
                if (stock == null || stock < en.getValue()) {
                    throw new JxcSubmitException(JxcOrderCode.NO_STOCK,
                            "库存不足：" + goodsRows.get(ownerGoodsId(carts, en.getKey())).getName());
                }
            }

            BigDecimal freight;
            if (MODE_DELIVERY.equals(mode)) {
                // R04：事务内 FOR UPDATE 重校验并 CAS 转 USED；失败抛异常整体回滚（含幂等认领）。
                // 运费快照 = 报价金额（整数分转 BigDecimal），不再使用政策固定运费。
                JxcDeliveryQuote consumed = quoteService.lockAndConsume(userId, deliveryQuote.getId(),
                        address, carts, LocalDateTime.now(clock), storeCode);
                freight = BigDecimal.valueOf(consumed.getAmountFen(), 2);
            } else {
                freight = BigDecimal.ZERO;
            }
            BigDecimal total = pricingService.totalWithFreight(goodsAmount, freight);
            String priceType = anyMember ? JxcPricingService.TYPE_MEMBER_88 : JxcPricingService.TYPE_NORMAL;

            // 8. 写订单
            LitemallOrder order = new LitemallOrder();
            order.setUserId(userId);
            order.setOrderSn(orderService.generateOrderSn(userId));
            order.setOrderStatus((short) 101);
            order.setConsignee(address == null ? "到店自取" : address.getName());
            order.setMobile(mobile);
            order.setMessage(message == null ? "" : message);
            order.setAddress(address == null ? "到店自取"
                    : address.getProvince() + address.getCity() + address.getCounty() + " " + address.getAddressDetail());
            order.setGoodsPrice(goodsAmount);
            order.setFreightPrice(freight);
            order.setCouponPrice(BigDecimal.ZERO);
            order.setIntegralPrice(BigDecimal.ZERO);
            order.setGrouponPrice(BigDecimal.ZERO);
            order.setOrderPrice(total);
            order.setActualPrice(total);
            orderService.add(order);
            Integer orderId = order.getId();

            // O2：按下单当时的未付款有效期固化截止时间；之后改门店配置只影响之后新建的订单
            LocalDateTime payDeadline = LocalDateTime.now(clock)
                    .plusMinutes(shopPolicy.operating().payMinutes());
            orderMapper.updatePayDeadline(orderId, payDeadline);

            BigDecimal memberDiscount = listAmount.subtract(goodsAmount);
            orderMapper.updateOrderSnapshot(orderId, priceType, listAmount, memberDiscount);

            // 9. 写订单商品快照（商品名/编号/图片/SKU 规格均取锁后行）
            for (PreparedLine line : lines) {
                LitemallOrderGoods orderGoods = new LitemallOrderGoods();
                orderGoods.setOrderId(orderId);
                orderGoods.setGoodsId(line.goods.getId());
                orderGoods.setGoodsSn(line.goods.getGoodsSn());
                orderGoods.setProductId(line.sku.getId());
                orderGoods.setGoodsName(line.goods.getName());
                orderGoods.setPicUrl(StringUtils.isBlank(line.sku.getUrl())
                        ? line.goods.getPicUrl() : line.sku.getUrl());
                orderGoods.setPrice(line.quote.getUnitPrice());
                orderGoods.setNumber((short) line.number);
                orderGoods.setSpecifications(JxcCartOptions.allowsCut(line.goods.getGoodsSn(), line.goods.getCutEnabled())
                        ? line.cart.getSpecifications()
                        : JxcCartOptions.withoutCutOption(line.cart.getSpecifications()));
                orderGoods.setAddTime(LocalDateTime.now(clock));
                orderGoodsService.add(orderGoods);
                orderMapper.updateOrderGoodsSnapshot(orderGoods.getId(), priceType, line.quote.getListPrice());
            }

            // 10. 占用库存（同一 SKU 一次扣总数量；扣不动抛异常整体回滚）
            for (Map.Entry<Integer, Integer> en : qtyByProduct.entrySet()) {
                if (productService.reduceStock(en.getKey(), (short) en.getValue().intValue()) == 0) {
                    throw new JxcSubmitException(JxcOrderCode.NO_STOCK,
                            "库存不足：" + goodsRows.get(ownerGoodsId(carts, en.getKey())).getName());
                }
            }

            // 11. 清购物车
            for (LitemallCart cart : carts) {
                cartService.deleteById(cart.getId());
            }

            // 12. 认领行回填订单信息（与写单同事务，提交后并发方回查即可见）
            orderMapper.updateSubmitOrder(claim.getId(), orderId, order.getOrderSn());

            logger.info("订单提交成功 userId=" + userId + " orderSn=" + order.getOrderSn()
                    + " priceType=" + priceType + " total=" + total);
            return ResponseUtil.ok(summary(orderId, order.getOrderSn(), deadlineText(payDeadline)));
        } catch (JxcSubmitException e) {
            throw e; // 保持类型向上，由模板回滚、submit 入口转换为错误码
        } catch (RuntimeException e) {
            logger.error("订单提交异常 userId=" + userId, e);
            throw new JxcSubmitException(500, "下单失败，请稍后重试");
        }
    }

    // ------------------------------------------------------------------ 内部

    private static String firstCartName(List<LitemallCart> carts, Integer goodsId) {
        for (LitemallCart cart : carts) {
            if (cart.getGoodsId().equals(goodsId)) {
                return cart.getGoodsName();
            }
        }
        return String.valueOf(goodsId);
    }

    private static Integer ownerGoodsId(List<LitemallCart> carts, Integer productId) {
        for (LitemallCart cart : carts) {
            if (cart.getProductId().equals(productId)) {
                return cart.getGoodsId();
            }
        }
        return null;
    }

    /** 合并 M1 地图选点坐标（存于地址扩展行）到域对象，供配送报价与坐标校验使用。 */
    private void fillLocation(LitemallAddress address) {
        var rows = jxcAddressMapper.selectLocationsByAddressIds(java.util.List.of(address.getId()));
        if (!rows.isEmpty()) {
            address.setLatitude(rows.get(0).getLatitude());
            address.setLongitude(rows.get(0).getLongitude());
        }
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

    /**
     * 请求指纹 v2：同键必须同显式内容，否则视为客户端误用（9020）。
     * 相比旧格式补充 contactPhone——它决定订单联系电话与取货联系对象，属于影响履约的字段。
     * 注意：购物车数量与勾选集合不在请求里，无法纳入指纹，以服务端成交快照为准（见 resolveExisting）。
     */
    private String fingerprint(Integer userId, String mode, Integer addressId, String message,
                               String contactPhone, List<Integer> cartIds) {
        StringBuilder sb = new StringBuilder("v2|");
        sb.append(userId).append('|').append(mode).append('|')
                .append(addressId == null ? 0 : addressId).append('|')
                .append(message == null ? "" : message).append('|')
                .append(contactPhone == null ? "" : contactPhone.trim()).append('|');
        appendCartIds(sb, cartIds);
        return sha256(sb.toString());
    }

    /**
     * R08 修复前的历史指纹格式（保留用于兼容既有幂等记录的恢复比对，新请求不再使用）。
     * 历史记录按此格式写入 request_hash；显式字段逐字一致时仍可恢复原单。
     */
    public static String legacyRequestHash(Integer userId, String mode, Integer addressId,
                                           String message, List<Integer> cartIds) {
        StringBuilder sb = new StringBuilder();
        sb.append(userId).append('|').append(mode).append('|')
                .append(addressId == null ? 0 : addressId).append('|')
                .append(message == null ? "" : message).append('|');
        appendCartIds(sb, cartIds);
        return sha256(sb.toString());
    }

    private static void appendCartIds(StringBuilder sb, List<Integer> cartIds) {
        if (cartIds == null || cartIds.isEmpty()) {
            sb.append("all-checked");
        } else {
            cartIds.stream().sorted().forEach(id -> sb.append(id).append(','));
        }
    }

    private static String sha256(String text) {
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

    /** ISO8601 带时区（契约：到期日按 Asia/Shanghai）；未固化返回 null。 */
    private static String deadlineText(LocalDateTime deadline) {
        if (deadline == null) {
            return null;
        }
        return deadline.atOffset(ZoneId.of("Asia/Shanghai").getRules().getOffset(deadline))
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }

    private Map<String, Object> summary(Integer orderId, String orderSn, String payExpiresAt) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("orderId", orderId);
        data.put("orderSn", orderSn);
        if (payExpiresAt != null) {
            data.put("payExpiresAt", payExpiresAt);
        }
        return data;
    }

    /** 已校验并算好价的一行；goods/sku 为锁后当前读行。 */
    private static class PreparedLine {
        private final LitemallCart cart;
        private final JxcGoodsSaleRow goods;
        private final JxcSkuSaleRow sku;
        private final PriceQuote quote;
        private final int number;
        private final BigDecimal amount;

        private PreparedLine(LitemallCart cart, JxcGoodsSaleRow goods, JxcSkuSaleRow sku,
                             PriceQuote quote, int number, BigDecimal amount) {
            this.cart = cart;
            this.goods = goods;
            this.sku = sku;
            this.quote = quote;
            this.number = number;
            this.amount = amount;
        }
    }
}
