package org.linlinjava.litemall.wx.jxc;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.core.jxc.JxcOrderCancelService;
import org.linlinjava.litemall.core.jxc.JxcPayService;
import org.linlinjava.litemall.core.jxc.JxcRefundService;
import org.linlinjava.litemall.core.jxc.pay.WxPayGateway;
import org.linlinjava.litemall.db.domain.OrderVo;
import org.linlinjava.litemall.db.service.LitemallOrderService;
import org.linlinjava.litemall.wx.Application;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@SpringBootTest(classes = Application.class, properties = {
        "spring.profiles.active=db,core,wx",
        "spring.datasource.druid.url=jdbc:mysql://127.0.0.1:13306/litemall?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false",
        "spring.datasource.druid.username=litemall",
        "spring.datasource.druid.password=litemall123456",
        "jxc.pay.mock-enabled=false",
        "jxc.refund.mock-enabled=false",
        "jxc.pay.expiry-worker=false"
})
class JxcWechatFundsIntegrationTest {
    @Autowired private JxcPayService payments;
    @Autowired private JxcRefundService refunds;
    @Autowired private JxcOrderCancelService cancellations;
    @Autowired private JdbcTemplate sql;
    @Autowired private LitemallOrderService orders;
    @Autowired private Environment environment;
    @MockitoBean private WxPayGateway gateway;

    private final String fixture = "it-wx-" + UUID.randomUUID().toString().substring(0, 12);
    private int user;
    private int order;
    private int product;
    private LocalDateTime paidAt;

    @BeforeEach
    void prepare() {
        assertTrue(environment.getRequiredProperty("spring.datasource.druid.url").startsWith("jdbc:mysql://127.0.0.1:13306/"));
        paidAt = LocalDateTime.now(ZoneId.of("Asia/Shanghai")).withNano(0);
        sql.update("insert into litemall_user (username, weixin_openid, add_time, update_time, deleted) values (?, ?, now(), now(), 0)",
                fixture, fixture);
        user = sql.queryForObject("select id from litemall_user where username = ?", Integer.class, fixture);
        sql.update("""
                insert into litemall_order (user_id, order_sn, order_status, consignee, mobile, address,
                     goods_price, freight_price, coupon_price, integral_price, groupon_price, order_price,
                     actual_price, add_time, update_time, pay_deadline, deleted)
                values (?, ?, 101, '测试', '00000000000', '', 12.50, 0, 0, 0, 0, 12.50, 12.50, now(), now(), ?, 0)
                """, user, fixture, paidAt.plusMinutes(15));
        order = sql.queryForObject("select id from litemall_order where order_sn = ?", Integer.class, fixture);
    }

    @AfterEach
    void cleanUp() {
        if (product != 0) sql.update("delete from litemall_goods_product where id = ?", product);
        if (order != 0) {
            sql.update("delete from litemall_order_goods where order_id = ?", order);
            sql.update("delete from jxc_refund_record where order_id = ?", order);
            sql.update("delete from jxc_outbox_task where order_id = ?", order);
            sql.update("delete from jxc_payment where order_id = ?", order);
            sql.update("delete from litemall_order where id = ?", order);
        }
        if (user != 0) sql.update("delete from litemall_user where id = ?", user);
    }

    @Test
    void prepayReusesTradeAndOnlyVerifiedFundsCanSettle() throws Exception {
        String trade = intent();
        assertEquals(trade, intent());
        assertEquals(1, sql.queryForObject("select count(*) from jxc_payment where order_id = ?", Integer.class, order));
        assertEquals(9030, ((Map<?, ?>) payments.confirmMock(user, trade, "mock")).get("errno"));
        when(gateway.owns(any(WxPayGateway.Payment.class))).thenReturn(true);
        assertThrows(IllegalArgumentException.class, () -> payments.acceptWechatReceipt(receipt(trade, 1)));
        assertEquals(101, status());
        payments.acceptWechatReceipt(receipt(trade, 1250));
        payments.acceptWechatReceipt(receipt(trade, 1250));
        assertEquals(201, status());
        assertEquals(1250, sql.queryForObject("select paid_fen from jxc_payment where pay_sn = ?", Integer.class, trade));

        // 店主直接发起部分退款。只有确认退款回执后才结算成功。
        Map<?, ?> response = (Map<?, ?>) cancellations.adminRefund(order, true, 300, false,
                "admin:fixture", fixture, "订单未制作，核对后退款");
        assertEquals(0, response.get("errno"));
        assertEquals(202, status());
        String refundNo = sql.queryForObject("select out_refund_no from jxc_refund_record where order_id = ?",
                String.class, order);
        verify(gateway).requestRefund(fixture, refundNo, 1250, 300, "订单未制作，核对后退款");
        when(gateway.owns(any(WxPayGateway.Refund.class))).thenReturn(true);
        var bad = new WxPayGateway.Refund("m", trade, fixture, refundNo, "r1", "SUCCESS", 1250, 301);
        assertThrows(IllegalArgumentException.class, () -> refunds.acceptWechatReceipt(bad));
        assertEquals(202, status());
        var good = new WxPayGateway.Refund("m", trade, fixture, refundNo, "r1", "SUCCESS", 1250, 300);
        refunds.acceptWechatReceipt(good);
        refunds.acceptWechatReceipt(good);
        assertEquals(203, status());
        assertEquals(300, sql.queryForObject("select refunded_fen from jxc_payment where pay_sn = ?", Integer.class, trade));
    }

