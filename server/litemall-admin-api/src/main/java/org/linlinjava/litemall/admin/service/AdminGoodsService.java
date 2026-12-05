package org.linlinjava.litemall.admin.service;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.linlinjava.litemall.admin.dto.GoodsAllinone;
import org.linlinjava.litemall.admin.dto.GoodsProductCommand;
import org.linlinjava.litemall.admin.jxc.JxcResponseCode;
import org.linlinjava.litemall.admin.vo.CatVo;
import org.linlinjava.litemall.admin.vo.JxcProductView;
import org.linlinjava.litemall.core.jxc.JxcPricingService;
import org.linlinjava.litemall.core.jxc.JxcCartOptions;
import org.linlinjava.litemall.core.qcode.QCodeService;
import org.linlinjava.litemall.core.util.ResponseUtil;
import org.linlinjava.litemall.db.dao.JxcCatalogMapper;
import org.linlinjava.litemall.db.domain.*;
import org.linlinjava.litemall.db.service.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.linlinjava.litemall.admin.util.AdminResponseCode.GOODS_NAME_EXIST;

/**
 * 后台商品管理。
 *
 * C2 相对上游的变化（见商品契约 v0.2 第 3、5、6 节）：
 * 1. SKU 支持三分支：不带 id 新增、id + deleted=true 逻辑删除、其余更新；不再限制“只能改价格/库存/图片”，
 *    但商品归属与规格值集合仍严格校验；
 * 2. 并发：写操作按 guard → goods → SKU（id 升序）取锁；商品用 jxc_version 聚合版本，SKU 用 expectedNumber，
 *    任一不符返回 505 让前端刷新，避免用陈旧页面覆盖订单扣减；
 * 3. 整个编辑在一个事务内，任一 SKU 校验失败整体回滚，不留部分写入；
 * 4. 商品重名校验改为“未删除即算重名”，下架商品的名字不能被新商品占用（611）；
 * 5. 详情返回顶层 version 与每个 SKU 的 expectedNumber。
 */
@Service
public class AdminGoodsService {
    private final Log logger = LogFactory.getLog(AdminGoodsService.class);

    @Autowired
    private JxcPricingService pricingService;
    @Autowired
    private LitemallGoodsService goodsService;
    @Autowired
    private LitemallGoodsSpecificationService specificationService;
    @Autowired
    private LitemallGoodsAttributeService attributeService;
    @Autowired
    private LitemallGoodsProductService productService;
    @Autowired
    private LitemallCategoryService categoryService;
    @Autowired
    private LitemallBrandService brandService;
    @Autowired
    private LitemallCartService cartService;
    @Autowired
    private QCodeService qCodeService;
    @Autowired
    private JxcCatalogMapper catalogMapper;

    public Object list(Integer goodsId, String goodsSn, String name,
                       Integer page, Integer limit, String sort, String order) {
        return listByCategory(goodsId, goodsSn, name, null, page, limit, sort, order);
    }

    public Object listByCategory(Integer goodsId, String goodsSn, String name, Integer categoryId,
                       Integer page, Integer limit, String sort, String order) {
        List<LitemallGoods> goodsList = goodsService.queryAdmin(goodsId, goodsSn, name, categoryId, page, limit, sort, order);
        return ResponseUtil.okList(goodsList);
    }

