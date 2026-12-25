# PayFlow merchant preview

This JavaScript application uses React, React Router, Vite, Tailwind CSS,
Recharts, Lucide React and Axios. It runs independently of the Java service.
All figures are fictional. Quick actions navigate between read-only screens.

## Run locally

Use Node.js 22.19 and npm 10.9 or compatible versions. From the repository root:

```sh
cd frontend
npm ci
npm run dev
```

Open http://127.0.0.1:5173/. Stop with Ctrl+C. Run `npm run lint` for ESLint,
`npm run build` to generate `dist/` and `npm run preview` to inspect that build
locally. A production web server must serve index.html for client-side routes.

## Structure and navigation

- `src/App.jsx` routes root traffic to `/preview/dashboard`. The other preview
  paths end in payments, wallets, refunds, transfers, transactions and settings.
  Unknown paths show a recovery link. Live paths such as `/payments` redirect
  to `/access`, which accepts no credentials.
- `src/layouts/` contains desktop navigation and the keyboard-accessible mobile drawer.
- `src/pages/` contains page components. The dashboard loads separately.
  The week selector changes summary cards and charts. Recent activity stays current.
- `src/components/` contains the reusable table and loading, empty and error states.
- `src/preview.js` contains sample records and weekly payment counts.
  These are never a fallback for failed requests.
- `src/styles.css` combines Tailwind utilities with navy navigation, blue actions,
  emerald success states, red errors and white cards on a slate background.
  `public/mark.svg` supplies the logo and favicon.

## Integration boundary

Vite proxies same-origin `/api/v1/` requests to `http://127.0.0.1:8081` during
development. Override the target with PAYFLOW_API_TARGET before starting Vite.
Use only a trusted backend address without credentials. The static build needs
separate same-origin proxy configuration.

The preview never calls the API. The Axios client in `src/services/api.js`
preserves response text and requires pre-serialized request bodies. Before
connecting live data, add lossless decimal parsing and JSON serialization
using scaled BigInt units. Keep currencies separate. Charts use counts only.

Future local merchant access must keep keys in memory only and clear them on
logout. Never put secrets in frontend configuration, storage, URLs or logs.
Public access needs an approved server-side session design.
See the [API reference](../docs/API.md).
