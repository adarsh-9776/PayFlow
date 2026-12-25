import { findWallet } from '../utils/operation'
import { useEffect, useEffectEvent, useState } from 'react'
import { useSession } from '../context/Session'

export default function useRecords(resource, page = 0, status = '', id, entryId) {
  const { send, version, wait, initial, setInitial } = useSession()
  const [refresh, setRefresh] = useState(0)
  const [result, setResult] = useState(null)
  const key = [resource, page, status, id, entryId, version, refresh].join(':')
  const dashboard = resource === 'dashboard'

  const read = useEffectEvent(async signal => {
    if (wait) {
      setResult({ key, error: 'Quota reached. Refresh after the cooldown.' })
      return
    }
    try {
      let data
      if (dashboard) {
        const walletPage = initial || await send({ resource: 'wallets' }, signal)
        if (!walletPage || signal.aborted) return
        setInitial(null)
        const paymentPage = await send({ resource: 'payments' }, signal)
        if (!paymentPage) return
        data = { walletPage, paymentPage }
      } else if (resource === 'originalWallet') {
        data = await findWallet(id, options => send(options, signal))
        if (data === null) throw new Error('Original wallet unavailable.')
      } else {
        data = await send({ resource, page, status, id, entryId }, signal)
      }
      if (data && !signal.aborted) setResult({ key, data })
    } catch (failure) {
      if (!signal.aborted) setResult({ key, error: failure.message })
    }
  })

  useEffect(() => {
    const controller = new AbortController()
    // Defer until the route is mounted. Never retry on cooldown ticks.
    const timer = setTimeout(() => read(controller.signal), 0)
    return () => {
      clearTimeout(timer)
      controller.abort()
    }
  }, [key])

  function reload() {
    setInitial(null)
    setRefresh(value => value + 1)
  }

  const current = result?.key === key ? result : null
  return { ...current, busy: !current, wait, reload }
}
