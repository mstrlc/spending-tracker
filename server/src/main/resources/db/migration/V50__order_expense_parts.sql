-- An order can be paid by several expenses: one card payment entered as one expense per category, the parts adding up
-- to the order's total. order_expenses replaces orders.expense_id (V49), whose links it takes over. An expense belongs
-- to one order at most; deleting it drops its link (the order keeps its other parts).
CREATE TABLE order_expenses (
    id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    household_id uuid NOT NULL,
    order_id     uuid NOT NULL,
    expense_id   uuid NOT NULL,
    UNIQUE (expense_id),
    FOREIGN KEY (household_id, order_id) REFERENCES orders (household_id, id) ON DELETE CASCADE,
    FOREIGN KEY (household_id, expense_id) REFERENCES expenses (household_id, id) ON DELETE CASCADE
);
CREATE INDEX order_expenses_order ON order_expenses (order_id);

CREATE TRIGGER audit AFTER INSERT OR UPDATE OR DELETE ON order_expenses
    FOR EACH ROW EXECUTE FUNCTION record_audit('order_expense');

INSERT INTO order_expenses (household_id, order_id, expense_id)
SELECT household_id, id, expense_id FROM orders WHERE expense_id IS NOT NULL;

ALTER TABLE orders DROP CONSTRAINT orders_one_payment, DROP COLUMN expense_id;

-- Of an order paid by several expenses, the one each product fell to: the expense whose amount its products make up.
ALTER TABLE order_items
    ADD COLUMN expense_id uuid,
    ADD CONSTRAINT order_items_expense_fk FOREIGN KEY (household_id, expense_id)
        REFERENCES expenses (household_id, id) ON DELETE SET NULL (expense_id);
