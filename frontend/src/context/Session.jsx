import { createContext, useContext, useEffect, useRef, useState } from 'react'
import { wallets, payments } from '../services/api'

const Session = createContext(null)

export function useSession() {
  return useContext(Session)
}

export default function SessionProvider({ children }) {
  const credential = useRef('')
  const pending = useRef(null)
  const [active, setActive] = useState(false)
  const [data, setData] = useState(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [wait, setWait] = useState(0)

  useEffect(() => {
    if (!wait) return
    const timer = setTimeout(() => setWait(wait - 1), 1000)
    return () => clearTimeout(timer)
  }, [wait])

  function logout() {
    pending.current?.abort()
    pending.current = null
    credential.current = ''
    setActive(false)
    setData(null)
    setBusy(false)
    setError('')
  }

  async function load(key = credential.current) {
    if (pending.current || wait || !key) return
    const request = new AbortController()
    pending.current = request
    setError('')
    setBusy(true)
    setData(null)
    try {
      const walletPage = await wallets(key, request.signal)
      if (request.signal.aborted) return
      credential.current = key
      setActive(true)
      const paymentPage = await payments(key, request.signal)
      if (!request.signal.aborted) setData({ walletPage, paymentPage })
    } catch (failure) {
      if (request.signal.aborted) return
      if (failure.status === 401) logout()
      setWait(failure.wait || 0)
      setError(failure.message)
    } finally {
      if (pending.current === request) {
        pending.current = null
        setBusy(false)
      }
    }
  }

  useEffect(() => {
    window.addEventListener('pagehide', logout)
    return () => window.removeEventListener('pagehide', logout)
  }, [])

  return <Session.Provider value={{ active, data, busy, error, wait, load, logout }}>
    {children}
  </Session.Provider>
}
