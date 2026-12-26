import { useState } from 'react'
import { STATES, api } from '../api'
import { Bars, OUTCOMES, StackedColumns } from '../charts'
import { useData } from '../live'
import { Card, Empty, Pager, Problem, Progress, ProgressLegend, STATE_LABEL, Search, State, Status, Tile, dateTime, duration, inFlight, number, percent } from '../ui'

const PAGE = 25

export function CampaignPage({ id }: { id: string }) {
  const summary = useData(() => api.campaign(id), [id])
  const view = useData(() => api.view(id), [id])
  const analytics = useData(() => api.campaignAnalytics(id), [id], 3000)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string>()
  const c = summary.data

  async function control(action: 'pause' | 'resume') {
    setBusy(true)
    setError(undefined)
    try {
      await api[action](id)
    } catch (e) {
      setError((e as Error).message)
    }
    await Promise.all([summary.reload(), view.reload()])
    setBusy(false)
  }

  if (!c) return <><a href="#/">← Campaigns</a>{summary.error ? <Problem message={summary.error} /> : <Empty>Loading…</Empty>}</>
  const timeline = analytics.data?.timeline.filter(b => OUTCOMES.some(o => b.counts[o.key])) ?? []
  const reasons = Object.entries(view.data?.failureReasons ?? {}).sort((a, b) => b[1] - a[1])

  return (
    <>
      <a href="#/">← Campaigns</a>
      <div className="title">
        <div>
          <h1>{c.currentVersion} → {c.targetVersion} <Status status={c.status} /></h1>
          <p className="note">{c.id} · created {dateTime(c.createdAt)} · {c.imageUrl}</p>
        </div>
        {c.status === 'RUNNING' && <button disabled={busy} onClick={() => control('pause')}>Pause</button>}
        {(c.status === 'PAUSED' || c.status === 'HALTED') && <button className="primary" disabled={busy} onClick={() => control('resume')}>Resume</button>}
      </div>
      <Problem message={error ?? summary.error} />
      {c.status === 'HALTED' && <p className="callout"><i className="icon critical" aria-hidden>■</i>Halted because more than {c.failureThresholdPercent}% of the finished devices failed. Upgrades already started will finish. Resuming counts failures from zero again.</p>}
      {c.status === 'PAUSED' && <p className="callout"><i className="icon warning" aria-hidden>⏸</i>No new devices are started. Upgrades already started will finish.</p>}

      <div className="tiles">
        <Tile label="Devices" value={number(c.total)} />
        <Tile label="In flight" value={number(inFlight(c.counts))} note={`of ${number(c.maxConcurrent)} allowed`} />
        <Tile label="Succeeded" value={number(c.counts.SUCCEEDED)} />
        <Tile label="Failed or timed out" value={number(c.counts.FAILED + c.counts.TIMED_OUT)} />
        <Tile label="Failure rate" value={percent(c.failureRatePercent)} note={`halts above ${c.failureThresholdPercent}%`} />
      </div>

      <Card title="Progress" note={`${percent((100 * (c.total - c.counts.PENDING - inFlight(c.counts))) / Math.max(1, c.total))} finished`}>
        <ProgressLegend />
        <Progress counts={c.counts} total={c.total} />
        <dl className="counts">{STATES.map(s => <div key={s}><dt><State state={s} /></dt><dd>{number(c.counts[s])}</dd></div>)}</dl>
      </Card>

      <Problem message={analytics.error} />
      <div className="grid">
        <Card title="Outcomes over time" note="Devices per interval">
          {timeline.length > 0
            ? <StackedColumns buckets={timeline} bucketMs={analytics.data!.bucketMs} from={analytics.data!.timeline[0].ts} to={analytics.data!.timeline.at(-1)!.ts} series={OUTCOMES} label="Outcomes over time" />
            : <Empty>No device has finished yet.</Empty>}
        </Card>
        <Card title="Failure reasons" note="Failed, timed out and unreachable devices">
          {reasons.length > 0 ? <Bars rows={reasons.map(([label, value]) => ({ label, value }))} /> : <Empty>No failures.</Empty>}
        </Card>
      </div>
      {analytics.data && analytics.data.stages.length > 0 && (
        <Card title="Time spent in each state" note="Before moving to the next one">
          <div className="scroll"><table>
            <thead><tr><th>State</th><th className="num">Moves</th><th className="num">Average</th><th className="num">Median</th><th className="num">95th percentile</th></tr></thead>
            <tbody>{analytics.data.stages.map(s => (
              <tr key={s.state}><td><State state={s.state} /></td><td className="num">{number(s.devices)}</td><td className="num">{duration(s.averageMs)}</td><td className="num">{duration(s.p50Ms)}</td><td className="num">{duration(s.p95Ms)}</td></tr>
            ))}</tbody>
          </table></div>
        </Card>
      )}
      <Devices id={id} />
    </>
  )
}

function Devices({ id }: { id: string }) {
  const [state, setState] = useState('')
  const [search, setSearch] = useState('')
  const [page, setPage] = useState(0)
  const { data, error } = useData(() => api.campaignDevices(id, { state, search, page, size: PAGE }), [id, state, search, page])
  return (
    <Card title="Devices" note="Most recently changed first" actions={<>
      <Search label="Find a device" onSearch={s => { setSearch(s); setPage(0) }} />
      <select aria-label="State" value={state} onChange={e => { setState(e.target.value); setPage(0) }}>
        <option value="">Any state</option>
        {STATES.map(s => <option key={s} value={s}>{STATE_LABEL[s]}</option>)}
      </select>
    </>}>
      <Problem message={error} />
      {data?.items.length === 0 ? <Empty>No device matches.</Empty> : (
        <div className="scroll"><table>
          <thead><tr><th>Device</th><th>Version now</th><th>State</th><th>Reason</th><th className="num">Attempts</th><th>Since</th></tr></thead>
          <tbody>{data?.items.map(d => (
            <tr key={d.deviceId}>
              <td><a href={`#/devices/${encodeURIComponent(d.deviceId)}`}>{d.deviceId}</a></td>
              <td>{d.firmwareVersion ?? 'Unknown'}</td><td><State state={d.state} /></td><td>{d.reason ?? ''}</td>
              <td className="num">{d.attempts}</td><td>{dateTime(d.stateSince)}</td>
            </tr>
          ))}</tbody>
        </table></div>
      )}
      {data && <Pager page={page} size={PAGE} total={data.total} onPage={setPage} />}
    </Card>
  )
}
