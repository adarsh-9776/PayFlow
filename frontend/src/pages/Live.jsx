import { RefreshCw } from 'lucide-react'
import { Bar, BarChart, ResponsiveContainer, XAxis, YAxis, Tooltip } from 'recharts'
import useRecords from '../hooks/useRecords'
import { Link } from 'react-router-dom'
import { Feedback } from '../components/Records'
import { decimal, units } from '../utils/money'

const format = value => decimal(units(value))
const timestamp = value => new Date(value).toISOString().slice(0, 19).replace('T', ' ')

function Overview({ walletPage, paymentPage }) {
  const rows = paymentPage.items
  const refunds = new Map()
  const days = new Map()
  for (const payment of rows) {
    const day = timestamp(payment.createdAt).slice(0, 10)
    days.set(day, (days.get(day) || 0) + 1)
    const currency = payment.currency
    refunds.set(currency, (refunds.get(currency) || 0n) + units(payment.refundedAmount))
  }
  const activity = Array.from(days, ([day, count]) => ({ day, count })).reverse()

  return (
    <>
      <section className="card p-5 mb-5">
        <h2>Wallet balances</h2>
        <p>Showing {walletPage.items.length} of {walletPage.totalElements} wallets · First page by currency</p>
        <div className="balances">
          {walletPage.items.map(wallet => <div key={wallet.id}>{wallet.currency}
            <strong>{format(wallet.balance)}</strong></div>)}
        </div>
        {!walletPage.items.length && <Feedback state="empty">No wallets yet.</Feedback>}
      </section>
      <h2>Payments · {paymentPage.totalElements} total</h2>
      <p className="mb-4">Activity, statuses and refunds cover only the latest {rows.length} payments.</p>
      {!rows.length ? <Feedback state="empty">No payments yet.</Feedback> : <>
        <div className="charts">
          <section className="card">
            <h2>Payments by active date · UTC</h2>
            <div className="plot mt-5">
              <ResponsiveContainer width="100%" height="100%">
                <BarChart data={activity}>
                  <XAxis dataKey="day" minTickGap={12} />
                  <YAxis width={28} allowDecimals={false} />
                  <Tooltip />
                  <Bar dataKey="count" name="Payments" fill="#2563eb" maxBarSize={54} isAnimationActive={false} />
                </BarChart>
              </ResponsiveContainer>
            </div>
            <p className="sr-only">{activity.map(d => d.day + ': ' + d.count).join(', ')}</p>
          </section>
          <section className="card">
            <h2>Payment status</h2>
            {['SUCCESS', 'FAILED', 'PROCESSING', 'PENDING'].map(status =>
              <p key={status} className="flex justify-between mt-3">{status}
                <b>{rows.filter(row => row.status === status).length}</b></p>)}
            <h2 className="mt-5">Refunded by currency</h2>
            {Array.from(refunds, ([currency, amount]) =>
              <p className="mt-2" key={currency}>{currency} {decimal(amount)}</p>)}
          </section>
        </div>
        <section className="card">
          <h2 className="p-5">Recent payments</h2>
          <div className="overflow-x-auto" tabIndex={0} role="region" aria-label="Recent payment records">
            <table className="live-table">
              <thead><tr><th>Created (UTC)</th><th>Reference</th><th>Status</th><th>Amount</th></tr></thead>
              <tbody>{rows.map(row => <tr key={row.id}>
                <td data-label="Created (UTC)">{timestamp(row.createdAt)}</td>
                <td data-label="Reference">{row.id}</td>
                <td data-label="Status">{row.status}</td>
                <td data-label="Amount">{row.currency} {format(row.amount)}</td>
              </tr>)}</tbody>
            </table>
          </div>
        </section>
      </>}
    </>
  )
}

export default function Live() {
  const { data, busy, error, wait, reload } = useRecords('dashboard')
  return <>
    <div className="heading">
      <div><h1>Dashboard</h1><p>Live merchant data · Simulated funds</p></div>
      <button className="button" disabled={busy || wait > 0} onClick={reload}>
        <RefreshCw size={16} />{wait ? 'Retry in ' + wait + 's' : 'Refresh'}
      </button>
    </div>
    <div className="actions mb-5 flex-wrap">
      <Link className="button" to="/payments">New payment</Link>
      <Link className="secondary" to="/wallets">Manage wallets</Link>
      <Link className="secondary" to="/refunds">Refunds</Link>
      <Link className="secondary" to="/transfers">Transfers</Link>
      <Link className="secondary" to="/transactions">Transactions</Link>
    </div>
    {busy && <Feedback state="loading" />}
    {error && <Feedback state="error">{error}</Feedback>}
    {data && <Overview {...data} />}
  </>
}
