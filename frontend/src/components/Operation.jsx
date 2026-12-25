import { useEffect, useRef, useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { useSession } from '../context/Session'
import { findWallet, submitOnce, uncertain } from '../utils/operation'

export const labels = {
  wallet: 'Create wallet', credit: 'Add simulated funds', debit: 'Withdraw simulated funds',
  payment: 'Create payment', process: 'Process payment',
}

const conflicts = {
  wallet: 'A wallet already exists for this currency.',
  credit: 'Balance limit or key conflict. Check the wallet.',
  debit: 'Insufficient funds or key conflict. Check the wallet.',
  payment: 'This operation key conflicts with another payment.',
  process: 'Check payment status and available funds in the matching currency wallet.',
}

export default function Operation({ intent, close }) {
  const { send, invalidate, wait, logout } = useSession()
  const navigate = useNavigate()
  const dialog = useRef(null)
  const lock = useRef(null)
  const [busy, setBusy] = useState(false)
  const [unknown, setUnknown] = useState(false)
  const [error, setError] = useState('')
  const [blocked, setBlocked] = useState(false)
  const { kind, resource, currency, amount, id, token } = intent

  useEffect(() => {
    const modal = dialog.current
    modal.showModal()
    modal.querySelector('h2').focus()
    return () => modal.close()
  }, [])

  useEffect(() => {
    if (!busy && !unknown) return
    function warn(event) {
      event.preventDefault()
      event.returnValue = true
    }
    window.addEventListener('beforeunload', warn)
    return () => window.removeEventListener('beforeunload', warn)
  }, [busy, unknown])

  function finish(path, message) {
    invalidate()
    close({ path, message })
    navigate(path)
  }

  async function submit() {
    if (lock.current || wait || blocked) return
    setBusy(true)
    setError('')
    try {
      const result = await submitOnce(lock, intent, send)
      if (!result) return
      const destination = id || result.id
      let message = 'Wallet created.'
      if (kind === 'credit') message = 'Simulated credit confirmed.'
      if (kind === 'debit') message = 'Simulated withdrawal confirmed.'
      if (kind === 'payment') message = result.created
        ? 'Payment created. No funds were deducted.' : 'Existing payment retrieved. No duplicate created.'
      if (kind === 'process') message = result.status === 'FAILED'
        ? 'Payment declined. No funds were deducted.' : 'Payment processed successfully.'
      finish('/' + resource + '/' + destination, message)
    } catch (failure) {
      if (uncertain(failure.status)) setUnknown(true)
      if (failure.status === 409) setBlocked(true)
      setError(failure.status === 409 ? conflicts[kind] : failure.message)
    } finally {
      setBusy(false)
    }
  }

  async function reconcile() {
    if (busy || wait) return
    if (kind === 'wallet') {
      setBusy(true)
      try {
        const wallet = await findWallet(currency, send)
        if (wallet === undefined) return
        if (wallet) finish('/wallets/' + wallet.id, currency + ' wallet found. Check its current balance.')
        else finish('/wallets', currency + ' was not found. Refresh before creating another wallet.')
      } catch (failure) {
        setError(failure.message)
      } finally {
        setBusy(false)
      }
      return
    }
    const path = '/' + resource + (id ? '/' + id : '')
    finish(path, 'Check the latest records before starting a new operation.')
  }

  return <dialog className="confirm" ref={dialog} aria-labelledby="confirm-heading"
    onKeyDown={event => { if (event.key === 'Enter' && event.repeat) event.preventDefault() }}
    onCancel={event => { event.preventDefault(); if (!busy && !unknown && !blocked) close() }}>
    <h2 id="confirm-heading" tabIndex={-1}>{labels[kind]}</h2>
    <strong className="block my-4 text-xl">{currency} {amount}</strong>
    {id && <p className="break-all mb-3">{kind === 'process' ? 'Payment' : 'Wallet'} · {id}</p>}
    <p>Simulation only. No real money moves.</p>
    {kind === 'payment' && <p>This creates a pending payment without deducting funds.</p>}
    {kind === 'process' && <p>Approval debits the matching wallet. The server determines the outcome.</p>}
    {error && <p role="alert" className="error p-3 mt-3">{error}</p>}
    {unknown && <p className="mt-3 font-semibold">This operation may have succeeded.
      {token ? ' Retry here with the same key and details. Checking records, reloading or logging out discards this key.'
        : ' Check the latest record before trying again.'}</p>}
    {busy && <p className="mt-2">The server may already have committed this operation. Logging out or reloading loses recovery details and cannot undo it.</p>}
    <div className="actions mt-5 flex-wrap">
      {!blocked && (!unknown || token) && <button className="button" disabled={busy || wait > 0} onClick={submit}>
        {busy ? 'Submitting…' : wait ? 'Retry in ' + wait + 's' : unknown ? 'Retry same operation' : 'Confirm'}
      </button>}
      {unknown || blocked
        ? <button className="secondary" disabled={busy || wait > 0} onClick={reconcile}>
          {wait ? 'Check in ' + wait + 's' : 'Check records'}
        </button>
        : <button className="secondary" disabled={busy} onClick={() => close()}>Cancel</button>}
      {(busy || unknown || blocked) && <button className="text-link" onClick={logout}>Log out</button>}
    </div>
  </dialog>
}