    @Test
    void closedOrderWithLateFundsRecordsDurableRefundWithoutReopening() throws Exception {
        String trade = intent();
        sql.update("update litemall_order set order_status = 103 where id = ?", order);
        sql.update("update jxc_payment set status = 'CLOSED' where pay_sn = ?", trade);
        when(gateway.owns(any(WxPayGateway.Payment.class))).thenReturn(true);
        payments.acceptWechatReceipt(receipt(trade, 1250));
        payments.acceptWechatReceipt(receipt(trade, 1250));
        assertEquals(103, status());
        assertEquals(1, sql.queryForObject("""
                select count(*) from jxc_refund_record
                where order_id = ? and purpose = 'LATE_PAYMENT' and status = 'PENDING' and amount_fen = 1250
                """, Integer.class, order));
    }

    @Test
    void expiryKeepsInventoryUntilWechatResultIsKnownAndPreservesHistoricalOrders() throws Exception {
        String trade = intent();
        prepareOrderGoods();
        sql.update("update litemall_order set pay_deadline = null where id = ?", order);
        payments.closeExpiredOrders();
        assertEquals(101, status());
        assertEquals(5, stock());
        verify(gateway, never()).queryPayment(trade);

        sql.update("update litemall_order set pay_deadline = ? where id = ?", paidAt.minusMinutes(1), order);
        when(gateway.queryPayment(trade)).thenThrow(new IllegalStateException("simulated timeout"))
                .thenReturn(receipt(trade, 1250));
        payments.closeExpiredOrders();
        assertEquals(101, status());
        assertEquals(5, stock());

        // The successful WeChat receipt predates the stored deadline.
        sql.update("update litemall_order set pay_deadline = ? where id = ?", paidAt.plusMinutes(1), order);
        when(gateway.owns(any(WxPayGateway.Payment.class))).thenReturn(true);
        payments.closeExpiredOrders(java.time.Clock.fixed(
                paidAt.plusMinutes(2).atZone(ZoneId.of("Asia/Shanghai")).toInstant(), ZoneId.of("Asia/Shanghai")));
        assertEquals(201, status());
        assertEquals(5, stock());
    }

    @Test
    void expiryRollsBackAllStockAndCanRetryAfterMissingProductIsResolved() {
        prepareOrderGoods();
        sql.update("insert into litemall_order_goods (order_id, product_id, number, specifications) values (?, -1, 1, '[]')", order);
        sql.update("update litemall_order set pay_deadline = ? where id = ?", paidAt.minusMinutes(1), order);
        payments.closeExpiredOrders();
        assertEquals(101, status());
        assertEquals(5, stock());

        sql.update("delete from litemall_order_goods where order_id = ? and product_id = -1", order);
        payments.closeExpiredOrders();
        assertEquals(103, status());
        assertEquals(7, stock());
        payments.closeExpiredOrders();
        assertEquals(7, stock());
    }

    @Test
    void merchantSearchBindsQuoteAndMatchesWildcardsLiterally() {
        prepareOrderGoods();
        String consignee = "O'Neil %_!" + fixture;
        sql.update("update litemall_order set consignee = ? where id = ?", consignee, order);
        sql.update("update litemall_user set nickname = ? where id = ?", consignee, user);
        sql.update("insert into litemall_order_goods (order_id, product_id, number, specifications) values (?, ?, 1, '[]')", order, product);
        var result = orders.queryVoSelective(consignee, consignee, fixture, paidAt.minusHours(1),
                paidAt.plusHours(1), List.of((short) 101), 1, 1, "ADD_TIME", "DESC");
        assertEquals(1L, result.get("total"));
        var rows = (List<?>) result.get("list");
        assertEquals(1, rows.size());
        assertEquals(order, ((OrderVo) rows.getFirst()).getId());
        assertEquals(2, ((OrderVo) rows.getFirst()).getGoodsVoList().size());
        assertEquals(0L, orders.queryVoSelective(null, "O'Neil %_!absent", fixture, null, null,
                null, 1, 1, "id", "asc").get("total"));
        assertEquals(1L, orders.queryVoSelective(null, "", fixture, null, null, List.of(),
                1, 1, "id", "asc").get("total"));
    }

    private void prepareOrderGoods() {
        sql.update("insert into litemall_goods_product (specifications, number, url) values ('[]', 5, ?)", fixture);
        product = sql.queryForObject("select id from litemall_goods_product where url = ?", Integer.class, fixture);
        sql.update("insert into litemall_order_goods (order_id, product_id, number, specifications) values (?, ?, 2, '[]')",
                order, product);
    }

    private int stock() {
        return sql.queryForObject("select number from litemall_goods_product where id = ?", Integer.class, product);
    }

    private String intent() throws Exception {
        when(gateway.prepay(anyString(), eq(fixture), eq(1250), anyString()))
                .thenReturn(Map.of("timeStamp", "1", "package", "prepay_id=fixture"));
        Map<?, ?> response = (Map<?, ?>) payments.createIntent(user, order);
        assertEquals(0, response.get("errno"), response.toString());
        return (String) ((Map<?, ?>) response.get("data")).get("paySn");
    }

    private WxPayGateway.Payment receipt(String trade, int fen) {
        return new WxPayGateway.Payment("wx", "m", trade, fixture, "JSAPI", "SUCCESS",
                paidAt.atZone(ZoneId.of("Asia/Shanghai")).toOffsetDateTime().toString(), fixture, fen, "CNY");
    }

    private int status() {
        return sql.queryForObject("select order_status from litemall_order where id = ?", Integer.class, order);
    }
}
