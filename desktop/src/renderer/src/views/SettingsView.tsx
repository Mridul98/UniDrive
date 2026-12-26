import QRCode from 'qrcode'
import { useEffect, useState, type ReactNode } from 'react'
import { ApiError } from '../api'
import { useStore } from '../store'
import { Icon, Logo, Modal } from '../ui'

interface Info {
  version: string
  platform: string
  electron: string
  chrome: string
}

/** Shows this computer's pairing code, only after the person asks to see it. */
export function ShowCodeModal({
  onClose,
  backup = false
}: {
  onClose: () => void
  backup?: boolean
}): ReactNode {
  const { api, toast } = useStore()
  const [code, setCode] = useState<string | null>(null)
  const [shown, setShown] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [qr, setQr] = useState<string | null>(null)

  // The QR code is drawn on this computer only while the code is shown, and dropped when hidden.
  useEffect(() => {
    if (!code || !shown) {
      setQr(null)
      return
    }
    let live = true
    QRCode.toDataURL(code, { errorCorrectionLevel: 'M', margin: 2, width: 260 })
      .then((url) => live && setQr(url))
      .catch(() => live && setQr(null))
    return () => {
      live = false
    }
  }, [code, shown])

  useEffect(() => {
    if (!api) return
    let live = true
    // Starting from a resolved promise also catches a synchronous failure (e.g. an outdated
    // session whose API object predates this feature) instead of crashing the screen.
    Promise.resolve()
      .then(() => api.pairingCode())
      .then((r) => live && setCode(r.code))
      .catch(
        () =>
          live &&
          setError('Could not get the code. Quit UniDrive completely and start it again, then retry.')
      )
    return () => {
      live = false // the code leaves memory when the window closes
    }
  }, [api])

  return (
    <Modal
      title="Pair another computer"
      onClose={onClose}
      width={520}
      footer={
        <>
          <button className="btn" onClick={onClose}>
            Close
          </button>
          {backup && (
            <button
              className="btn"
              onClick={async () => {
                await api?.confirmKeyBackup().catch(() => undefined)
                toast('Thanks. Keep it safe: it is the only way to recover your files.')
                onClose()
              }}
            >
              I saved it
            </button>
          )}
          <button
            className="btn primary"
            disabled={!code || !shown}
            onClick={async () => {
              try {
                await navigator.clipboard.writeText(code ?? '')
                toast('Pairing code copied. Paste it on the other computer, then clear your clipboard.')
              } catch {
                toast('Could not copy. Select the code and copy it by hand.', true)
              }
            }}
          >
            Copy code
          </button>
        </>
      }
    >
      <ol className="pair-steps">
        <li>Install UniDrive on the other computer and open it.</li>
        <li>
          Go to <b>Settings → Pair this computer</b> and enter the code below.
        </li>
        <li>
          Sign in to the same Google accounts there. You don't need to copy any Google files: the code
          includes the sign-in setup. Your files appear after the first sync.
        </li>
      </ol>
      {error ? (
        <div className="view-error">
          <Icon name="warning" size={18} /> {error}
        </div>
      ) : (
        <div className="pair-code" aria-live="polite">
          {code === null ? 'Loading…' : shown ? code : '•••• •••• •••• •••• •••• •••• ••••'}
        </div>
      )}
      {qr && (
        <div className="pair-qr">
          <img src={qr} width={260} height={260} alt="QR code of the pairing code" />
          <span>On a phone: open UniDrive, choose Scan QR code.</span>
        </div>
      )}
      <div className="pair-actions">
        <button className="btn" disabled={!code} onClick={() => setShown((v) => !v)}>
          {shown ? 'Hide code' : 'Show code'}
        </button>
      </div>
      <p className="pop-note">
        This code unlocks every file you store with UniDrive. Share it only with your own
        computers. Never send it in chat, email or tickets.
      </p>
    </Modal>
  )
}

