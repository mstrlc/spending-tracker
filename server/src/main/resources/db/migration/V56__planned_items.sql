-- Money the household expects to come or go, for the forecast: a salary from a month on, family support until another,
-- a one-off like a wedding. Recurring payments to merchants stay in recurring_payments and everyday spending is
-- estimated from the ledger, so this holds only what neither can know. An expense can be paid from a goal: what the
-- goal claims then goes down with it.

CREATE TABLE planned_items (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    household_id    uuid        NOT NULL REFERENCES households (id) ON DELETE CASCADE,
    kind            text        NOT NULL CHECK (kind IN ('income', 'expense')),
    name            text        NOT NULL,
    amount_minor    bigint      NOT NULL CHECK (amount_minor > 0),
    -- The only date, or the first one; later ones keep its day, clamped to shorter months.
    date            date        NOT NULL,
    -- Null: once.
    interval_months integer     CHECK (interval_months IN (1, 2, 3, 6, 12)),
    -- The last day it can still come on; null for no end.
    last_date       date,
    -- Whose it is; null for joint.
    owner_user_id   uuid,
    goal_id         uuid,
    notes           text        NOT NULL DEFAULT '',
    version         integer     NOT NULL DEFAULT 1,
    created_by      uuid        REFERENCES users (id) ON DELETE SET NULL,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (household_id, id),
    CHECK (last_date IS NULL OR (interval_months IS NOT NULL AND last_date >= date)),
    CHECK (goal_id IS NULL OR kind = 'expense'),
    FOREIGN KEY (household_id, owner_user_id) REFERENCES household_members (household_id, user_id)
        ON UPDATE CASCADE ON DELETE SET NULL (owner_user_id),
    FOREIGN KEY (household_id, goal_id) REFERENCES goals (household_id, id) ON DELETE SET NULL (goal_id)
);

CREATE TRIGGER audit AFTER INSERT OR UPDATE OR DELETE ON planned_items
    FOR EACH ROW EXECUTE FUNCTION record_audit('planned_item');
