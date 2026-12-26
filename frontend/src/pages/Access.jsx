import { useState } from 'react'
import { Link } from 'react-router-dom'
import { Eye, EyeOff } from 'lucide-react'
import { useSession } from '../context/Session'
import { Feedback } from '../components/Records'
import { supportsExactMoney } from '../utils/money'

const compatible = supportsExactMoney()

export default function Access() {
  const [visible, setVisible] = useState(false)
  const { logout, logoutPending, load, busy, error, wait } = useSession()

  function submit(event) {
    event.preventDefault()
    const { merchant, password } = event.currentTarget.elements
    const credentials = { username: merchant.value, password: password.value }
    password.value = ''
    setVisible(false)
    load(credentials)
  }

  return (
    <main className="center">
      <title>Merchant access | PayFlow</title>
      <section className="card">
        <img src="/mark.svg" width="48" alt="PayFlow" />
        <h1>Merchant access</h1>
        <p>Merchant workspace · Simulated funds</p>
        <p>Sign in with your provisioned account. No real money moves.</p>
        {!compatible ? <Feedback state="error">
          This browser lacks required financial or session safeguards. Update your browser to access live data.
        </Feedback> : logoutPending ? <>
          {error && <Feedback state="error">{error}</Feedback>}
          <button className="button mt-4" disabled={busy} onClick={logout}>Retry logout</button>
        </> : <form onSubmit={submit} className="mt-5">
          <label htmlFor="merchant" className="font-semibold">Username</label>
          <div className="search w-full mt-2 mb-4">
            <input id="merchant" name="merchant" autoComplete="username" required maxLength={64}
              disabled={busy} className="flex-1 min-w-0" spellCheck="false" autoCapitalize="none" />
          </div>
          <label htmlFor="password" className="font-semibold">Password</label>
          <div className="search w-full mt-2">
            <input id="password" name="password" type={visible ? 'text' : 'password'} required maxLength={256}
              className="flex-1 min-w-0" disabled={busy}
              spellCheck="false" autoCapitalize="none" autoComplete="current-password" />
            <button type="button" aria-label={visible ? 'Hide password' : 'Show password'}
              onClick={() => setVisible(!visible)}>{visible ? <EyeOff size={18} /> : <Eye size={18} />}</button>
          </div>
          {error && <Feedback state="error">{error}</Feedback>}
          <button className="button w-full mt-4" disabled={busy || wait > 0}>
            {busy ? 'Connecting…' : wait ? 'Try again in ' + wait + 's' : 'Open dashboard'}
          </button>
        </form>}
        {!busy && !logoutPending && <Link className="text-link" to="/preview/dashboard">Explore sample data</Link>}
      </section>
    </main>
  )
}
