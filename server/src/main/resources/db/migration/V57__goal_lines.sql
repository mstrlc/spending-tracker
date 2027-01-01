-- A goal's budget: what it's made of (a wedding's venue, photographer, clothes), each part with the most it may cost,
-- the agreed price once there is one, and the expenses that paid for it. What's paid is added up from the expenses,
-- refunds taken off, and is drawn from the money assigned to the goal.

CREATE TABLE goal_lines (
    id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    household_id  uuid        NOT NULL REFERENCES households (id) ON DELETE CASCADE,
    goal_id       uuid        NOT NULL,
    name          text        NOT NULL,
    -- The most it may cost.
    planned_minor bigint      NOT NULL CHECK (planned_minor >= 0),
    -- The price agreed with whoever provides it; null while there is none.
    agreed_minor  bigint      CHECK (agreed_minor >= 0),
    -- When what's left of it has to be paid.
    due_date      date,
    -- Nothing more will be paid, whatever was planned or agreed.
    settled       boolean     NOT NULL DEFAULT false,
    notes         text        NOT NULL DEFAULT '',
    version       integer     NOT NULL DEFAULT 1,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    UNIQUE (household_id, id),
    FOREIGN KEY (household_id, goal_id) REFERENCES goals (household_id, id) ON DELETE CASCADE
);
CREATE INDEX goal_lines_goal ON goal_lines (goal_id);

CREATE TRIGGER audit AFTER INSERT OR UPDATE OR DELETE ON goal_lines
    FOR EACH ROW EXECUTE FUNCTION record_audit('goal_line');

-- Apart from the expense itself, so that saving an expense from a client that doesn't know about goals keeps the link.
CREATE TABLE goal_line_expenses (
    id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    household_id uuid NOT NULL REFERENCES households (id) ON DELETE CASCADE,
    line_id      uuid NOT NULL,
    expense_id   uuid NOT NULL,
    -- An expense pays for one line at most.
    UNIQUE (expense_id),
    FOREIGN KEY (household_id, line_id) REFERENCES goal_lines (household_id, id) ON DELETE CASCADE,
    FOREIGN KEY (household_id, expense_id) REFERENCES expenses (household_id, id) ON DELETE CASCADE
);
CREATE INDEX goal_line_expenses_line ON goal_line_expenses (line_id);

CREATE TRIGGER audit AFTER INSERT OR UPDATE OR DELETE ON goal_line_expenses
    FOR EACH ROW EXECUTE FUNCTION record_audit('goal_line_expense');
