package org.linlinjava.litemall.admin.vo;

import java.math.BigDecimal;

/**
 * 后台商品详情里的 SKU 视图。
 *
 * 与生成的 LitemallGoodsProduct 相比多一个 expectedNumber：前端编辑时把读到的库存原样带回，
 * 服务端据此判断期间是否有订单扣减（商品契约 v0.2 第 5 节）。
 */
public class JxcProductView {

    private Integer id;
    private String[] specifications;
    private BigDecimal price;
    /** 派生会员价（只读）：普通价 × 0.88，后台仅展示实时预览。 */
    private BigDecimal memberPrice;
    private Integer number;
    private String url;
    private Boolean deleted;
    private Integer expectedNumber;

    public Integer getId() {
        return id;
    }

    public void setId(Integer id) {
        this.id = id;
    }

    public String[] getSpecifications() {
        return specifications;
    }

    public void setSpecifications(String[] specifications) {
        this.specifications = specifications;
    }

    public BigDecimal getPrice() {
        return price;
    }

    public void setPrice(BigDecimal price) {
        this.price = price;
    }

    public BigDecimal getMemberPrice() {
        return memberPrice;
    }

    public void setMemberPrice(BigDecimal memberPrice) {
        this.memberPrice = memberPrice;
    }

    public Integer getNumber() {
        return number;
    }

    public void setNumber(Integer number) {
        this.number = number;
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public Boolean getDeleted() {
        return deleted;
    }

    public void setDeleted(Boolean deleted) {
        this.deleted = deleted;
    }

    public Integer getExpectedNumber() {
        return expectedNumber;
    }

    public void setExpectedNumber(Integer expectedNumber) {
        this.expectedNumber = expectedNumber;
    }
}
