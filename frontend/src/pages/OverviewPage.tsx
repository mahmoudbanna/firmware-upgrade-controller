import { useState } from 'react'
import { api, type CampaignStatus, type Change } from '../api'
import { Bars, OUTCOMES, StackedColumns, type Series } from '../charts'
import { useData, useLive } from '../live'
import { Card, Empty, Pager, Problem, Progress, ProgressLegend, STATE_LABEL, Status, Tile, dateTime, inFlight, number, percent, shortId, time } from '../ui'
import type { DeviceState } from '../api'
import { CreateCampaign } from './CreateCampaign'

const PAGE = 10
const RANGES: [number, string][] = [[15, 'Last 15 minutes'], [60, 'Last hour'], [360, 'Last 6 hours'], [1440, 'Last 24 hours'], [10080, 'Last 7 days']]
const VERSION_COLORS = ['var(--series-1)', 'var(--series-2)', 'var(--series-3)']

export function OverviewPage() {
  const [creating, setCreating] = useState(false)
  const [page, setPage] = useState(0)
  const [status, setStatus] = useState('')
  const [minutes, setMinutes] = useState(60)
  const campaigns = useData(() => api.campaigns(page, PAGE, status), [page, status])
  const running = useData(() => api.campaigns(0, 100, 'RUNNING'), [])
  const versions = useData(api.versions, [])
  const overview = useData(() => api.overview(minutes), [minutes], 3000)

  const fleet = versions.data?.reduce((sum, v) => sum + v.devices, 0)
  const flying = running.data?.items.reduce((sum, c) => sum + inFlight(c.counts), 0)
  const recent = (state: string) => overview.data?.states.reduce((sum, b) => sum + (b.counts[state] ?? 0), 0)
  const range = RANGES.find(([m]) => m === minutes)![1].toLowerCase()

  return (
    <>
      <div className="title">
        <h1>Campaigns</h1>
        <button className="primary" onClick={() => setCreating(true)}>New campaign</button>
      </div>
      {creating && <CreateCampaign versions={versions.data ?? []} onClose={() => setCreating(false)} />}

      <div className="tiles">
        <Tile label="Running campaigns" value={running.data ? number(running.data.total) : '–'} />
        <Tile label="Devices in flight" value={flying === undefined ? '–' : number(flying)} note="updating at this moment" />
        <Tile label="Devices known" value={fleet === undefined ? '–' : number(fleet)} />
        <Tile label="Upgraded" value={recent('SUCCEEDED') === undefined ? '–' : number(recent('SUCCEEDED')!)} note={range} />
        <Tile label="Failed or timed out" value={recent('FAILED') === undefined ? '–' : number(recent('FAILED')! + recent('TIMED_OUT')!)} note={range} />
      </div>

      <Card title="All campaigns" actions={
        <select aria-label="Status" value={status} onChange={e => { setStatus(e.target.value); setPage(0) }}>
          <option value="">Any status</option>
          {(['RUNNING', 'PAUSED', 'HALTED', 'COMPLETED'] as CampaignStatus[]).map(s => <option key={s} value={s}>{s[0] + s.slice(1).toLowerCase()}</option>)}
        </select>}>
        <Problem message={campaigns.error} />
        {campaigns.data && campaigns.data.items.length === 0 && <Empty>{status ? 'No campaign has this status.' : 'No campaigns yet. Create one to start upgrading devices.'}</Empty>}
        {campaigns.data && campaigns.data.items.length > 0 && (
          <>
            <ProgressLegend />
            <div className="scroll"><table>
              <thead><tr><th>Campaign</th><th>Status</th><th>Upgrade</th><th className="wide">Progress</th><th className="num">Done</th><th className="num">In flight</th><th className="num">Failure rate</th><th>Created</th></tr></thead>
              <tbody>{campaigns.data.items.map(c => (
                <tr key={c.id}>
                  <td><a href={`#/campaigns/${c.id}`}>{shortId(c.id)}</a></td>
                  <td><Status status={c.status} /></td>
                  <td>{c.currentVersion} → {c.targetVersion}</td>
                  <td><Progress counts={c.counts} total={c.total} /></td>
                  <td className="num">{number(c.total - c.counts.PENDING - inFlight(c.counts))} / {number(c.total)}</td>
                  <td className="num">{number(inFlight(c.counts))} / {number(c.maxConcurrent)}</td>
                  <td className="num">{percent(c.failureRatePercent)}</td>
                  <td>{dateTime(c.createdAt)}</td>
                </tr>
              ))}</tbody>
            </table></div>
            <Pager page={page} size={PAGE} total={campaigns.data.total} onPage={setPage} />
          </>
        )}
      </Card>

      <div className="grid">
        <Card title="Firmware versions" note="Devices per version now">
          <Problem message={versions.error} />
          {versions.data?.length === 0 ? <Empty>No devices have reported yet.</Empty>
            : <Bars rows={(versions.data ?? []).map(v => ({ label: v.version ?? 'Unknown', value: v.devices, href: v.version ? `#/devices?version=${encodeURIComponent(v.version)}` : undefined }))} />}
        </Card>
        <Card title="Live activity" note="Newest first"><Feed /></Card>
      </div>

      <div className="title">
        <h2>Activity</h2>
        <select aria-label="Time range" value={minutes} onChange={e => setMinutes(Number(e.target.value))}>
          {RANGES.map(([m, label]) => <option key={m} value={m}>{label}</option>)}
        </select>
      </div>
      <Problem message={overview.error} />
      {overview.data && (
        <div className="grid">
          <Card title="Upgrade outcomes" note="Devices per interval, all campaigns">
            <StackedColumns {...overview.data} buckets={overview.data.states} series={OUTCOMES} label="Upgrade outcomes over time" />
          </Card>
          <Card title="Version changes" note="Devices reporting a new version">
            <VersionChanges data={overview.data} />
          </Card>
        </div>
      )}
    </>
  )
}

