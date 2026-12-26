# PayFlow screenshot notes

The [README gallery](../README.md#screenshots) uses Chrome captures from the local Compose deployment with two fictional merchants. The dashboard and wallet pages use live simulated records. The browser shortened UUIDs to eight characters before capture. No financial values or charts were replaced.

| View | What to look for |
|---|---|
| [Dashboard](images/dashboard.png) | Two successful payments and a currency-specific balance |
| [Payment](images/payment.png) | The payment stays successful after a partial refund |
| [Ledger](images/ledger.png) | The balance after each entry, including the later INR 100 debit |
| [Transfer](images/incoming-transfer.png) | The receiving wallet shows the incoming INR 150 transfer |
| [Mobile](images/mobile-wallet.png) | Wallet controls at a 390 by 844 browser viewport |
| [Monitoring](images/grafana.png) | Nine infrastructure panels over a three-hour local window |

Grafana shows observed local activity, including idle periods. This is not a load test. The mobile capture uses a resized desktop browser.

For future updates, use the [local walkthrough](LOCAL.md#walkthrough) with disposable accounts. Keep the simulation label visible. Exclude browser chrome, credentials, full identifiers, personal information, private reasons, terminal output and developer tools. Inspect each image before publishing.
