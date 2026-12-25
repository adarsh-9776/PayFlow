import { ArrowDownLeft, ArrowLeftRight, CreditCard, RotateCcw } from 'lucide-react'

const icons = { Payment: CreditCard, Transfer: ArrowLeftRight, Refund: RotateCcw, Credit: ArrowDownLeft }

export function Feedback({ state, children }) {
  return <p className={'feedback ' + state} role={state === 'error' ? 'alert' : 'status'}>
    {state === 'loading' ? 'Loading…' : children}
  </p>
}

export default function Records({ rows, title }) {
  if (!rows.length) return <Feedback state="empty">No matching preview records.</Feedback>
  return (
    <table aria-label={title}>
      <thead><tr><th>Type</th><th>Reference</th><th>Date (UTC)</th><th>Amount</th><th>Status</th></tr></thead>
      <tbody>
        {rows.map(([type, reference, date, amount, status]) => {
          const Icon = icons[type]
          return (
            <tr key={reference}>
              <td><div className="flex items-center gap-3">
                <span className={'symbol ' + type}><Icon size={17} /></span>
                <div>{type}<small className="mobile-detail">{reference} · {date} UTC</small></div>
              </div></td>
              <td>{reference}</td><td>{date}</td>
              <td>{amount}</td>
              <td><span className={'badge ' + status}><span className="dot" />{status}</span></td>
            </tr>
          )
        })}
      </tbody>
    </table>
  )
}
