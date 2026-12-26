import { useEffect, useState, type ReactNode } from 'react'
import type { CampaignStatus, Counts, DeviceState } from './api'

export const number = (n: number) => n.toLocaleString('en-US')
export const percent = (n: number) => `${n.toFixed(1)}%`
export const time = (ms: number) => new Date(ms).toLocaleTimeString()
export const dateTime = (ms: number | null) => (ms ? new Date(ms).toLocaleString() : '–')
export const shortId = (id: string) => id.slice(0, 8)
export function duration(ms: number) {
  if (ms < 1000) return `${Math.round(ms)} ms`
  if (ms < 60_000) return `${(ms / 1000).toFixed(1)} s`
  return `${Math.floor(ms / 60_000)} min ${Math.round((ms % 60_000) / 1000)} s`
}

export const STATE_LABEL: Record<DeviceState, string> = {
  PENDING: 'Pending', NOTIFIED: 'Notified', DOWNLOAD_SENT: 'Download sent', UPGRADING: 'Upgrading',
  SUCCEEDED: 'Succeeded', FAILED: 'Failed', TIMED_OUT: 'Timed out', UNREACHABLE: 'Unreachable',
}
const STATE_TONE: Record<DeviceState, string> = {
  PENDING: 'idle', NOTIFIED: 'active', DOWNLOAD_SENT: 'active', UPGRADING: 'active',
  SUCCEEDED: 'good', FAILED: 'critical', TIMED_OUT: 'serious', UNREACHABLE: 'muted',
}
const STATUS: Record<CampaignStatus, [tone: string, icon: string, label: string]> = {
  RUNNING: ['active', '▶', 'Running'], PAUSED: ['warning', '⏸', 'Paused'],
  HALTED: ['critical', '■', 'Halted'], COMPLETED: ['good', '✓', 'Completed'],
}

export function Status({ status }: { status: CampaignStatus }) {
  const [tone, icon, label] = STATUS[status]
  return <span className="badge"><i className={`icon ${tone}`} aria-hidden>{icon}</i>{label}</span>
}
export function State({ state }: { state: DeviceState }) {
  return <span className="badge"><i className={`dot ${STATE_TONE[state]}`} aria-hidden />{STATE_LABEL[state]}</span>
}

/** The five groups the UI shows device states in, in display order. */
export const inFlight = (c: Counts) => c.NOTIFIED + c.DOWNLOAD_SENT + c.UPGRADING
const groups = (c: Counts) => [
  { label: 'Succeeded', tone: 'good', n: c.SUCCEEDED },
  { label: 'Failed', tone: 'critical', n: c.FAILED },
  { label: 'Timed out', tone: 'serious', n: c.TIMED_OUT },
  { label: 'Unreachable', tone: 'muted', n: c.UNREACHABLE },
  { label: 'In flight', tone: 'active', n: inFlight(c) },
  { label: 'Pending', tone: 'idle', n: c.PENDING },
]
export function Progress({ counts, total }: { counts: Counts; total: number }) {
  const parts = groups(counts).filter(g => g.n > 0)
  const text = parts.map(g => `${g.label}: ${number(g.n)} (${percent((100 * g.n) / total)})`).join('\n')
  return (
    <div className="progress" role="img" aria-label={text.replaceAll('\n', ', ')} title={text}>
      {parts.map(g => <span key={g.label} className={g.tone} style={{ flexGrow: g.n }} />)}
    </div>
  )
}
export function ProgressLegend() {
  return (
    <ul className="legend">
      {[['good', 'Succeeded'], ['critical', 'Failed'], ['serious', 'Timed out'], ['muted', 'Unreachable'], ['active', 'In flight'], ['idle', 'Pending']]
        .map(([tone, label]) => <li key={label}><i className={`swatch ${tone}`} />{label}</li>)}
    </ul>
  )
}

export function Tile({ label, value, note }: { label: string; value: ReactNode; note?: ReactNode }) {
  return <div className="tile"><div className="tile-label">{label}</div><div className="tile-value">{value}</div>{note && <div className="tile-note">{note}</div>}</div>
}
export function Card({ title, note, actions, children }: { title: string; note?: ReactNode; actions?: ReactNode; children: ReactNode }) {
  return (
    <section className="card">
      <header><h2>{title}</h2>{note && <span className="note">{note}</span>}{actions && <div className="actions">{actions}</div>}</header>
      {children}
    </section>
  )
}
export function Problem({ message }: { message?: string }) {
  return message ? <p className="problem" role="alert"><i className="icon critical" aria-hidden>!</i>{message}</p> : null
}
export const Empty = ({ children }: { children: ReactNode }) => <p className="empty">{children}</p>

export function Pager({ page, size, total, onPage }: { page: number; size: number; total: number; onPage: (p: number) => void }) {
  if (total <= size) return null
  return (
    <nav className="pager" aria-label="Pages">
      <button disabled={page === 0} onClick={() => onPage(page - 1)}>Previous</button>
      <span>{number(page * size + 1)}–{number(Math.min(total, (page + 1) * size))} of {number(total)}</span>
      <button disabled={(page + 1) * size >= total} onClick={() => onPage(page + 1)}>Next</button>
    </nav>
  )
}

/** A search box that reports its value once typing pauses. */
export function Search({ label, onSearch }: { label: string; onSearch: (s: string) => void }) {
  const [text, setText] = useState('')
  useEffect(() => {
    const timer = window.setTimeout(() => onSearch(text), 300)
    return () => window.clearTimeout(timer)
  }, [text])
  return <input type="search" aria-label={label} placeholder={label} value={text} onChange={e => setText(e.target.value)} />
}
