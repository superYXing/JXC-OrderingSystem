package org.linlinjava.litemall.admin.jxc;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.admin.dto.GoodsAllinone;
import org.linlinjava.litemall.admin.dto.GoodsProductCommand;
import org.linlinjava.litemall.admin.service.AdminGoodsService;
import org.linlinjava.litemall.admin.vo.JxcProductView;
import org.linlinjava.litemall.core.qcode.QCodeService;
import org.linlinjava.litemall.db.domain.LitemallGoods;
import org.linlinjava.litemall.db.domain.LitemallGoodsProduct;
import org.linlinjava.litemall.db.domain.LitemallGoodsSpecification;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * C2 商品规格（SKU）切片的集成测试：SKU 增删、版本号、库存并发与规格一致性。
 *
 * 约束：只连本地隔离库 127.0.0.1:13306；夹具名称带唯一 runId；只逻辑删除自己的夹具。
 * 分享图服务用 MockitoBean 替换，避免调用真实微信接口。
 */
@SpringBootTest(properties = {
        "spring.datasource.druid.url=jdbc:mysql://127.0.0.1:13306/litemall?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&verifyServerCertificate=false&useSSL=false",
        "spring.datasource.druid.username=litemall",
        "spring.datasource.druid.password=litemall123456"
})
public class JxcCatalogIntegrationTest {

    private static final String RUN_ID = "c2" + Long.toString(System.currentTimeMillis(), 36);
    private static final int CATEGORY_ID = 1005000;

    @Autowired
    private AdminGoodsService goodsService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private Environment environment;

    /** 分享图会调用微信接口，测试中一律替换为空实现。 */
    @MockitoBean
    private QCodeService qCodeService;

    @BeforeEach
    public void requireIsolatedDatabase() {
        String url = environment.getProperty("spring.datasource.druid.url");
        assertNotNull(url, "必须能读到数据源地址");
        assertTrue(url.contains("127.0.0.1:13306") || url.contains("jxc-mysql"),
                "只允许在本地隔离库上运行，实际为 " + url);
    }

    @AfterEach
    public void removeFixtures() {
        jdbcTemplate.update("update litemall_goods set deleted = 1 where goods_sn like ?", snPrefix() + "%");
        jdbcTemplate.update("update litemall_goods_product set deleted = 1 where goods_id in " +
                "(select id from (select id from litemall_goods where goods_sn like ?) t)", snPrefix() + "%");
        jdbcTemplate.update("update litemall_goods_specification set deleted = 1 where goods_id in " +
                "(select id from (select id from litemall_goods where goods_sn like ?) t)", snPrefix() + "%");
    }

    // ------------------------------------------------------------------ 1. 新增第三个 SKU

    @Test
    public void addingThirdSkuKeepsExistingIdsAndBumpsVersion() {
        int goodsId = createGoodsWithTwoSkus("新增规格");
        Map<String, Object> before = detail(goodsId);
        assertEquals(2, products(before).size(), "初始应有 2 个 SKU");
        assertEquals(Integer.valueOf(0), versionOf(before), "新建商品版本从 0 开始");

        List<JxcProductView> existing = products(before);
        GoodsAllinone request = updateRequest(goodsId, versionOf(before), "三斤");
        request.setProducts(new GoodsProductCommand[]{
                updateSku(existing.get(0), existing.get(0).getNumber()),
                updateSku(existing.get(1), existing.get(1).getNumber()),
                newSku("三斤", new BigDecimal("62.00"), 5)
        });

        assertErrno(0, goodsService.update(request));

        Map<String, Object> after = detail(goodsId);
        List<JxcProductView> skus = products(after);
        assertEquals(3, skus.size(), "新增后应有 3 个 SKU");
        assertEquals(Integer.valueOf(1), versionOf(after), "每次成功编辑版本 +1");
        boolean newSkuHasId = skus.stream().anyMatch(v -> v.getId() != null && "三斤".equals(v.getSpecifications()[0]));
        assertTrue(newSkuHasId, "新 SKU 必须带自增 id");
        assertTrue(skus.stream().anyMatch(v -> v.getId().equals(existing.get(0).getId())),
                "原有 SKU 的 id 必须保持不变");
    }

    // ------------------------------------------------------------------ 2. 逻辑删除 SKU

