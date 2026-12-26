import { useEffect, useRef, useState, type FormEvent } from 'react'
import { api, type VersionCount } from '../api'
import { Problem, number } from '../ui'

export function CreateCampaign({ versions, onClose }: { versions: VersionCount[]; onClose: () => void }) {
  const dialog = useRef<HTMLDialogElement>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string>()
  useEffect(() => { if (!dialog.current!.open) dialog.current!.showModal() }, [])

  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault()
    const form = new FormData(e.currentTarget)
    const text = (name: string) => String(form.get(name)).trim()
    setBusy(true)
    setError(undefined)
    try {
      const created = await api.create({
        targetVersion: text('target'),
        imageUrl: text('image'),
        deviceFilter: { currentVersion: text('current') },
        maxConcurrent: Number(text('max')),
        failureThresholdPercent: Number(text('threshold')),
      })
      location.hash = `#/campaigns/${created.id}`
    } catch (e) {
      setError((e as Error).message)
      setBusy(false)
    }
  }

  return (
    <dialog ref={dialog} onClose={onClose} aria-labelledby="create-title">
      <form onSubmit={submit}>
        <h2 id="create-title">New campaign</h2>
        <label>Upgrade devices on version
          <input name="current" required list="versions" defaultValue={versions[0]?.version ?? ''} />
          <datalist id="versions">{versions.filter(v => v.version).map(v => <option key={v.version} value={v.version!}>{number(v.devices)} devices</option>)}</datalist>
        </label>
        <label>To version<input name="target" required placeholder="2.0.0" /></label>
        <label>Image URL<input name="image" type="url" required placeholder="http://img/2.0.0.bin" /></label>
        <label>Devices updating at the same time<input name="max" type="number" min={1} step={1} required defaultValue={150} /></label>
        <label>Halt when failures exceed (%)<input name="threshold" type="number" min={0} max={100} step="any" required defaultValue={20} /></label>
        <p className="note">Dispatching starts as soon as the campaign is created. Devices already in another unfinished campaign are left out.</p>
        <Problem message={error} />
        <div className="actions">
          <button type="button" onClick={() => dialog.current!.close()}>Cancel</button>
          <button className="primary" disabled={busy}>{busy ? 'Creating…' : 'Create campaign'}</button>
        </div>
      </form>
    </dialog>
  )
}
