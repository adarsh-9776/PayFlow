import { useState } from 'react'
import { Link, useOutletContext, useParams } from 'react-router-dom'
import { Plus, RefreshCw, Wallet } from 'lucide-react'
import { Feedback } from '../components/Records'
import { labels } from '../components/Operation'
import { operation } from '../utils/operation'
import { decimal, units } from '../utils/money'
import useRecords from '../hooks/useRecords'

const format = value => decimal(units(value))
const utc = value => new Date(value).toISOString().replace('T', ' ').slice(0, 19) + ' UTC'

function Form({ kind, record }) {
  const review = useOutletContext()
  const [error, setError] = useState('')
  function submit(event) {
    event.preventDefault()
    const fields = new FormData(event.currentTarget)
    try {
      const intent = operation(kind, record?.currency ?? fields.get('currency'),
        kind === 'process' ? record.amount : fields.get('amount'), record?.id)
      setError('')
      review(intent)
    } catch (failure) {
      setError(failure.message)
    }
  }
  return <form className="finance-form" onSubmit={submit}>
    {!record && <label>Currency<input name="currency" placeholder="INR" required autoComplete="off" /></label>}
    {kind !== 'wallet' && kind !== 'process' && <label>{kind === 'credit' ? 'Credit amount' : kind === 'debit' ? 'Withdrawal amount' : 'Amount'} {record?.currency}
      <input name="amount" inputMode="decimal" placeholder="0.0000" required autoComplete="off" /></label>}
    <button className="button">{labels[kind]}</button>
    {error && <p role="alert" className="error w-full">{error}</p>}
  </form>
}

export function Status({ value }) {
  return <span className={'badge ' + value}>{value.replaceAll('_', ' ')}</span>
}

function Detail({ row, wallet }) {
  return <>
    <section className="card p-5 mb-5">
      <p className="break-all">{row.id}</p>
      <h2 className="text-xl my-3">{row.currency} {format(wallet ? row.balance : row.amount)}</h2>
      {!wallet && <>
        <div className="flex gap-2 flex-wrap"><Status value={row.status} /><Status value={row.refundStatus} /></div>
        <p className="my-3">Refunded · {row.currency} {format(row.refundedAmount)}</p>
      </>}
      <p>Created · {utc(row.createdAt)}</p>
      <p>Updated · {utc(row.updatedAt)}</p>
      {wallet && <div className="actions flex-wrap mt-4">
        <Link className="secondary" to={'/transfers/' + row.id}>Transfers</Link>
        <Link className="secondary" to={'/transactions/' + row.id}>Transactions</Link>
      </div>}
      {!wallet && row.status === 'SUCCESS' &&
        <Link className="secondary mt-4" to={'/refunds/' + row.id}>Manage refunds</Link>}
      {!wallet && row.status === 'PENDING' && <Form kind="process" record={row} />}
    </section>
    {wallet && <section className="card p-5">
      <h2>Simulated ledger operations</h2>
      <p>Credits and debits affect this simulated wallet only. No bank account is involved.</p>
      <Form kind="credit" record={row} />
      <Form kind="debit" record={row} />
    </section>}
  </>
}

export function Pagination({ data, setPage }) {
  const { page, totalElements, size } = data
  return (
    <div className="actions mt-5 flex-wrap">
      <button className="secondary" disabled={!page} onClick={() => setPage(page - 1)}>Previous</button>
      <span>Page {page + 1} · {totalElements} total</span>
      <button className="secondary" disabled={(page + 1) * size >= totalElements}
        onClick={() => setPage(page + 1)}>Next</button>
    </div>
  )
}

export function Listing({ data, wallet, setPage, destination }) {
  const { items } = data
  return <>
    {!items.length ? <Feedback state="empty">No matching records.</Feedback> : wallet ?
      <div className="wallet-grid">{items.map(row =>
        <Link className="card p-5" key={row.id} to={'/' + (destination || 'wallets') + '/' + row.id}>
          <h2><Wallet size={18} />{row.currency}</h2>
          <p className="mt-4">Available balance</p>
          <strong className="text-xl block my-2">{format(row.balance)}</strong>
          <span className="text-link">{destination ? 'Select wallet' : 'Manage wallet'} →</span>
        </Link>)}</div> :
      <section className="card overflow-x-auto">
        <table className="live-table" aria-label="Payments">
          <thead><tr><th>Created (UTC)</th><th>Payment</th><th>Status</th><th>Amount</th></tr></thead>
          <tbody>{items.map(row => <tr key={row.id}>
            <td data-label="Created">{utc(row.createdAt)}</td>
            <td data-label="Payment"><Link className="text-link" to={'/' + (destination || 'payments') + '/' + row.id}
              aria-label={'Payment ' + row.id}>{row.id.slice(0, 8)} →</Link></td>
            <td data-label="Status"><div className="grid justify-items-start gap-1">
              <Status value={row.status} /><Status value={row.refundStatus} /></div></td>
            <td data-label="Amount">{row.currency} {format(row.amount)}</td>
          </tr>)}</tbody>
        </table>
      </section>}
    <Pagination data={data} setPage={setPage} />
  </>
}

export default function Management({ resource }) {
  const { id } = useParams()
  const wallet = resource === 'wallets'
  const [page, setPage] = useState(0)
  const [status, setStatus] = useState('')
  const { busy, data, error, wait, reload } = useRecords(resource, page, status, id)
  const title = wallet ? 'Wallets' : 'Payments'
  return <>
    <div className="heading">
      <div><h1>{id ? (wallet ? 'Wallet details' : 'Payment details') : title}</h1>
        {id ? <Link className="text-link mt-2" to={'/' + resource}>← All {resource}</Link>
          : <p>{wallet ? 'Manage simulated balances by currency.' : 'Create pending payments and review their status.'}</p>}
      </div>
      <button className="secondary" disabled={busy || wait > 0} onClick={reload}>
        <RefreshCw size={15} />{wait ? 'Retry in ' + wait + 's' : 'Refresh'}</button>
    </div>
    {!id && <section className="card p-5 mb-5">
      <h2><Plus size={18} />{wallet ? 'New wallet' : 'New payment'}</h2>
      <Form kind={wallet ? 'wallet' : 'payment'} />
    </section>}
    {!wallet && !id && <label className="filter">Payment status
      <select value={status} onChange={e => { setStatus(e.target.value); setPage(0) }}>
        <option value="">All statuses</option>
        {['PENDING', 'PROCESSING', 'SUCCESS', 'FAILED'].map(value => <option key={value}>{value}</option>)}
      </select></label>}
    {busy && <Feedback state="loading" />}
    {error && <Feedback state="error">Could not load the latest records. {error} Use Refresh to check again. Do not repeat a confirmed operation.</Feedback>}
    {data && (id ? <Detail key={id} row={data} wallet={wallet} />
      : <Listing data={data} wallet={wallet} setPage={setPage} />)}
  </>
}