/** The three most common new versions get a colour; the rest are "Other". */
function VersionChanges({ data }: { data: import('../api').Overview }) {
  const totals = new Map<string, number>()
  for (const b of data.versions) for (const [v, n] of Object.entries(b.counts)) totals.set(v, (totals.get(v) ?? 0) + n)
  const top = [...totals].sort((a, b) => b[1] - a[1]).slice(0, 3).map(([v]) => v).sort()
  const series: Series[] = top.map((v, i) => ({ key: `v:${v}`, label: v, color: VERSION_COLORS[i] }))
  if (totals.size > top.length) series.push({ key: 'other', label: 'Other', color: 'var(--muted)' })
  if (series.length === 0) return <Empty>No device changed its version in this period.</Empty>
  const buckets = data.versions.map(b => {
    const counts: Record<string, number> = {}
    for (const [v, n] of Object.entries(b.counts)) {
      const key = top.includes(v) ? `v:${v}` : 'other'
      counts[key] = (counts[key] ?? 0) + n
    }
    return { ts: b.ts, counts }
  })
  return <StackedColumns buckets={buckets} bucketMs={data.bucketMs} from={data.from} to={data.to} series={series} label="Version changes over time" />
}

function describe({ event: e }: Change) {
  if (e.toState) return <>{device(e.deviceId!)} {STATE_LABEL[e.toState as DeviceState].toLowerCase()}{e.reason ? ` (${e.reason})` : ''} in {campaign(e.campaignId!)}</>
  if (e.firmwareVersion) return <>{device(e.deviceId!)} {e.previousVersion ? `moved from ${e.previousVersion} to` : 'is on'} {e.firmwareVersion}</>
  return <>Campaign {campaign(e.campaignId!)} {e.type === 'CREATED' ? `created for ${e.targetVersion}` : `is now ${e.status!.toLowerCase()}`}</>
}
const device = (id: string) => <a href={`#/devices/${encodeURIComponent(id)}`}>{id}</a>
const campaign = (id: string) => <a href={`#/campaigns/${id}`}>{shortId(id)}</a>

function Feed() {
  const { feed } = useLive()
  if (feed.length === 0) return <Empty>Changes appear here as they happen.</Empty>
  return <ol className="feed">{feed.map(c => <li key={c.event.eventId}><time>{time(c.event.ts)}</time><span>{describe(c)}</span></li>)}</ol>
}
