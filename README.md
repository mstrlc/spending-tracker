# Spending Tracker

Multi-tenant spending tracker. See [ARCHITECTURE.md](ARCHITECTURE.md) for decisions and roadmap.

## Screenshots

Web app — Overview with the month summary and the "Where the money went" sankey:

<img src="docs/screenshots/web/01-overview.png" alt="Web overview" width="760">

Android app — Overview and Expenses:

<img src="docs/screenshots/android/01-overview.png" alt="Android overview" width="210"> <img src="docs/screenshots/android/02-expenses.png" alt="Android expenses" width="210">

Full gallery in [docs/screenshots](docs/screenshots/README.md) — web and Android, light and dark.

## Layout

- `server/`: Ktor API (Kotlin, JVM 21 bytecode), Flyway migrations in `src/main/resources/db/migration`
- `shared/`: Kotlin Multiplatform domain code for server and mobile apps
- `mcp/`: MCP server for assistants (reads, and syncs bank feeds), a local stdio client of the API (see [mcp/README.md](mcp/README.md))
- `web/`: React + Vite frontend with shadcn/ui and Tailwind CSS; API types generated from the server's OpenAPI spec

## Running locally

Requires a JDK (21+), Docker, Node and pnpm.

```bash
scripts/dev.sh setup               # once per checkout: Postgres on localhost:5433, this checkout's ports and database
scripts/dev.sh api                 # API on http://localhost:8080 (docs at /api/docs)
scripts/dev.sh web                 # web on http://localhost:5173, proxies /api to the server
```

That's for the main checkout. A git worktree gets its own ports and database, so several can run side by side;
see "Worktrees" in [AGENTS.md](AGENTS.md). `scripts/dev.sh status` lists them.

Local demo account (created by hand during development, lives only in your local database):
`demo@example.test` / `demo-password-123`. Or sign up with any email at http://localhost:5173/signup.

For a household full of data, `scripts/dev.sh demo` fills the running API with a made-up couple: a year of expenses,
income, transfers, trips, assets, debts, recurring payments, goals, planned money and wants, plus two weeks of bank rows waiting in the Inbox.
Sign in as `demo.alice@example.com` or `demo.bob@example.com` with `demo-password`. The same `--seed` and `--today`
always give the same household; `--email-prefix` makes another. Signup must be on (it is locally). The screenshots
in `docs/screenshots` come from it.

For a household full of realistic made-up data, run `scripts/dev.sh demo` with the API running: a Prague couple
with a year of expenses, income, trips, assets and debts, and the last two weeks waiting in the Inbox. Sign in as
`demo.alice@example.com` or `demo.bob@example.com` / `demo-password`. `--email-prefix other` makes another one;
`--seed` and `--today` vary it (see `scripts/demo-data.mjs`).

### Android app

