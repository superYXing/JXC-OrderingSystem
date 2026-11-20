package org.linlinjava.litemall.core.jxc.print;

import org.linlinjava.litemall.db.dao.JxcFulfillmentMapper;
import org.linlinjava.litemall.db.dao.JxcOrderMapper;
import org.linlinjava.litemall.db.dao.JxcPaymentMapper;
import org.linlinjava.litemall.db.domain.JxcOutboxTask;
import org.linlinjava.litemall.db.domain.JxcPayment;
import org.linlinjava.litemall.db.service.LitemallOrderGoodsService;
import org.linlinjava.litemall.db.service.LitemallOrderService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.format.DateTimeFormatter;
import java.util.Objects;

/** 58 mm 结账单。小票数据从订单快照取得。 */
@Component
public class JxcReceiptRenderer {
    private static final int COLUMNS = 32;
    private static final String RULE = "-".repeat(COLUMNS);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm");

    private final LitemallOrderService orders;
    private final LitemallOrderGoodsService orderGoods;
    private final JxcOrderMapper orderMapper;
    private final JxcFulfillmentMapper fulfillmentMapper;
    private final JxcPaymentMapper payments;
    private final String shopPhone;

    public JxcReceiptRenderer(LitemallOrderService orders, LitemallOrderGoodsService orderGoods,
                              JxcOrderMapper orderMapper, JxcFulfillmentMapper fulfillmentMapper,
                              JxcPaymentMapper payments,
                              @Value("${jxc.shop.receipt-phone:18526170272}") String shopPhone) {
        this.orders = orders;
        this.orderGoods = orderGoods;
        this.orderMapper = orderMapper;
        this.fulfillmentMapper = fulfillmentMapper;
        this.payments = payments;
        this.shopPhone = shopPhone;
    }

    public String render(JxcOutboxTask task) {
        Integer orderId = task.getOrderId();
        var order = orders.findById(orderId);
        if (order == null) {
            throw new IllegalStateException("小票订单不存在");
        }
        var fulfillment = fulfillmentMapper.selectByOrderId(orderId);
        String mode = fulfillment == null ? orderMapper.selectSubmittedMode(orderId) : fulfillment.getMode();
        boolean delivery = "DELIVERY".equalsIgnoreCase(mode);
        JxcPayment payment = payments.selectSuccessByOrder(orderId).stream()
                .filter(p -> !"TOPUP".equals(p.getPurpose())).findFirst().orElse(null);
        boolean simulated = payment != null && "MOCK".equals(payment.getProvider());
        StringBuilder ticket = new StringBuilder();
        centered(ticket, "津乡厨");
        centered(ticket, "政远路店");
        centered(ticket, delivery ? "结账单 · 外送" : "结账单 · 自取");
        if (simulated) {
            centered(ticket, "测试单");
        }
        if ("PRINT:REPRINT".equals(task.getTaskType())) {
            centered(ticket, "补打");
        }
        if (!delivery && fulfillment != null && fulfillment.getPickupCode() != null) {
            centered(ticket, "取餐码 " + fulfillment.getPickupCode());
        }
        line(ticket, RULE);
        line(ticket, "订单号 " + printable(order.getOrderSn()));
        if (fulfillment != null && fulfillment.getAcceptAt() != null) {
            line(ticket, "接单时间 " + TIME.format(fulfillment.getAcceptAt()));
        } else if (order.getPayTime() != null) {
            line(ticket, "付款时间 " + TIME.format(order.getPayTime()));
        }
        if (delivery) {
            field(ticket, "收货人", order.getConsignee());
            field(ticket, "电话", order.getMobile());
            field(ticket, "地址", order.getAddress());
        } else {
            String digits = Objects.toString(order.getMobile(), "").replaceAll("[^0-9]", "");
            if (digits.length() >= 4) {
                line(ticket, "手机尾号 " + digits.substring(digits.length() - 4));
            }
        }
        field(ticket, "备注", order.getMessage());
        line(ticket, RULE);
        columns(ticket, "商品 / 规格", "数量   金额");
        for (var item : orderGoods.queryByOid(orderId)) {
            line(ticket, printable(item.getGoodsName()));
            String spec = item.getSpecifications() == null ? "" : printable(String.join(" / ", item.getSpecifications()));
            String amount = money(item.getPrice().multiply(BigDecimal.valueOf(item.getNumber())));
            columns(ticket, spec, item.getNumber() + "  " + amount);
        }
        line(ticket, RULE);
        BigDecimal discount = Objects.requireNonNullElse(orderMapper.selectMemberDiscount(orderId), BigDecimal.ZERO);
        columns(ticket, "商品原价", money(order.getGoodsPrice().add(discount)));
        if (discount.signum() > 0) {
            columns(ticket, "会员优惠", money(discount.negate()));
        }
        if (delivery) {
            columns(ticket, "外送运费", money(order.getFreightPrice()));
        }
        if (payment == null || payment.getPaidFen() == null) {
            columns(ticket, "订单金额", money(order.getActualPrice()));
        } else {
            columns(ticket, simulated ? "模拟实付" : "微信实收", money(BigDecimal.valueOf(payment.getPaidFen(), 2)));
        }
        line(ticket, RULE);
        centered(ticket, "谢谢惠顾");
        centered(ticket, "门店电话 " + printable(shopPhone));
        return ticket.toString();
    }

    private static void field(StringBuilder ticket, String label, String value) {
        String text = printable(value);
        if (!text.isEmpty()) {
            line(ticket, label + " " + text);
        }
    }

    private static String printable(String text) {
        return Objects.toString(text, "").replaceAll("[\\p{Cc}\\p{Zl}\\p{Zp}]+", " ").strip()
                .replace('<', '＜').replace('>', '＞');
    }

    private static String money(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private static void columns(StringBuilder ticket, String label, String value) {
        int spaces = COLUMNS - width(label) - width(value);
        if (spaces < 1) {
            line(ticket, label);
            label = "";
            spaces = COLUMNS - width(value);
        }
        line(ticket, label + " ".repeat(Math.max(0, spaces)) + value);
    }

    private static void centered(StringBuilder ticket, String text) {
        line(ticket, " ".repeat(Math.max(0, (COLUMNS - width(text)) / 2)) + text);
    }

    private static int width(String text) {
        return text.codePoints().map(JxcReceiptRenderer::characterWidth).sum();
    }

    private static int characterWidth(int character) {
        return character < 128 ? 1 : 2;
    }

    private static void line(StringBuilder ticket, String text) {
        int width = 0;
        for (int i = 0; i < text.length();) {
            int character = text.codePointAt(i);
            int columns = characterWidth(character);
            if (width + columns > COLUMNS) {
                ticket.append('\n');
                width = 0;
            }
            ticket.appendCodePoint(character);
            width += columns;
            i += Character.charCount(character);
        }
        ticket.append('\n');
    }
}
