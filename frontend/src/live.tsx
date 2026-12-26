import { createContext, useCallback, useContext, useEffect, useRef, useState, type ReactNode } from 'react'
import type { Change } from './api'

interface Live { connected: boolean; tick: number; feed: Change[] }
const LiveContext = createContext<Live>({ connected: false, tick: 0, feed: [] })
export const useLive = () => useContext(LiveContext)

const FEED_SIZE = 40

/** Holds the one connection to GET /stream. `tick` changes whenever something changed on the server. */
export function LiveProvider({ children }: { children: ReactNode }) {
  const [live, setLive] = useState<Live>({ connected: false, tick: 0, feed: [] })
  useEffect(() => {
    let source: EventSource
    let retry: number | undefined
    const connect = () => {
      source = new EventSource('/api/stream')
      source.onopen = () => setLive(l => ({ ...l, connected: true, tick: l.tick + 1 }))
      source.onerror = () => {
        setLive(l => ({ ...l, connected: false }))
        // The browser reconnects by itself unless it got an HTTP error, e.g. while the API restarts.
        if (source.readyState === EventSource.CLOSED) retry = window.setTimeout(connect, 3000)
      }
      source.addEventListener('changes', e => {
        const batch: { events: Change[] } = JSON.parse((e as MessageEvent).data)
        setLive(l => {
          const seen = new Set(l.feed.map(c => c.event.eventId))
          const fresh = batch.events.filter(c => !seen.has(c.event.eventId)).reverse()
          return { connected: true, tick: l.tick + 1, feed: [...fresh, ...l.feed].slice(0, FEED_SIZE) }
        })
      })
    }
    connect()
    return () => { window.clearTimeout(retry); source.close() }
  }, [])
  return <LiveContext.Provider value={live}>{children}</LiveContext.Provider>
}

/**
 * Loads data and keeps it fresh: again when the server reports a change (at most every `minMs`), and
 * every 10 s in case the live connection is down. Keeps the last data while loading and on errors.
 */
export function useData<T>(load: () => Promise<T>, deps: unknown[], minMs = 1000) {
  const { tick } = useLive()
  const [state, setState] = useState<{ data?: T; error?: string }>({})
  const run = useRef(0)
  const last = useRef(0)
  const busy = useRef(false)
  const again = useRef(false) // something changed while loading
  const loadNow = useCallback(async () => {
    const mine = ++run.current
    busy.current = true
    last.current = Date.now()
    try {
      const data = await load()
      if (mine === run.current) setState({ data })
    } catch (e) {
      if (mine === run.current) setState(s => ({ data: s.data, error: (e as Error).message }))
    } finally {
      if (mine === run.current) {
        busy.current = false
        if (again.current) window.setTimeout(() => { if (mine === run.current) loadNow() }, minMs)
        again.current = false
      }
    }
  }, deps)

  useEffect(() => {
    loadNow()
    const timer = window.setInterval(() => { if (!busy.current) loadNow() }, 10_000)
    return () => { window.clearInterval(timer); run.current++ }
  }, [loadNow])

  useEffect(() => {
    if (tick === 0) return
    const wait = Math.max(0, last.current + minMs - Date.now())
    const timer = window.setTimeout(() => { if (busy.current) again.current = true; else loadNow() }, wait)
    return () => window.clearTimeout(timer)
  }, [tick, loadNow, minMs])

  return { ...state, reload: loadNow }
}
