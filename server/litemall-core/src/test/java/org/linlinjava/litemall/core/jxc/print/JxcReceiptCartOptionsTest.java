package org.linlinjava.litemall.core.jxc.print;

import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.db.dao.JxcFulfillmentMapper;
import org.linlinjava.litemall.db.dao.JxcOrderMapper;
import org.linlinjava.litemall.db.dao.JxcPaymentMapper;
import org.linlinjava.litemall.db.dao.JxcPickupCodeMapper;
import org.linlinjava.litemall.db.domain.JxcOutboxTask;
import org.linlinjava.litemall.db.domain.LitemallOrder;
import org.linlinjava.litemall.db.domain.LitemallOrderGoods;
import org.linlinjava.litemall.db.service.LitemallOrderGoodsService;
import org.linlinjava.litemall.db.service.LitemallOrderService;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class JxcReceiptCartOptionsTest {
    @Test
    void rendersCutAndUncutAsSeparateLinesAndIncludesFreeChili() {
        LitemallOrderService orders = mock(LitemallOrderService.class);
        LitemallOrderGoodsService goods = mock(LitemallOrderGoodsService.class);
        JxcPaymentMapper payments = mock(JxcPaymentMapper.class);
        JxcReceiptRenderer renderer = new JxcReceiptRenderer(orders, goods,
                mock(JxcOrderMapper.class), mock(JxcFulfillmentMapper.class), payments,
                mock(JxcPickupCodeMapper.class), "13211198988");
        LitemallOrder order = new LitemallOrder();
        order.setGoodsPrice(new BigDecimal("20"));
        order.setActualPrice(new BigDecimal("20"));
        when(orders.findById(1)).thenReturn(order);
        when(payments.selectSuccessByOrder(1)).thenReturn(List.of());
        when(goods.queryByOid(1)).thenReturn(List.of(
                item("猪耳朵", "10", 1, "1个", "切开：是"),
                item("猪耳朵", "10", 1, "1个", "切开：否"),
                item("辣椒面", "0", 5, "1包")));
        JxcOutboxTask task = new JxcOutboxTask();
        task.setOrderId(1);

        String ticket = renderer.render(task);

        String feieTicket = renderer.renderFeie(task);
        assertTrue(feieTicket.startsWith("<C><BOLD>津乡厨熟食·熏肉铺子</BOLD></C><BR>"));
        assertTrue(feieTicket.endsWith("<QR>" + JxcReceiptTemplates.serviceQr().text() + "</QR><BR>"));
        assertTrue(feieTicket.indexOf("<QR>") == feieTicket.lastIndexOf("<QR>"));

        int cut = ticket.indexOf("切开：是");
        int uncut = ticket.indexOf("切开：否");
        assertTrue(cut > ticket.indexOf("猪耳朵") && uncut > ticket.lastIndexOf("猪耳朵") && cut < uncut);
        assertTrue(ticket.substring(ticket.indexOf("辣椒面")).contains("5  0.00"));
    }

    private LitemallOrderGoods item(String name, String price, int quantity, String... specs) {
        LitemallOrderGoods line = new LitemallOrderGoods();
        line.setGoodsName(name);
        line.setPrice(new BigDecimal(price));
        line.setNumber((short) quantity);
        line.setSpecifications(specs);
        return line;
    }
}