    @Test
    public void deletingSkuIsLogicalAndHidesIt() {
        int goodsId = createGoodsWithTwoSkus("删除规格");
        Map<String, Object> before = detail(goodsId);
        List<JxcProductView> existing = products(before);
        Integer secondId = existing.get(1).getId();

        GoodsAllinone request = updateRequest(goodsId, versionOf(before));
        GoodsProductCommand keep = updateSku(existing.get(0), existing.get(0).getNumber());
        GoodsProductCommand remove = new GoodsProductCommand();
        remove.setId(secondId);
        remove.setDeleted(true);
        request.setProducts(new GoodsProductCommand[]{keep, remove});

        assertErrno(0, goodsService.update(request));

        assertEquals(1, products(detail(goodsId)).size(), "删除后只剩 1 个 SKU");
        Integer deleted = jdbcTemplate.queryForObject(
                "select deleted from litemall_goods_product where id = ?", Integer.class, secondId);
        assertEquals(Integer.valueOf(1), deleted, "删除必须是逻辑删除，行仍在");
    }

    // ------------------------------------------------------------------ 3. 跨商品 SKU

    @Test
    public void skuFromAnotherGoodsIsRejected() {
        int goodsId = createGoodsWithTwoSkus("跨商品");
        int otherGoodsId = createGoodsWithTwoSkus("另一个商品");
        List<JxcProductView> otherSkus = products(detail(otherGoodsId));

        GoodsAllinone request = updateRequest(goodsId, versionOf(detail(goodsId)));
        GoodsProductCommand stolen = updateSku(otherSkus.get(0), otherSkus.get(0).getNumber());
        request.setProducts(new GoodsProductCommand[]{stolen});

        assertErrno(692, goodsService.update(request));
    }

    // ------------------------------------------------------------------ 4. 规格值不在集合内

    @Test
    public void skuWithSpecificationOutsideSetIsRejected() {
        int goodsId = createGoodsWithTwoSkus("规格越界");
        Map<String, Object> before = detail(goodsId);
        List<JxcProductView> existing = products(before);

        GoodsAllinone request = updateRequest(goodsId, versionOf(before));
        GoodsProductCommand bad = newSku("十斤", new BigDecimal("90.00"), 3);
        request.setProducts(new GoodsProductCommand[]{updateSku(existing.get(0), existing.get(0).getNumber()), bad});

        assertErrno(694, goodsService.update(request));
    }

    // ------------------------------------------------------------------ 5. 版本号过期

    @Test
    public void staleVersionIsRejected() {
        int goodsId = createGoodsWithTwoSkus("版本过期");
        Map<String, Object> before = detail(goodsId);
        List<JxcProductView> existing = products(before);

        GoodsAllinone request = updateRequest(goodsId, versionOf(before) + 5);
        request.setProducts(new GoodsProductCommand[]{updateSku(existing.get(0), existing.get(0).getNumber())});

        assertErrno(505, goodsService.update(request));
    }

    @Test
    public void missingVersionIsRejected() {
        int goodsId = createGoodsWithTwoSkus("缺少版本");
        List<JxcProductView> existing = products(detail(goodsId));

        GoodsAllinone request = updateRequest(goodsId, null);
        request.setProducts(new GoodsProductCommand[]{updateSku(existing.get(0), existing.get(0).getNumber())});

        assertErrno(401, goodsService.update(request));
    }

    // ------------------------------------------------------------------ 6. 库存被订单扣减后，旧 expectedNumber 被拒

    @Test
    public void staleExpectedNumberIsRejectedAfterStockDeduction() {
        int goodsId = createGoodsWithTwoSkus("库存并发");
        Map<String, Object> before = detail(goodsId);
        JxcProductView sku = products(before).get(0);
        int loadedNumber = sku.getNumber();

        // 模拟并发订单扣库（真实下单走 reduceStock 条件更新）
        jdbcTemplate.update("update litemall_goods_product set number = number - 1 where id = ?", sku.getId());
        assertEquals(Integer.valueOf(loadedNumber - 1), jdbcTemplate.queryForObject(
                "select number from litemall_goods_product where id = ?", Integer.class, sku.getId()));

        GoodsAllinone request = updateRequest(goodsId, versionOf(before));
        request.setProducts(new GoodsProductCommand[]{
                updateSku(sku, loadedNumber)  // 拿着旧的库存提交
        });

        assertErrno(505, goodsService.update(request));
        assertEquals(Integer.valueOf(loadedNumber - 1), jdbcTemplate.queryForObject(
                "select number from litemall_goods_product where id = ?", Integer.class, sku.getId()),
                "被拒绝的编辑不能把并发扣减的库存写回去");
    }

