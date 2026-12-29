-- An approval may also let the app start a bank feed's sync (the OAuth scope "sync"), and nothing else beyond
-- reading. Existing approvals stay read-only.
ALTER TABLE oauth_grants ADD COLUMN can_sync boolean NOT NULL DEFAULT false;
