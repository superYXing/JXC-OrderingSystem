ALTER TABLE litemall_goods ADD COLUMN cut_enabled BIT(1) NOT NULL DEFAULT b'1' AFTER is_on_sale;
UPDATE litemall_goods SET cut_enabled = b'0' WHERE goods_sn = 'JXC-COND-CHILI';
