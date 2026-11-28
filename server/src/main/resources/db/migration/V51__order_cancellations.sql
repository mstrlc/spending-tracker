-- A cancelled order (the shop's email says so: not picked up in time, or cancelled by the buyer) was never paid: it
-- isn't matched to anything and doesn't wait for a payment. The day its cancellation was read.
ALTER TABLE orders ADD COLUMN cancelled_on date;
