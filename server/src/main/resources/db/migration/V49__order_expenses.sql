-- An order can belong to an expense directly: one already filed (from a bank row before the order's email came, or
-- entered by hand) when no pending row paid it. Its items then stand as the expense's line items, apart from the
-- expense's split. An order is paid by a pending row (bank_row_id, which keeps it once the row is filed) or by an
-- expense, never both.
ALTER TABLE orders
    ADD COLUMN expense_id uuid,
    ADD CONSTRAINT orders_expense_fk FOREIGN KEY (household_id, expense_id)
        REFERENCES expenses (household_id, id) ON DELETE SET NULL (expense_id),
    ADD CONSTRAINT orders_expense_id_key UNIQUE (expense_id),
    ADD CONSTRAINT orders_one_payment CHECK (bank_row_id IS NULL OR expense_id IS NULL);
