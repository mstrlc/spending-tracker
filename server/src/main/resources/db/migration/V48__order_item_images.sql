-- The product's picture from the shop's email (an https address on the shop's site), shown next to the item. Sending
-- the order again without pictures keeps those of items of the same name.
ALTER TABLE order_items ADD COLUMN image_url text CHECK (image_url LIKE 'https://%');