/** New computer: sign in, ask the other computer, wait for it to approve. */
function AskOtherComputer({ onDone }: { onDone: () => void }): ReactNode {
  const { api, toast, go, refreshUsage } = useStore()
  const [state, setState] = useState<'idle' | 'waiting'>('idle')
  const [code, setCode] = useState('')
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    if (state !== 'waiting' || !api) return
    let live = true
    const tick = async (replace = false): Promise<void> => {
      try {
        const r = await api.pairingJoinStatus(replace)
        if (!live) return
        if (r.status === 'approved') {
          toast('Paired! Fetching your files…')
          onDone()
          void api.sync().finally(() => {
            void refreshUsage()
            go('files')
          })
        } else if (r.status === 'expired' || r.status === 'none') {
          setState('idle')
          setError('The request expired. Try again.')
        }
      } catch (e) {
        if (!live) return
        if (e instanceof ApiError && e.status === 409) {
          if (window.confirm(`${e.message}\n\nReplace this computer's key?`)) await tick(true)
          else {
            await api.pairingJoinCancel().catch(() => undefined)
            setState('idle')
          }
        }
      }
    }
    const timer = window.setInterval(() => void tick(), 3000)
    return () => {
      live = false
      window.clearInterval(timer)
    }
  }, [state, api, toast, go, refreshUsage, onDone])

  const start = async (): Promise<void> => {
    if (!api) return
    setError(null)
    try {
      const { accounts } = await api.accounts()
      if (accounts.length === 0) {
        setError('First connect one Google account in the Accounts tab, then come back here.')
        return
      }
      const r = await api.pairingJoin()
      setCode(r.code)
      setState('waiting')
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Could not send the request.')
    }
  }

  if (state === 'waiting') {
    return (
      <div>
        <p>
          On your other computer, open UniDrive and approve this computer. When it asks, type this
          code:
        </p>
        <div className="pair-code">{code}</div>
        <p className="pop-note">Waiting for approval…</p>
        <button
          className="btn"
          onClick={async () => {
            await api?.pairingJoinCancel().catch(() => undefined)
            setState('idle')
          }}
        >
          Cancel
        </button>
      </div>
    )
  }
  return (
    <div>
      <p>
        Connect one Google account first (Accounts tab). Then ask your other computer to let this
        one in. No code to copy.
      </p>
      <button className="btn primary" onClick={() => void start()}>
        Ask my other computer
      </button>
      {error && (
        <div className="view-error">
          <Icon name="warning" size={18} /> {error}
        </div>
      )}
    </div>
  )
}

/** Choose (or change) the passphrase that opens your files on a new computer. */
function PassphraseModal({ onClose, onSaved }: { onClose: () => void; onSaved: () => void }): ReactNode {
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
    setBusy(true)
    setError(null)
    try {
      await Promise.resolve().then(() => api.setPassphrase(one))
      toast('Passphrase saved. You can now open your files on a new computer with it.')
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
      title="Passphrase for your files"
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
        On a new computer you will sign in to Google and type this passphrase, and your files open.
        Choose four or five unrelated words, at least 14 characters.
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
        UniDrive can't recover a forgotten passphrase. If you forget it, you can still use your
        pairing code or another paired computer. Anyone who gets into your Google account could try to
        guess a weak passphrase, so don't reuse one from elsewhere.
      </p>
    </Modal>
  )
}

/** New computer: open the files with the passphrase after signing in to Google. */
function UnlockWithPassphrase({ onDone }: { onDone: () => void }): ReactNode {
  const { api, toast, go, refreshUsage } = useStore()
  const [found, setFound] = useState(0)
  const [value, setValue] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    if (!api) return
    void api
      .passphraseStatus()
      .then((r) => setFound(r.found))
      .catch(() => undefined)
  }, [api])

  if (found === 0) return null

  const unlock = async (): Promise<void> => {
    if (!api || !value) return
    setBusy(true)
    setError(null)
    try {
      await Promise.resolve().then(() => api.unlockWithPassphrase(value))
      setValue('')
      toast('Unlocked. Fetching your files…')
      onDone()
      void api.sync().finally(() => {
        void refreshUsage()
        go('files')
      })
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Could not unlock.')
    } finally {
      setBusy(false)
    }
  }

  return (
    <div>
      <p>
        <b>Your passphrase</b> opens your files here.
      </p>
      <input
        className="text-input pair-input"
        type="password"
        autoComplete="off"
        spellCheck={false}
        autoFocus
        maxLength={200}
        placeholder="Your passphrase"
        value={value}
        onChange={(e) => setValue(e.target.value)}
        onKeyDown={(e) => e.key === 'Enter' && void unlock()}
      />
      <button className="btn primary" disabled={busy || !value} onClick={() => void unlock()}>
        {busy ? 'Unlocking…' : 'Unlock'}
      </button>
      {error && (
        <div className="view-error">
          <Icon name="warning" size={18} /> {error}
        </div>
      )}
      <p className="pair-or">Or use another way in</p>
    </div>
  )
}

