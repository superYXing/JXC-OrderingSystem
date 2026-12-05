-- 本地菜单的免费随单调料。已有商品和库存保留。
START TRANSACTION;

SELECT id FROM jxc_catalog_guard WHERE id = 1 FOR UPDATE;

INSERT INTO litemall_category (name, keywords, pid, icon_url, pic_url, level, sort_order, deleted, add_time, update_time)
SELECT '调料', '调料', 0, '', '', 'L1', 80, 0, NOW(), NOW()
WHERE NOT EXISTS (SELECT 1 FROM litemall_category WHERE name = '调料' AND pid = 0 AND deleted = 0);

SET @chili_category = (SELECT id FROM litemall_category WHERE name = '调料' AND pid = 0 AND deleted = 0 ORDER BY id LIMIT 1);
INSERT INTO litemall_goods (goods_sn, name, category_id, brand_id, gallery, keywords, brief, is_on_sale,
                            sort_order, pic_url, share_url, is_new, is_hot, unit, counter_price, retail_price,
                            detail, deleted, jxc_version, add_time, update_time)
SELECT 'JXC-COND-CHILI', '辣椒面', @chili_category, 0, '[]', '辣椒面,调料', '随单免费，每单最多 5 包',
       1, 90, '', '', 0, 0, '包', 0.00, 0.00, '', 0, 0, NOW(), NOW()
WHERE NOT EXISTS (SELECT 1 FROM litemall_goods WHERE goods_sn = 'JXC-COND-CHILI' AND deleted = 0);

SET @chili_goods = (SELECT id FROM litemall_goods WHERE goods_sn = 'JXC-COND-CHILI' AND deleted = 0 ORDER BY id LIMIT 1);
INSERT INTO litemall_goods_product (goods_id, specifications, price, number, url, add_time, update_time, deleted)
SELECT @chili_goods, '["1包"]', 0.00, 200, '', NOW(), NOW(), 0
WHERE NOT EXISTS (SELECT 1 FROM litemall_goods_product WHERE goods_id = @chili_goods AND deleted = 0);

INSERT INTO litemall_goods_specification (goods_id, specification, value, pic_url, add_time, update_time, deleted)
SELECT @chili_goods, '规格', '1包', '', NOW(), NOW(), 0
WHERE NOT EXISTS (SELECT 1 FROM litemall_goods_specification WHERE goods_id = @chili_goods AND deleted = 0);

COMMIT;
