-- The payment reconciler looks for orders stuck in PAYMENT_PENDING every minute; this keeps that lookup small.
CREATE INDEX orders_payment_pending_idx ON orders (updated_at) WHERE status = 'PAYMENT_PENDING';
