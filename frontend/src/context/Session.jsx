import { createContext, useCallback, useContext, useEffect, useRef, useState } from 'react'
import { browserSession, request } from '../services/api'
import { supportsExactMoney } from '../utils/money'

const Session = createContext(null)

export function useSession() {
  return useContext(Session)
}

export default function SessionProvider({ children }) {
  const controller = useRef(null)
  const csrf = useRef('')
  const [active, setActive] = useState(false)
  const [checking, setChecking] = useState(true)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [wait, setWait] = useState(0)
  const [version, setVersion] = useState(0)
  const [logoutPending, setLogoutPending] = useState(false)

  useEffect(() => {
    if (!wait) return
    const timer = setTimeout(() => setWait(wait - 1), 1000)
    return () => clearTimeout(timer)
  }, [wait])

  const clear = useCallback((message = '') => {
    controller.current?.abort()
    controller.current = null
    csrf.current = ''
    setActive(false)
    setBusy(false)
    setError(message)
  }, [])

  const connect = useCallback(async credentials => {
    if (controller.current) return
    const session = new AbortController()
    controller.current = session
    setBusy(true)
    setError('')
    try {
      const read = () => browserSession('session', null, undefined, session.signal)
      let state = await read()
      if (credentials) {
        if (state.authenticated) throw new Error('A session already exists. Reload before continuing.')
        await browserSession('login', state.csrfToken, credentials, session.signal)
        state = await read()
        if (!state.authenticated) throw new Error('Session unavailable. Check browser cookie settings.')
      }
      if (session.signal.aborted) return
      if (state.authenticated) {
        csrf.current = state.csrfToken
        setActive(true)
      } else controller.current = null
    } catch (failure) {
      if (session.signal.aborted) return
      controller.current = null
      setError(failure.message)
      if (failure.wait) setWait(failure.wait)
    } finally {
      if (!session.signal.aborted) {
        setChecking(false)
        setBusy(false)
      }
    }
  }, [])

  useEffect(() => {
    const timer = setTimeout(() => {
      if (supportsExactMoney() && !window.location.pathname.startsWith('/preview')) connect()
      else setChecking(false)
    }, 0)
    const hide = () => clear()
    const show = event => { if (event.persisted) window.location.reload() }
    window.addEventListener('pagehide', hide)
    window.addEventListener('pageshow', show)
    return () => {
      clearTimeout(timer)
      window.removeEventListener('pagehide', hide)
      window.removeEventListener('pageshow', show)
    }
  }, [clear, connect])

  async function logout() {
    const token = csrf.current
    clear()
    setBusy(true)
    setLogoutPending(true)
    try {
      await browserSession('logout', token)
      setLogoutPending(false)
    } catch (failure) {
      if (failure.status === 401) setLogoutPending(false)
      else {
        csrf.current = token
        setError('Logout was not confirmed. Retry or reload to check the session. A pending write may have completed.')
      }
    } finally {
      setBusy(false)
    }
  }

  const send = useCallback(async (options, signal) => {
    const session = controller.current
    if (!session || !csrf.current) return
    const combined = signal ? AbortSignal.any([session.signal, signal]) : session.signal
    try {
      const result = await request(csrf.current, combined, options)
      if (!combined.aborted) return result
    } catch (failure) {
      if (combined.aborted) return
      if ([401, 403].includes(failure.status)) {
        clear(failure.message + ' Check records before repeating any pending operation.')
        return
      }
      if (failure.wait) setWait(value => Math.max(value, failure.wait))
      throw failure
    }
  }, [clear])

  function invalidate() {
    setVersion(value => value + 1)
  }

  return <Session.Provider value={{ active, busy, error, wait, load: connect, logout, logoutPending, send, version, invalidate }}>
    {checking ? <p className="center" role="status">Checking session…</p> : children}
  </Session.Provider>
}
