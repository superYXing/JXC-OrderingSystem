package org.linlinjava.litemall.admin.dto;

import org.linlinjava.litemall.db.domain.LitemallGoods;
import org.linlinjava.litemall.db.domain.LitemallGoodsAttribute;
import org.linlinjava.litemall.db.domain.LitemallGoodsSpecification;

/**
 * 商品整体提交体：商品基本信息 + 规格值字典 + 参数 + SKU 列表。
 *
 * C2 改动：
 * - products 改为 {@link GoodsProductCommand}，支持“新增 / 逻辑删除 / 更新”三分支与 expectedNumber 并发校验；
 * - 新增顶层 version：编辑必填，取自详情接口；创建时忽略（由数据库默认 0 开始）。
 */
public class GoodsAllinone {
    LitemallGoods goods;
    LitemallGoodsSpecification[] specifications;
    LitemallGoodsAttribute[] attributes;
    GoodsProductCommand[] products;
    Integer version;
    private java.util.List<Integer> categoryIds;

    public java.util.List<Integer> getCategoryIds() {
        return categoryIds;
    }

    public void setCategoryIds(java.util.List<Integer> categoryIds) {
        this.categoryIds = categoryIds;
    }

    public LitemallGoods getGoods() {
        return goods;
    }

    public void setGoods(LitemallGoods goods) {
        this.goods = goods;
    }

    public GoodsProductCommand[] getProducts() {
        return products;
    }

    public void setProducts(GoodsProductCommand[] products) {
        this.products = products;
    }

    public LitemallGoodsSpecification[] getSpecifications() {
        return specifications;
    }

    public void setSpecifications(LitemallGoodsSpecification[] specifications) {
        this.specifications = specifications;
    }

    public LitemallGoodsAttribute[] getAttributes() {
        return attributes;
    }

    public void setAttributes(LitemallGoodsAttribute[] attributes) {
        this.attributes = attributes;
    }

    public Integer getVersion() {
        return version;
    }

    public void setVersion(Integer version) {
        this.version = version;
    }

}