Requires the Android SDK (`ANDROID_HOME`). Open the repo in Android Studio and run the `android`
configuration on an emulator, or `./gradlew :android:assembleDebug` for the APK. Run `scripts/dev.sh api`
first and log in with the server URL `http://10.0.2.2:<PORT>` (the emulator's route to the host; `PORT` is in
this checkout's `.env.local`, 8080 for the main one). Plain HTTP works in debug builds only — on a device use
`adb reverse tcp:<PORT> tcp:<PORT>` and `http://localhost:<PORT>`. Worktree slots apply.

### iOS app

Requires Xcode 27 and a JDK. Run `scripts/dev.sh api` and `scripts/dev.sh web` (logging in opens the web app's
page), open `ios/SpendingTracker.xcodeproj`, run the `SpendingTracker` scheme on a simulator and log in with the server
URL `http://localhost:<PORT>` (`PORT` from `.env.local`). To run it on an iPhone, pick your team under Signing &
Capabilities. On a deployed server, `APP_URL` must be the address you use, as that's where the app sends you to log in.

### MCP server (Claude and other assistants)

`mcp/` is an [MCP](https://modelcontextprotocol.io) server, so an assistant can answer questions like "what
did we spend on groceries this year?" or "which subscriptions changed price?". It runs on your machine over stdio and
reads the API with your bearer token, like the mobile apps: the server gains no endpoint, and only GET requests are
made, except to sync a bank feed on request. Its 28 tools cover the overview, expenses, income, the spending report, recurring payments, savings goals, the forecast, wants, debts, balances,
assets, trips, the Inbox, orders and the order mailbox, bank status and the activity log.

```bash
./gradlew :mcp:installDist         # then add mcp/build/install/spending-tracker-mcp/bin/spending-tracker-mcp to your client
```

Setup (getting a token, `claude mcp add`), the tools and the security model are in [mcp/README.md](mcp/README.md).

### Production build, all in Docker

Only Docker needed. Builds the API and the web app and serves both on one origin through Caddy, against the same database as dev:

```bash
docker compose --profile app up -d --build --wait   # app on http://localhost:8000
docker compose --profile app down                   # stop it (data stays in the pgdata volume)
```

Rerun the first command after pulling or changing code to rebuild.

### Self-hosting

`scripts/deploy.sh` runs the app on any Docker host you can reach over ssh, behind a reverse proxy that terminates
TLS (Caddy, Traefik, nginx…) and sits on a Docker network. It builds the images here, so the host doesn't need the
JDK or Node, and it works on a Raspberry Pi.

1. On the host, create `~/spending-tracker/.env` from [deploy/server.env.example](deploy/server.env.example): the
   domain, the proxy's Docker network, a backup directory and a database password.
2. Here, create `deploy/local.env` (gitignored) with `DEPLOY_HOST=<ssh destination>`; optionally `DEPLOY_DIR` and
   `DEPLOY_PLATFORM` (default `linux/arm64`).
3. Run `scripts/deploy.sh`. It loads the images on the host, starts [deploy/compose.prod.yml](deploy/compose.prod.yml)
   (Postgres, API, web; no host ports), and installs a nightly `pg_dump` into `BACKUP_DIR` in root's crontab.
4. Point the proxy at `spending-web:80` for your domain. Limit who can reach it there if it's only for you (an IP
   allowlist, a VPN like Tailscale). Proxy the whole site, `/.well-known/` included: the MCP server at `/api/mcp`
   (see [mcp/README.md](mcp/README.md#remote)) is found through it.

Signup is off by default: start once with `SIGNUP=on` in the host's `.env` to create the accounts, then remove it and
redeploy (or invite people from the household page). Rerun `scripts/deploy.sh` after changing code: it copies only
the images that changed (`scripts/deploy.sh api` or `web` limits it to one). New migrations run when the API starts. A gitignored `deploy/local.md` is the place for notes on your own deployment.

#### Off-site backups

`backup.sh` can also copy each nightly dump to Google Drive (or any rclone remote), encrypted with
[age](https://age-encryption.org) so the host and Google only ever hold ciphertext. The remote keeps 30 days of
dailies and the 1st of each month for a year.

1. Here: `age-keygen -o spending-backup.key`. Keep that file in a password manager, off the host: without it the
   copies can't be restored. Its `# public key: age1…` line is the recipient.
2. On the host: `sudo apt install age rclone`, then `rclone config --config ~/spending-tracker/rclone.conf` and add a
   Google Drive remote (say `gdrive`). It's headless, so answer "n" to auto config and run the `rclone authorize`
   command it prints on a machine with a browser.
3. In the host's `.env`: `BACKUP_REMOTE=gdrive:spending-tracker` and `BACKUP_AGE_RECIPIENT=age1…`. Test with
   `sudo ~/spending-tracker/backup.sh`.

Restore: `rclone --config rclone.conf cat gdrive:spending-tracker/FILE.age | age -d -i spending-backup.key > FILE`,
then `pg_restore` as in the comment at the top of [deploy/backup.sh](deploy/backup.sh).

#### Order emails

The server can read e-shop order emails (Alza for now) from a mailbox over IMAP, so orders arrive without uploading
them in the Inbox. It only reads: nothing in the mailbox is marked or moved, and it remembers the emails it has by
their Message-ID. Give it a mailbox of its own, since the login it holds opens everything in it:

1. Create a new mailbox, e.g. a Gmail account just for orders. Gmail needs 2-Step Verification on it and an
   [app password](https://myaccount.google.com/apppasswords) for the server.
2. In your own mail, add a filter that forwards mail from `@alza.cz` to it. Gmail first sends a confirmation code to
   the new address: once the server runs, it shows up under Inbox → Order emails as "Not an order", with its text.
3. In the host's `.env`: `ORDER_MAIL_IMAP_HOST=imap.gmail.com`, `ORDER_MAIL_USER` (the address),
   `ORDER_MAIL_PASSWORD` (the app password) and optionally `ORDER_MAIL_FROM=alza.cz`. With more than one household,
   also `ORDER_MAIL_HOUSEHOLD` (its id, from the URL). The other settings are in
   [deploy/server.env.example](deploy/server.env.example).

The mailbox is checked every 10 minutes, looking back 14 days, and Inbox → Order emails has "Check now".

After changing API endpoints, with the server running:

```bash
scripts/dev.sh gen-api             # regenerates web/src/api/schema.d.ts from this checkout's API
```

## Importing the old app

The household's Import page (owners only) accepts an import file with people, accounts, categories, trips,
expenses, income and assets (see `POST /import` in the API docs). `data/legacy/` (gitignored) holds the old app's
exported database and the import file made from it; the script that converted it is gone with the cutover.

## Tests

```bash
./gradlew build                    # server tests use Testcontainers (Docker must be running)
./gradlew :mcp:build               # MCP tools against a mocked API
pnpm --dir web test
```
