import { api } from '../api'
import { useData } from '../live'
import { Card, Empty, Problem, State, Tile, dateTime, shortId } from '../ui'

export function DevicePage({ id }: { id: string }) {
  const { data, error } = useData(() => api.device(id), [id])
  if (!data) return <><a href="#/devices">← Devices</a>{error ? <Problem message={error} /> : <Empty>Loading…</Empty>}</>
  const d = data.device
  return (
    <>
      <a href="#/devices">← Devices</a>
      <div className="title"><h1>{d.deviceId}</h1></div>
      <Problem message={error} />
      <div className="tiles">
        <Tile label="Firmware version" value={d.firmwareVersion ?? 'Unknown'} note={d.previousVersion ? `was ${d.previousVersion}` : undefined} />
        <Tile label="Upgrade" value={d.state ? <State state={d.state} /> : 'Idle'} note={d.activeCampaignId && <a href={`#/campaigns/${d.activeCampaignId}`}>campaign {shortId(d.activeCampaignId)}</a>} />
        <Tile label="Last seen" value={d.lastSeenAt ? dateTime(d.lastSeenAt) : 'Never'} />
      </div>
      <Card title="Version history">
        <div className="scroll"><table>
          <thead><tr><th>Version</th><th>Previous</th><th>Reported by</th><th>When</th></tr></thead>
          <tbody>{data.versions.map((v, i) => <tr key={i}><td>{v.firmwareVersion}</td><td>{v.previousVersion ?? '–'}</td><td>{v.source}</td><td>{dateTime(v.changedAt)}</td></tr>)}</tbody>
        </table></div>
      </Card>
      <Card title="Campaigns">
        {data.campaigns.length === 0 ? <Empty>This device has not been in a campaign.</Empty> : (
          <div className="scroll"><table>
            <thead><tr><th>Campaign</th><th>Target</th><th>State</th><th>Reason</th><th className="num">Attempts</th><th>Since</th></tr></thead>
            <tbody>{data.campaigns.map(c => (
              <tr key={c.campaignId}><td><a href={`#/campaigns/${c.campaignId}`}>{shortId(c.campaignId)}</a></td><td>{c.targetVersion}</td><td><State state={c.state} /></td><td>{c.reason ?? ''}</td><td className="num">{c.attempts}</td><td>{dateTime(c.stateSince)}</td></tr>
            ))}</tbody>
          </table></div>
        )}
      </Card>
    </>
  )
}
