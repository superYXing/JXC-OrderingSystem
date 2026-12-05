package org.linlinjava.litemall.core.jxc.print;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import static java.nio.charset.StandardCharsets.UTF_8;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.linlinjava.litemall.db.domain.JxcOutboxTask;
import org.linlinjava.litemall.core.jxc.JxcStores;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

@Component
@ConditionalOnProperty(name = "jxc.print.feie-enabled", havingValue = "true")
public class FeieyunPrintGateway implements PrintGateway {
    private static final URI CHINA_STATION = URI.create("https://api.feieyun.cn/Api/Open/");
    private static final Duration TIMEOUT = Duration.ofSeconds(8);
    private static final Set<Integer> REJECTIONS = Set.of(-1, -2, -3, 1001, 1002);

    private final JxcReceiptRenderer renderer;
    private final String user;
    private final String ukey;
    private final String printerSn;
    private final String haibinPrinterSn;
    private final URI baseUri;
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    @Autowired
    public FeieyunPrintGateway(JxcReceiptRenderer renderer,
                               @Value("${jxc.print.feie-user:}") String user,
                               @Value("${jxc.print.feie-ukey:}") String ukey,
                               @Value("${jxc.print.feie-sn:}") String printerSn,
                               @Value("${jxc.print.feie-haibin-sn:}") String haibinPrinterSn) {
        this(renderer, user, ukey, printerSn, haibinPrinterSn, CHINA_STATION);
    }

    FeieyunPrintGateway(JxcReceiptRenderer renderer, String user, String ukey, String printerSn, String haibinPrinterSn, URI baseUri) {
        if (user.isBlank() || ukey.isBlank() || printerSn.isBlank()) {
            throw new IllegalArgumentException("启用飞鹅打印需要配置用户名、UKEY 和设备 SN");
        }
        this.renderer = renderer;
        this.user = user;
        this.ukey = ukey;
        this.printerSn = printerSn.trim();
        this.haibinPrinterSn = haibinPrinterSn.trim();
        this.baseUri = baseUri;
    }

    @Override
    public Submission print(JxcOutboxTask task) {
        String storeCode = renderer.orderStore(task);
        String device = switch (storeCode) {
            case JxcStores.ZHENGYUAN -> printerSn;
            case JxcStores.HAIBIN -> haibinPrinterSn;
            default -> throw new IllegalStateException("打印任务所属门店无效");
        };
        if (device.isEmpty() || (JxcStores.HAIBIN.equals(storeCode) && device.equals(printerSn))) {
            throw new IllegalStateException("海滨店未配置独立打印机");
        }
        return submit(device, renderer.renderFeie(task));
    }

    public String printerStatus() {
        JsonNode status = post("queryPrinterStatus", "Open_queryPrinterStatus", Map.of("sn", printerSn));
        if (!status.isTextual() || status.asText().isBlank()) {
            throw new PrintResultUnknownException("飞鹅未返回设备状态");
        }
        return status.asText();
    }

    public Submission printTest() {
        return submit(printerSn, "<C><BOLD>津乡厨熟食·熏肉铺子</BOLD></C><BR>"
                + "<C>打印机测试 · 无需备餐</C><BR>"
                + "<C>扫描下方二维码添加客服</C><BR>"
                + "<QR>" + JxcReceiptTemplates.serviceQr().text() + "</QR><BR>");
    }

    private Submission submit(String device, String content) {
        if (content.getBytes(UTF_8).length > 5000) {
            throw new IllegalStateException("小票超过飞鹅 5000 字节限制，请在后台查看订单明细");
        }
        JsonNode data = post("printMsg", "Open_printMsg", Map.of("sn", device, "content", content, "times", "1"));
        String id = data.asText("");
        if (!data.isTextual() || !id.matches("[A-Za-z0-9_-]{1,128}")) {
            throw new PrintResultUnknownException("飞鹅出票单号待核对");
        }
        return new Submission(id, null);
    }

    @Override
    public boolean canQuery() { return true; }

    @Override
    public boolean isPrinted(String orderId) {
        JsonNode data = post("queryOrderState", "Open_queryOrderState", Map.of("orderid", orderId));
        if (!data.isBoolean()) {
            throw new PrintResultUnknownException("飞鹅查单结果待核对");
        }
        return data.booleanValue();
    }

    private JsonNode post(String path, String operation, Map<String, String> fields) {
        String now = Long.toString(Instant.now().getEpochSecond());
        Map<String, String> form = new LinkedHashMap<>();
        form.put("user", user);
        form.put("stime", now);
        form.put("sig", sign(user + ukey + now));
        form.put("apiname", operation);
        form.putAll(fields);
        String encoded = form.entrySet().stream()
                .map(entry -> entry.getKey() + "=" + URLEncoder.encode(entry.getValue(), UTF_8))
                .collect(Collectors.joining("&"));
        HttpRequest request = HttpRequest.newBuilder(baseUri.resolve(path)).timeout(TIMEOUT)
                .header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(encoded, UTF_8)).build();
        var pending = http.sendAsync(request, HttpResponse.BodyHandlers.ofString(UTF_8));
        try {
            var response = pending.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            if (response.statusCode() != 200) {
                throw new PrintResultUnknownException("飞鹅响应异常，HTTP " + response.statusCode());
            }
            JsonNode result = json.readTree(response.body());
            if (result == null) {
                throw new PrintResultUnknownException("飞鹅回复为空，需核对设备");
            }
            JsonNode ret = result.path("ret");
            if (ret.isInt() && ret.intValue() == 0) {
                return result.path("data");
            }
            if (ret.isInt() && REJECTIONS.contains(ret.intValue()) && result.path("data").isNull()) {
                throw new IllegalStateException("飞鹅明确拒绝任务，返回码 " + ret.intValue());
            }
            throw new PrintResultUnknownException("飞鹅返回结果待核对");
        } catch (InterruptedException e) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw new PrintResultUnknownException("飞鹅请求中断，需核对结果");
        } catch (TimeoutException e) {
            pending.cancel(true);
            throw new PrintResultUnknownException("飞鹅请求超时，需核对结果");
        } catch (IOException | ExecutionException e) {
            throw new PrintResultUnknownException("未收到可确认的飞鹅答复");
        }
    }

    private static String sign(String source) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(source.getBytes(UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("缺少飞鹅签名算法", e);
        }
    }
}
