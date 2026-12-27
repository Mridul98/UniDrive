import { useEffect, useState, type ReactNode } from 'react'
import { useStore } from '../store'
import { Icon, Logo, Modal } from '../ui'
import { StrengthMeter, strength } from './Onboard'

interface Info {
  version: string
  platform: string
  electron: string
  chrome: string
}

/** Choose (or change) the passphrase that opens your files on a new computer. */
function PassphraseModal({
  onClose,
  onSaved,
  poolId,
  remembered
}: {
  onClose: () => void
  onSaved: () => void
  poolId: string
  remembered: boolean
}): ReactNode {
  const { api, toast } = useStore()
  const [one, setOne] = useState('')
  const [two, setTwo] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  const save = async (): Promise<void> => {
    if (!api) return
    if (one !== two) {
      setError('The two passphrases are different.')
      return
    }
    if (strength(one).score < 2) {
      setError(strength(one).text + '. Use at least 14 characters; four or five unrelated words work well.')
      return
    }
    setBusy(true)
    setError(null)
    try {
      await Promise.resolve().then(() => api.setPassphrase(one))
      if (remembered) await window.ud.pools.remember(poolId, one)
      toast('Passphrase changed. Use the new one on other devices from now on.')
      onSaved()
      onClose()
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Could not save the passphrase.')
    } finally {
      setBusy(false)
    }
  }

  return (
    <Modal
      title="Change passphrase"
      onClose={onClose}
      width={520}
      footer={
        <>
          <button className="btn" onClick={onClose}>
            Cancel
          </button>
          <button className="btn primary" disabled={busy || !one || !two} onClick={() => void save()}>
            {busy ? 'Saving…' : 'Save passphrase'}
          </button>
        </>
      }
    >
      <p>
        On a new computer or phone you sign in to Google and type this passphrase to open this
        pool. Devices that already have it open keep working. Choose four or five unrelated words,
        at least 14 characters.
      </p>
      <input
        className="text-input pair-input"
        type="password"
        autoComplete="new-password"
        spellCheck={false}
        autoFocus
        maxLength={200}
        placeholder="Passphrase"
        value={one}
        onChange={(e) => setOne(e.target.value)}
      />
      <StrengthMeter value={one} />
      <input
        className="text-input pair-input"
        type="password"
        autoComplete="new-password"
        spellCheck={false}
        maxLength={200}
        placeholder="Type it again"
        value={two}
        onChange={(e) => setTwo(e.target.value)}
        onKeyDown={(e) => e.key === 'Enter' && void save()}
      />
      {error && (
        <div className="view-error">
          <Icon name="warning" size={18} /> {error}
        </div>
      )}
      <p className="pop-note">
        Nobody can recover a forgotten passphrase. If you forget it and lose every device that has
        this pool open, the files can't be opened. Anyone who gets into your Google account could try
        to guess a weak passphrase, so don't reuse one from elsewhere.
      </p>
    </Modal>
  )
}

type Device = {
  id: string
  name: string
  platform: string
  added_at: number
  last_seen: number
  this: boolean
}

function platformName(p: string): string {
  return p.startsWith('win') ? 'Windows' : p === 'darwin' ? 'macOS' : p.startsWith('linux') ? 'Linux' : p
}

function seen(ts: number): string {
  const mins = Math.max(0, Math.round((Date.now() / 1000 - ts) / 60))
  if (mins < 90) return 'active in the last hour'
  const hours = Math.round(mins / 60)
  if (hours < 48) return `last seen ${hours} hours ago`
  return `last seen ${Math.round(hours / 24)} days ago`
}

/** The computers sharing this pool (a read-only list). */
function ComputersList(): ReactNode {
  const { api } = useStore()
  const [list, setList] = useState<Device[] | null>(null)
  const [enabled, setEnabled] = useState(true)

  useEffect(() => {
    if (!api) return
    let live = true
    api
      .devices()
      .then((r) => {
        if (!live) return
        setList(r.devices)
        setEnabled(r.enabled)
      })
      .catch(() => live && setList([]))
    return () => {
      live = false
    }
  }, [api])

  if (!enabled) return null
  return (
    <div className="computers">
      <h4>Computers and phones using your files</h4>
      {list === null && <p className="pop-note">Loading…</p>}
      {list?.length === 0 && <p className="pop-note">No computers listed yet.</p>}
      {list?.map((d) => (
        <div className="computer-row" key={d.id}>
          <Icon name={/android|ios/i.test(d.platform) ? 'phone' : 'laptop'} size={22} />
          <div className="computer-main">
            <b>{d.name}</b> {d.this && <span className="badge">This computer</span>}
            <div className="setting-detail">
              {platformName(d.platform)} · {d.this ? 'online now' : seen(d.last_seen)}
            </div>
          </div>
        </div>
      ))}
      <p className="pop-note">Computers appear here after their first sync.</p>
    </div>
  )
}

