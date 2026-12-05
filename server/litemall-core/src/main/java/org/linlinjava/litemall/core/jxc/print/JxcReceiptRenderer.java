package org.linlinjava.litemall.core.jxc.print;

import org.linlinjava.litemall.core.jxc.JxcCartOptions;
import org.linlinjava.litemall.core.jxc.JxcStores;
import org.linlinjava.litemall.db.dao.JxcFulfillmentMapper;
import org.linlinjava.litemall.db.dao.JxcOrderMapper;
import org.linlinjava.litemall.db.dao.JxcPaymentMapper;
import org.linlinjava.litemall.db.dao.JxcPickupCodeMapper;
import org.linlinjava.litemall.db.domain.JxcOutboxTask;
import org.linlinjava.litemall.db.domain.JxcPayment;
import org.linlinjava.litemall.db.service.LitemallOrderGoodsService;
import org.linlinjava.litemall.db.service.LitemallOrderService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Objects;
import java.util.stream.Collectors;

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
    private final JxcPickupCodeMapper pickupCodes;
    private final String shopPhone;
    private final JxcReceiptTemplates templates;

    @org.springframework.beans.factory.annotation.Autowired
    public JxcReceiptRenderer(LitemallOrderService orders, LitemallOrderGoodsService orderGoods,
                              JxcOrderMapper orderMapper, JxcFulfillmentMapper fulfillmentMapper,
                              JxcPaymentMapper payments, JxcPickupCodeMapper pickupCodes,
                              @Value("${jxc.shop.receipt-phone:13211198988}") String shopPhone, JxcReceiptTemplates templates) {
        this.orders = orders;
        this.orderGoods = orderGoods;
        this.orderMapper = orderMapper;
        this.fulfillmentMapper = fulfillmentMapper;
        this.payments = payments;
        this.pickupCodes = pickupCodes;
        this.shopPhone = shopPhone;
        this.templates = templates;
    }

    JxcReceiptRenderer(LitemallOrderService orders, LitemallOrderGoodsService orderGoods,
                       JxcOrderMapper orderMapper, JxcFulfillmentMapper fulfillmentMapper,
                       JxcPaymentMapper payments, JxcPickupCodeMapper pickupCodes, String shopPhone) {
        this(orders, orderGoods, orderMapper, fulfillmentMapper, payments, pickupCodes, shopPhone, null);
    }

    public String render(JxcOutboxTask task) {
        return render(task, false);
    }

    String orderStore(JxcOutboxTask task) {
        return JxcStores.orderStore(orderMapper.selectSubmitByOrderId(task.getOrderId()));
    }

    public String renderFeie(JxcOutboxTask task) {
        return render(task, true);
    }

    private String render(JxcOutboxTask task, boolean feie) {
        Integer orderId = task.getOrderId();
        var order = orders.findById(orderId);
        if (order == null) {
            throw new IllegalStateException("小票订单不存在");
        }
        String storeCode = orderStore(task);
        var fulfillment = fulfillmentMapper.selectByOrderId(orderId);
        String mode = fulfillment == null ? orderMapper.selectSubmittedMode(orderId) : fulfillment.getMode();
        boolean delivery = "DELIVERY".equalsIgnoreCase(mode);
        JxcPayment payment = payments.selectSuccessByOrder(orderId).stream()
                .filter(p -> !"TOPUP".equals(p.getPurpose())).findFirst().orElse(null);
        boolean simulated = payment != null && "MOCK".equals(payment.getProvider());
        var sections = new java.util.HashMap<String, String>();
        String title = delivery ? "结账单 · 跑腿配送" : "结账单 · 自取";
        StringBuilder heading = new StringBuilder();
        styled(heading, title, "center", false, false, feie);
        if (simulated) styled(heading, "测试单", "center", false, false, feie);
        if ("PRINT:REPRINT".equals(task.getTaskType())) styled(heading, "补打", "center", false, false, feie);
        sections.put("title", heading.toString());
        if (!delivery) {
            String code = fulfillment == null ? pickupCodes.selectCode(orderId) : fulfillment.getPickupCode();
            if (code != null && code.matches("[0-9]{6}")) {
                StringBuilder pickup = new StringBuilder();
                styled(pickup, "取餐码", "center", false, false, feie);
                styled(pickup, code, "center", true, true, feie);
                sections.put("code", pickup.toString());
            }
        }
        StringBuilder ticket = new StringBuilder();
        line(ticket, RULE);
        if (JxcStores.HAIBIN.equals(storeCode)) line(ticket, "门店 " + JxcStores.storeName(storeCode));
        line(ticket, "订单号 " + printable(order.getOrderSn()));
        if (order.getPayTime() != null) {
            line(ticket, "付款时间 " + TIME.format(order.getPayTime()));
        } else if (fulfillment != null && fulfillment.getAcceptAt() != null) {
            line(ticket, "接单时间 " + TIME.format(fulfillment.getAcceptAt()));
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
        sections.put("order", ticket.toString());
        ticket.setLength(0);
        line(ticket, RULE);
        columns(ticket, "商品 / 规格", "数量   金额");
        for (var item : orderGoods.queryByOid(orderId)) {
            String name = printable(item.getGoodsName());
            String[] specifications = item.getSpecifications();
            String spec = specifications == null ? "" : printable(Arrays.stream(specifications)
                    .filter(value -> !JxcCartOptions.isCutLabel(value))
                    .collect(Collectors.joining(" / ")));
            String amount = money(item.getPrice().multiply(BigDecimal.valueOf(item.getNumber())));
            boolean condiment = "辣椒面".equals(name);
            line(ticket, spec.isEmpty() || condiment ? name : name + "/" + spec);
            columns(ticket, condiment ? spec : "", item.getNumber() + "  " + amount);
            Boolean cut = JxcCartOptions.cutRequested(specifications);
            if (cut != null) line(ticket, cut ? "切开：是" : "切开：否");
        }
        sections.put("goods", ticket.toString());
        ticket.setLength(0);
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
            columns(ticket, simulated ? "模拟付款" : "实际付款", money(BigDecimal.valueOf(payment.getPaidFen(), 2)));
        }
        line(ticket, RULE);
        sections.put("totals", ticket.toString());
        ticket.setLength(0);
        String modeKey = delivery ? "delivery" : "pickup";
        var rows = templates == null ? JxcReceiptTemplates.defaultRows(modeKey) : templates.load(modeKey);
        for (var configuredRow : rows) {
            var row = JxcReceiptTemplates.printRow(configuredRow);
            switch (row.kind()) {
                case "text" -> styled(ticket, row.text().replace("宝坻政远路店", JxcStores.storeName(storeCode)),
                        row.align(), row.large(), row.bold(), feie);
                case "phone" -> styled(ticket, "门店电话 " + printable(shopPhone), "center", false, false, feie);
                case "rule" -> ticket.append(RULE).append('\n');
                case "qr" -> {
                    if (feie) appendQr(ticket, row.text());
                }
                default -> ticket.append(sections.getOrDefault(row.kind(), ""));
            }
        }
        if (feie && rows.stream().noneMatch(row -> "qr".equals(row.kind()))) {
            appendQr(ticket, JxcReceiptTemplates.serviceQr().text());
        }
        return feie ? ticket.toString().replace("\n", "<BR>") : ticket.toString();
    }

    private static void appendQr(StringBuilder ticket, String content) {
        ticket.append("<QR>").append(content).append("</QR>\n");
    }

    private static void field(StringBuilder ticket, String label, String value) {
        String text = printable(value);
        if (!text.isEmpty()) {
            line(ticket, label + " " + text);
        }
    }

    private static String printable(String text) {
        return Objects.toString(text, "").replaceAll("[\\p{Cc}\\p{Zl}\\p{Zp}]+", " ").strip()
                .replace('&', '＆').replace('<', '＜').replace('>', '＞');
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

    private static void styled(StringBuilder ticket, String value, String align, boolean large, boolean bold, boolean feie) {
        String text = printable(value);
        var encoded = new StringBuilder();
        line(encoded, text, large ? COLUMNS / 2 : COLUMNS);
        for (String part : encoded.toString().split("\n", -1)) {
            if (part.isEmpty() && !text.isEmpty()) continue;
            if (feie) {
                String styled = bold ? "<BOLD>" + part + "</BOLD>" : part;
                String tag = switch (align) {
                    case "center" -> large ? "CB" : "C";
                    case "right" -> "RIGHT";
                    default -> "";
                };
                if (large && !tag.equals("CB")) styled = "<B>" + styled + "</B>";
                ticket.append(tag.isEmpty() ? styled : "<" + tag + ">" + styled + "</" + tag + ">");
            } else {
                int padding = Math.max(0, COLUMNS - width(part));
                ticket.append(" ".repeat("center".equals(align) ? padding / 2 : "right".equals(align) ? padding : 0)).append(part);
            }
            ticket.append('\n');
            if (text.isEmpty()) break;
        }
    }

    private static int width(String text) {
        return text.codePoints().map(JxcReceiptRenderer::characterWidth).sum();
    }

    private static int characterWidth(int character) {
        return character < 128 ? 1 : 2;
    }

    private static void line(StringBuilder ticket, String text) {
        line(ticket, text, COLUMNS);
    }

    private static void line(StringBuilder ticket, String text, int columns) {
        int width = 0;
        for (int i = 0; i < text.length();) {
            int character = text.codePointAt(i);
            int characterColumns = characterWidth(character);
            if (width + characterColumns > columns) {
                ticket.append('\n');
                width = 0;
            }
            ticket.appendCodePoint(character);
            width += characterColumns;
            i += Character.charCount(character);
        }
        ticket.append('\n');
    }
}
