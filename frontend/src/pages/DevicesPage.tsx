import { useState } from 'react'
import { api } from '../api'
import { useData } from '../live'
import { Card, Empty, Pager, Problem, Search, State, dateTime, number, shortId } from '../ui'

const PAGE = 25

export function DevicesPage({ initialVersion }: { initialVersion: string }) {
  const [version, setVersion] = useState(initialVersion)
  const [search, setSearch] = useState('')
  const [page, setPage] = useState(0)
  const versions = useData(api.versions, [])
  const { data, error } = useData(() => api.devices({ version, search, page, size: PAGE }), [version, search, page])
  const known = (versions.data ?? []).filter(v => v.version)
  return (
    <>
      <div className="title"><h1>Devices</h1></div>
      <Card title={data ? `${number(data.total)} devices` : 'Devices'} actions={<>
        <Search label="Find a device" onSearch={s => { setSearch(s); setPage(0) }} />
        <select aria-label="Version" value={version} onChange={e => { setVersion(e.target.value); setPage(0) }}>
          <option value="">Any version</option>
          {version && !known.some(v => v.version === version) && <option value={version}>{version}</option>}
          {known.map(v => <option key={v.version} value={v.version!}>{v.version} ({number(v.devices)})</option>)}
        </select>
      </>}>
        <Problem message={error} />
        {data?.items.length === 0 ? <Empty>No device matches.</Empty> : (
          <div className="scroll"><table>
            <thead><tr><th>Device</th><th>Version</th><th>Previous version</th><th>Version changed</th><th>Last seen</th><th>Campaign</th><th>State</th></tr></thead>
            <tbody>{data?.items.map(d => (
              <tr key={d.deviceId}>
                <td><a href={`#/devices/${encodeURIComponent(d.deviceId)}`}>{d.deviceId}</a></td>
                <td>{d.firmwareVersion ?? 'Unknown'}</td><td>{d.previousVersion ?? '–'}</td>
                <td>{d.previousVersion ? dateTime(d.versionChangedAt) : '–'}</td><td>{dateTime(d.lastSeenAt)}</td>
                <td>{d.activeCampaignId ? <a href={`#/campaigns/${d.activeCampaignId}`}>{shortId(d.activeCampaignId)}</a> : '–'}</td>
                <td>{d.state ? <State state={d.state} /> : 'Idle'}</td>
              </tr>
            ))}</tbody>
          </table></div>
        )}
        {data && <Pager page={page} size={PAGE} total={data.total} onPage={setPage} />}
      </Card>
    </>
  )
}
