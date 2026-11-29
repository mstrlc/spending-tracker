-- OAuth 2.1 for the remote MCP endpoint (/api/mcp): clients register themselves (RFC 7591), a user approves one
-- on the consent page, and it gets read-only tokens the API enforces. Not household data, so no audit trigger
-- (like sessions). As with sessions, only SHA-256 hashes of codes and tokens are stored.

CREATE TABLE oauth_clients (
    id            text PRIMARY KEY,
    name          text        NOT NULL CHECK (length(trim(name)) > 0),
    redirect_uris text[]      NOT NULL CHECK (cardinality(redirect_uris) BETWEEN 1 AND 10),
    created_at    timestamptz NOT NULL DEFAULT now()
);

-- A user's approval of a client; revoking it (from the web app) ends every token it issued.
CREATE TABLE oauth_grants (
    id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id      uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    client_id    text        NOT NULL REFERENCES oauth_clients (id) ON DELETE CASCADE,
    created_at   timestamptz NOT NULL DEFAULT now(),
    last_used_at timestamptz
);
CREATE INDEX oauth_grants_user ON oauth_grants (user_id);
CREATE INDEX oauth_grants_client ON oauth_grants (client_id);

-- Authorization codes: single use, minutes long, bound to the redirect URI and the PKCE challenge.
CREATE TABLE oauth_codes (
    code_hash      bytea PRIMARY KEY,
    grant_id       uuid        NOT NULL REFERENCES oauth_grants (id) ON DELETE CASCADE,
    redirect_uri   text        NOT NULL,
    code_challenge text        NOT NULL,
    expires_at     timestamptz NOT NULL
);

-- Access tokens (an hour) and refresh tokens (rotated on use). kind tells them apart, so a refresh token is never
-- accepted as an access token.
CREATE TABLE oauth_tokens (
    token_hash bytea PRIMARY KEY,
    grant_id   uuid        NOT NULL REFERENCES oauth_grants (id) ON DELETE CASCADE,
    kind       text        NOT NULL CHECK (kind IN ('access', 'refresh')),
    expires_at timestamptz NOT NULL
);
CREATE INDEX oauth_tokens_grant ON oauth_tokens (grant_id);
