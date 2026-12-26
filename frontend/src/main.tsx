import { StrictMode, useEffect, useState } from 'react'
import { createRoot } from 'react-dom/client'
import { CampaignPage } from './pages/CampaignPage'
import { DevicePage } from './pages/DevicePage'
import { DevicesPage } from './pages/DevicesPage'
import { OverviewPage } from './pages/OverviewPage'
import { LiveProvider, useLive } from './live'
import './styles.css'

function useRoute() {
  const [hash, setHash] = useState(location.hash)
  useEffect(() => {
    const update = () => { setHash(location.hash); window.scrollTo(0, 0) }
    window.addEventListener('hashchange', update)
    return () => window.removeEventListener('hashchange', update)
  }, [])
  const [path, search] = hash.replace(/^#\/?/, '').split('?')
  const [page, id] = path.split('/')
  return { page, id: id && decodeURIComponent(id), params: new URLSearchParams(search) }
}

function Header({ page }: { page: string }) {
  const { connected } = useLive()
  const [grafana, setGrafana] = useState<string>()
  useEffect(() => {
    fetch('/config.json').then(r => r.json())
      .then(c => setGrafana(`${location.protocol}//${location.hostname}:${c.grafanaPort}`)).catch(() => {})
  }, [])
  return (
    <header className="top">
      <strong>Firmware campaigns</strong>
      <nav>
        <a href="#/" aria-current={page === '' || page === 'campaigns' ? 'page' : undefined}>Campaigns</a>
        <a href="#/devices" aria-current={page === 'devices' ? 'page' : undefined}>Devices</a>
        {grafana && <a href={grafana} target="_blank" rel="noreferrer">Grafana ↗</a>}
      </nav>
      <span className="badge" role="status"><i className={`dot ${connected ? 'good' : 'warning'}`} />{connected ? 'Live' : 'Reconnecting, refreshing every 10 s'}</span>
    </header>
  )
}

function App() {
  const { page, id, params } = useRoute()
  return (
    <LiveProvider>
      <Header page={page} />
      <main>
        {page === 'campaigns' && id ? <CampaignPage key={id} id={id} />
          : page === 'devices' && id ? <DevicePage key={id} id={id} />
          : page === 'devices' ? <DevicesPage key={params.get('version') ?? ''} initialVersion={params.get('version') ?? ''} />
          : <OverviewPage />}
      </main>
    </LiveProvider>
  )
}

createRoot(document.getElementById('root')!).render(<StrictMode><App /></StrictMode>)
