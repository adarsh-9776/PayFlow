import { createContext, useCallback, useContext, useEffect, useRef, useState } from 'react'
import { request } from '../services/api'

const Session = createContext(null)

export function useSession() {
  return useContext(Session)
}

export default function SessionProvider({ children }) {
  const credential = useRef('')
  const controller = useRef(null)
  const [active, setActive] = useState(false)
  const [initial, setInitial] = useState(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [wait, setWait] = useState(0)
  const [version, setVersion] = useState(0)

  useEffect(() => {
    if (!wait) return
    const timer = setTimeout(() => setWait(wait - 1), 1000)
    return () => clearTimeout(timer)
  }, [wait])

  const logout = useCallback(() => {
    controller.current?.abort()
    controller.current = null
    credential.current = ''
    setActive(false)
    setInitial(null)
    setBusy(false)
    setError('')
  }, [])

  const send = useCallback(async (options, signal) => {
    const session = controller.current
    if (!session) return
    const combined = signal ? AbortSignal.any([session.signal, signal]) : session.signal
    try {
      const result = await request(credential.current, combined, options)
      if (!combined.aborted) return result
    } catch (failure) {
      if (combined.aborted) return
      if (failure.status === 401) {
        logout()
        setError(failure.message)
        return
      }
      if (failure.wait) setWait(value => Math.max(value, failure.wait))
      throw failure
    }
  }, [logout])

  async function load(key) {
    if (controller.current || wait || !key) return
    controller.current = new AbortController()
    credential.current = key
    setError('')
    setBusy(true)
    try {
      const page = await send({ resource: 'wallets' })
      if (!page) return
      setInitial(page)
      setActive(true)
      setBusy(false)
    } catch (failure) {
      logout()
      setError(failure.message)
    }
  }

  useEffect(() => {
    window.addEventListener('pagehide', logout)
    return () => window.removeEventListener('pagehide', logout)
  }, [logout])

  function invalidate() {
    setInitial(null)
    setVersion(value => value + 1)
  }

  return <Session.Provider value={{ active, busy, error, wait, load, logout, send, version, invalidate, initial, setInitial }}>
    {children}
  </Session.Provider>
}
