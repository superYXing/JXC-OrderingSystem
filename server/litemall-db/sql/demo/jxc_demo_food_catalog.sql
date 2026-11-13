-- 津乡厨演示用熟食商品数据（仅本地/演示环境）
--
-- 目的：上游种子数据是网易严选的床品、宠物用品，和熟食店完全不搭，
--       小程序点单页看起来不像津乡厨。这里按 docs/prototype/小程序原型.html
--       的商品清单写入 3 个分类、4 个商品、5 个 SKU。
--
-- 特性：
--   1. 可重复执行（ON DUPLICATE KEY UPDATE），不会产生重复数据；
--   2. 不动任何原有数据，只把非 JXC 前缀的商品置为下架（is_on_sale=0），
--      需要恢复见文件末尾的还原语句；
--   3. 会员价不落库：由 JxcPricingService 按普通价 × 0.88 实时计算，
--      这里只写普通价（retail_price 取该商品最低 SKU 普通价）。
--
-- 应用：
--   docker exec -i jxc-mysql-local mysql --default-character-set=utf8mb4 \
--     -ulitemall -plitemall123456 litemall < server/litemall-db/sql/demo/jxc_demo_food_catalog.sql

-- ------------------------------------------------------------------ 分类（单层：level=L1，pid=0）

INSERT INTO litemall_category (id, name, keywords, `desc`, pid, icon_url, pic_url, level, sort_order, deleted, add_time, update_time)
VALUES
  (2000001, '招牌热销', '招牌', '本店招牌，现卤现卖', 0, '', '', 'L1', 10, 0, NOW(), NOW()),
  (2000002, '熏卤系列', '熏卤', '老汤慢卤，古法熏制', 0, '', '', 'L1', 20, 0, NOW(), NOW()),
  (2000003, '扣碗系列', '扣碗', '传统扣碗，加热即食', 0, '', '', 'L1', 30, 0, NOW(), NOW())
ON DUPLICATE KEY UPDATE
  name = VALUES(name), keywords = VALUES(keywords), `desc` = VALUES(`desc`),
  pid = VALUES(pid), level = VALUES(level), sort_order = VALUES(sort_order),
  deleted = 0, update_time = NOW();

-- ------------------------------------------------------------------ 商品
-- retail_price = 该商品最低 SKU 普通价；unit 用于列表「/个」这类后缀

INSERT INTO litemall_goods (id, goods_sn, name, category_id, brand_id, gallery, keywords, brief, is_on_sale,
                            sort_order, pic_url, share_url, is_new, is_hot, unit, counter_price, retail_price,
                            detail, deleted, jxc_version, add_time, update_time)
VALUES
  (2100001, 'JXC-F-001', '招牌脱脂猪前蹄', 2000001, 1001000, '[]', '猪蹄,卤味,招牌',
   '老汤慢卤 4 小时，去骨脱脂，胶质弹牙', 1, 10, '', '', 1, 1, '个', 32.90, 32.90,
   '精选猪前蹄，老汤慢卤后古法熏制，冷吃热吃都合适。', 0, 0, NOW(), NOW()),
  (2100002, 'JXC-F-002', '手枪大鸡腿', 2000001, 1001000, '[]', '鸡腿,卤味',
   '整只带骨手枪腿，卤透入味', 1, 20, '', '', 0, 1, '个', 9.90, 9.90,
   '整只带骨手枪腿，老汤卤至脱骨，微波加热更香。', 0, 0, NOW(), NOW()),
  (2100003, 'JXC-F-003', '招牌脱脂猪头肉', 2000002, 1001000, '[]', '猪头肉,熏卤',
   '肥瘦相间，切片即食', 1, 10, '', '', 0, 1, '份', 28.90, 14.45,
   '招牌脱脂猪头肉，肥瘦相间不腻口，250g / 500g 两种规格。', 0, 0, NOW(), NOW()),
  (2100004, 'JXC-F-004', '四喜丸子', 2000003, 1001000, '[]', '丸子,扣碗',
   '手工摔打上劲，一碗四只', 1, 10, '', '', 0, 0, '碗', 26.90, 26.90,
   '手工摔打上劲的四喜丸子，配原汤扣碗，加热 15 分钟即可上桌。', 0, 0, NOW(), NOW())
ON DUPLICATE KEY UPDATE
  name = VALUES(name), category_id = VALUES(category_id), brief = VALUES(brief),
  is_on_sale = VALUES(is_on_sale), unit = VALUES(unit), retail_price = VALUES(retail_price),
  detail = VALUES(detail), deleted = 0, update_time = NOW();

-- ------------------------------------------------------------------ SKU（specifications 为 JSON 数组字符串）

INSERT INTO litemall_goods_product (id, goods_id, specifications, price, `number`, url, deleted, add_time, update_time)
VALUES
  (2200001, 2100001, '["1个"]', 32.90, 28, '', 0, NOW(), NOW()),
  (2200002, 2100002, '["1个"]', 9.90, 36, '', 0, NOW(), NOW()),
  (2200003, 2100003, '["250g"]', 14.45, 24, '', 0, NOW(), NOW()),
  (2200005, 2100003, '["500g"]', 28.90, 12, '', 0, NOW(), NOW()),
  (2200004, 2100004, '["1碗"]', 26.90, 18, '', 0, NOW(), NOW())
ON DUPLICATE KEY UPDATE
  goods_id = VALUES(goods_id), specifications = VALUES(specifications), price = VALUES(price),
  `number` = VALUES(`number`), deleted = 0, update_time = NOW();

-- ------------------------------------------------------------------ 规格值（后台编辑商品时用于 694 校验）

INSERT INTO litemall_goods_specification (id, goods_id, specification, value, pic_url, add_time, update_time, deleted)
VALUES
  (2300001, 2100001, '规格', '1个', '', NOW(), NOW(), 0),
  (2300002, 2100002, '规格', '1个', '', NOW(), NOW(), 0),
  (2300003, 2100003, '规格', '250g', '', NOW(), NOW(), 0),
  (2300005, 2100003, '规格', '500g', '', NOW(), NOW(), 0),
  (2300004, 2100004, '规格', '1碗', '', NOW(), NOW(), 0)
ON DUPLICATE KEY UPDATE
  goods_id = VALUES(goods_id), specification = VALUES(specification), value = VALUES(value),
  deleted = 0, update_time = NOW();

-- ------------------------------------------------------------------ 下架上游演示商品（不删除，随时可还原）

UPDATE litemall_goods
SET is_on_sale = 0, update_time = NOW()
WHERE deleted = 0 AND is_on_sale = 1 AND goods_sn NOT LIKE 'JXC-%';

-- 收起上游演示分类：否则小程序分类栏会列出 9 个没有任何商品的一级分类。
-- 分类没有上下架列，这里用逻辑删除；商品行原样保留（已下架），可随时还原。
UPDATE litemall_category
SET deleted = 1, update_time = NOW()
WHERE deleted = 0 AND id NOT BETWEEN 2000001 AND 2000009;

-- 还原上游演示数据（需要时手动执行）：
-- UPDATE litemall_goods SET is_on_sale = 1 WHERE deleted = 0 AND goods_sn NOT LIKE 'JXC-%';
-- UPDATE litemall_category SET deleted = 0 WHERE id NOT BETWEEN 2000001 AND 2000009;
