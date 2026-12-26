# PayFlow merchant dashboard

React, React Router, Vite, Tailwind CSS, Lucide React, Recharts and Axios power
a merchant workspace for simulated payments. Use a modern browser with
JSON reviver source support, JSON.rawJSON and BigInt. Node 22.19 and npm 10.9
were used for verification. The access page checks for exact numeric tokens,
BigInt, JSON.rawJSON, crypto.randomUUID and AbortSignal.any before accepting a key. If the check fails, update the
browser or use the sample preview.

## Run locally

From the repository root:

```sh
cd frontend
npm ci
npm run dev
```

Open http://127.0.0.1:5173/access. Stop with Ctrl+C. Run `npm test` for decimal
regressions, `npm run lint` for ESLint and `npm run build` to generate `dist/`.
`npm run preview` serves static assets without the API proxy.

## Production build on localhost

From the repository root, follow the [Compose credential setup](../README.md#setup-and-lifecycle)
first. Use disposable merchant keys. All money movements are simulated.

```powershell
$stack = @('-f','compose.yaml','-f','compose.stack.yaml','--profile','monitoring')
docker compose @stack config --quiet
docker compose @stack up -d --build --wait --wait-timeout 240
docker compose @stack ps
# Open http://127.0.0.1:8080/access
docker compose @stack stop
```

Use `PAYFLOW_FRONTEND_PORT` to change the loopback port. The Node 24.16.0
Alpine build uses `npm ci` and Vite. Only compiled assets enter the Nginx
1.30.1 Alpine runtime under `/srv/payflow`. UID 101 serves port 8080.
SIGQUIT drains requests before the 20-second stop deadline. Access logs
are off. Asset filenames include hashes and can be cached for a year.
HTML and API responses use no-store. Browser routes fall back to index.html.
The proxy has a fixed destination, a two-second connect timeout and eight-second
read and send timeouts. It never retries writes. A gateway error may follow
a committed operation. Follow [recovery instructions](#confirmation-and-recovery).
Compose mounts `compose-upstream.conf` read-only. Nginx refreshes the backend
address through Docker DNS with a five-second cache. Brief 502 responses
are possible during replacement. Kubernetes uses the image default and
resolves the stable Service ClusterIP at startup. Restart the frontend if
the Service itself is recreated with a new IP. Kubernetes instructions are
[in the root guide](../README.md#local-kubernetes-frontend-phase-27).

### Isolated production browser check

With Python 3.11+, Node, installed Chrome and Docker Desktop, run from the root:

```powershell
npm --prefix frontend ci
docker build -t payflow-payment:phase27 .
docker build -t payflow-frontend:phase27 frontend
python -B scripts/frontend_smoke.py
```

The launcher reserves loopback ports 28080, 28081, 25432, 26379, 29092,
29090 and 23000. It generates credentials and a fresh Compose project,
checks Nginx, runs the browser scenario below against the compiled UI,
checks Kafka receipts and duplicate handling, then starts monitoring after
Chrome closes. It verifies upstream failure and stops the project.
The scenario creates additional transactions after the baseline assertions.
Named QA volumes remain on disk. Never remove volumes containing needed data.
If forcibly interrupted, inspect the printed project name and stop only its
remaining services. Run Maven, Compose and Kubernetes separately on small
machines. Check available physical memory and commit headroom between runs.

### Before public deployment

- Configure HTTPS and keep internal infrastructure and management routes private.
- Replace JavaScript-held merchant keys with server-side credential handling,
  isolated expiring sessions, logout invalidation and Secure, HttpOnly, SameSite cookies.
- Add CSRF protection for state changes, secret rotation and managed secret storage.
- Review image digests and vulnerabilities, backups, availability and access controls.

## Browser verification

Use Java 21, Docker with Linux containers, Node 22.19 or compatible, and
installed Chrome or Edge. Stop any local Vite server first. From the root
in PowerShell, run these steps sequentially:

```powershell
.\mvnw.cmd clean verify
cd frontend
npm ci
npm run lint
npm test
npm run build
npm audit
npm run test:browser
# Optional second run with installed Edge
npm run test:browser -- msedge
```

The Maven suite uses Testcontainers. The browser run uses the resulting JAR
and starts its own loopback Vite proxy, Spring Boot process, PostgreSQL 17.12
and Redis 8.2.3 with temporary storage and random credentials. No development
key or database setup is needed. Kafka publication is disabled for this run.
The script stops its processes and containers on normal completion or test
failure. A five-minute watchdog and handled interrupts trigger best-effort
cleanup with a nonzero exit code. After a forced interruption, inspect Docker for leftover `pf-qa-`
containers before starting another run.

Playwright Core drives an installed browser. The scenario checks access,
session changes, all 16 routes, pagination, validation and cooldowns.
After funding A with INR 1000, processing 250, refunding 50 and transferring
150 to B, it checks balances of 650 and 150 and all five ledger rows before
further tests. Browser interception drops real write responses, delays a
transfer response across logout and injects a failed refresh. These are
controlled faults. Redis interruption and quota checks use the isolated
Redis instance. A cancellation cannot undo a committed write.

The suite checks selected layouts at 320, 390, 768, 1280 and 1440 CSS pixels,
keyboard focus, reduced-motion mode and selected WCAG rules with axe-core.
Form boundaries use darker borders and dialog cleanup restores focus before
removal. Automated checks cannot establish WCAG conformance. Test screen
readers, browser zoom, touch devices and additional engines separately.
Chrome and Edge share Chromium. Firefox, WebKit, physical devices and manual
screen-reader use remain unverified. Missing exact JSON support blocks live access.
Public deployment still requires protected server-side sessions, CSRF
protection, HTTPS and a configured same-origin API reverse proxy.

- **Preview** — Select Explore sample data or visit `/preview/dashboard`.
  The sample payments, wallets, refunds, transfers, transactions and settings
  pages need no backend. They cannot sign you in or change financial records.
- **Live local demo** — Start the [backend](../README.md#run-the-complete-stack-in-docker)
  and [provision a disposable merchant key](../README.md#merchant-authentication)
  in an isolated demo environment. Use only a trusted local backend.
  Vite forwards `/api/v1/` to http://127.0.0.1:8081. To select another local
  instance set PAYFLOW_API_TARGET to an origin such as `http://127.0.0.1:18081`
  before starting Vite. Other hosts, paths and URL credentials are rejected.
  Never put credentials in that address or in frontend environment variables.
- Enter the 64-character lowercase hexadecimal key. A successful wallet listing
  opens `/dashboard`, even for an empty account. The client then requests payments.
  `/settings` explains session behaviour. Live operations use simulated money only.
  Log out to switch merchants or return to the sample workspace.

## Live API inventory

All calls use the same-origin `/api/v1` prefix and the authenticated merchant.
The following 16 operations use the [existing contracts](../docs/API.md).

| Workspace | Methods and relative paths |
| --- | --- |
| Wallets | GET and POST `/wallets`, GET `/wallets/{id}` |
| Simulated funding | POST `/wallets/{id}/credit`, POST `/wallets/{id}/debit` |
| Payments | GET and POST `/payments`, GET `/payments/{id}`, POST `/payments/{id}/process` |
| Refunds | GET and POST `/payments/{paymentId}/refunds`, GET `/payments/{paymentId}/refunds/{refundId}` |
| Transfers | GET and POST `/wallets/{walletId}/transfers`, GET `/wallets/{walletId}/transfers/{transferId}` |
| Transactions | GET `/wallets/{walletId}/transactions` |

In Refunds, choose a successful payment. Only wallet-funded payments with a
positive remainder qualify. Enter a partial amount or use the full remaining
amount. The server checks the current remainder again at submission. If another
refund changes eligibility, use **Check records** after a conflict and review
the refreshed amount before starting a new operation. An optional reason is
limited to 255 UTF-16 code units after stripping outer whitespace as Java does.
Blank reasons are omitted. NUL and runs of 64 hexadecimal characters are rejected.
Never include secrets. The original wallet receives the credit and the payment
stays successful. Its refund status changes separately. History belongs to that
payment only. Open an entry to see its reason, reference and UTC timestamp.

In Transfers, choose an owned wallet and enter another merchant's wallet UUID.
Check both full IDs and the exact amount before ticking the confirmation box.
UUID confirmation does not establish the recipient's identity. Confirm the ID
independently. There is no public directory, conversion, fee or bank transfer.
Only the server can check the destination's ownership, currency and capacity.
Incoming and outgoing entries belong to the selected wallet.

Transactions shows one wallet's newest entries first, 20 per page. Amounts
and historical resulting balances use that wallet's currency. Payment, refund
and transfer references identify linked entries. Unlinked credits and debits
are manual. Refresh after concurrent activity because new entries can shift pages.

## Confirmation and recovery

- In `/wallets`, create one wallet per currency using three uppercase letters.
  Open a wallet to add or withdraw simulated funds. These are ledger entries
  only. No bank accounts or payment providers are involved.
- In `/payments`, filter by status or create a pending payment. Creation
  reserves nothing. Open a payment to see exact values, refund status and UTC
  timestamps. Only PENDING offers processing. The server approves or declines.
  Approval debits the matching wallet. A decline is terminal without a debit.
  A missing or underfunded wallet leaves the payment pending.
- Confirm each operation in the dialog. Enter positive decimals up to
  999999999999999.9999. Extra trailing zeros are accepted without rounding.
  After confirmation the UI reloads the resource. The dashboard reads fresh
  listings when reopened. A failed refresh does not undo a committed operation.
  Use Refresh to read the latest data. Do not repeat a confirmed write.
- Each credit, debit, payment creation, refund and transfer gets one UUID.
  Refund keys belong to the payment and transfer keys to the sender wallet.
  Refund and transfer creation return 201 for a new entry and 200 for a replay.
  If the response is lost, use **Retry same operation** in the dialog. It
  retains the original payment or wallet, key and frozen payload even if the
  underlying page changes. Payment creation returns 201 for a new payment and
  200 for a replay. Manual entries return 200 in both cases. Their historical
  balance is never used in place of the current wallet balance.
- Wallet creation has no key. **Check records** searches the authenticated
  currency-sorted pages and opens the matching wallet if found. Concurrent
  inserts can shift pages, so a missing match is not proof that creation failed.
  Processing sends no body or key. **Check records**
  retrieves current status before another attempt. A 409 requires review,
  never an automatic replacement key. No financial write retries automatically.
- The confirmation dialog stays open during in-app navigation while signed in.
  Escape cannot dismiss an unresolved write. For a keyed operation, choosing
  **Check records**, logging out or reloading ends in-memory retry protection.
  The browser may warn before leaving, but a prompt is not guaranteed.
  Cancellation cannot reverse a submitted request. If the outcome remains
  unclear, reconcile through the backend and wallet history before creating
  a new intent. A balance alone cannot identify an individual transaction.

## Data and session boundaries

The dashboard uses page 0, size 20 of wallets and payments. Management pages
use server-side pagination and the payment status filter resets to page 0.
The payment total uses totalElements. Charts count payments on represented UTC
dates. Status counts and per-currency refunds cover only loaded payments.
Wallet and payment reads are separate snapshots and may change between calls.
There is no background polling or fallback to sample data.

The key is sent in X-API-Key on same-origin wallet and payment requests. It stays in React
memory and the input clears on submission. Logout cancels outstanding requests
and clears session data. Reload requires re-entry. Logout does not revoke keys.
A 401 clears the session when received. Revocation is detected on the next request.
A 429 pauses requests in this tab for Retry-After
seconds. Redis outages (503), other server errors and network failures display
safe messages. Each request times out after ten seconds. Retry manually.

Local demonstration only. Browser scripts, extensions and developer tools can
see keys. Decline password saving. Do not use production keys. Public deployment
requires an approved [server-side session design](../docs/ARCHITECTURE.md#browser-security-proposal),
TLS and a trusted same-origin proxy. Static hosting also requires SPA route fallback.

## Source guide

- `src/App.jsx`, `layouts/`, `pages/` and `components/` define routes,
  responsive navigation, lazy dashboards and feedback states.
- `context/Session.jsx` owns the active session. `services/api.js` restricts
  requests and sanitizes errors. `preview.js` supplies fictional examples only.
- `hooks/useRecords.js` cancels obsolete reads. `utils/operation.js` captures
  confirmed details and guards against duplicate submissions.
- `utils/money.js` reads original numeric tokens using the JSON reviver source.
  Unsupported tokens fail closed. Amounts remain decimal strings, with BigInt
  units of 0.0001 for sums and four-place formatting. The tested serializer
  emits numeric JSON tokens for requests. Charts use counts only.
- `styles.css` combines Tailwind with navy navigation, blue actions and
  status colours. `public/mark.svg` supplies the logo and favicon.
