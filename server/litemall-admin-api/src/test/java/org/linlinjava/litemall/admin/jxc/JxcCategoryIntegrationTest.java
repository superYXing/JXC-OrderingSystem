package org.linlinjava.litemall.admin.jxc;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.admin.service.JxcCategoryService;
import org.linlinjava.litemall.admin.vo.CategoryVo;
import org.linlinjava.litemall.db.dao.JxcCatalogMapper;
import org.linlinjava.litemall.db.domain.LitemallCategory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * C1 分类切片的集成测试：单层分类校验、删除引用校验、单店 guard 串行化。
 *
 * 约束（见 docs/superpowers/plans/2026-11-02-catalog-member-content-implementation.md）：
 * 只跑本地隔离库 127.0.0.1:13306；夹具名称带唯一 runId；不 TRUNCATE、不清理既有数据。
 * 测试结束只把本次夹具逻辑删除。
 */
@SpringBootTest(properties = {
        "spring.datasource.druid.url=jdbc:mysql://127.0.0.1:13306/litemall?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&verifyServerCertificate=false&useSSL=false",
        "spring.datasource.druid.username=litemall",
        "spring.datasource.druid.password=litemall123456"
})
@WebAppConfiguration
public class JxcCategoryIntegrationTest {

    /** 本次运行唯一前缀：分类名上限 20 字，所以前缀要短且带运行唯一后缀。 */
    private static final String RUN_ID = "c1" + Long.toString(System.currentTimeMillis(), 36);
    private static final String NAME_PREFIX = RUN_ID + "-";

    @Autowired
    private JxcCategoryService categoryService;

    @Autowired
    private JxcCatalogMapper catalogMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private Environment environment;

    private TransactionTemplate transactionTemplate;

