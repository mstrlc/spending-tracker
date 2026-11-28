-- Emails the app received on its own (read from a mailbox over IMAP, later perhaps sent to a forwarding address),
-- each read as an order email: imported (it became [order_id]), not recognised by any parser (kept, so it can be
-- read again once a parser knows its shop, and so its text can be read in the app: a mail provider's forwarding
-- confirmation lands here), or failed (the parser read it but the order was refused; [error] says why).
-- [message_id] is what makes reading the same mailbox again skip it.

CREATE TABLE order_mails (
    id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    household_id uuid        NOT NULL REFERENCES households (id) ON DELETE CASCADE,
    -- Where it came from, e.g. 'imap'.
    source       text        NOT NULL CHECK (source <> ''),
    -- The Message-ID header, or a hash of the email when it has none.
    message_id   text        NOT NULL CHECK (message_id <> ''),
    sender       text        NOT NULL DEFAULT '',
    subject      text        NOT NULL DEFAULT '',
    received_at  timestamptz NOT NULL,
    status       text        NOT NULL CHECK (status IN ('imported', 'unrecognised', 'failed')),
    error        text        NOT NULL DEFAULT '',
    order_id     uuid        REFERENCES orders (id) ON DELETE SET NULL,
    -- The whole email (MIME). Kept out of the audit log.
    raw          text        NOT NULL,
    created_at   timestamptz NOT NULL DEFAULT now(),
    updated_at   timestamptz NOT NULL DEFAULT now(),
    UNIQUE (household_id, message_id)
);
CREATE INDEX order_mails_household_received ON order_mails (household_id, received_at DESC);

CREATE TRIGGER audit AFTER INSERT OR UPDATE OR DELETE ON order_mails
    FOR EACH ROW EXECUTE FUNCTION record_audit('order_mail');
