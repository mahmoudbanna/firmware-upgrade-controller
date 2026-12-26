import { useEffect, useRef, useState } from 'react'
import type { Bucket } from './api'
import { number, percent } from './ui'

export interface Series { key: string; label: string; color: string }

export const OUTCOMES: Series[] = [
  { key: 'SUCCEEDED', label: 'Succeeded', color: 'var(--good)' },
  { key: 'FAILED', label: 'Failed', color: 'var(--critical)' },
  { key: 'TIMED_OUT', label: 'Timed out', color: 'var(--serious)' },
  { key: 'UNREACHABLE', label: 'Unreachable', color: 'var(--muted)' },
]

const HEIGHT = 200
const M = { top: 10, right: 8, bottom: 24, left: 40 }

function useWidth() {
  const ref = useRef<HTMLDivElement>(null)
  const [width, setWidth] = useState(600)
  useEffect(() => {
    const observer = new ResizeObserver(([e]) => setWidth(e.contentRect.width))
    observer.observe(ref.current!)
    return () => observer.disconnect()
  }, [])
  return [ref, width] as const
}

/** Clean y-axis steps for whole numbers. */
function ticks(max: number) {
  const raw = Math.max(max, 1) / 4
  const magnitude = 10 ** Math.floor(Math.log10(raw))
  const step = Math.max(1, [1, 2, 5, 10].map(m => m * magnitude).find(s => s >= raw)!)
  const out = [0]
  while (out[out.length - 1] < max) out.push(out[out.length - 1] + step)
  return out.length > 1 ? out : [0, 1]
}

const clock = (ts: number, bucketMs: number) => new Date(ts).toLocaleTimeString([], {
  hour: '2-digit', minute: '2-digit', ...(bucketMs < 60_000 ? { second: '2-digit' } : {}),
})
const stamp = (ts: number, bucketMs: number) => (bucketMs >= 3_600_000 ? new Date(ts).toLocaleString() : clock(ts, bucketMs))

