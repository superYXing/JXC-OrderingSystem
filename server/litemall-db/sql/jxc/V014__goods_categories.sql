CREATE TABLE IF NOT EXISTS jxc_goods_category (
    goods_id INT NOT NULL,
    category_id INT NOT NULL,
    PRIMARY KEY (goods_id, category_id),
    KEY idx_goods_category_category (category_id, goods_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
