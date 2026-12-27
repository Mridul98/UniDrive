import { useCallback, useEffect, useState, type ReactNode } from 'react'
import { StoreProvider, useStore, type ViewId } from './store'
import { Icon, Logo, PartsMeter, Spinner } from './ui'
import { Mark, acctColor } from './brand'
import { FilesView } from './views/FilesView'
import { StorageView } from './views/StorageView'
import { AccountsView } from './views/AccountsView'
import { SettingsView } from './views/SettingsView'
import { Onboard, type PoolState } from './views/Onboard'
import { fmtBytes } from './util'

const NAV: { id: ViewId; label: string; icon: string }[] = [
  { id: 'files', label: 'Files', icon: 'folderNav' },
  { id: 'storage', label: 'Storage', icon: 'pie' },
  { id: 'accounts', label: 'Accounts', icon: 'people' },
  { id: 'settings', label: 'Settings', icon: 'gear' }
]

/** The open pool's name; click to switch to another pool or add one (native menu). */
function PoolSwitcher(): ReactNode {
  const { toast, backend } = useStore()
  const [pools, setPools] = useState<{ id: string; alias: string; active: boolean }[]>([])

  useEffect(() => {
    void window.ud.pools.list().then((r) => setPools(r.pools))
  }, [backend.state])

  const current = pools.find((p) => p.active)
  const open = async (): Promise<void> => {
    const picked = await window.ud.contextMenu([
      ...pools.map((p) => ({ id: `pool:${p.id}`, label: p.alias, checked: p.active })),
      { id: 'sep', type: 'separator' as const },
      { id: 'add', label: 'Add another pool…' }
    ])
    if (!picked) return
    try {
      if (picked === 'add') await window.ud.pools.add()
      else if (picked.startsWith('pool:') && picked.slice(5) !== current?.id) {
        await window.ud.pools.switchTo(picked.slice(5))
      }
    } catch (e) {
      toast(e instanceof Error ? e.message.replace(/^Error invoking remote method '[^']+': (Error: )?/, '') : 'Could not switch pools.', true)
    }
  }

  return (
    <button className="pool-switch" onClick={() => void open()} title="Switch pool" aria-label={`Pool: ${current?.alias ?? ''}. Switch pool`}>
      <b>{current?.alias ?? 'Pool'}</b>
      <Icon name="chevronDown" size={14} />
    </button>
  )
}

function Sidebar(): ReactNode {
  const { view, go, usage, backend } = useStore()
  return (
    <aside className="sidebar">
      <div className="side-brand">
        <Logo size={32} />
        <span>UniDrive</span>
      </div>
      <nav className="side-nav">
        {NAV.map((n) => (
          <button
            key={n.id}
            className={`side-item${view === n.id ? ' on' : ''}`}
            aria-current={view === n.id ? 'page' : undefined}
            onClick={() => go(n.id)}
          >
            <Icon name={n.icon} size={20} />
            {n.label}
          </button>
        ))}
      </nav>
      <div className="side-foot">
        {usage && (
          <div className="side-pool">
            <PoolSwitcher />
            <div className="side-pool-head">
              <span>
                {usage.pool.total === null
                  ? 'Unlimited'
                  : `${fmtBytes(usage.stored_bytes)} of ${fmtBytes(usage.pool.total)}`}
              </span>
            </div>
            {usage.pool.total !== null && usage.pool.total > 0 && (
              <PartsMeter
                parts={usage.drives.map((d, i) => [d.unidrive_bytes || 0, acctColor(i)])}
                total={usage.pool.total}
                height={8}
                label={`UniDrive uses ${fmtBytes(usage.stored_bytes)} of ${fmtBytes(usage.pool.total)}`}
              />
            )}
            <div className="side-pool-text">
              <span className={`engine-dot ${backend.state}`} title={`Engine: ${backend.state}`} />
              {usage.drives.length} account{usage.drives.length === 1 ? '' : 's'}
              {usage.pool.total !== null && ` · ${fmtBytes(usage.pool.free)} free`}
            </div>
          </div>
        )}
        {!usage && (
          <div className="side-pool">
            <PoolSwitcher />
            <div className={`engine-dot ${backend.state}`} title={`Engine: ${backend.state}`} />
          </div>
        )}
      </div>
    </aside>
  )
}

function JobBanner(): ReactNode {
  const { api, job, setJob } = useStore()
  if (!job) return null
  return (
    <div className="job-banner">
      <Spinner />
      <span className="job-text">{job.text}</span>
      {job.jobId && api && (
        <button
          className="btn"
          onClick={async () => {
            try {
              await api.cancelJob(job.jobId!)
            } catch {
              /* the poller reports the final state */
            }
          }}
        >
          Cancel
        </button>
      )}
      <button className="icon-btn" aria-label="Dismiss" onClick={() => setJob(null)}>
        <Icon name="x" size={14} />
      </button>
    </div>
  )
}

function Toasts(): ReactNode {
  const { toasts, dismissToast } = useStore()
  return (
    <div className="toasts">
      {toasts.map((t) => (
        <div className={`toast${t.err ? ' err' : ''}`} key={t.id} onClick={() => dismissToast(t.id)}>
          {t.msg}
        </div>
      ))}
    </div>
  )
}

function UploadQueue(): ReactNode {
  const { uploads, setUploads } = useStore()
  if (uploads.length === 0) return null
  const finished = uploads.filter((u) => u.done).length
  return (
    <div className="upload-queue" role="region" aria-label="Transfers">
      <div className="uq-head">
        <Mark
          size={26}
          motion={
            finished === uploads.length
              ? undefined
              : uploads.some((u) => !u.done && !u.error && u.kind === 'download')
                ? 'gather'
                : 'split'
          }
        />
        <b>
          Transfers ({finished}/{uploads.length})
        </b>
        {finished > 0 && (
          <button
            className="uq-clear"
            onClick={() => setUploads((list) => list.filter((x) => !x.done))}
          >
            Clear finished
          </button>
        )}
      </div>
      <div className="uq-list">
      {uploads.map((u) => (
        <div className={`uq-item${u.error ? ' err' : u.done ? ' done' : ''}`} key={u.id}>
          <span className="uq-name" title={u.name}>
            {u.name}
          </span>
          <div className="uq-bar">
            <div
              className="uq-fill"
              style={{
                width: `${
                  u.stored !== undefined && u.storedTotal
                    ? Math.min(100, (u.stored / u.storedTotal) * 100)
                    : u.total
                      ? Math.min(100, (u.loaded / u.total) * 100)
                      : 0
                }%`
              }}
            />
          </div>
          <span className="uq-status">
            {u.error
              ? u.error
              : u.queued
                ? 'Waiting…'
                : u.done
                ? u.kind === 'download'
                  ? '✓ Saved'
                  : '✓ Done'
                : u.kind === 'download'
                  ? u.stored !== undefined && u.storedTotal
                    ? `Downloading from your drives · ${fmtBytes(u.stored)} / ${fmtBytes(u.storedTotal)}`
                    : u.loaded > 0
                      ? 'Saving…'
                      : 'Starting download…'
                  : u.stored !== undefined && u.storedTotal
                  ? `Uploading to your drives · ${fmtBytes(u.stored)} / ${fmtBytes(u.storedTotal)}`
                  : u.loaded >= u.total && u.total > 0
                    ? 'Preparing upload…'
                    : `Reading · ${fmtBytes(u.loaded)} / ${fmtBytes(u.total)}`}
          </span>
        </div>
      ))}
      </div>
    </div>
  )
}

/** A newer release is out: say so, with what changed. */
function UpdateBanner(): ReactNode {
  const { update, dismissUpdate } = useStore()
  const [open, setOpen] = useState(false)
  if (!update) return null
  const hasNotes = update.changes.some((c) => c.notes.length > 0)
  return (
    <div className="update-banner">
      <div className="job-banner">
        <Icon name="download" size={16} />
        <span className="job-text">
          UniDrive {update.latest} is available (you have {update.current}).
        </span>
        {hasNotes && (
          <button className="btn" onClick={() => setOpen((o) => !o)}>
            {open ? 'Hide what\u2019s new' : 'What\u2019s new'}
          </button>
        )}
        <a className="btn primary" href={update.url} target="_blank" rel="noreferrer">
          Download
        </a>
        <button className="btn" onClick={dismissUpdate}>
          Not now
        </button>
      </div>
      {open && (
        <div className="update-notes">
          <p className="update-why">
            Updating gets you these improvements and fixes. Your files and accounts stay as they
            are.
          </p>
          {update.changes
            .filter((c) => c.notes.length > 0)
            .map((c) => (
              <div key={c.version}>
                <b>Version {c.version}</b>
                <ul>
                  {c.notes.map((n, i) => (
                    <li key={i}>{n}</li>
                  ))}
                </ul>
              </div>
            ))}
        </div>
      )}
    </div>
  )
}

function Splash(): ReactNode {
  const { backend, restartBackend } = useStore()
  return (
    <div className="splash">
      {backend.state === 'crashed' ? (
        <Mark size={96} colors={['var(--ring)', 'var(--ring)', 'var(--ring)']} dot="var(--danger)" />
      ) : (
        <Mark size={120} motion="seal" label="UniDrive" />
      )}
      {backend.state === 'crashed' ? (
        <>
          <h2>The engine stopped</h2>
          <pre className="splash-detail">{backend.detail}</pre>
          <button className="btn primary" onClick={() => void restartBackend()}>
            <Icon name="refresh" size={14} /> Try again
          </button>
        </>
      ) : (
        <>
          <h2>UniDrive</h2>
          <p className="tagline">Many drives. One key. Only yours.</p>
          <div className="side-pool-text">
            <Spinner /> Starting the engine…
          </div>
          {backend.detail && <p className="splash-detail">{backend.detail}</p>}
        </>
      )}
    </div>
  )
}

function Shell(): ReactNode {
  const { view, backend, api } = useStore()
  const [pool, setPool] = useState<PoolState | null>(null)

  const loadPool = useCallback(() => {
    if (!api) {
      setPool(null)
      return
    }
    void api
      .poolState()
      .then(setPool)
      .catch(() => setPool({ accounts: 1, passphrase_set: true, slots_found: 0, has_files: false }))
  }, [api])
  useEffect(loadPool, [loadPool])

  if (backend.state !== 'ready' || (api && !pool)) {
    return (
      <div className="app">
        <Sidebar />
        <main className="content">
          <Splash />
        </main>
        <Toasts />
      </div>
    )
  }
  if (pool && (pool.accounts === 0 || !pool.passphrase_set)) {
    return (
      <div className="app solo">
        <main className="content">
          <Onboard state={pool} onDone={loadPool} />
        </main>
        <Toasts />
      </div>
    )
  }
  return (
    <div className="app">
      <Sidebar />
      <main className="content">
        <JobBanner />
        <UpdateBanner />
        {view === 'files' && <FilesView />}
        {view === 'storage' && <StorageView />}
        {view === 'accounts' && <AccountsView />}
        {view === 'settings' && <SettingsView />}
      </main>
      <UploadQueue />
      <Toasts />
    </div>
  )
}

export default function App(): ReactNode {
  return (
    <StoreProvider>
      <Shell />
    </StoreProvider>
  )
}
