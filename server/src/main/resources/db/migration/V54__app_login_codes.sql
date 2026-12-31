-- Logging in to a mobile app through the web app's login page: the page hands the app a single-use code, which the app
-- exchanges for a session with the PKCE verifier only it knows. Not household data, so no audit trigger (like
-- sessions). Only the code's SHA-256 is stored.

CREATE TABLE app_login_codes (
    code_hash      bytea PRIMARY KEY,
    user_id        uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    code_challenge text        NOT NULL,
    expires_at     timestamptz NOT NULL
);
CREATE INDEX app_login_codes_user ON app_login_codes (user_id);
