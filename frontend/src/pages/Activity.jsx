import { useState } from 'react'
import { Link, useOutletContext, useParams } from 'react-router-dom'
import { ArrowLeftRight, RefreshCw, RotateCcw } from 'lucide-react'
import { Feedback } from '../components/Records'
import useRecords from '../hooks/useRecords'
import { decimal, units } from '../utils/money'
import { refund, remaining, source, transfer } from '../utils/operation'
import { Listing, Pagination, Status } from './Management'

const titles = { refunds: 'Refunds', transfers: 'Transfers', transactions: 'Transactions' }
const format = value => decimal(units(value))
const timestamp = value => new Date(value).toISOString().slice(0, 19).replace('T', ' ') + ' UTC'
const direction = (row, walletId) => row.senderWalletId === walletId ? 'Outgoing' : 'Incoming'

function ReadState({ result }) {
  if (result.busy) return <Feedback state="loading" />
  if (!result.error) return null
  return <div className="card p-4">
    <Feedback state="error">{result.error} Refresh the records without repeating a confirmed operation.</Feedback>
    <button className="secondary mt-3" disabled={result.wait > 0} onClick={result.reload}>
      {result.wait ? 'Retry in ' + result.wait + 's' : 'Refresh records'}
    </button>
  </div>
}

function Selection({ resource }) {
  const [page, setPage] = useState(0)
  const payments = resource === 'refunds'
  const result = useRecords(payments ? 'payments' : 'wallets', page, payments ? 'SUCCESS' : '')
  return <>
    <p className="mb-5">{payments
      ? 'Select a successful payment. Only wallet-funded payments with an outstanding refundable amount can be refunded.'
      : 'Select one of your wallets to view its ' + resource + '.'}</p>
    <ReadState result={result} />
    {result.data && <Listing data={result.data} wallet={!payments} setPage={setPage} destination={resource} />}
  </>
}

function EntryForm({ record, isRefund }) {
  const review = useOutletContext()
  const [error, setError] = useState('')
  const [amount, setAmount] = useState('')
  const available = isRefund ? remaining(record) : format(record.balance)
  if (isRefund && !units(available)) {
    return <p>No refundable balance. Only successful wallet-funded payments with remaining funds qualify.</p>
  }

  function submit(event) {
    event.preventDefault()
    const fields = new FormData(event.currentTarget)
    try {
      const intent = isRefund
        ? refund(record, amount, fields.get('reason'))
        : transfer(record, fields.get('recipient'), amount)
      setError('')
      review(intent)
    } catch (failure) {
      setError(failure.message)
    }
  }

  return <section className="card p-5">
    <h2>{isRefund ? <RotateCcw size={18} /> : <ArrowLeftRight size={18} />}
      {isRefund ? 'Refund to original wallet' : 'Send simulated funds'}</h2>
    <p className="mt-2">{isRefund ? 'The original payment stays successful.'
      : 'Use another merchant’s wallet in the same currency. A UUID does not verify identity.'}</p>
    <form className="finance-form entry-form" onSubmit={submit} autoComplete="off">
      {!isRefund && <label className="w-full">Destination wallet UUID
        <input name="recipient" required spellCheck="false" placeholder="Enter the full wallet UUID" />
      </label>}
      <label>Amount ({record.currency})
        <input inputMode="decimal" name="amount" required value={amount} placeholder="0.0000"
          onChange={event => setAmount(event.target.value)} />
      </label>
      {isRefund && <>
        <button type="button" className="secondary" onClick={() => { setAmount(available); setError('') }}>
          Use full remaining amount
        </button>
        <label className="w-full">Reason (optional)
          <input name="reason" placeholder="Up to 255 characters. Never include credentials." />
        </label>
      </>}
      <button className="button">{isRefund ? 'Review refund' : 'Review transfer'}</button>
      {error && <p role="alert" className="error w-full p-2">{error}</p>}
    </form>
  </section>
}

function OriginalWallet({ currency }) {
  const result = useRecords('originalWallet', 0, '', currency)
  return result.data
    ? <p>Current wallet balance · {currency} {format(result.data.balance)}</p>
    : <ReadState result={result} />
}

