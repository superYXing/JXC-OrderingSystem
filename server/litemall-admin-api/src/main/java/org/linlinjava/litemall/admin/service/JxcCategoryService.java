package org.linlinjava.litemall.admin.service;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.linlinjava.litemall.admin.jxc.JxcResponseCode;
import org.linlinjava.litemall.admin.vo.CategoryVo;
import org.linlinjava.litemall.core.util.ResponseUtil;
import org.linlinjava.litemall.db.dao.JxcCatalogMapper;
import org.linlinjava.litemall.db.domain.JxcCategoryRow;
import org.linlinjava.litemall.db.domain.LitemallCategory;
import org.linlinjava.litemall.db.service.LitemallCategoryService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.List;

/**
 * 单层分类写操作。
 *
 * 设计要求（商品契约 v0.2 第 2、5、6 节）：
 * 1. 分类只使用一级：level 固定 L1、pid 固定 0，商品直接挂该分类；
 * 2. 分类写操作在单店 guard 行上 SELECT ... FOR UPDATE 串行化，避免同名并发与
 *    “分类刚删又挂商品”的竞态；不加 (name, deleted) 唯一键，保持逻辑删除；
 * 3. 删除前校验未删除商品引用（含已下架商品）。
 */
@Service
public class JxcCategoryService {
    private final Log logger = LogFactory.getLog(JxcCategoryService.class);

    /** 分类名称长度上限，去首尾空格后计算。 */
    public static final int NAME_MAX_LENGTH = 20;

    /** 上游 sort_order 是 tinyint(3) 有符号列，可用区间 0~127。 */
    public static final int SORT_ORDER_MIN = 0;
    public static final int SORT_ORDER_MAX = 127;
    public static final int SORT_ORDER_DEFAULT = 100;

    @Resource
    private JxcCatalogMapper catalogMapper;

    @Resource
    private LitemallCategoryService categoryService;

    /**
     * 新建分类：guard 锁内校验重名并插入，返回带自增 id 的分类。
     */
    @Transactional(rollbackFor = Exception.class)
    public Object create(LitemallCategory request) {
        Object error = validate(request, false);
        if (error != null) {
            return error;
        }
        if (lockGuard() == null) {
            return ResponseUtil.serious();
        }
        String name = normalizeName(request.getName());
        if (catalogMapper.countActiveCategoryByName(name, null) > 0) {
            return JxcResponseCode.categoryNameDuplicate();
        }

        LitemallCategory category = new LitemallCategory();
        category.setName(name);
        category.setKeywords(request.getKeywords() == null ? "" : request.getKeywords());
        category.setDesc(request.getDesc() == null ? "" : request.getDesc());
        category.setPicUrl(request.getPicUrl() == null ? "" : request.getPicUrl());
        category.setIconUrl(request.getIconUrl() == null ? "" : request.getIconUrl());
        category.setLevel("L1");
        category.setPid(0);
        category.setSortOrder(sortOrderOrDefault(request.getSortOrder()));
        catalogMapper.insertL1Category(category);
        logger.info("新增分类 id=" + category.getId() + " name=" + name);
        return ResponseUtil.ok(category);
    }

    /**
     * 修改分类名称/图标/排序；level 与 pid 由服务端固定，不接受前端改层级。
     */
    @Transactional(rollbackFor = Exception.class)
    public Object update(LitemallCategory request) {
        Object error = validate(request, true);
        if (error != null) {
            return error;
        }
        if (lockGuard() == null) {
            return ResponseUtil.serious();
        }
        Integer id = request.getId();
        String name = normalizeName(request.getName());
        if (catalogMapper.countActiveCategoryByName(name, id) > 0) {
            return JxcResponseCode.categoryNameDuplicate();
        }
        int rows = catalogMapper.updateCategoryBasic(id, name,
                request.getIconUrl() == null ? "" : request.getIconUrl(),
                request.getSortOrder() == null ? null : request.getSortOrder().intValue());
        if (rows == 0) {
            return ResponseUtil.updatedDataFailed();
        }
        return ResponseUtil.ok();
    }

