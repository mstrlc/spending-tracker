# Spending Tracker MCP server

A read-only [Model Context Protocol](https://modelcontextprotocol.io) server, so an assistant such as Claude can
answer questions about a household's spending. It runs on your own machine over stdio and is just another client of
the API, like the Android app: it reads through the shared client (`dev.spendingtracker.shared.client`) with your
bearer token, and the API's own checks (login, household membership) apply as for any client.

## Tools

All are annotated `readOnlyHint` and only send GET requests (`SpendingApi` has no other kind):

| Tool | What it reads |
|---|---|
| `list_households` | Your households (id, name, currency, role) |
| `list_members` | A household's members |
| `get_overview` | A month at a glance (`GET …/overview`): cash flow, typical month, anomalies, subscriptions, top lists, net worth |
| `list_expenses` | Expenses in a date range (default this month), by category, account or merchant; capped (`limit`, default 200) and says when truncated |
| `list_categories` | The category tree |
| `list_accounts` | Money accounts |

`householdId` can be left out when you belong to one household. Amounts are integer minor units, as in the API.

## Security model

A self-hosted server may face the internet (or sit behind a public hostname with only an IP allowlist in front), so
the MCP server adds nothing to it:

- **No new endpoint.** The MCP server runs locally and talks to the existing HTTPS API. Nothing about MCP is served by
  the API, and there's no OAuth flow to expose (a remote connector for claude.ai would need one).
- **HTTPS only.** `SPENDING_TRACKER_URL` must be `https://`; plain `http://` is refused except to `localhost`, so the
  token never travels in the clear. The URL must be the server's root, with no path, query or credentials.
- **Read-only in the client.** Only GET requests are made; the tests fail if any tool sends anything else.

Not yet: the token is an ordinary session token (`POST /api/auth/token`), valid 30 days and renewed on use, and the
API would accept writes from it. A leaked MCP config is therefore a leaked login. Next on this branch: read-only API
tokens that the server enforces (GET only), with a name, an expiry that doesn't slide, and revocation from the web app.
Until then, log the token out (`POST /api/auth/logout` with it) when you stop using it, and keep the config file private.

## Running it

Build the launcher (needs a JDK 21+):

```bash
./gradlew :mcp:installDist
```

Get a token (prompts for the password, so it stays out of your shell history):

```bash
read -rs "PW?Password: " && curl -s https://<server>/api/auth/token -H 'content-type: application/json' \
  -d "$(jq -n --arg e you@example.com --arg p "$PW" '{email:$e,password:$p}')" | jq -r .token; unset PW
```

(`read -rs PW` in bash.) Then add it to Claude Code:

```bash
claude mcp add spending-tracker \
  --env SPENDING_TRACKER_URL=https://<server> --env SPENDING_TRACKER_TOKEN=<token> \
  -- "$PWD/mcp/build/install/spending-tracker-mcp/bin/spending-tracker-mcp"
```

Against a local dev server use `http://localhost:8080` (or this checkout's `PORT`) and the demo account from the
root README. Logs go to stderr (warnings only); stdout carries the protocol.

## Tests

```bash
./gradlew :mcp:build
```

`SpendingToolsTest` runs the tools against a mock API (`MockEngine`) and checks every request is an authenticated GET.