    /**
     * 参数校验（与是否新建无关的部分），业务性校验见 {@link #validateSkus} 与 {@link #checkVersion}。
     */
    private Object validate(GoodsAllinone goodsAllinone) {
        if (goodsAllinone == null || goodsAllinone.getGoods() == null) {
            return ResponseUtil.badArgument();
        }
        LitemallGoods goods = goodsAllinone.getGoods();
        String name = goods.getName();
        if (StringUtils.isEmpty(name)) {
            return ResponseUtil.badArgument();
        }
        String goodsSn = goods.getGoodsSn();
        if (StringUtils.isEmpty(goodsSn)) {
            return ResponseUtil.badArgument();
        }
        // 品牌商可以不设置，如果设置则需要验证品牌商存在
        Integer brandId = goods.getBrandId();
        if (brandId != null && brandId != 0) {
            if (brandService.findById(brandId) == null) {
                return ResponseUtil.badArgumentValue();
            }
        }
        // 分类可以不设置，如果设置则需要验证分类存在
        Integer categoryId = goods.getCategoryId();
        if (categoryId != null && categoryId != 0) {
            if (categoryService.findById(categoryId) == null) {
                return ResponseUtil.badArgumentValue();
            }
        }

        LitemallGoodsAttribute[] attributes = goodsAllinone.getAttributes();
        if (attributes != null) {
            for (LitemallGoodsAttribute attribute : attributes) {
                if (StringUtils.isEmpty(attribute.getAttribute()) || StringUtils.isEmpty(attribute.getValue())) {
                    return ResponseUtil.badArgument();
                }
            }
        }

        LitemallGoodsSpecification[] specifications = goodsAllinone.getSpecifications();
        if (specifications == null || specifications.length == 0) {
            return ResponseUtil.badArgument();
        }
        Set<String> specValues = new HashSet<>();
        for (LitemallGoodsSpecification specification : specifications) {
            if (StringUtils.isEmpty(specification.getSpecification()) || StringUtils.isEmpty(specification.getValue())) {
                return ResponseUtil.badArgument();
            }
            if (!specValues.add(specification.getValue().trim())) {
                // 同一商品内规格值不允许重复
                return ResponseUtil.badArgumentValue();
            }
        }

        GoodsProductCommand[] products = goodsAllinone.getProducts();
        if (products == null || products.length == 0) {
            return ResponseUtil.badArgument();
        }
        for (GoodsProductCommand product : products) {
            if (product.isDeleted()) {
                continue;
            }
            Integer number = product.getNumber();
            if (number == null || number < 0) {
                return ResponseUtil.badArgument();
            }
            BigDecimal price = product.getPrice();
            if (price == null || (JxcCartOptions.isChili(goodsSn) ? price.signum() != 0 : price.signum() <= 0)) {
                return ResponseUtil.badArgumentValue();
            }
            if (price.scale() > 2) {
                return ResponseUtil.badArgumentValue();
            }
            String[] productSpecifications = product.getSpecifications();
            if (productSpecifications == null || productSpecifications.length == 0) {
                return ResponseUtil.badArgument();
            }
        }
        return null;
    }

    /**
     * SKU 规格一致性：每个可售 SKU 的规格值都必须出现在本次提交的规格值集合里，且组合不重复（694）。
     */
    private Object validateSkus(GoodsAllinone goodsAllinone) {
        Set<String> specValues = new LinkedHashSet<>();
        for (LitemallGoodsSpecification specification : goodsAllinone.getSpecifications()) {
            if (!Boolean.TRUE.equals(specification.getDeleted())) {
                specValues.add(specification.getValue().trim());
            }
        }
        Set<String> combinations = new HashSet<>();
        for (GoodsProductCommand product : goodsAllinone.getProducts()) {
            if (product.isDeleted()) {
                continue;
            }
            String[] values = product.getSpecifications();
            for (String value : values) {
                if (!specValues.contains(value.trim())) {
                    return ResponseUtil.fail(JxcResponseCode.SKU_SPECIFICATION_MISMATCH,
                            "规格值不在规格集合内：" + value);
                }
            }
            if (!combinations.add(String.join("/", values).trim())) {
                return ResponseUtil.fail(JxcResponseCode.SKU_SPECIFICATION_MISMATCH, "同一商品内规格组合重复");
            }
        }
        return null;
    }