/** Enter a pairing code from another computer so this one can read the same files. */
function PairModal({ onClose }: { onClose: () => void }): ReactNode {
  const { api, toast, go, refreshUsage } = useStore()
  const [code, setCode] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  const submit = async (replace = false): Promise<void> => {
    if (!api || !code.trim()) return
    setBusy(true)
    setError(null)
    try {
      const r = await Promise.resolve().then(() => api.pairingImport(code.trim(), replace))
      setCode('')
      toast(
        r.client_installed
          ? 'Paired. Now sign in to your Google accounts here to see your files.'
          : 'Paired. Add your Google client file in Accounts, then sign in to your accounts.'
      )
      void refreshUsage()
      onClose()
      go('accounts')
    } catch (e) {
      if (e instanceof ApiError && e.status === 409 && !replace) {
        if (window.confirm(`${e.message}\n\nReplace this computer's key with the code you entered?`)) {
          await submit(true)
          return
        }
      } else {
        setError(e instanceof Error ? e.message : 'Could not pair.')
      }
    } finally {
      setBusy(false)
    }
  }

  return (
    <Modal
      title="Pair this computer"
      onClose={onClose}
      width={520}
      footer={
        <>
          <button className="btn" onClick={onClose}>
            Cancel
          </button>
          <button className="btn primary" disabled={busy || !code.trim()} onClick={() => void submit()}>
            {busy ? 'Pairing…' : 'Pair'}
          </button>
        </>
      }
    >
      <UnlockWithPassphrase onDone={onClose} />
      <AskOtherComputer onDone={onClose} />
      <p className="pair-or">Or paste a pairing code</p>
      <p>
        On your other computer open <b>Settings → Pair another computer</b>, show the code, copy
        it and paste it here.
      </p>
      <input
        className="text-input pair-input"
        type="password"
        autoComplete="off"
        spellCheck={false}
        autoFocus
        maxLength={1000}
        placeholder="Paste the pairing code (UD2-…)"
        value={code}
        onChange={(e) => setCode(e.target.value)}
        onKeyDown={(e) => e.key === 'Enter' && void submit()}
      />
      {error && (
        <div className="view-error">
          <Icon name="warning" size={18} /> {error}
        </div>
      )}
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

export function SettingsView(): ReactNode {
  const { backend, restartBackend, toast, checkUpdate } = useStore()
  const { api } = useStore()
  const [pairing, setPairing] = useState<'show' | 'enter' | 'passphrase' | null>(null)
  const [phrase, setPhrase] = useState<boolean | null>(null)

  const loadPhrase = (): void => {
    if (!api) return
    void api
      .passphraseStatus()
      .then((r) => setPhrase(r.set))
      .catch(() => setPhrase(null))
  }
  useEffect(loadPhrase, [api]) // eslint-disable-line react-hooks/exhaustive-deps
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
          <h3 className="sec-label">Your key and other computers</h3>
          <div className="setting-row">
            <span>
              Passphrase{' '}
              {phrase !== null && <span className={`chip ${phrase ? 'ok' : 'warn'}`}>{phrase ? 'Set' : 'Not set'}</span>}
              <span className="setting-detail">Opens your pool on a new computer or phone. Nobody can reset it.</span>
            </span>
            <button className="btn sm" onClick={() => setPairing('passphrase')}>
              {phrase ? 'Change' : 'Set passphrase'}
            </button>
            {phrase && (
              <button
                className="btn sm danger"
                onClick={async () => {
                  if (!api || !window.confirm('Remove the passphrase? New computers will need a pairing code or approval instead.')) return
                  await api.removePassphrase().catch(() => undefined)
                  toast('Passphrase removed.')
                  loadPhrase()
                }}
              >
                Remove
              </button>
            )}
          </div>
          <div className="setting-row">
            <span>
              Pair another computer or phone
              <span className="setting-detail">Shows a code and QR code. Scan it with the phone app, or copy it to the other computer.</span>
            </span>
            <button className="btn sm" onClick={() => setPairing('show')}>
              Show code
            </button>
          </div>
          <div className="setting-row">
            <span>
              This is the new computer
              <span className="setting-detail">Enter a pairing code from a computer that already uses UniDrive.</span>
            </span>
            <button className="btn sm" onClick={() => setPairing('enter')}>
              Pair this computer
            </button>
          </div>
          <ComputersList />
          {pairing === 'show' && <ShowCodeModal onClose={() => setPairing(null)} />}
          {pairing === 'enter' && <PairModal onClose={() => setPairing(null)} />}
          {pairing === 'passphrase' && (
            <PassphraseModal onClose={() => setPairing(null)} onSaved={loadPhrase} />
          )}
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
