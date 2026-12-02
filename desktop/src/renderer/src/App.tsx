import { type ReactNode } from 'react'
import { StoreProvider, useStore, type ViewId } from './store'
import { Icon, Logo, Meter, Spinner } from './ui'
import { FilesView } from './views/FilesView'
import { StorageView } from './views/StorageView'
import { AccountsView } from './views/AccountsView'
import { SettingsView } from './views/SettingsView'
import { fmtBytes } from './util'

const NAV: { id: ViewId; label: string; icon: string }[] = [
  { id: 'files', label: 'Files', icon: 'files' },
  { id: 'storage', label: 'Storage', icon: 'chart' },
  { id: 'accounts', label: 'Accounts', icon: 'users' },
  { id: 'settings', label: 'Settings', icon: 'gear' }
]

function Sidebar(): ReactNode {
  const { view, go, usage, backend } = useStore()
  return (
    <aside className="sidebar">
      <div className="side-brand">
        <Logo size={24} />
        <span>UniDrive</span>
      </div>
      <nav className="side-nav">
        {NAV.map((n) => (
          <button
            key={n.id}
            className={`side-item${view === n.id ? ' on' : ''}`}
            onClick={() => go(n.id)}
          >
            <Icon name={n.icon} size={17} />
            {n.label}
          </button>
        ))}
      </nav>
      <div className="side-foot">
        {usage && (
          <div className="side-pool" title={`${fmtBytes(usage.pool.free)} free of ${usage.pool.total === null ? '∞' : fmtBytes(usage.pool.total)}`}>
            <div className="side-pool-text">
              {usage.pool.total === null ? 'Unlimited pool' : `${fmtBytes(usage.pool.free)} free`}
            </div>
            {usage.pool.total !== null && <Meter used={usage.pool.used} total={usage.pool.total} height={4} />}
          </div>
        )}
        <div className={`engine-dot ${backend.state}`} title={`Engine: ${backend.state}`} />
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
  const { uploads } = useStore()
  if (uploads.length === 0) return null
  return (
    <div className="upload-queue">
      {uploads.map((u) => (
        <div className={`uq-item${u.error ? ' err' : ''}`} key={u.id}>
          <span className="uq-name" title={u.name}>
            {u.name}
          </span>
          <div className="uq-bar">
            <div
              className="uq-fill"
              style={{ width: `${u.total ? Math.min(100, (u.loaded / u.total) * 100) : 0}%` }}
            />
          </div>
          <span className="uq-status">
            {u.error ? u.error : u.done ? 'Done' : `${fmtBytes(u.loaded)} / ${fmtBytes(u.total)}`}
          </span>
        </div>
      ))}
    </div>
  )
}

function Splash(): ReactNode {
  const { backend, restartBackend } = useStore()
  return (
    <div className="splash">
      <Logo size={56} />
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
          <Spinner />
          <h2>Starting the UniDrive engine…</h2>
          {backend.detail && <p className="splash-detail">{backend.detail}</p>}
        </>
      )}
    </div>
  )
}

function Shell(): ReactNode {
  const { view, backend } = useStore()
  if (backend.state !== 'ready') {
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
  return (
    <div className="app">
      <Sidebar />
      <main className="content">
        <JobBanner />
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