    /**
     * 编辑商品：SKU 三分支 + 版本/库存并发校验，单事务。
     */
    @Transactional(rollbackFor = Exception.class)
    public Object update(GoodsAllinone goodsAllinone) {
        Object error = validate(goodsAllinone);
        if (error != null) {
            return error;
        }
        LitemallGoods goods = goodsAllinone.getGoods();
        Integer goodsId = goods.getId();
        if (goodsId == null) {
            return ResponseUtil.badArgument();
        }
        Integer expectedVersion = goodsAllinone.getVersion();
        if (expectedVersion == null) {
            // 编辑必须带版本，避免整份覆盖并发修改
            return ResponseUtil.badArgument();
        }
        error = validateSkus(goodsAllinone);
        if (error != null) {
            return error;
        }

        // 锁顺序：guard → goods → SKU（id 升序）
        if (catalogMapper.lockCatalogGuard() == null) {
            return ResponseUtil.serious();
        }
        var categoryIds = goodsAllinone.getCategoryIds();
        if (categoryIds != null) {
            if (categoryIds.isEmpty() || categoryIds.stream().anyMatch(id -> id == null || id <= 0
                    || catalogMapper.countActiveCategory(id) == 0)) {
                return ResponseUtil.badArgumentValue();
            }
            goods.setCategoryId(categoryIds.getFirst());
        }
        if (catalogMapper.lockGoods(goodsId) == null) {
            return ResponseUtil.badArgumentValue();
        }
        Integer currentVersion = catalogMapper.readGoodsVersion(goodsId);
        if (!expectedVersion.equals(currentVersion)) {
            return ResponseUtil.updatedDataFailed();
        }
        Map<Integer, Integer> stocks = new HashMap<>();
        for (JxcSkuStock stock : catalogMapper.lockSkuStocks(goodsId)) {
            stocks.put(stock.getId(), stock.getNumber());
        }

        error = checkSkuOwnershipAndStock(goodsId, goodsAllinone.getProducts(), stocks);
        if (error != null) {
            return error;
        }
        error = checkRemainingSkuCount(goodsAllinone.getProducts(), stocks);
        if (error != null) {
            return error;
        }

        // 规格值字典：新增插入 / 标记删除逻辑删 / 其余只改图片
        for (LitemallGoodsSpecification specification : goodsAllinone.getSpecifications()) {
            if (specification.getId() == null || specification.getId() == 0) {
                specification.setId(null);
                specification.setGoodsId(goodsId);
                specification.setDeleted(false);
                specificationService.add(specification);
            } else if (Boolean.TRUE.equals(specification.getDeleted())) {
                specificationService.deleteById(specification.getId());
            } else {
                // 只允许改图片，避免把规格名/值直接改掉导致 SKU 引用错乱
                specification.setSpecification(null);
                specification.setValue(null);
                specificationService.updateById(specification);
            }
        }

        // SKU 三分支
        for (GoodsProductCommand command : goodsAllinone.getProducts()) {
            if (command.isDeleted()) {
                if (command.isNew()) {
                    continue;
                }
                if (catalogMapper.logicalDeleteSku(command.getId(), goodsId) == 0) {
                    throw new IllegalStateException("SKU 逻辑删除失败：" + command.getId());
                }
                continue;
            }
            if (command.isNew()) {
                LitemallGoodsProduct product = toEntity(command, goodsId);
                productService.add(product);
                command.setId(product.getId());
                continue;
            }
            if (catalogMapper.updateSkuBasic(command.getId(), goodsId, command.getPrice(), command.getNumber(),
                    command.getUrl() == null ? "" : command.getUrl()) == 0) {
                throw new IllegalStateException("SKU 更新失败：" + command.getId());
            }
        }

        List<LitemallGoodsProduct> activeProducts = productService.queryByGid(goodsId);
        goods.setRetailPrice(lowestPrice(activeProducts));

        // 分享图：保持上游行为，失败不阻断保存
        try {
            String url = qCodeService.createGoodShareImage(goodsId.toString(), goods.getPicUrl(), goods.getName());
            goods.setShareUrl(url);
        } catch (Exception e) {
            logger.warn("生成商品分享图失败，忽略：" + e.getMessage());
        }

        if (goodsService.updateById(goods) == 0) {
            throw new IllegalStateException("更新商品失败");
        }
        // 版本推进：持有商品行锁期间不会有其他写者，返回 0 说明数据被绕过协议修改
        if (catalogMapper.updateGoodsVersion(goodsId, expectedVersion) == 0) {
            throw new IllegalStateException("商品版本更新失败");
        }

        // 购物车缓存的价格与名称同步；已删除的 SKU 不动购物车行，由结算侧剔除
        for (LitemallGoodsProduct product : activeProducts) {
            cartService.updateProduct(product.getId(), goods.getGoodsSn(), goods.getName(),
                    product.getPrice(), product.getUrl());
        }

        for (LitemallGoodsAttribute attribute : emptyIfNull(goodsAllinone.getAttributes())) {
            if (attribute.getId() == null || attribute.getId().equals(0)) {
                attribute.setGoodsId(goodsId);
                attributeService.add(attribute);
            } else if (Boolean.TRUE.equals(attribute.getDeleted())) {
                attributeService.deleteById(attribute.getId());
            } else {
                attributeService.updateById(attribute);
            }
        }

        saveExtraCategories(goods.getId(), categoryIds);
        return ResponseUtil.ok();
    }