    /**
     * 删除分类：仍有未删除商品（含已下架）时返回 690，否则逻辑删除。
     */
    @Transactional(rollbackFor = Exception.class)
    public Object delete(Integer id) {
        if (id == null) {
            return ResponseUtil.badArgument();
        }
        if (lockGuard() == null) {
            return ResponseUtil.serious();
        }
        if (catalogMapper.countActiveGoodsByCategory(id) > 0) {
            return JxcResponseCode.categoryHasGoods();
        }
        categoryService.deleteById(id);
        return ResponseUtil.ok();
    }

    /**
     * 扁平分类列表：单层，children 恒为空数组，按 sort_order、id 升序。
     *
     * 说明：上游演示数据里仍有 84 条未迁移的 L2 分类，本切片不执行数据迁移，
     * 因此这些历史行会按原 level 一并扁平返回（后台才能继续管理挂在它们下面的商品）；
     * 新建与编辑一律写入 L1，正式上架数据整理时再统一拍平。
     */
    public List<CategoryVo> listFlat() {
        List<JxcCategoryRow> rows = catalogMapper.listActiveCategories();
        List<CategoryVo> result = new ArrayList<>(rows.size());
        for (JxcCategoryRow row : rows) {
            CategoryVo vo = new CategoryVo();
            vo.setId(row.getId());
            vo.setName(row.getName());
            vo.setKeywords(row.getKeywords());
            vo.setDesc(row.getDesc());
            vo.setIconUrl(row.getIconUrl());
            vo.setPicUrl(row.getPicUrl());
            vo.setLevel(row.getLevel());
            vo.setPid(row.getPid());
            vo.setSortOrder(row.getSortOrder());
            vo.setChildren(new ArrayList<CategoryVo>());
            result.add(vo);
        }
        return result;
    }

    /**
     * 商品绑定分类时的守卫：取 guard 锁并确认分类仍有效。
     *
     * 供商品新增/编辑（C2）在同一事务内调用；返回 false 表示分类已被删除，调用方必须拒绝绑定，
     * 从而不会出现“分类刚删又挂商品”的悬挂引用。
     */
    @Transactional(propagation = Propagation.REQUIRED, rollbackFor = Exception.class)
    public boolean lockForGoodsBinding(Integer categoryId) {
        if (lockGuard() == null) {
            throw new IllegalStateException("jxc_catalog_guard 未初始化，请先应用 V001 迁移");
        }
        return categoryId != null && catalogMapper.countActiveCategory(categoryId) > 0;
    }

    /**
     * 参数校验：只接受单层分类与可编辑字段。
     * 放在服务层而不是控制器，既保证任何入口（网页、后续移动端）口径一致，也让集成测试不必经过 Shiro 拦截。
     */
    public Object validate(LitemallCategory category, boolean requireId) {
        if (category == null) {
            return ResponseUtil.badArgument();
        }
        if (requireId && category.getId() == null) {
            return ResponseUtil.badArgument();
        }

        String name = normalizeName(category.getName());
        if (StringUtils.isEmpty(name)) {
            return ResponseUtil.badArgument();
        }
        if (name.length() > NAME_MAX_LENGTH) {
            return ResponseUtil.badArgumentValue();
        }

        String level = category.getLevel();
        if (!StringUtils.isEmpty(level) && !"L1".equals(level)) {
            return ResponseUtil.badArgumentValue();
        }
        Integer pid = category.getPid();
        if (pid != null && pid != 0) {
            return ResponseUtil.badArgumentValue();
        }

        Byte sortOrder = category.getSortOrder();
        if (sortOrder != null && (sortOrder < SORT_ORDER_MIN || sortOrder > SORT_ORDER_MAX)) {
            return ResponseUtil.badArgumentValue();
        }
        return null;
    }

    private Integer lockGuard() {
        Integer guardId = catalogMapper.lockCatalogGuard();
        if (guardId == null) {
            logger.error("jxc_catalog_guard 缺少 id=1 的锁行，分类写操作不可用");
        }
        return guardId;
    }

    private String normalizeName(String name) {
        return name == null ? "" : name.trim();
    }

    private Byte sortOrderOrDefault(Byte sortOrder) {
        return sortOrder == null ? Byte.valueOf((byte) SORT_ORDER_DEFAULT) : sortOrder;
    }
}
