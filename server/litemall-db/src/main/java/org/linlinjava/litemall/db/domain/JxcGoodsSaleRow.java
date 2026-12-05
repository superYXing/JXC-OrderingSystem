package org.linlinjava.litemall.db.domain;

import java.math.BigDecimal;

/**
 * R09：下单事务内 FOR UPDATE 锁读得到的商品行（当前读，成交依据）。
 *
 * 只承载成交校验与订单快照所需的最小列；由 JxcOrderMapper.lockGoodsForSale 填充。
 * 任何字段以取得商品行锁之后的值为准，不使用事务快照里的旧数据。
 */
public class JxcGoodsSaleRow {

    private Integer id;
    private String name;
    private String goodsSn;
    private String picUrl;
    private Boolean isOnSale;
    private Boolean cutEnabled;
    private Boolean deleted;

    public Integer getId() {
        return id;
    }

    public void setId(Integer id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getGoodsSn() {
        return goodsSn;
    }

    public void setGoodsSn(String goodsSn) {
        this.goodsSn = goodsSn;
    }

    public String getPicUrl() {
        return picUrl;
    }

    public void setPicUrl(String picUrl) {
        this.picUrl = picUrl;
    }

    public Boolean getCutEnabled() {
        return cutEnabled;
    }

    public void setCutEnabled(Boolean cutEnabled) {
        this.cutEnabled = cutEnabled;
    }

    public Boolean getIsOnSale() {
        return isOnSale;
    }

    public void setIsOnSale(Boolean isOnSale) {
        this.isOnSale = isOnSale;
    }

    public Boolean getDeleted() {
        return deleted;
    }

    public void setDeleted(Boolean deleted) {
        this.deleted = deleted;
    }
}