interface PoolSummary {
  id: string
  alias: string
  active: boolean
  saved: boolean
}

/** Rename the open pool (the name is only on this computer). */
function RenameModal({ pool, onClose }: { pool: PoolSummary; onClose: () => void }): ReactNode {
  const { toast } = useStore()
  const [name, setName] = useState(pool.alias)
  const save = async (): Promise<void> => {
    try {
      await window.ud.pools.rename(pool.id, name)
      onClose()
    } catch (e) {
      toast(e instanceof Error ? e.message : 'Could not rename.', true)
    }
  }
  return (
    <Modal
      title="Rename pool"
      onClose={onClose}
      footer={
        <>
          <button className="btn" onClick={onClose}>
            Cancel
          </button>
          <button className="btn primary" disabled={!name.trim()} onClick={() => void save()}>
            Save
          </button>
        </>
      }
    >
      <p>The name is only shown on this computer, to tell your pools apart.</p>
      <input
        className="text-input pair-input"
        autoFocus
        maxLength={60}
        value={name}
        onChange={(e) => setName(e.target.value)}
        onKeyDown={(e) => e.key === 'Enter' && void save()}
      />
    </Modal>
  )
}

/** Shows a saved passphrase after Touch ID (or a confirmation). Dropped from memory on close. */
function RevealModal({ value, onClose }: { value: string; onClose: () => void }): ReactNode {
  return (
    <Modal
      title="Your passphrase"
      onClose={onClose}
      footer={
        <button className="btn primary" onClick={onClose}>
          Done
        </button>
      }
    >
      <div className="revealed">{value}</div>
      <p className="pop-note">
        Type it on your other device after signing in to Google. Don&rsquo;t send it in chat, email
        or tickets.
      </p>
    </Modal>
  )
}

