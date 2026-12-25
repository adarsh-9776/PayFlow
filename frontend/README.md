# PayFlow merchant dashboard

React, React Router, Vite, Tailwind CSS, Lucide React, Recharts and Axios power
a read-only dashboard for simulated payments. Use a modern browser with
JSON reviver source support, JSON.rawJSON and BigInt. Node 22.19 and npm 10.9
were used for verification. The access page checks for exact numeric tokens,
BigInt and JSON.rawJSON before accepting a key. If the check fails, update the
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
  `/settings` explains session behaviour. Other live pages are placeholders.
  Log out to switch merchants or return to the sample workspace.

## Data and session boundaries

Each login or manual refresh requests page 0, size 20 of wallets and payments.
The payment total uses totalElements. Charts count payments on represented UTC
dates. Status counts and per-currency refunds cover only loaded payments.
Wallet and payment reads are separate snapshots and may change between calls.
No background polling, financial controls or fallback fixtures are present.

The key is sent in X-API-Key on the two allowed reads only. It stays in React
memory and the input clears on submission. Logout cancels outstanding requests
and clears session data. Reload requires re-entry. Logout does not revoke keys.
A 401 clears the session when received. Revocation is detected on the next read.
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
  reads and sanitizes errors. `preview.js` supplies fictional examples only.
- `utils/money.js` reads original numeric tokens using the JSON reviver source.
  Unsupported tokens fail closed. Amounts remain decimal strings, with BigInt
  units of 0.0001 for sums and four-place formatting. The tested serializer
  emits numeric JSON tokens for future use. Charts use counts only.
- `styles.css` combines Tailwind with navy navigation, blue actions and
  status colours. `public/mark.svg` supplies the logo and favicon.