function EntryDetail({ resource, parent, entryId }) {
  const result = useRecords(resource, 0, '', parent.id, entryId)
  const row = result.data
  const isRefund = resource === 'refunds'
  return <>
    <Link className="text-link" to={'/' + resource + '/' + parent.id}>← Back to {resource}</Link>
    <ReadState result={result} />
    {row && <section className="card p-5 mt-4 break-words">
      <h2>{isRefund ? 'Refund details' : direction(row, parent.id) + ' transfer'}</h2>
      <strong className="block my-3 text-xl">{row.currency} {format(row.amount)}</strong>
      <p>Reference · {row.id}</p>
      <p>Created · {timestamp(row.createdAt)}</p>
      {isRefund ? <>
        <p>Reason · {row.reason || 'None provided'}</p>
        <OriginalWallet currency={row.currency} />
      </> : <>
        <p>Sender · {row.senderWalletId}</p>
        <p>Recipient · {row.receiverWalletId}</p>
      </>}
    </section>}
  </>
}

function History({ resource, parent }) {
  const [page, setPage] = useState(0)
  const result = useRecords(resource, page, '', parent.id)
  const ledger = resource === 'transactions'
  const refunds = resource === 'refunds'
  return <section className="mt-6">
    <h2>{refunds ? 'Refund history' : ledger ? 'Wallet ledger' : 'Transfer history'}</h2>
    <p className="mt-1 mb-4">Newest first · {refunds ? 'Selected payment' : 'Selected wallet'} only</p>
    <ReadState result={result} />
    {result.data && <>
      {!result.data.items.length ? <Feedback state="empty">No {resource} on this page.</Feedback> :
        <div className="card overflow-x-auto">
          <table className="live-table history" aria-label={titles[resource]}>
            <thead><tr><th>Created (UTC)</th><th>{ledger ? 'Source' : 'Type'}</th>
              <th>Amount</th><th>{ledger ? 'Resulting balance' : 'Details'}</th></tr></thead>
            <tbody>{result.data.items.map(row => {
              const reference = row.paymentId || row.refundId || row.transferId
              return <tr key={row.id}>
                <td data-label="Created">{timestamp(row.createdAt)}</td>
                <td data-label="Source">{ledger ? source(row) : refunds ? 'Refund' : direction(row, parent.id)}
                  {ledger && reference && <small className="block">{reference}</small>}</td>
                <td data-label="Amount">{parent.currency} {format(row.amount)}</td>
                <td data-label={ledger ? 'Resulting balance' : 'Details'}>{ledger
                  ? parent.currency + ' ' + format(row.resultingBalance)
                  : <Link className="text-link" to={'/' + resource + '/' + parent.id + '/' + row.id}
                      aria-label={'View ' + row.id}>View {row.id.slice(0, 8)} →</Link>}</td>
              </tr>
            })}</tbody>
          </table>
        </div>}
      <Pagination data={result.data} setPage={setPage} />
    </>}
  </section>
}

function Selected({ resource, id, entryId }) {
  const isRefund = resource === 'refunds'
  const parent = isRefund ? 'payments' : 'wallets'
  const result = useRecords(parent, 0, '', id)
  const row = result.data
  return <>
    <div className="heading">
      <Link className="text-link" to={'/' + resource}>← Choose another {isRefund ? 'payment' : 'wallet'}</Link>
      <button className="secondary" disabled={result.busy || result.wait > 0} onClick={result.reload}>
        <RefreshCw size={15} />{result.wait ? 'Retry in ' + result.wait + 's' : 'Refresh'}
      </button>
    </div>
    <ReadState result={result} />
    {row && <>
      <section className="card p-5 mb-5">
        <Link className="text-link break-all" to={'/' + parent + '/' + row.id}>
          {isRefund ? 'Payment' : 'Wallet'} · {row.id}
        </Link>
        {isRefund && <div className="flex gap-2 mt-3 flex-wrap">
          <Status value={row.status} /><Status value={row.refundStatus} />
        </div>}
        <div className="balances">
          <div>{isRefund ? 'Original amount' : 'Available balance'}
            <strong>{row.currency} {format(isRefund ? row.amount : row.balance)}</strong></div>
          {isRefund && <>
            <div>Refunded<strong>{row.currency} {format(row.refundedAmount)}</strong></div>
            <div>Remaining refundable<strong>{row.currency} {remaining(row)}</strong></div>
          </>}
        </div>
      </section>
      {entryId ? <EntryDetail resource={resource} parent={row} entryId={entryId} /> : <>
        {resource !== 'transactions' && <EntryForm record={row} isRefund={isRefund} />}
        <History resource={resource} parent={row} />
      </>}
    </>}
  </>
}

export default function Activity({ resource }) {
  const { id, entryId } = useParams()
  return <>
    <h1>{titles[resource]}</h1>
    <p className="mt-1 mb-5">Live merchant data · Simulated funds only</p>
    {id ? <Selected key={id + ':' + entryId} resource={resource} id={id} entryId={entryId} />
      : <Selection resource={resource} />}
  </>
}