    @BeforeEach
    public void requireIsolatedDatabase() {
        String url = environment.getProperty("spring.datasource.druid.url");
        assertNotNull(url, "必须能读到数据源地址");
        assertTrue(url.contains("127.0.0.1:13306") || url.contains("jxc-mysql"), "只允许在本地隔离库上运行，实际为 " + url);
        transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @AfterEach
    public void removeFixtures() {
        // 只逻辑删除本次夹具，不动既有数据
        jdbcTemplate.update("update litemall_goods set deleted = 1 where name like ?", NAME_PREFIX + "%");
        jdbcTemplate.update("update litemall_category set deleted = 1 where name like ?", NAME_PREFIX + "%");
    }

    // ------------------------------------------------------------------ 1. guard 串行化

    @Test
    public void guardLockSerializesConcurrentWriters() throws Exception {
        final long holdMillis = 800L;
        final java.util.concurrent.CountDownLatch holding = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);

        Thread first = new Thread(new Runnable() {
            @Override
            public void run() {
                transactionTemplate.execute(status -> {
                    catalogMapper.lockCatalogGuard();
                    holding.countDown();
                    try {
                        release.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return null;
                });
            }
        }, "c1-guard-holder");
        first.start();

        assertTrue(holding.await(10, TimeUnit.SECONDS), "第一个写者应能立即取得 guard");

        long start = System.nanoTime();
        transactionTemplate.execute(status -> {
            catalogMapper.lockCatalogGuard();
            return null;
        });
        long waitedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        release.countDown();
        first.join(10_000L);

        assertTrue(waitedMillis >= holdMillis / 2, "第二个写者必须等待 guard 行锁，实际等待 " + waitedMillis + "ms");
    }

    // ------------------------------------------------------------------ 2. 同名并发

    @Test
    public void concurrentSameNameOnlyOneSucceeds() throws Exception {
        final String name = NAME_PREFIX + "并发同名";
        final CyclicBarrier barrier = new CyclicBarrier(2);
        final AtomicInteger created = new AtomicInteger();
        final AtomicInteger duplicated = new AtomicInteger();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Object>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(pool.submit((Callable<Object>) () -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    return categoryService.create(newCategory(name, 20));
                }));
            }
            for (Future<Object> future : futures) {
                int errno = errnoOf(future.get(30, TimeUnit.SECONDS));
                if (errno == 0) {
                    created.incrementAndGet();
                } else if (errno == 691) {
                    duplicated.incrementAndGet();
                } else {
                    fail("同名并发只允许成功或返回 691，实际 errno=" + errno);
                }
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, created.get(), "并发同名只能成功一次");
        assertEquals(1, duplicated.get(), "另一次必须返回 691");
        Integer rows = jdbcTemplate.queryForObject(
                "select count(*) from litemall_category where name = ? and deleted = 0", Integer.class, name);
        assertEquals(Integer.valueOf(1), rows, "库里同名有效分类只能有一条");
    }

    // ------------------------------------------------------------------ 3. 删除引用校验

    @Test
    public void offSaleGoodsBlocksCategoryDeletion() {
        int categoryId = createCategoryExpectOk(NAME_PREFIX + "待删分类");
        int fallbackCategoryId = createCategoryExpectOk(NAME_PREFIX + "备用分类");
        int goodsId = insertGoods(NAME_PREFIX + "下架商品", categoryId, false);

        assertErrno("下架商品仍应阻止删除分类", 690, categoryService.delete(categoryId));
        assertTrue(listCategoryIds().contains(categoryId), "被拒绝的删除不能留下部分写入，分类仍应存在");

        jdbcTemplate.update("update litemall_goods set category_id = ? where id = ?", fallbackCategoryId, goodsId);

        assertErrno("商品移走后应允许删除", 0, categoryService.delete(categoryId));
        assertFalse(listCategoryIds().contains(categoryId), "删除后的分类不应再出现在列表里");
    }

    @Test
    public void onSaleGoodsAlsoBlocksCategoryDeletion() {
        int categoryId = createCategoryExpectOk(NAME_PREFIX + "在售分类");
        insertGoods(NAME_PREFIX + "在售商品", categoryId, true);

        assertErrno("在售商品同样阻止删除", 690, categoryService.delete(categoryId));
    }

    // ------------------------------------------------------------------ 4. 删除与绑定商品竞态

    @Test
    public void deleteAndBindNeverLeaveDanglingReference() throws Exception {
        final int categoryId = createCategoryExpectOk(NAME_PREFIX + "竞态分类");
        final int goodsId = insertGoods(NAME_PREFIX + "竞态商品", null, true);

        final CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Object> deleter = pool.submit((Callable<Object>) () -> {
                barrier.await(10, TimeUnit.SECONDS);
                return categoryService.delete(categoryId);
            });
            Future<?> binder = pool.submit((Callable<Void>) () -> {
                barrier.await(10, TimeUnit.SECONDS);
                transactionTemplate.execute(status -> {
                    if (categoryService.lockForGoodsBinding(categoryId)) {
                        jdbcTemplate.update("update litemall_goods set category_id = ? where id = ?", categoryId, goodsId);
                    }
                    return null;
                });
                return null;
            });
            deleter.get(30, TimeUnit.SECONDS);
            binder.get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        Integer dangling = jdbcTemplate.queryForObject(
                "select count(*) from litemall_goods g left join litemall_category c on c.id = g.category_id " +
                        "where g.deleted = 0 and g.category_id = ? and (c.id is null or c.deleted = 1)",
                Integer.class, categoryId);
        assertEquals(Integer.valueOf(0), dangling, "删除与绑定并发后不允许出现指向已删分类的商品");
    }

    // ------------------------------------------------------------------ 5. 单层分类校验

    @Test
    public void secondLevelCategoryIsRejected() {
        LitemallCategory category = newCategory(NAME_PREFIX + "二级分类", 10);
        category.setLevel("L2");
        category.setPid(1005000);
        assertErrno("不再接受二级分类", 402, categoryService.create(category));
    }

    @Test
    public void blankAndTooLongNamesAreRejected() {
        LitemallCategory blank = newCategory("   ", 10);
        assertErrno("纯空白名称应被拒绝", 401, categoryService.create(blank));

        LitemallCategory tooLong = newCategory(NAME_PREFIX + "一二三四五六七八九十一二三四五六七八九十", 10);
        assertErrno("超过 20 字应被拒绝", 402, categoryService.create(tooLong));
    }

    @Test
    public void levelAndPidAreFilledByServer() {
        LitemallCategory category = newCategory("  " + NAME_PREFIX + "服务端填字段  ", 10);
        category.setLevel("L2");
        category.setPid(123456);
        Map<String, Object> body = asMap(categoryService.create(category));
        assertEquals(Integer.valueOf(402), Integer.valueOf(((Number) body.get("errno")).intValue()));

        LitemallCategory plain = newCategory("  " + NAME_PREFIX + "服务端填字段  ", 10);
        Map<String, Object> okBody = asMap(categoryService.create(plain));
        assertEquals(Integer.valueOf(0), Integer.valueOf(((Number) okBody.get("errno")).intValue()));

        Integer id = createdId(okBody);
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "select level, pid, name, sort_order from litemall_category where id = ?", id);
        assertEquals("L1", row.get("level"), "等级由服务端固定为 L1");
        assertEquals(Integer.valueOf(0), Integer.valueOf(((Number) row.get("pid")).intValue()), "父级由服务端固定为 0");
        assertEquals(NAME_PREFIX + "服务端填字段", row.get("name"), "名称去掉首尾空格");
    }

    @Test
    public void sortOrderDefaultsAndRangeIsChecked() {
        LitemallCategory noSort = newCategory(NAME_PREFIX + "默认排序", null);
        Map<String, Object> body = asMap(categoryService.create(noSort));
        assertEquals(Integer.valueOf(0), Integer.valueOf(((Number) body.get("errno")).intValue()));
        Integer id = createdId(body);
        Integer sortOrder = jdbcTemplate.queryForObject(
                "select sort_order from litemall_category where id = ?", Integer.class, id);
        assertEquals(Integer.valueOf(100), sortOrder, "默认排序为 100");

        LitemallCategory outOfRange = newCategory(NAME_PREFIX + "越界排序", -1);
        assertErrno("排序为负数应被拒绝", 402, categoryService.create(outOfRange));
    }

    @Test
    public void listIsFlatAndOrdered() {
        int high = createCategoryWithSort(NAME_PREFIX + "排序B", 5);
        int low = createCategoryWithSort(NAME_PREFIX + "排序A", 1);

        List<CategoryVo> list = categoryService.listFlat();
        assertFalse(list.isEmpty(), "分类列表不应为空");

        List<Integer> ids = new ArrayList<>();
        for (CategoryVo vo : list) {
            ids.add(vo.getId());
            assertNotNull(vo.getChildren(), "children 必须存在");
            assertTrue(vo.getChildren().isEmpty(), "单层分类不应有子节点");
        }
        int lowIndex = ids.indexOf(low);
        int highIndex = ids.indexOf(high);
        assertTrue(lowIndex < highIndex, "应按 sortOrder 升序，实际 low=" + lowIndex + " high=" + highIndex);
        assertTrue(lowIndex >= 0 && highIndex >= 0, "列表应包含新建分类");
    }

    // ------------------------------------------------------------------ 夹具与工具

    private LitemallCategory newCategory(String name, Integer sortOrder) {
        LitemallCategory category = new LitemallCategory();
        category.setName(name);
        // 上游 sort_order 为 tinyint(3) 有符号列，实体字段是 Byte，可用区间 0~127
        category.setSortOrder(sortOrder == null ? null : Byte.valueOf(sortOrder.byteValue()));
        category.setIconUrl("");
        return category;
    }

    private int createCategoryExpectOk(String name) {
        Map<String, Object> body = asMap(categoryService.create(newCategory(name, 10)));
        assertEquals(0, ((Number) body.get("errno")).intValue(), "创建分类应成功：" + name);
        return createdId(body);
    }

    private int createCategoryWithSort(String name, int sortOrder) {
        Map<String, Object> body = asMap(categoryService.create(newCategory(name, sortOrder)));
        assertEquals(0, ((Number) body.get("errno")).intValue(), "创建分类应成功：" + name);
        return createdId(body);
    }

    private int insertGoods(String name, Integer categoryId, boolean onSale) {
        jdbcTemplate.update(
                "insert into litemall_goods (goods_sn, name, category_id, is_on_sale, deleted, add_time, update_time) " +
                        "values (?, ?, ?, ?, 0, now(), now())",
                "SN-" + name, name, categoryId, onSale ? 1 : 0);
        return jdbcTemplate.queryForObject("select id from litemall_goods where goods_sn = ?", Integer.class,
                "SN-" + name);
    }

    private List<Integer> listCategoryIds() {
        List<Integer> ids = new ArrayList<>();
        for (CategoryVo vo : categoryService.listFlat()) {
            ids.add(vo.getId());
        }
        return ids;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object body) {
        assertNotNull(body, "接口不应返回 null");
        return (Map<String, Object>) body;
    }

    /** 新建接口把整条分类放在 data 里，这里取回自增 id。 */
    private static Integer createdId(Map<String, Object> body) {
        Object data = body.get("data");
        assertTrue(data instanceof LitemallCategory, "新建成功应返回分类对象");
        Integer id = ((LitemallCategory) data).getId();
        assertNotNull(id, "新建分类应回填自增 id");
        return id;
    }

    private static void assertErrno(String message, int expected, Object body) {
        assertEquals(Integer.valueOf(expected), errnoOf(body), message);
    }

    private static Integer errnoOf(Object body) {
        Object errno = asMap(body).get("errno");
        assertNotNull(errno, "响应必须包含 errno");
        return Integer.valueOf(((Number) errno).intValue());
    }
}