export function SettingsView(): ReactNode {
  const { backend, restartBackend, toast, checkUpdate } = useStore()
  const [modal, setModal] = useState<'passphrase' | 'rename' | null>(null)
  const [pools, setPools] = useState<PoolSummary[]>([])
  const [canRemember, setCanRemember] = useState(false)
  const [revealed, setRevealed] = useState<string | null>(null)

  const loadPools = (): void => {
    void window.ud.pools.list().then((r) => {
      setPools(r.pools)
      setCanRemember(r.canRemember)
    })
  }
  useEffect(loadPools, [])
  const pool = pools.find((p) => p.active)
  const message = (e: unknown, fallback: string): string =>
    e instanceof Error ? e.message.replace(/^Error invoking remote method '[^']+': (Error: )?/, '') : fallback

  const [settings, setSettings] = useState<{ theme: string; minimizeToTray: boolean } | null>(null)
  const [info, setInfo] = useState<Info | null>(null)
  const [restarting, setRestarting] = useState(false)
  const [checking, setChecking] = useState(false)

  useEffect(() => {
    void window.ud.getSettings().then(setSettings)
    void window.ud.appInfo().then(setInfo)
  }, [])

  const stateText =
    backend.state === 'ready'
      ? 'Running'
      : backend.state === 'starting'
        ? 'Starting…'
        : backend.state === 'crashed'
          ? 'Stopped unexpectedly'
          : 'Stopped'

  return (
    <div className="view settings-view">
      <div className="view-head">
        <h2>Settings</h2>
      </div>

      <div className="settings-grid">
        <section className="card">
          <h3 className="sec-label">This pool</h3>
          <div className="setting-row">
            <span>
              Name
              <span className="setting-detail">
                {pool?.alias ?? '…'} · only shown on this computer
                {pools.length > 1 ? `. Switch pools from the sidebar.` : ''}
              </span>
            </span>
            <button className="btn sm" disabled={!pool} onClick={() => setModal('rename')}>
              Rename
            </button>
          </div>
          <div className="setting-row">
            <span>
              Passphrase <span className="chip ok">Set</span>
              <span className="setting-detail">
                Sign in to Google and type it to open this pool on another computer or phone. Nobody
                can reset it.
              </span>
            </span>
            <button className="btn sm" onClick={() => setModal('passphrase')}>
              Change
            </button>
          </div>
          <label className="setting-row">
            <span>
              Remember passphrase on this computer
              <span className="setting-detail">
                {canRemember
                  ? 'Kept locked in this computer\u2019s keychain. Showing it asks for Touch ID or a confirmation.'
                  : 'This computer has no secure place to keep it.'}
              </span>
            </span>
            {pool?.saved && (
              <button
                className="btn sm"
                onClick={async (e) => {
                  e.preventDefault()
                  try {
                    const v = await window.ud.pools.passphrase(pool.id)
                    if (v) setRevealed(v)
                  } catch (err) {
                    toast(message(err, 'Could not read the passphrase.'), true)
                  }
                }}
              >
                Show
              </button>
            )}
            <input
              type="checkbox"
              role="switch"
              className="switch"
              disabled={!pool || (!pool.saved && !canRemember)}
              checked={pool?.saved ?? false}
              onChange={async (e) => {
                if (!pool) return
                if (e.target.checked) {
                  toast('Change the passphrase (or open the pool again) to save it here.')
                  return
                }
                await window.ud.pools.remember(pool.id, null)
                toast('The passphrase is no longer kept on this computer.')
                loadPools()
              }}
            />
          </label>
          <ComputersList />
          <div className="setting-row">
            <span>
              Forget this pool on this computer
              <span className="setting-detail">
                Removes its key, file list and sign-ins from this computer only. Your files stay in
                Google Drive and open again with Google sign-in and the passphrase.
              </span>
            </span>
            <button
              className="btn sm danger"
              disabled={!pool}
              onClick={async () => {
                if (!pool) return
                if (!window.confirm(`Forget “${pool.alias}” on this computer?\n\nYou'll need Google sign-in and the passphrase to open it here again.`)) return
                try {
                  await window.ud.pools.forget()
                } catch (err) {
                  toast(message(err, 'Could not forget the pool.'), true)
                }
              }}
            >
              Forget
            </button>
          </div>
          {modal === 'passphrase' && pool && (
            <PassphraseModal
              poolId={pool.id}
              remembered={pool.saved}
              onClose={() => setModal(null)}
              onSaved={loadPools}
            />
          )}
          {modal === 'rename' && pool && (
            <RenameModal
              pool={pool}
              onClose={() => {
                setModal(null)
                loadPools()
              }}
            />
          )}
          {revealed && <RevealModal value={revealed} onClose={() => setRevealed(null)} />}
        </section>

        <div className="settings-col">
          <section className="card">
            <h3 className="sec-label">Appearance</h3>
            <div className="setting-row">
              <span>
                Theme
                <span className="setting-detail">Follows your system unless you pick one.</span>
              </span>
              <div className="seg" role="radiogroup" aria-label="Theme">
                {(['system', 'light', 'dark'] as const).map((m) => (
                  <button
                    key={m}
                    role="radio"
                    aria-checked={settings?.theme === m}
                    className={`seg-btn${settings?.theme === m ? ' on' : ''}`}
                    onClick={async () => {
                      setSettings(await window.ud.setTheme(m))
                    }}
                  >
                    {m[0].toUpperCase() + m.slice(1)}
                  </button>
                ))}
              </div>
            </div>
            <label className="setting-row">
              <span>
                Minimize to tray on close
                <span className="setting-detail">UniDrive keeps syncing in the background.</span>
              </span>
              <input
                type="checkbox"
                role="switch"
                className="switch"
                checked={settings?.minimizeToTray ?? false}
                onChange={async (e) => {
                  setSettings(await window.ud.setSettings({ minimizeToTray: e.target.checked }))
                }}
              />
            </label>
          </section>

          <section className="card">
            <h3 className="sec-label">Engine and data</h3>
            <div className="setting-row">
              <span>
                Engine{' '}
                <span className={`chip ${backend.state === 'ready' ? 'ok' : backend.state === 'crashed' ? 'bad' : 'warn'}`}>
                  ● {stateText}
                </span>
                <span className="setting-detail">The local service that encrypts and moves your files.</span>
                {backend.detail && <span className="setting-detail">{backend.detail}</span>}
              </span>
              <button
                className="btn sm"
                disabled={restarting || backend.state === 'starting'}
                onClick={async () => {
                  setRestarting(true)
                  try {
                    await restartBackend()
                    toast('Engine restart requested')
                  } finally {
                    setRestarting(false)
                  }
                }}
              >
                Restart
              </button>
            </div>
            <div className="setting-row">
              <span>
                Data folder
                <span className="setting-detail">Local cache, keys and settings. No file contents.</span>
              </span>
              <button className="btn sm" onClick={() => void window.ud.openDataFolder()}>
                Open folder
              </button>
            </div>
          </section>

          <section className="card about-card">
            <Logo size={48} />
            <div className="about-main">
              <b>UniDrive {info?.version ?? 'dev'}</b>
              <span className="setting-detail">
                Many Google Drive accounts. One drive. · Electron {info?.electron} · Chromium {info?.chrome}
              </span>
            </div>
            <button
              className="btn sm"
              disabled={checking}
              onClick={() => {
                setChecking(true)
                void checkUpdate()
                  .then((m) => toast(m))
                  .finally(() => setChecking(false))
              }}
            >
              {checking ? 'Checking…' : 'Check for updates'}
            </button>
          </section>
        </div>
      </div>
    </div>
  )
}
