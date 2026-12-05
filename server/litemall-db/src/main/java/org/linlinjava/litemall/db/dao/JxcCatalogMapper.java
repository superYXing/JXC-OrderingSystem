package org.linlinjava.litemall.db.dao;

import org.apache.ibatis.annotations.Param;
import org.linlinjava.litemall.db.domain.JxcCategoryRow;
import org.linlinjava.litemall.db.domain.JxcSkuStock;
import org.linlinjava.litemall.db.domain.LitemallCategory;

import java.util.List;

/**
 * 本项目自定义目录 mapper：只承载上游生成 mapper 不提供的增量能力。
 *
 * 约束：不修改 MyBatis 生成文件；本接口 SQL 见同名 XML。
 * 锁顺序固定为 guard → goods → SKU（当前切片只用到 guard）。
 */
public interface JxcCatalogMapper {

    /**
     * 取单店目录写锁（固定行 id=1，SELECT ... FOR UPDATE）。
     * 必须在事务内调用；分类新增/改名/删除、商品分类绑定、商品创建都要先取此锁。
     *
     * @return 锁行 id；1 表示取得，null 表示锁行缺失（迁移未应用）
     */
    Integer lockCatalogGuard();

    /**
     * 读取商品聚合版本。
     */
    Integer readGoodsVersion(@Param("goodsId") Integer goodsId);

    /**
     * 按预期版本推进商品聚合版本（jxc_version = jxc_version + 1）。
     *
     * @return 受影响行数；0 表示版本已变化，调用方应返回 505 让前端刷新
     */
    int updateGoodsVersion(@Param("goodsId") Integer goodsId, @Param("expectedVersion") Integer expectedVersion);

    /**
     * 统计同层（pid=0）未删除分类中同名数量。
     */
    int countActiveCategoryByName(@Param("name") String name, @Param("excludeId") Integer excludeId);

    /**
     * 统计指向该分类的未删除商品数量（含已下架商品）。
     */
    List<Integer> selectGoodsIdsByCategories(@Param("ids") List<Integer> ids);

    List<Integer> selectExtraCategoryIds(@Param("goodsId") int goodsId);

    List<Integer> selectExtraCategoriesForGoods(@Param("ids") List<Integer> ids);

    int deleteExtraCategories(@Param("goodsId") int goodsId);

    int insertExtraCategory(@Param("goodsId") int goodsId, @Param("categoryId") int categoryId);

    int countActiveGoodsByCategory(@Param("categoryId") Integer categoryId);

    /**
     * 统计该分类存在且未删除。
     */
    int countActiveCategory(@Param("categoryId") Integer categoryId);

    /**
     * 扁平分类列表：只返回未删除记录，按 sort_order、id 升序。
     */
    List<JxcCategoryRow> listActiveCategories();

    /**
     * 新增单层分类并按自增回填 id。
     * 上游生成 mapper 未开启 useGeneratedKeys，这里显式回填。
     */
    int insertL1Category(LitemallCategory category);

    /**
     * 锁定商品行（SELECT ... FOR UPDATE），返回商品 id；不存在返回 null。
     * 锁顺序固定 guard → goods → SKU。
     */
    Integer lockGoods(@Param("goodsId") Integer goodsId);

    /**
     * 按 id 升序锁定该商品未删除的 SKU，返回 id 与当前库存。
     * 用于校验提交的 expectedNumber 是否仍等于库内库存。
     */
    List<JxcSkuStock> lockSkuStocks(@Param("goodsId") Integer goodsId);

    /**
     * 查某个 SKU 归属的商品 id（含已逻辑删除的行）；不存在返回 null。
     * 用于区分“SKU 属于别的商品（692）”与“该 SKU 在本商品下已被删除”。
     */
    Integer findSkuOwnerGoodsId(@Param("skuId") Integer skuId);

    /**
     * 统计该商品未删除的 SKU 数量。
     */
    int countActiveSkus(@Param("goodsId") Integer goodsId);

    /**
     * 更新 SKU 可编辑字段（价格、库存、图片），限定在指定商品与未删除行内。
     *
     * @return 受影响行数；0 表示 SKU 不属于该商品或已删除
     */
    int updateSkuBasic(@Param("skuId") Integer skuId,
                       @Param("goodsId") Integer goodsId,
                       @Param("price") java.math.BigDecimal price,
                       @Param("number") Integer number,
                       @Param("url") String url);

    /**
     * 逻辑删除 SKU，限定在指定商品与未删除行内。
     *
     * @return 受影响行数；0 表示 SKU 不属于该商品或已删除
     */
    int logicalDeleteSku(@Param("skuId") Integer skuId, @Param("goodsId") Integer goodsId);

    /**
     * 更新分类可编辑字段（名称/图标/排序），level 固定 L1、pid 固定 0。
     *
     * @return 受影响行数；0 表示分类不存在或已删除
     */
    int updateCategoryBasic(@Param("id") Integer id,
                            @Param("name") String name,
                            @Param("iconUrl") String iconUrl,
                            @Param("sortOrder") Integer sortOrder);
}
