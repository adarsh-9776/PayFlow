import { useState } from 'react'
import { Link } from 'react-router-dom'
import { ArrowRight, CalendarDays, ChevronDown, CreditCard, Plus, RotateCcw, Wallet } from 'lucide-react'
import { Area, AreaChart, CartesianGrid, Pie, PieChart, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
import { records, weeks } from '../preview'
import Records from '../components/Records'

const summaries = [
  { name: 'Wallet balance', icon: Wallet, type: 'Payment', values: ['₹2,48,560.00', '₹2,21,340.00'],
    trends: ['+12.3%', '+8.4%'], color: '#2563eb', points: '0,35 12,30 24,33 36,18 48,22 60,14 72,19 84,7 96,10 108,2' },
  { name: 'Successful payments', icon: CreditCard, type: 'Credit', values: ['₹86,420.00', '₹79,800.00'],
    trends: ['+8.3%', '+4.2%'], color: '#059669', points: '0,36 12,25 24,29 36,20 48,23 60,11 72,18 84,8 96,11 108,4' },
  { name: 'Refunds issued', icon: RotateCcw, type: 'Refund', values: ['₹4,280.00', '₹4,520.00'],
    trends: ['−5.3%', '−2.1%'], color: '#8056d9', points: '0,9 12,16 24,8 36,23 48,18 60,27 72,21 84,33 96,27 108,36' },
]

function Summary({ item, period }) {
  const Icon = item.icon
  return (
    <article className="card summary">
      <h2><span className={'symbol ' + item.type}><Icon size={19} /></span>{item.name}</h2>
      <strong>{item.values[period]}</strong>
      <p><b>{item.trends[period]}</b> vs prior week</p>
      <svg aria-hidden="true" viewBox="0 0 110 40">
        <polyline points={item.points} stroke={item.color} strokeWidth="2.5" fill="none" strokeLinejoin="round" />
      </svg>
    </article>
  )
}

const statuses = ['Success', 'Pending', 'Processing', 'Failed']
const colors = ['#2563eb', '#f5ac27', '#8b5cf6', '#ef5555']

function Charts({ week }) {
  const points = week.counts.map((count, i) => ({
    day: (week.start + i) + ' Jun', count, prior: week.previous[i],
  }))
  const slices = statuses.map((name, i) => ({ name, value: week.statuses[i], fill: colors[i] }))
  const total = week.counts.reduce((sum, count) => sum + count, 0)
  return (
    <div className="charts">
      <section className="card activity">
        <h2>Payment activity</h2>
        <div className="legend"><span>Selected week</span><span>Prior week</span></div>
        <div className="plot">
          <ResponsiveContainer width="100%" height="100%" minWidth={0}>
            <AreaChart data={points} margin={{ top: 8, right: 20, bottom: 0, left: 0 }}>
              <defs>
                <linearGradient id="area" x1="0" y1="0" x2="0" y2="1">
                  <stop offset="0%" stopColor="#2563eb" stopOpacity={0.2} />
                  <stop offset="100%" stopColor="#2563eb" stopOpacity={0.01} />
                </linearGradient>
              </defs>
              <CartesianGrid vertical={false} strokeDasharray="4 4" stroke="#dbe3ee" />
              <XAxis dataKey="day" tickMargin={10} tickLine={false} axisLine={false} minTickGap={6} />
              <YAxis width={35} axisLine={false} tickLine={false} domain={[0, 300]} ticks={[0,75,150,225,300]} />
              <Tooltip contentStyle={{ borderRadius: 10, fontSize: 13 }} />
              <Area dataKey="prior" name="Prior week" type="monotone" fill="none" stroke="#64748b"
                strokeWidth={2} strokeDasharray="5 5" isAnimationActive={false} />
              <Area dataKey="count" name="Selected week" type="monotone" fill="url(#area)"
                stroke="#2563eb" strokeWidth={3} isAnimationActive={false} />
            </AreaChart>
          </ResponsiveContainer>
        </div>
        <p className="sr-only">{points.map(p => p.day + ': ' + p.count + ' payments, prior week ' + p.prior).join('. ')}</p>
      </section>
      <section className="card distribution">
        <h2>Payment status</h2>
        <div className="donut">
          <PieChart width={166} height={166} accessibilityLayer={false}>
            <Pie data={slices} dataKey="value" innerRadius={61} outerRadius={79}
              startAngle={90} endAngle={-270} isAnimationActive={false} strokeWidth={3} />
          </PieChart>
          <div><strong>{total.toLocaleString('en-IN')}</strong> Payments</div>
        </div>
        <ul>{slices.map(s =>
          <li key={s.name}><span className="dot" style={{ background: s.fill }} />{s.name}
            <b>{s.value.toLocaleString('en-IN')}</b></li>
        )}</ul>
      </section>
    </div>
  )
}

export default function Dashboard() {
  const [period, setPeriod] = useState(0)
  return (
    <>
      <div className="heading">
        <div><h1>Dashboard</h1><p>Preview data · INR wallet and payment overview</p></div>
        <div className="actions">
          <label className="period"><CalendarDays size={16} />
            <select aria-label="Summary week" value={period} onChange={e => setPeriod(Number(e.target.value))}>
              {weeks.map((week, i) => <option key={week.label} value={i}>{week.label}</option>)}
            </select><ChevronDown size={15} />
          </label>
          <details className="relative" onBlur={event => {
            if (!event.currentTarget.contains(event.relatedTarget)) event.currentTarget.open = false
          }} onKeyDown={event => {
            if (event.key === 'Escape') {
              event.currentTarget.open = false
              event.currentTarget.querySelector('summary').focus()
            }
          }}>
            <summary className="button cursor-pointer"><Plus size={18} />Quick actions</summary>
            <div className="card quick-links">
              <Link to="/preview/payments">View payments</Link>
              <Link to="/preview/wallets">Open wallets</Link>
              <Link to="/preview/refunds">Review refunds</Link>
              <Link to="/preview/transfers">View transfers</Link>
            </div>
          </details>
        </div>
      </div>
      <div className="summaries">
        {summaries.map(item => <Summary key={item.name} item={item} period={period} />)}
      </div>
      <Charts week={weeks[period]} />
      <section className="card overflow-hidden">
        <div className="section-title">
          <h2>Recent transactions</h2>
          <Link to="/preview/transactions">View all <ArrowRight size={15} /></Link>
        </div>
        <Records rows={records.slice(0, 5)} title="Recent preview transactions" />
      </section>
    </>
  )
}
