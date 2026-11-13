package org.linlinjava.litemall.admin.dto;

import java.math.BigDecimal;

/**
 * 商品规格（SKU）编辑命令。
 *
 * 在生成的 LitemallGoodsProduct 之上补两个编辑语义字段：
 * - expectedNumber：读取时的库存，提交后服务端按行锁校验是否仍相等，防止用陈旧库存覆盖订单扣减；
 * - deleted：标记逻辑删除该 SKU（id 必填）。
 *
 * 三分支语义（商品契约 v0.2 第 3.3 节）：
 * id 为空 → 新增；id 存在且 deleted=true → 逻辑删除；其余 → 更新。
 * 派生会员价等只读字段不允许出现在这里。
 */
public class GoodsProductCommand {

    private Integer id;
    private String[] specifications;
    private BigDecimal price;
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

    public boolean isNew() {
        return id == null || id == 0;
    }

    public boolean isDeleted() {
        return Boolean.TRUE.equals(deleted);
    }
}