/** Stacked columns over time: events per bucket. Buckets missing from the data are zero. */
export function StackedColumns({ buckets, bucketMs, from, to, series, label }: {
  buckets: Bucket[]; bucketMs: number; from: number; to: number; series: Series[]; label: string
}) {
  const [ref, width] = useWidth()
  const [hover, setHover] = useState<number>()
  const [table, setTable] = useState(false)
  const start = Math.floor(from / bucketMs) * bucketMs
  const slots = Math.max(1, Math.floor((to - start) / bucketMs) + 1)
  const bySlot = new Map(buckets.map(b => [Math.round((b.ts - start) / bucketMs), b]))
  const total = (b?: Bucket) => series.reduce((sum, s) => sum + (b?.counts[s.key] ?? 0), 0)
  const yTicks = ticks(Math.max(...buckets.map(total), 0))
  const max = yTicks[yTicks.length - 1]
  const plotW = Math.max(50, width - M.left - M.right)
  const plotH = HEIGHT - M.top - M.bottom
  const slotW = plotW / slots
  const barW = Math.min(24, Math.max(1, slotW - 2))
  const x = (slot: number) => M.left + slot * slotW + (slotW - barW) / 2
  const y = (n: number) => M.top + plotH * (1 - n / max)
  const labelEvery = Math.max(1, Math.ceil(slots / Math.max(2, Math.floor(plotW / 100))))
  const at = hover === undefined ? undefined : bySlot.get(hover)

  const legend = (
    <div className="chart-head">
      <ul className="legend">{series.map(s => <li key={s.key}><i className="swatch" style={{ background: s.color }} />{s.label}</li>)}</ul>
      <button className="link" onClick={() => setTable(t => !t)}>{table ? 'Show chart' : 'Show table'}</button>
    </div>
  )
  if (table) {
    return (
      <div ref={ref}>{legend}
        <div className="scroll chart-table"><table>
          <thead><tr><th>Time</th>{series.map(s => <th key={s.key} className="num">{s.label}</th>)}</tr></thead>
          <tbody>{buckets.map(b => (
            <tr key={b.ts}><td>{stamp(b.ts, bucketMs)}</td>{series.map(s => <td key={s.key} className="num">{number(b.counts[s.key] ?? 0)}</td>)}</tr>
          ))}</tbody>
        </table></div>
      </div>
    )
  }
  return (
    <div ref={ref} className="chart">{legend}
      <svg width="100%" height={HEIGHT} role="img" tabIndex={0} aria-label={`${label}. Use the arrow keys to read values.`}
        onPointerMove={e => {
          const slot = Math.floor((e.clientX - e.currentTarget.getBoundingClientRect().left - M.left) / slotW)
          setHover(slot >= 0 && slot < slots ? slot : undefined)
        }}
        onPointerLeave={() => setHover(undefined)} onBlur={() => setHover(undefined)}
        onKeyDown={e => {
          const step = e.key === 'ArrowRight' ? 1 : e.key === 'ArrowLeft' ? -1 : 0
          if (!step) return
          e.preventDefault()
          setHover(h => Math.min(slots - 1, Math.max(0, (h ?? (step > 0 ? -1 : slots)) + step)))
        }}>
        {yTicks.map(t => (
          <g key={t}>
            <line x1={M.left} x2={M.left + plotW} y1={y(t)} y2={y(t)} className={t === 0 ? 'axis' : 'grid'} />
            <text x={M.left - 6} y={y(t)} dy="0.32em" textAnchor="end">{number(t)}</text>
          </g>
        ))}
        {Array.from({ length: slots }, (_, i) => i).filter(i => i % labelEvery === 0).map(i => (
          <text key={i} x={x(i) + barW / 2} y={HEIGHT - 6} textAnchor="middle">{clock(start + i * bucketMs, bucketMs)}</text>
        ))}
        {hover !== undefined && <rect x={M.left + hover * slotW} y={M.top} width={slotW} height={plotH} className="hover" />}
        {[...bySlot].filter(([slot]) => slot >= 0 && slot < slots).map(([slot, b]) => {
          let base = 0
          const drawn = series.filter(s => b.counts[s.key])
          return <g key={slot}>{drawn.map((s, i) => {
            const n = b.counts[s.key]
            const bottom = y(base) - (i > 0 ? 2 : 0) // the 2px gap between segments
            base += n
            const h = Math.max(1, bottom - y(base))
            const r = i === drawn.length - 1 ? Math.min(4, barW / 2, h) : 0
            const left = x(slot), top = bottom - h
            return <path key={s.key} fill={s.color}
              d={`M${left},${bottom}V${top + r}Q${left},${top} ${left + r},${top}H${left + barW - r}Q${left + barW},${top} ${left + barW},${top + r}V${bottom}Z`} />
          })}</g>
        })}
      </svg>
      {hover !== undefined && (
        <div className="tooltip" style={{ left: Math.min(width - 170, Math.max(0, x(hover) + 14)) }}>
          <div className="note">{stamp(start + hover * bucketMs, bucketMs)}</div>
          {series.map(s => <div key={s.key}><i className="key" style={{ background: s.color }} /><b>{number(at?.counts[s.key] ?? 0)}</b> {s.label}</div>)}
        </div>
      )}
    </div>
  )
}

/** Ranked horizontal bars in one hue. The label and value are text, so there is no separate table. */
export function Bars({ rows }: { rows: { label: string; value: number; href?: string }[] }) {
  const max = Math.max(...rows.map(r => r.value), 1)
  const sum = rows.reduce((a, r) => a + r.value, 0)
  return (
    <ul className="bars">
      {rows.map(r => (
        <li key={r.label} title={`${r.label}: ${number(r.value)} (${percent((100 * r.value) / Math.max(sum, 1))})`}>
          <span className="bar-label">{r.href ? <a href={r.href}>{r.label}</a> : r.label}</span>
          <span className="bar-track"><span style={{ width: `${(100 * r.value) / max}%` }} /></span>
          <span className="num">{number(r.value)}</span>
        </li>
      ))}
    </ul>
  )
}
