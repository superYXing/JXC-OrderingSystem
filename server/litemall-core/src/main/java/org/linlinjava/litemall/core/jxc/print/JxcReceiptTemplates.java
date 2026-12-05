package org.linlinjava.litemall.core.jxc.print;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Service
public class JxcReceiptTemplates {
    private static final Set<String> SECTIONS = Set.of("title", "code", "order", "goods", "totals");
    private static final String SHOP_TITLE = "津乡厨熟食·熏肉铺子";
    private static final Row SERVICE_QR = new Row("qr", "https://u.wechat.com/MGQ8OaB5052x8rhSN3ofL34?s=3", "center", false, false);
    private static final List<Row> DEFAULT = List.of(
            new Row("text", SHOP_TITLE, "center", false, true), Row.text("宝坻政远路店"),
            Row.section("title"), Row.section("code"), Row.section("order"),
            Row.section("goods"), Row.section("totals"), Row.text("谢谢惠顾"),
            Row.section("phone"), Row.text("添加客服微信享终身88折"), SERVICE_QR);
    private final JdbcTemplate jdbc;
    private final ObjectMapper json = new ObjectMapper();

    public record Row(String kind, String text, String align, boolean large, boolean bold) {
        static Row text(String text) { return new Row("text", text, "center", false, false); }
        static Row section(String kind) { return new Row(kind, "", "left", false, false); }
    }

    public JxcReceiptTemplates(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Row> defaults(String mode) {
        return defaultRows(mode);
    }

    static List<Row> defaultRows(String mode) {
        checkMode(mode);
        return DEFAULT.stream().filter(row -> !mode.equals("delivery") || !row.kind().equals("code")).toList();
    }

    public List<Row> load(String mode) {
        checkMode(mode);
        var saved = jdbc.queryForList("SELECT template FROM jxc_receipt_template WHERE mode = ?", String.class, mode);
        if (saved.isEmpty()) return defaults(mode);
        try {
            return json.readValue(saved.getFirst(), new TypeReference<List<Row>>() {});
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("小票模板数据无法读取", e);
        }
    }

    public void save(String mode, List<Row> rows) {
        validate(mode, rows);
        try {
            String value = json.writeValueAsString(rows);
            jdbc.update("""
                    INSERT INTO jxc_receipt_template (mode, template) VALUES (?, ?)
                    ON DUPLICATE KEY UPDATE template = ?
                    """, mode, value, value);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("小票模板格式无效", e);
        }
    }

    static Row printRow(Row row) {
        if ("text".equals(row.kind()) && SHOP_TITLE.equals(row.text()) && !row.bold()) {
            return new Row(row.kind(), row.text(), row.align(), row.large(), true);
        }
        return row;
    }

    static Row serviceQr() {
        return SERVICE_QR;
    }

    private static void checkMode(String mode) {
        if (!"pickup".equals(mode) && !"delivery".equals(mode)) throw new IllegalArgumentException("订单类型无效");
    }

    private static void validate(String mode, List<Row> rows) {
        checkMode(mode);
        if (rows == null || rows.isEmpty() || rows.size() > 24) throw new IllegalArgumentException("模板最多 24 行");
        Set<String> present = new HashSet<>();
        for (Row row : rows) {
            if (row == null || row.kind() == null || row.text() == null || row.align() == null
                    || !Set.of("left", "center", "right").contains(row.align())
                    || row.text().codePoints().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("小票行格式无效");
            }
            if ("text".equals(row.kind())) {
                if (row.text().length() > 48) throw new IllegalArgumentException("每行文字最多 48 字");
            } else if ("qr".equals(row.kind())) {
                if (!present.add("qr") || row.text().isBlank() || row.text().length() > 240
                        || row.text().matches(".*[<>&].*")) {
                    throw new IllegalArgumentException("每张小票可使用一个有效二维码，内容最长 240 字且不能包含 <、>、&");
                }
            } else if ((!SECTIONS.contains(row.kind()) && !Set.of("phone", "rule").contains(row.kind()))
                    || (!"rule".equals(row.kind()) && !present.add(row.kind()))
                    || ("code".equals(row.kind()) && "delivery".equals(mode))) {
                throw new IllegalArgumentException("订单区块重复或不适用于当前订单类型");
            }
        }
        if (!present.containsAll(Set.of("title", "order", "goods", "totals"))
                || ("pickup".equals(mode) && !present.contains("code"))) {
            throw new IllegalArgumentException("请保留标题、订单、商品、费用和自取码区块");
        }
    }
}
