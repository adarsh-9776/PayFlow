import { useState } from 'react'
import { Link } from 'react-router-dom'
import { ArrowRight, FlaskConical, LockKeyhole, Search, Wallet } from 'lucide-react'
import Records, { Feedback } from '../components/Records'
import { records } from '../preview'

const descriptions = {
  Wallets: 'Review each simulated currency balance separately.',
  Payments: 'Explore payment amounts and processing statuses.',
  Refunds: 'Review simulated refunds to the original wallet.',
  Transfers: 'Review incoming and outgoing wallet transfers.',
  Transactions: 'Review posted credits and debits for the INR wallet.',
}

export function Collection({ title }) {
  const [query, setQuery] = useState('')
  const rows = records.filter(([type, reference, , , status]) => {
    const posted = status === 'Completed' || status === 'Success'
    const relevant = title === 'Transactions' ? posted : title === type + 's'
    return relevant && [type, reference, status].join(' ').toLowerCase().includes(query.trim().toLowerCase())
  })
  return (
    <>
      <div className="heading">
        <div><h1>{title}</h1><p>{descriptions[title]}</p></div>
        <Link className="button" to="/access"><LockKeyhole size={16} />Merchant access</Link>
      </div>
      <p className="notice"><FlaskConical size={17} />Preview data only. Financial actions are unavailable.</p>
      {title === 'Wallets' ?
        <section className="card p-6">
          <h2><Wallet size={20} /> INR wallet</h2>
          <p className="my-4 text-3xl font-bold">₹2,48,560.00</p>
          <Link className="text-link" to="/preview/transactions">Transaction history <ArrowRight size={16} /></Link>
        </section> :
        <section className="card overflow-hidden">
          <div className="section-title">
            <h2>Sample records</h2>
            <label className="search"><Search size={16} />
              <input type="search" aria-label="Search preview records" placeholder="Search records" value={query}
                onChange={e => setQuery(e.target.value)} />
            </label>
          </div>
          <Records rows={rows} title={title} />
        </section>}
    </>
  )
}

export function Settings() {
  return (
    <>
      <h1>Settings</h1>
      <p className="mt-1 mb-6">Preview workspace configuration</p>
      <section className="card p-6">
        <h2>Workspace details</h2>
        <dl>{[['Mode', 'Simulation'], ['Data source', 'Preview only'], ['Currency', 'INR'], ['Time zone', 'UTC']].map(
          ([term, value]) => <div key={term} className="flex justify-between border-b border-slate-100 py-4">
            <dt>{term}</dt><dd className="font-semibold">{value}</dd>
          </div>
        )}</dl>
      </section>
    </>
  )
}

export function Access() {
  return (
    <main className="center">
      <section className="card">
        <title>Merchant access | PayFlow</title>
        <img src="/mark.svg" width="48" alt="PayFlow" />
        <h1>Merchant access</h1>
        <p>Simulation mode · Preview only</p>
        <p>Merchant sign-in is not connected yet. Explore the sample workspace without providing an API key.</p>
        <Link className="button" to="/preview/dashboard">Open preview <ArrowRight size={17} /></Link>
      </section>
    </main>
  )
}

export function NotFound() {
  return (
    <main className="center">
      <section className="card">
        <title>Page not found | PayFlow</title>
        <h1>Page not found</h1>
        <Feedback state="error">This page is unavailable. Check the address or return to the dashboard.</Feedback>
        <Link className="button" to="/preview/dashboard">Back to preview</Link>
      </section>
    </main>
  )
}