    @Test
    public void missingExpectedNumberIsRejected() {
        int goodsId = createGoodsWithTwoSkus("缺少期望库存");
        Map<String, Object> before = detail(goodsId);
        JxcProductView sku = products(before).get(0);

        GoodsAllinone request = updateRequest(goodsId, versionOf(before));
        GoodsProductCommand noExpected = updateSku(sku, null);
        request.setProducts(new GoodsProductCommand[]{noExpected});

        assertErrno(401, goodsService.update(request));
    }

    // ------------------------------------------------------------------ 7. 失败整体回滚

    @Test
    public void failureLeavesNoPartialSkuWrites() {
        int goodsId = createGoodsWithTwoSkus("回滚");
        Map<String, Object> before = detail(goodsId);
        List<JxcProductView> existing = products(before);
        Integer countBefore = jdbcTemplate.queryForObject(
                "select count(*) from litemall_goods_product where goods_id = ? and deleted = 0",
                Integer.class, goodsId);

        // 第一个合法新增 + 第二个规格越界，整体应回滚
        GoodsAllinone request = updateRequest(goodsId, versionOf(before), "三斤");
        GoodsProductCommand good = newSku("三斤", new BigDecimal("62.00"), 5);
        GoodsProductCommand bad = newSku("十斤", new BigDecimal("90.00"), 3);
        request.setProducts(new GoodsProductCommand[]{
                updateSku(existing.get(0), existing.get(0).getNumber()), good, bad});

        assertErrno(694, goodsService.update(request));
        Integer countAfter = jdbcTemplate.queryForObject(
                "select count(*) from litemall_goods_product where goods_id = ? and deleted = 0",
                Integer.class, goodsId);
        assertEquals(countBefore, countAfter, "失败请求不能留下部分 SKU");
        assertEquals(Integer.valueOf(0), jdbcTemplate.queryForObject(
                "select jxc_version from litemall_goods where id = ?", Integer.class, goodsId),
                "失败请求不能推进版本号");
    }

    // ------------------------------------------------------------------ 8. 最低价与库存

    @Test
    public void retailPriceFollowsLowestActiveSkuPrice() {
        int goodsId = createGoodsWithTwoSkus("最低价");
        Map<String, Object> before = detail(goodsId);
        List<JxcProductView> existing = products(before);

        GoodsAllinone request = updateRequest(goodsId, versionOf(before), "特价");
        request.setProducts(new GoodsProductCommand[]{
                updateSku(existing.get(0), existing.get(0).getNumber()),
                updateSku(existing.get(1), existing.get(1).getNumber()),
                newSku("特价", new BigDecimal("5.90"), 2)});
        assertErrno(0, goodsService.update(request));

        BigDecimal retail = jdbcTemplate.queryForObject(
                "select retail_price from litemall_goods where id = ?", BigDecimal.class, goodsId);
        assertEquals(0, new BigDecimal("5.90").compareTo(retail), "retail_price 应等于最低普通价");
    }

    @Test
    public void negativeStockIsRejected() {
        int goodsId = createGoodsWithTwoSkus("负库存");
        Map<String, Object> before = detail(goodsId);
        JxcProductView sku = products(before).get(0);

        GoodsAllinone request = updateRequest(goodsId, versionOf(before));
        GoodsProductCommand negative = updateSku(sku, sku.getNumber());
        negative.setNumber(-1);
        request.setProducts(new GoodsProductCommand[]{negative});

        assertErrno(401, goodsService.update(request));
        assertTrue(jdbcTemplate.queryForObject(
                "select min(number) from litemall_goods_product where goods_id = ?", Integer.class, goodsId) >= 0,
                "库存不允许为负");
    }

    // ------------------------------------------------------------------ 9. 重名（含下架商品）

    @Test
    public void creatingGoodsWithNameOfOffSaleGoodsIsRejected() {
        String name = nameOf("重名");
        int goodsId = createGoodsWithTwoSkus("重名");
        jdbcTemplate.update("update litemall_goods set is_on_sale = 0 where id = ?", goodsId);

        assertErrno(611, goodsService.create(createRequest("dup-" + RUN_ID, name)));
    }

    // ------------------------------------------------------------------ 夹具

    private String snPrefix() {
        return "C2-" + RUN_ID + "-";
    }

    private String nameOf(String label) {
        return RUN_ID + "-" + label;
    }

