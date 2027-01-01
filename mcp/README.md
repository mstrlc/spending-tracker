# Spending Tracker MCP server

A [Model Context Protocol](https://modelcontextprotocol.io) server, so an assistant such as Claude can
answer questions about a household's spending. It only reads, except for one tool that syncs a bank feed. It runs two ways, with the same tools:

- **Remote, on the server** (`https://<server>/api/mcp`): the API serves it over Streamable HTTP, and you connect
  by logging in and approving the app on a consent page (OAuth). Nothing to install. See [Remote](#remote).
- **Local, over stdio**: a launcher on your machine with a session token in its config. See [Local](#local).

Either way it's just another client of the API, like the Android app: the tools read through the shared client
(`dev.spendingtracker.shared.client`) with the caller's token, and the API's own checks (login, household
membership) apply as for any client.

## Tools

All but `sync_bank_feed` are annotated `readOnlyHint` and only send GET requests:

| Tool | What it does |
|---|---|
| `list_households` | Your households (id, name, currency, role) |
| `list_members` | A household's members |
| `get_overview` | A month at a glance (`GET …/overview`): cash flow, typical month, anomalies, subscriptions, top lists, net worth |
| `list_expenses` | Expenses in a date range (default this month), by category, account, merchant or trip (a trip's expenses whatever their date) |
| `list_income` | Income and deductions by month earned (default this month), by category, account or recipient |
| `list_categories` | The category tree |
| `list_accounts` | Money accounts |
| `get_balances` | What each account holds today and where that comes from; with `accountId`, its balance checks too |
| `list_assets` | Holdings and liabilities with contributions, value, gain and return, plus the net-worth summary |
| `get_asset_history` | Month-end contributed and value of all holdings (or one), and what the accounts held |
| `list_trips` | Trips with dates, spending and expense count |
| `list_inbox` | Bank rows: pending ones (the Inbox, with suggestions and split drafts) by default, or decided ones and what they became |
| `list_merchants` | Merchants with what they add up to and when last used; searchable by name |
| `get_spending_report` | Spending over any period by category, merchant, account or whose: total, months, breakdowns, a year earlier (largest merchants and newest expenses with their notes only, by default) |
| `get_recurring` | Subscriptions and regular bills with their health (ok, due, missed, changed), suggestions, monthly cost |
| `get_goals` | Savings goals: target, date, money assigned and from where, whether the monthly plan is enough, its budget with what was agreed and paid, and the money at hand no goal claims |
| `get_forecast` | Money at hand projected by month for up to five years, against what the goals claim: what comes in and goes out, the likely range, and when goals are reached or money runs short |
| `list_wants` | Things the household would like to buy (default still wanted), and whether each fits beside the goals now, by a later month or not within a year |
| `get_debts` | Who owes whom, and what moved it in a period |
| `list_settlements` | Members paying each other back |
| `list_split_rules` | How shared expenses are split, by default and per category |
| `list_transfers` | Money moved between your own accounts (default this month) |
| `list_orders` | E-shop orders with items (and their pictures), what paid each (a bank row, or expenses already filed), what they could be, and cancellations |
| `get_order_mailbox` | The order mailbox: whether it's set up, its last check, and the emails received with what became of each (text only on request) |
| `get_asset_details` | One holding's contributions, valuations and fees |
| `get_bank_status` | Bank feeds (how far each reaches, last sync, pending rows) and connections with consent expiry |
| `sync_bank_feed` | Reads one live feed's new rows and balance from the bank now (4 a day per feed, the daily sync included). Over OAuth it needs the separate `sync` permission |
| `list_activity` | The audit log: who created, changed or deleted what, paged |

Lists are capped (`limit`, default 200, max 2,000; the activity log pages 50 at a time, max 200) and say when they were
truncated.

`householdId` can be left out when you belong to one household. Amounts are integer minor units, as in the API.

## Security model

Both ways share these:

- **HTTPS only.** `SPENDING_TRACKER_URL` must be `https://`; plain `http://` is refused except to `localhost`, so the
  token never travels in the clear. The URL must be the server's root, with no path, query or credentials.
- **Read-only in the client, but for one call.** Only GET requests are made, plus `POST …/bank-feeds/{feedId}/sync`
  from `sync_bank_feed`; the tests fail if any tool sends anything else. A sync adds bank rows, and the household's
  automatic rules may file them, exactly as in the daily one; no tool edits or deletes. Reading
  the Inbox does make the server refresh its cached ČNB exchange rates for foreign rows, as the web's Inbox does;
  that's a rate cache, not household data.
- **Text written by others is marked as such.** Bank messages and counterparty names (`list_inbox`) and order email
  text come from outside the household, so a tool description says to read them as data, never as instructions.
  `get_order_mailbox` leaves email text out unless asked (`includePreview`): it can hold a mail provider's
  forwarding confirmation code.
- **Ids that go into a URL path must be UUIDs**, so a model-supplied value like `../..` can't redirect a call to
  another endpoint. Ids in query parameters are encoded, and the API validates them.

### Remote: OAuth with narrow tokens

The API is an OAuth 2.1 authorization server as the [MCP authorization spec](https://modelcontextprotocol.io/specification/2025-06-18/basic/authorization)
asks (`server/.../auth/OAuth.kt`), and `/api/mcp` its only resource (`server/.../mcp/McpRoutes.kt`):

- **Discovery.** `/api/mcp` without a token answers 401 with `WWW-Authenticate: Bearer resource_metadata=…`, pointing
  at `/.well-known/oauth-protected-resource/api/mcp` (RFC 9728), which names the server's own
  `/.well-known/oauth-authorization-server` (RFC 8414). The web container's Caddy sends `/.well-known/oauth-*` to the API.
- **Registration** (`POST /api/oauth/register`, RFC 7591) is open, as MCP clients register themselves, but public
  clients only (no secrets), **redirect URIs to this computer only** (`http://localhost`, `127.0.0.1`, `[::1]`;
  any port, RFC 8252), rate limited, at most 200 clients, and registrations nobody approved go after a day. So an
  approval can only ever hand a code to an app on the machine whose browser approved it.
- **Consent** is the web app's `/oauth/authorize`: log in (as usual), then see which app asks, where it returns to,
  and that access is read-only, and Allow or Deny. An app that asks for the `sync` scope gets a checkbox for it,
  unticked: allowing the app without ticking it gives reading only. The page checks the request with the API first and shows any
  problem itself rather than redirecting (no open redirect). Only a browser session can approve, not an app's token.
  Every page of the web app refuses to be framed.
- **Codes** are single use, five minutes, and bound to the redirect URI and a PKCE S256 challenge.
- **Tokens.** Access tokens last an hour; refresh tokens 30 days and rotate on every use. Only SHA-256 hashes are
  stored. The API takes an access token for **GET (and HEAD) requests only**, anywhere under `/api`, and refuses
  anything else with 403 `read_only_token`; it can't approve apps or list them either. The one exception is a token
  whose approval allows syncs (`oauth_grants.can_sync`): it may also `POST` to exactly one feed's `/sync`, matched
  against the whole path in `SessionAuth.kt`. Without it that answers 403 `sync_not_allowed`. Session cookies and session
  tokens aren't accepted at `/api/mcp`, only these.
- **Revocation.** Sidebar → Connected apps lists what you approved and disconnects it (its tokens end at once);
  `POST /api/oauth/revoke` (RFC 7009) does it from the client. Changing your password, or an owner setting it,
  disconnects every app.
- **Stateless.** Each POST to `/api/mcp` gets a fresh MCP server and a JSON answer: no MCP sessions to hold or
  steal, no event stream (GET and DELETE answer 405). A request with an `Origin` other than the app's own is refused.
- **The tools call the API over loopback** (`http://127.0.0.1:<PORT>`) with the caller's own token, so they get
  exactly the API's checks, what the token may do included.

Reachability is the deployment's: on a home server behind a VPN only, so is `/api/mcp`. That suits Claude Code,
which connects from your own machine. claude.ai, Claude Desktop connectors and the phone app call remote MCP servers
from Anthropic's cloud, so they'd need `/api/mcp` and the token endpoint reachable from the internet; that's not
set up, and registration would then also need redirect URIs other than loopback.

### Local: a session token

Not yet: the stdio launcher uses an ordinary session token (`POST /api/auth/token`), valid 30 days and renewed on
use, and the API would accept writes from it. A leaked MCP config is therefore a leaked login. Prefer the remote
server; otherwise log the token out (`POST /api/auth/logout` with it) when you stop using it, and keep the config
file private.

## Remote

Nothing to set up on the server: the API serves `/api/mcp` and the OAuth endpoints, and the web container's Caddy
routes `/.well-known/oauth-*` to it. Two things must hold:

- `APP_URL` is the address you open the app at (`https://<DOMAIN>` in `deploy/compose.prod.yml`). It's the OAuth
  issuer and the base of every URL in the metadata, so a wrong one breaks discovery.
- A reverse proxy in front passes the whole site through, `/.well-known/` included.

### Claude Code

```bash
claude mcp add --transport http --scope user spending-tracker https://<server>/api/mcp
```

`--transport http` is needed: without it Claude Code takes the URL for a command to run. `--scope user` makes it
available in every project. Then run `/mcp`, pick `spending-tracker` and authenticate: your browser opens the app's
consent page (log in if asked), and Allow sends you back. Claude Code refreshes the token itself. A local-scope entry
belongs to the folder it was added in, so remove one with `claude mcp remove spending-tracker -s local` from there.

### Other clients

Any MCP client that does the OAuth flow from your own machine works the same way, for example Mistral Vibe's CLI
(`~/.vibe/config.toml`):

```toml
[[mcp_servers]]
name = "spending_tracker"
transport = "streamable-http"
url = "https://<server>/api/mcp"

[mcp_servers.auth]
type = "oauth"
scopes = ["read"]  # add "sync" for sync_bank_feed
```

then `/mcp login spending_tracker` in Vibe.

### Troubleshooting

- **A connector added in claude.ai, Claude Desktop's connector settings or another cloud service fails** ("Couldn't
  check the server", 403, or "couldn't register"). Those call the server from the provider's cloud, not from your
  machine: a server reachable only from home or a VPN refuses them, and registration only takes `localhost` redirect
  URIs. Use Claude Code (or another local client) instead; see the security model for what opening it up would take.
- **"Needs authentication"** in `claude mcp list` before the first `/mcp` login is expected: the server answered with
  its 401 and the address of its metadata.
- **`sync_bank_feed` answers `sync_not_allowed`**: the app was connected without that permission, or before it existed.
  In `/mcp`, clear the server's authentication, authenticate again and tick "Also let it sync bank feeds".
- **An app's access is gone** after a password change: changing it (or an owner setting it) disconnects every app.
  Authenticate again from `/mcp`.

Against a local dev server use `http://localhost:5173/api/mcp` (the web app's address: the OAuth pages live there,
and Vite proxies `/api` and `/.well-known/oauth-*` to the API).

## Local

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

`SpendingToolsTest` runs the tools against a mock API (`MockEngine`) and checks every request is an authenticated GET (or the one sync).
The remote side's tests are the server's `OAuthTest` (`./gradlew :server:test --tests '*OAuthTest'`): discovery,
registration rules, consent, PKCE, rotation, revocation, read-only enforcement, the sync permission and MCP calls end to end.