    /**
     * SKU 归属与库存校验：跨商品 id → 692；同商品已删除 SKU 再更新 → 505；expectedNumber 不符 → 505。
     */
    private Object checkSkuOwnershipAndStock(Integer goodsId, GoodsProductCommand[] products,
                                             Map<Integer, Integer> stocks) {
        for (GoodsProductCommand product : products) {
            if (product.isNew()) {
                continue;
            }
            Integer skuId = product.getId();
            if (!stocks.containsKey(skuId)) {
                Integer owner = catalogMapper.findSkuOwnerGoodsId(skuId);
                if (owner == null || !owner.equals(goodsId)) {
                    return ResponseUtil.fail(JxcResponseCode.SKU_NOT_BELONG_TO_GOODS,
                            "规格不属于该商品：" + skuId);
                }
                // 同商品但已删除：删除请求幂等放过，更新请求要求刷新
                if (!product.isDeleted()) {
                    return ResponseUtil.updatedDataFailed();
                }
                continue;
            }
            if (product.isDeleted()) {
                continue;
            }
            Integer expectedNumber = product.getExpectedNumber();
            if (expectedNumber == null) {
                return ResponseUtil.badArgument();
            }
            if (!expectedNumber.equals(stocks.get(skuId))) {
                return ResponseUtil.updatedDataFailed();
            }
        }
        return null;
    }

    /**
     * 至少保留一个可售 SKU，避免商品变成不可购买的死数据。
     */
    private Object checkRemainingSkuCount(GoodsProductCommand[] products, Map<Integer, Integer> stocks) {
        int remaining = stocks.size();
        for (GoodsProductCommand product : products) {
            if (product.isNew() && !product.isDeleted()) {
                remaining++;
            } else if (!product.isNew() && product.isDeleted() && stocks.containsKey(product.getId())) {
                remaining--;
            }
        }
        if (remaining <= 0) {
            return ResponseUtil.badArgumentValue();
        }
        return null;
    }

    private LitemallGoodsProduct toEntity(GoodsProductCommand command, Integer goodsId) {
        LitemallGoodsProduct product = new LitemallGoodsProduct();
        product.setGoodsId(goodsId);
        product.setSpecifications(command.getSpecifications());
        product.setPrice(command.getPrice());
        product.setNumber(command.getNumber());
        product.setUrl(command.getUrl() == null ? "" : command.getUrl());
        product.setDeleted(false);
        return product;
    }

    private BigDecimal lowestPrice(List<LitemallGoodsProduct> products) {
        BigDecimal lowest = null;
        for (LitemallGoodsProduct product : products) {
            BigDecimal price = product.getPrice();
            if (price == null) {
                continue;
            }
            if (lowest == null || price.compareTo(lowest) < 0) {
                lowest = price;
            }
        }
        // retail_price 非空列：没有可售 SKU 时保持 0，等待下一次补齐
        return lowest == null ? BigDecimal.ZERO : lowest;
    }

