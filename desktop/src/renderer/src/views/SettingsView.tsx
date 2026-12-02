import { useEffect, useState, type ReactNode } from 'react'
import { useStore } from '../store'
import { Icon } from '../ui'

interface Info {
  version: string
  platform: string
  electron: string
  chrome: string
}

export function SettingsView(): ReactNode {
  const { backend, restartBackend, toast } = useStore()
  const [settings, setSettings] = useState<{ theme: string; minimizeToTray: boolean } | null>(null)
  const [info, setInfo] = useState<Info | null>(null)
  const [restarting, setRestarting] = useState(false)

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
      <h2>Settings</h2>

      <section className="card">
        <h3>Appearance</h3>
        <div className="setting-row">
          <span>Theme</span>
          <div className="seg">
            {(['system', 'light', 'dark'] as const).map((m) => (
              <button
                key={m}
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
      </section>

      <section className="card">
        <h3>Window</h3>
        <label className="setting-row">
          <span>Minimize to tray on close</span>
          <input
            type="checkbox"
            checked={settings?.minimizeToTray ?? false}
            onChange={async (e) => {
              setSettings(await window.ud.setSettings({ minimizeToTray: e.target.checked }))
            }}
          />
        </label>
      </section>

      <section className="card">
        <h3>Data</h3>
        <div className="setting-row">
          <span>Catalog, keys and settings folder</span>
          <button className="btn" onClick={() => void window.ud.openDataFolder()}>
            <Icon name="folder" size={14} /> Open folder
          </button>
        </div>
      </section>

      <section className="card">
        <h3>Engine</h3>
        <div className="setting-row">
          <span>
            Status: <b className={backend.state === 'ready' ? 'ok-text' : backend.state === 'crashed' ? 'bad-text' : ''}>{stateText}</b>
            {backend.detail && <span className="setting-detail">{backend.detail}</span>}
          </span>
          <button
            className="btn"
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
            <Icon name="refresh" size={14} /> Restart engine
          </button>
        </div>
      </section>

      <section className="card">
        <h3>About</h3>
        <div className="about-grid">
          <span>UniDrive</span>
          <b>{info?.version ?? 'dev'}</b>
          <span>Electron</span>
          <b>{info?.electron}</b>
          <span>Chromium</span>
          <b>{info?.chrome}</b>
        </div>
        <p className="pop-note">Many Google Drive accounts. One drive.</p>
      </section>
    </div>
  )
}
