package org.linlinjava.litemall.db.domain;

/**
 * SKU 行锁读取结果：只带 id 与当前库存。
 *
 * 用于编辑商品时按 id 升序 SELECT ... FOR UPDATE，再校验提交的 expectedNumber 是否仍然相等。
 */
public class JxcSkuStock {

    private Integer id;
    private Integer number;

    public Integer getId() {
        return id;
    }

    public void setId(Integer id) {
        this.id = id;
    }

    public Integer getNumber() {
        return number;
    }

    public void setNumber(Integer number) {
        this.number = number;
    }
}