    private LitemallGoodsAttribute[] emptyIfNull(LitemallGoodsAttribute[] attributes) {
        return attributes == null ? new LitemallGoodsAttribute[0] : attributes;
    }

    @Transactional(rollbackFor = Exception.class)
    public Object delete(LitemallGoods goods) {
        Integer id = goods.getId();
        if (id == null) {
            return ResponseUtil.badArgument();
        }

        Integer gid = goods.getId();
        goodsService.deleteById(gid);
        specificationService.deleteByGid(gid);
        attributeService.deleteByGid(gid);
        productService.deleteByGid(gid);
        catalogMapper.deleteExtraCategories(gid);
        return ResponseUtil.ok();
    }

    private void saveExtraCategories(int goodsId, List<Integer> categoryIds) {
        if (categoryIds == null) return;
        catalogMapper.deleteExtraCategories(goodsId);
        categoryIds.stream().distinct().skip(1)
                .forEach(id -> catalogMapper.insertExtraCategory(goodsId, id));
    }

    @Transactional(rollbackFor = Exception.class)
    public Object create(GoodsAllinone goodsAllinone) {
        Object error = validate(goodsAllinone);
        if (error != null) {
            return error;
        }
        error = validateSkus(goodsAllinone);
        if (error != null) {
            return error;
        }

        LitemallGoods goods = goodsAllinone.getGoods();
        LitemallGoodsAttribute[] attributes = emptyIfNull(goodsAllinone.getAttributes());
        LitemallGoodsSpecification[] specifications = goodsAllinone.getSpecifications();
        GoodsProductCommand[] products = goodsAllinone.getProducts();

        // 名称唯一性在 guard 锁内校验，避免并发创建同名商品
        if (catalogMapper.lockCatalogGuard() == null) {
            return ResponseUtil.serious();
        }
        var categoryIds = goodsAllinone.getCategoryIds();
        if (categoryIds != null) {
            if (categoryIds.isEmpty() || categoryIds.stream().anyMatch(id -> id == null || id <= 0
                    || catalogMapper.countActiveCategory(id) == 0)) {
                return ResponseUtil.badArgumentValue();
            }
            goods.setCategoryId(categoryIds.getFirst());
        }
        String name = goods.getName();
        if (goodsService.checkExistByName(name)) {
            return ResponseUtil.fail(GOODS_NAME_EXIST, "商品名已经存在");
        }

        List<LitemallGoodsProduct> initialProducts = new ArrayList<>(products.length);
        for (GoodsProductCommand command : products) {
            if (command.isDeleted()) {
                continue;
            }
            initialProducts.add(toEntity(command, null));
        }
        goods.setRetailPrice(lowestPrice(initialProducts));

        // 商品基本信息表litemall_goods
        goods.setCutEnabled(JxcCartOptions.allowsCut(goods.getGoodsSn(), goods.getCutEnabled()));
        goodsService.add(goods);
        saveExtraCategories(goods.getId(), categoryIds);

        //将生成的分享图片地址写入数据库
        try {
            String url = qCodeService.createGoodShareImage(goods.getId().toString(), goods.getPicUrl(), goods.getName());
            if (!StringUtils.isEmpty(url)) {
                goods.setShareUrl(url);
                if (goodsService.updateById(goods) == 0) {
                    throw new IllegalStateException("更新商品失败");
                }
            }
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            logger.warn("生成商品分享图失败，忽略：" + e.getMessage());
        }

        // 商品规格表litemall_goods_specification
        for (LitemallGoodsSpecification specification : specifications) {
            if (Boolean.TRUE.equals(specification.getDeleted())) {
                continue;
            }
            specification.setId(null);
            specification.setGoodsId(goods.getId());
            specification.setDeleted(false);
            specificationService.add(specification);
        }

        // 商品参数表litemall_goods_attribute
        for (LitemallGoodsAttribute attribute : attributes) {
            attribute.setGoodsId(goods.getId());
            attributeService.add(attribute);
        }

        // 商品货品表litemall_goods_product
        for (GoodsProductCommand command : products) {
            if (command.isDeleted()) {
                continue;
            }
            LitemallGoodsProduct product = toEntity(command, goods.getId());
            productService.add(product);
            command.setId(product.getId());
        }
        return ResponseUtil.ok();
    }

