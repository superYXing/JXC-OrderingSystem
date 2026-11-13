package org.linlinjava.litemall.wx.jxc;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.db.domain.LitemallAddress;
import org.linlinjava.litemall.wx.Application;
import org.linlinjava.litemall.wx.dto.JxcAddressSaveCommand;
import org.linlinjava.litemall.wx.web.WxAddressController;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * M1 地址簿地图选点验收（2026-11-03 切片）。
 *
 * 覆盖设计稿 C 组用例：手填保存 4 字段为 NULL（C-05）、选点保存与列表读回（C-06）、
 * 新客户端主动清除（"location": null）、旧客户端省略字段（保留已存选点）、
 * 坐标缺半组（C-03）、越界（C-02）、归属校验回归（C-01）、默认地址切换回归（C-04）、
 * 删除回归。只连本地隔离库 127.0.0.1:13306，夹具按 runId 清理。
 */
@SpringBootTest(classes = Application.class, properties = {
        "spring.datasource.druid.url=jdbc:mysql://127.0.0.1:13306/litemall?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&verifyServerCertificate=false&useSSL=false",
        "spring.datasource.druid.username=litemall",
        "spring.datasource.druid.password=litemall123456"
})
public class JxcAddressLocationIntegrationTest {

    private static final String RUN_ID = "addr" + Long.toString(System.currentTimeMillis(), 36);
    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule())
            .disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    @Autowired
    private WxAddressController addressController;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private Environment environment;

    private int userA;
    private int userB;
    private final List<Integer> addressIds = new ArrayList<>();

    @BeforeEach
    public void prepare() {
        String url = environment.getProperty("spring.datasource.druid.url");
        assertNotNull(url);
        assertTrue(url.contains("127.0.0.1:13306"), "只允许本地隔离库，实际 " + url);
        userA = createUser("A");
        userB = createUser("B");
    }

    @AfterEach
    public void cleanUp() {
        int[] users = {userA, userB};
        for (int uid : users) {
            if (uid == 0) {
                continue;
            }
            runQuietly("delete from litemall_address where user_id = ?", uid);
            runQuietly("delete from litemall_user where id = ?", uid);
        }
    }

    private void runQuietly(String sql, Object... args) {
        try {
            jdbcTemplate.update(sql, args);
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------- 保存与读回

    @Test
    @SuppressWarnings("unchecked")
    public void c05_handFilledSaveKeepsLocationColumnsNull() throws Exception {
        Map<String, Object> resp = save(userA, baseCreate());
        assertEquals(0, resp.get("errno"));
        int id = (Integer) resp.get("data");
        addressIds.add(id);

        Map<String, Object> row = queryLocation(id);
        assertNull(row.get("location_name"));
        assertNull(row.get("latitude"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void c06_locationSavedAndReadBack() throws Exception {
        int id = createSaved(userA,
                "{\"location\":{\"locationName\":\"津乡厨熟食熏肉铺子\",\"locationAddress\":\"天津市宝坻区政远路菜市场\",\"latitude\":39.714,\"longitude\":117.304}}");

        Map<String, Object> row = queryLocation(id);
        assertEquals("津乡厨熟食熏肉铺子", row.get("location_name"));
        assertEquals("天津市宝坻区政远路菜市场", row.get("location_address"));
        assertEquals(0, ((BigDecimal) row.get("latitude")).compareTo(new BigDecimal("39.714")));
        assertEquals(0, ((BigDecimal) row.get("longitude")).compareTo(new BigDecimal("117.304")));

        // 列表读回（C-06）：先序列化成 JSON 再解析，同时验证接口输出确实带 locationName/latitude
        Map<String, Object> listResp = (Map<String, Object>) addressController.list(userA);
        assertEquals(0, listResp.get("errno"));
        List<Map<String, Object>> list = listData(listResp);
        Map<String, Object> target = list.stream()
                .filter(a -> ((Integer) a.get("id")).intValue() == id).findFirst().orElse(null);
        assertNotNull(target, "列表应包含新地址");
        assertEquals("津乡厨熟食熏肉铺子", target.get("locationName"));
        assertEquals(0, new BigDecimal(target.get("latitude").toString()).compareTo(new BigDecimal("39.714")));
    }

    @Test
    public void locationExplicitNullClearsExistingSelection() throws Exception {
        int id = createSaved(userA, "{\"location\":{\"locationName\":\"老选点\",\"latitude\":39.7,\"longitude\":117.3}}");
        Map<String, Object> resp = save(userA, updateBody(id, "\"location\":null"));
        assertEquals(0, resp.get("errno"));
        Map<String, Object> row = queryLocation(id);
        assertNull(row.get("location_name"));
        assertNull(row.get("latitude"));
    }

    @Test
    public void legacyClientOmittedLocationKeepsExistingSelection() throws Exception {
        int id = createSaved(userA, "{\"location\":{\"locationName\":\"老选点\",\"latitude\":39.7,\"longitude\":117.3}}");
        // 不带 location 属性（旧客户端语义：不碰已存选点）
        Map<String, Object> resp = save(userA, updateBody(id, null));
        assertEquals(0, resp.get("errno"));
        Map<String, Object> row = queryLocation(id);
        assertEquals("老选点", row.get("location_name"));
        assertEquals(0, new BigDecimal(row.get("latitude").toString()).compareTo(new BigDecimal("39.7")));
    }

    // ------------------------------------------------- 校验

    @Test
    public void c03_halfCoordinatesRejected() throws Exception {
        // 只有 longitude，缺 latitude：一有一无按参数错误拒绝（badArgumentValue = 402）
        Map<String, Object> resp = save(userA,
                baseCreateWith("\"location\":{\"longitude\":117.3}"));
        assertEquals(402, resp.get("errno"));
    }

    @Test
    public void c02_outOfBoundsCoordinatesRejected() throws Exception {
        Map<String, Object> resp = save(userA,
                baseCreateWith("\"location\":{\"latitude\":999,\"longitude\":117.3}"));
        assertEquals(402, resp.get("errno"));
        resp = save(userA,
                baseCreateWith("\"location\":{\"latitude\":39.7,\"longitude\":181}"));
        assertEquals(402, resp.get("errno"));
    }

    @Test
    public void c01_crossUserSaveRejected() throws Exception {
        int id = createSaved(userA, null);
        Map<String, Object> resp = save(userB, updateBody(id, null));
        assertEquals(402, resp.get("errno"), "非本人 addressId 保存应被拒绝");
    }

    // ------------------------------------------------- 回归

    @Test
    public void c04_defaultAddressSwitchRegression() throws Exception {
        int first = createSaved(userA, null);
        Map<String, Object> resp = save(userA,
                "{\"name\":\"王芳\",\"tel\":\"13900139000\",\"province\":\"天津市\",\"city\":\"天津市\",\"county\":\"宝坻区\",\"areaCode\":\"120119\",\"addressDetail\":\"环城北路2号\",\"isDefault\":true}");
        assertEquals(0, resp.get("errno"));
        int second = (Integer) resp.get("data");
        addressIds.add(second);

        Boolean firstDefault = jdbcTemplate.queryForObject(
                "select is_default from litemall_address where id = ?", Boolean.class, first);
        Boolean secondDefault = jdbcTemplate.queryForObject(
                "select is_default from litemall_address where id = ?", Boolean.class, second);
        assertEquals(Boolean.FALSE, firstDefault, "旧默认应被自动取消");
        assertEquals(Boolean.TRUE, secondDefault);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void deleteRegression() throws Exception {
        int id = createSaved(userA, null);
        LitemallAddress deleteBody = new LitemallAddress();
        deleteBody.setId(id);
        Map<String, Object> resp = (Map<String, Object>) addressController.delete(userA, deleteBody);
        assertEquals(0, resp.get("errno"));
        Map<String, Object> listResp = (Map<String, Object>) addressController.list(userA);
        List<Map<String, Object>> list = listData(listResp);
        assertTrue(list.stream().noneMatch(a -> ((Integer) a.get("id")).intValue() == id), "删除后列表不应包含该地址");
    }

    // ------------------------------------------------- 夹具与工具

    private int createUser(String suffix) {
        String username = "jxc" + RUN_ID + "-" + suffix + "-" + SEQ.incrementAndGet();
        jdbcTemplate.update("insert into litemall_user (username, nickname, mobile, avatar, status, deleted, " +
                "add_time, update_time) values (?, ?, ?, ?, 0, 0, now(), now())", username, "地址验证" + suffix, "13800000000", "");
        return jdbcTemplate.queryForObject("select id from litemall_user where username = ?", Integer.class, username);
    }

    private String baseCreate() {
        return baseCreateWith(null);
    }

    private String baseCreateWith(String locationMember) {
        String base = "{\"name\":\"李雷\",\"tel\":\"13800138000\",\"province\":\"天津市\",\"city\":\"天津市\",\"county\":\"宝坻区\",\"areaCode\":\"120119\",\"addressDetail\":\"政远路1号\",\"isDefault\":false";
        return locationMember == null ? base + "}" : base + "," + locationMember + "}";
    }

    private String updateBody(int id, String locationMember) {
        // locationMember 为 "location":... 片段（不含外层花括号），null 表示整个属性省略
        String base = "{\"id\":" + id + ",\"name\":\"李雷\",\"tel\":\"13800138000\",\"province\":\"天津市\",\"city\":\"天津市\",\"county\":\"宝坻区\",\"areaCode\":\"120119\",\"addressDetail\":\"政远路1号\",\"isDefault\":false";
        return locationMember == null ? base + "}" : base + "," + locationMember + "}";
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> save(int userId, String body) throws Exception {
        JxcAddressSaveCommand command = MAPPER.readValue(body, JxcAddressSaveCommand.class);
        return (Map<String, Object>) addressController.save(userId, command);
    }

    /** 创建一条基础地址，locationJson 形如 {"location":{...}}，null 表示不带 location。 */
    private int createSaved(int uid, String locationJson) throws Exception {
        String body = locationJson == null
                ? baseCreate()
                : baseCreate().substring(0, baseCreate().length() - 1) + "," + locationJson.substring(1);
        Map<String, Object> resp = save(uid, body);
        assertEquals(0, resp.get("errno"));
        int id = (Integer) resp.get("data");
        addressIds.add(id);
        return id;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> listData(Map<String, Object> listResp) {
        Map<String, Object> data = (Map<String, Object>) listResp.get("data");
        List<?> raw = (List<?>) data.get("list");
        // 元素是 JxcAddressView 对象，经 JSON 往返转成 Map，同时验证接口 JSON 输出形状
        List<Map<String, Object>> list = new ArrayList<>();
        for (Object item : raw) {
            list.add(MAPPER.convertValue(item, Map.class));
        }
        return list;
    }

    private Map<String, Object> queryLocation(int addressId) {
        return jdbcTemplate.queryForMap(
                "select location_name, location_address, latitude, longitude from litemall_address where id = ?", addressId);
    }
}
