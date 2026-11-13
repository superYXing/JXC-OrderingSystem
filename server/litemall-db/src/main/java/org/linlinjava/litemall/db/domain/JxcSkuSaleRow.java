package org.linlinjava.litemall.db.domain;

import java.math.BigDecimal;

/**
 * R09：下单事务内 FOR UPDATE 锁读得到的 SKU 行（当前读，成交依据）。
 *
 * 价格、库存、归属、删除标记均以取得 SKU 行锁之后的值为准；
 * 由 JxcOrderMapper.lockSkuForSale 填充。
 */
public class JxcSkuSaleRow {

    private Integer id;
    private Integer goodsId;
    private BigDecimal price;
    private Integer number;
    private String url;
    private Boolean deleted;

    public Integer getId() {
        return id;
    }

    public void setId(Integer id) {
        this.id = id;
    }

    public Integer getGoodsId() {
        return goodsId;
    }

    public void setGoodsId(Integer goodsId) {
        this.goodsId = goodsId;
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
}