    public Object list2() {
        // http://element-cn.eleme.io/#/zh-CN/component/cascader
        // 管理员设置“所属分类”
        List<LitemallCategory> l1CatList = categoryService.queryL1();
        List<CatVo> categoryList = new ArrayList<>(l1CatList.size());

        for (LitemallCategory l1 : l1CatList) {
            CatVo l1CatVo = new CatVo();
            l1CatVo.setValue(l1.getId());
            l1CatVo.setLabel(l1.getName());

            List<LitemallCategory> l2CatList = categoryService.queryByPid(l1.getId());
            List<CatVo> children = new ArrayList<>(l2CatList.size());
            for (LitemallCategory l2 : l2CatList) {
                CatVo l2CatVo = new CatVo();
                l2CatVo.setValue(l2.getId());
                l2CatVo.setLabel(l2.getName());
                children.add(l2CatVo);
            }
            l1CatVo.setChildren(children);

            categoryList.add(l1CatVo);
        }

        // http://element-cn.eleme.io/#/zh-CN/component/select
        // 管理员设置“所属品牌商”
        List<LitemallBrand> list = brandService.all();
        List<Map<String, Object>> brandList = new ArrayList<>(l1CatList.size());
        for (LitemallBrand brand : list) {
            Map<String, Object> b = new HashMap<>(2);
            b.put("value", brand.getId());
            b.put("label", brand.getName());
            brandList.add(b);
        }

        Map<String, Object> data = new HashMap<>();
        data.put("categoryList", categoryList);
        data.put("brandList", brandList);
        return ResponseUtil.ok(data);
    }

    /**
     * 商品详情：额外返回顶层 version（编辑时必须原样回传）与每个 SKU 的 expectedNumber。
     */
    public Object detail(Integer id) {
        LitemallGoods goods = goodsService.findById(id);
        if (goods == null) {
            return ResponseUtil.badArgumentValue();
        }
        List<LitemallGoodsProduct> products = productService.queryByGid(id);
        List<LitemallGoodsSpecification> specifications = specificationService.queryByGid(id);
        List<LitemallGoodsAttribute> attributes = attributeService.queryByGid(id);

        List<JxcProductView> productViews = new ArrayList<>(products.size());
        for (LitemallGoodsProduct product : products) {
            JxcProductView view = new JxcProductView();
            view.setId(product.getId());
            view.setSpecifications(product.getSpecifications());
            view.setPrice(product.getPrice());
            view.setMemberPrice(pricingService.resolveGoodsPrice(goods.getGoodsSn(), product.getPrice(), null).getMemberPrice());
            view.setNumber(product.getNumber());
            view.setUrl(product.getUrl());
            view.setDeleted(product.getDeleted());
            view.setExpectedNumber(product.getNumber());
            productViews.add(view);
        }

        Integer categoryId = goods.getCategoryId();
        LitemallCategory category = categoryId == null ? null : categoryService.findById(categoryId);
        Integer[] categoryIds = new Integer[]{};
        if (category != null) {
            categoryIds = new Integer[]{category.getPid(), categoryId};
        }

        Map<String, Object> data = new HashMap<>();
        data.put("goods", goods);
        data.put("specifications", specifications);
        data.put("products", productViews);
        data.put("attributes", attributes);
        data.put("categoryIds", categoryIds);
        var assigned = new java.util.LinkedHashSet<Integer>();
        if (category != null) assigned.add(categoryId);
        assigned.addAll(catalogMapper.selectExtraCategoryIds(id));
        data.put("assignedCategoryIds", assigned);
        data.put("version", catalogMapper.readGoodsVersion(id));

        return ResponseUtil.ok(data);
    }

}