    private int createGoodsWithTwoSkus(String label) {
        String sn = snPrefix() + label;
        GoodsAllinone request = createRequest(sn, nameOf(label));
        assertErrno(0, goodsService.create(request));
        Integer id = jdbcTemplate.queryForObject(
                "select id from litemall_goods where goods_sn = ? and deleted = 0", Integer.class, sn);
        assertNotNull(id, "夹具商品应创建成功");
        return id;
    }

    private GoodsAllinone createRequest(String sn, String name) {
        LitemallGoods goods = new LitemallGoods();
        goods.setGoodsSn(sn);
        goods.setName(name);
        goods.setCategoryId(CATEGORY_ID);
        goods.setPicUrl("");
        goods.setUnit("份");
        goods.setIsOnSale(true);
        goods.setSortOrder((short) 10);
        goods.setDetail("");

        LitemallGoodsSpecification half = specification("半斤");
        LitemallGoodsSpecification one = specification("一斤");

        GoodsAllinone request = new GoodsAllinone();
        request.setGoods(goods);
        request.setSpecifications(new LitemallGoodsSpecification[]{half, one});
        request.setAttributes(new org.linlinjava.litemall.db.domain.LitemallGoodsAttribute[0]);
        request.setProducts(new GoodsProductCommand[]{
                newSku("半斤", new BigDecimal("22.00"), 20),
                newSku("一斤", new BigDecimal("42.00"), 12)});
        return request;
    }

    private LitemallGoodsSpecification specification(String value) {
        LitemallGoodsSpecification specification = new LitemallGoodsSpecification();
        specification.setSpecification("规格");
        specification.setValue(value);
        specification.setPicUrl("");
        return specification;
    }

    private GoodsAllinone updateRequest(int goodsId, Integer version, String... extraSpecValues) {
        LitemallGoods goods = new LitemallGoods();
        goods.setId(goodsId);
        String sn = jdbcTemplate.queryForObject("select goods_sn from litemall_goods where id = ?", String.class, goodsId);
        String name = jdbcTemplate.queryForObject("select name from litemall_goods where id = ?", String.class, goodsId);
        goods.setGoodsSn(sn);
        goods.setName(name);
        goods.setCategoryId(CATEGORY_ID);
        goods.setPicUrl("");
        goods.setUnit("份");
        goods.setIsOnSale(true);
        goods.setDetail("");

        List<LitemallGoodsSpecification> specs = new ArrayList<>();
        specs.add(specification("半斤"));
        specs.add(specification("一斤"));
        for (String extra : extraSpecValues) {
            specs.add(specification(extra));
        }

        GoodsAllinone request = new GoodsAllinone();
        request.setGoods(goods);
        request.setVersion(version);
        request.setSpecifications(specs.toArray(new LitemallGoodsSpecification[0]));
        request.setAttributes(new org.linlinjava.litemall.db.domain.LitemallGoodsAttribute[0]);
        return request;
    }

    private GoodsProductCommand newSku(String value, BigDecimal price, int number) {
        GoodsProductCommand command = new GoodsProductCommand();
        command.setSpecifications(new String[]{value});
        command.setPrice(price);
        command.setNumber(number);
        command.setUrl("");
        return command;
    }

    private GoodsProductCommand updateSku(JxcProductView view, Integer expectedNumber) {
        GoodsProductCommand command = new GoodsProductCommand();
        command.setId(view.getId());
        command.setSpecifications(view.getSpecifications());
        command.setPrice(view.getPrice());
        command.setNumber(view.getNumber());
        command.setUrl(view.getUrl());
        command.setExpectedNumber(expectedNumber);
        return command;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> detail(int goodsId) {
        Object body = goodsService.detail(goodsId);
        Map<String, Object> map = (Map<String, Object>) body;
        assertEquals(Integer.valueOf(0), Integer.valueOf(((Number) map.get("errno")).intValue()), "详情接口应成功");
        return (Map<String, Object>) map.get("data");
    }

    @SuppressWarnings("unchecked")
    private List<JxcProductView> products(Map<String, Object> data) {
        return (List<JxcProductView>) data.get("products");
    }

    private Integer versionOf(Map<String, Object> data) {
        Object version = data.get("version");
        assertNotNull(version, "详情必须返回顶层 version");
        return Integer.valueOf(((Number) version).intValue());
    }

    private static void assertErrno(int expected, Object body) {
        assertNotNull(body, "接口不应返回 null");
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) body;
        Object errno = map.get("errno");
        assertNotNull(errno, "响应必须包含 errno");
        assertEquals(Integer.valueOf(expected), Integer.valueOf(((Number) errno).intValue()),
                "期望 errno=" + expected + "，实际响应 " + map);
    }
}
