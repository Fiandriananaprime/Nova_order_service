UPDATE orders
SET status = 'confirmed'
WHERE status IN ('processing', 'preparing');
