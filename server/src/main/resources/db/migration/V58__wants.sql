-- Things someone in the household would like to buy. Whether one fits beside the goals is worked out from the forecast
-- when asked, so nothing about it is stored.

CREATE TABLE wants (
    id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    household_id  uuid        NOT NULL REFERENCES households (id) ON DELETE CASCADE,
    name          text        NOT NULL,
    -- The product's page and picture, on the shop's site; '' for none.
    url           text        NOT NULL DEFAULT '',
    image_url     text        NOT NULL DEFAULT '',
    shop          text        NOT NULL DEFAULT '',
    -- In the household currency when it was added; null while nobody knows.
    price_minor   bigint      CHECK (price_minor > 0),
    -- Where its expense would be filed.
    category_id   uuid,
    -- Who it's for; null for joint.
    owner_user_id uuid,
    notes         text        NOT NULL DEFAULT '',
    status        text        NOT NULL DEFAULT 'wanted' CHECK (status IN ('wanted', 'bought', 'dropped')),
    version       integer     NOT NULL DEFAULT 1,
    created_by    uuid        REFERENCES users (id) ON DELETE SET NULL,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    UNIQUE (household_id, id),
    FOREIGN KEY (household_id, category_id) REFERENCES categories (household_id, id) ON DELETE SET NULL (category_id),
    FOREIGN KEY (household_id, owner_user_id) REFERENCES household_members (household_id, user_id)
        ON UPDATE CASCADE ON DELETE SET NULL (owner_user_id)
);

CREATE TRIGGER audit AFTER INSERT OR UPDATE OR DELETE ON wants
    FOR EACH ROW EXECUTE FUNCTION record_audit('want');
