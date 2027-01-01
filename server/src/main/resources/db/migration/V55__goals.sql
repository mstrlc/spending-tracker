-- Savings goals: what the household's money is for. A goal doesn't hold money itself; parts of real balances are
-- assigned to it (goal_allocations), and what no open goal claims is unassigned. The target is an amount, or a number
-- of typical months' spending (a buffer that follows what the household really spends). A done goal keeps its
-- allocations for the record but no longer claims the money.

CREATE TABLE goals (
    id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    household_id  uuid        NOT NULL REFERENCES households (id) ON DELETE CASCADE,
    name          text        NOT NULL,
    status        text        NOT NULL DEFAULT 'active' CHECK (status IN ('active', 'done')),
    priority      text        NOT NULL DEFAULT 'normal' CHECK (priority IN ('high', 'normal', 'low')),
    target_minor  bigint      CHECK (target_minor > 0),
    target_months integer     CHECK (target_months BETWEEN 1 AND 60),
    target_date   date,
    -- What the household plans to put aside for it each month.
    monthly_minor bigint      NOT NULL DEFAULT 0 CHECK (monthly_minor >= 0),
    -- Whose it is; null for joint.
    owner_user_id uuid,
    notes         text        NOT NULL DEFAULT '',
    version       integer     NOT NULL DEFAULT 1,
    created_by    uuid        REFERENCES users (id) ON DELETE SET NULL,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    UNIQUE (household_id, id),
    CHECK (num_nonnulls(target_minor, target_months) = 1),
    FOREIGN KEY (household_id, owner_user_id) REFERENCES household_members (household_id, user_id)
        ON UPDATE CASCADE ON DELETE SET NULL (owner_user_id)
);

CREATE TRIGGER audit AFTER INSERT OR UPDATE OR DELETE ON goals
    FOR EACH ROW EXECUTE FUNCTION record_audit('goal');

CREATE TABLE goal_allocations (
    id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    household_id uuid        NOT NULL REFERENCES households (id) ON DELETE CASCADE,
    goal_id      uuid        NOT NULL,
    -- Null: from money at hand in general, no particular account.
    account_id   uuid,
    amount_minor bigint      NOT NULL CHECK (amount_minor > 0),
    created_at   timestamptz NOT NULL DEFAULT now(),
    UNIQUE NULLS NOT DISTINCT (goal_id, account_id),
    FOREIGN KEY (household_id, goal_id) REFERENCES goals (household_id, id) ON DELETE CASCADE,
    FOREIGN KEY (household_id, account_id) REFERENCES accounts (household_id, id)
);
CREATE INDEX goal_allocations_household ON goal_allocations (household_id);

CREATE TRIGGER audit AFTER INSERT OR UPDATE OR DELETE ON goal_allocations
    FOR EACH ROW EXECUTE FUNCTION record_audit('goal_allocation');
