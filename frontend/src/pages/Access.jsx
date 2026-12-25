import { useState } from 'react'
import { Link } from 'react-router-dom'
import { Eye, EyeOff } from 'lucide-react'
import { useSession } from '../context/Session'
import { Feedback } from '../components/Records'
import { supportsExactMoney } from '../utils/money'

const compatible = supportsExactMoney()

export default function Access() {
  const [visible, setVisible] = useState(false)
  const { logout, load, busy, error, wait } = useSession()

  function submit(event) {
    event.preventDefault()
    const input = event.currentTarget.elements.merchant
    const key = input.value
    input.value = ''
    setVisible(false)
    load(key)
  }

  return (
    <main className="center">
      <title>Merchant access | PayFlow</title>
      <section className="card">
        <img src="/mark.svg" width="48" alt="PayFlow" />
        <h1>Merchant access</h1>
        <p>Local demonstration only · Simulated funds</p>
        <p>Use a disposable development key. This tab keeps it in memory until logout or reload.</p>
        {!compatible ? <Feedback state="error">
          This browser lacks required financial or session safeguards. Update your browser to access live data.
        </Feedback> : <form onSubmit={submit} autoComplete="off" className="mt-5">
          <label htmlFor="merchant" className="font-semibold">Merchant API key</label>
          <div className="search w-full mt-2">
            <input id="merchant" type={visible ? 'text' : 'password'} required pattern="[a-f0-9]{64}"
              aria-describedby="format" className="flex-1 min-w-0" disabled={busy}
              spellCheck="false" autoCapitalize="none" autoComplete="off" />
            <button type="button" aria-label={visible ? 'Hide key' : 'Show key'}
              onClick={() => setVisible(!visible)}>{visible ? <EyeOff size={18} /> : <Eye size={18} />}</button>
          </div>
          <small id="format">64 lowercase hexadecimal characters</small>
          {error && <Feedback state="error">{error}</Feedback>}
          <button className="button w-full mt-4" disabled={busy || wait > 0}>
            {busy ? 'Connecting…' : wait ? 'Try again in ' + wait + 's' : 'Open dashboard'}
          </button>
        </form>}
        <Link onClick={logout} className="text-link" to="/preview/dashboard">Explore sample data</Link>
      </section>
    </main>
  )
}
