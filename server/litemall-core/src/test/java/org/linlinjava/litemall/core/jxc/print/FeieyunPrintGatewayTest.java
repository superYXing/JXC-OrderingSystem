package org.linlinjava.litemall.core.jxc.print;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.db.domain.JxcOutboxTask;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FeieyunPrintGatewayTest {
    private HttpServer server;
    private FeieyunPrintGateway gateway;
    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicReference<String> reply = new AtomicReference<>();
    private final AtomicReference<Map<String, String>> form = new AtomicReference<>();
    private final AtomicReference<String> path = new AtomicReference<>();
    private final JxcOutboxTask task = new JxcOutboxTask();
    private JxcReceiptRenderer renderer;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/Api/Open/", exchange -> {
            requests.incrementAndGet();
            path.set(exchange.getRequestURI().getPath());
            Map<String, String> parsed = new HashMap<>();
            for (String field : new String(exchange.getRequestBody().readAllBytes(), UTF_8).split("&")) {
                String[] pair = field.split("=", 2);
                parsed.put(pair[0], URLDecoder.decode(pair[1], UTF_8));
            }
            form.set(parsed);
            byte[] body = reply.get().getBytes(UTF_8);
            try (exchange) {
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        renderer = mock(JxcReceiptRenderer.class);
        when(renderer.renderFeie(task)).thenReturn("<C>结账单 · 自取</C><BR><C>取餐码</C><BR><CB><BOLD>381527</BOLD></CB><BR>备注 ＜B＞ ＆lt; 分开装<BR>");
        URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/Api/Open/");
        when(renderer.orderStore(task)).thenReturn("zhengyuan");
        gateway = new FeieyunPrintGateway(renderer, "test@example.invalid", "fake-ukey", "test-sn", "haibin-sn", base);
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void submitsOneReceiptAndQueriesItsProviderId() throws Exception {
        reply.set("""
                {"ret":0,"data":"test_device_001"}
                """);
        assertEquals("test_device_001", gateway.print(task).providerOrderId());
        assertEquals("/Api/Open/printMsg", path.get());
        assertEquals("Open_printMsg", form.get().get("apiname"));
        assertEquals("test-sn", form.get().get("sn"));
        assertEquals("1", form.get().get("times"));
        assertFalse(form.get().containsKey("ukey"));
        String signInput = "test@example.invalidfake-ukey" + form.get().get("stime");
        assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(signInput.getBytes(UTF_8))),
                form.get().get("sig"));
        assertEquals("<C>结账单 · 自取</C><BR><C>取餐码</C><BR><CB><BOLD>381527</BOLD></CB><BR>备注 ＜B＞ ＆lt; 分开装<BR>",
                form.get().get("content"));

        reply.set("{\"ret\":0,\"data\":false}");
        assertFalse(gateway.isPrinted("test_device_001"));
        assertEquals("/Api/Open/queryOrderState", path.get());
        assertEquals("test_device_001", form.get().get("orderid"));
        reply.set("{\"ret\":0,\"data\":true}");
        assertTrue(gateway.isPrinted("test_device_001"));
        assertEquals(3, requests.get());
    }

    @Test
    void distinguishesAmbiguousResultFromDocumentedRejection() {
        reply.set("{\"ret\":0,\"data\":null}");
        assertThrows(PrintResultUnknownException.class, () -> gateway.print(task));
        assertEquals(1, requests.get());
        reply.set("{\"ret\":1002,\"data\":null,\"msg\":\"sensitive-response\"}");
        var rejected = assertThrows(IllegalStateException.class, () -> gateway.print(task));
        assertFalse(rejected.getMessage().contains("sensitive-response"));
        assertEquals(2, requests.get());
    }

    @Test
    void sendsHaibinInitialAndReprintToHaibinPrinter() {
        when(renderer.orderStore(task)).thenReturn("haibin");
        reply.set("{\"ret\":0,\"data\":\"test_haibin\"}");
        gateway.print(task);
        assertEquals("haibin-sn", form.get().get("sn"));
        task.setTaskType("PRINT:REPRINT");
        gateway.print(task);
        assertEquals("haibin-sn", form.get().get("sn"));
    }

    @Test
    void doesNotSendHaibinOrderToMainPrinterWhenUnconfigured() {
        when(renderer.orderStore(task)).thenReturn("haibin");
        var unconfigured = new FeieyunPrintGateway(renderer, "test@example.invalid", "fake-ukey", "test-sn", "",
                URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/Api/Open/"));
        assertThrows(IllegalStateException.class, () -> unconfigured.print(task));
        assertEquals(0, requests.get());
    }

    @Test
    void rejectsOversizedReceiptBeforeSending() {
        when(renderer.renderFeie(task)).thenReturn("例".repeat(1700));
        assertThrows(IllegalStateException.class, () -> gateway.print(task));
        assertEquals(0, requests.get());
    }
}
