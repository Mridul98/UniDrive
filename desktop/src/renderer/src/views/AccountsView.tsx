import { useCallback, useEffect, useRef, useState, type ReactNode } from 'react'
import { pollJob } from '../api'
import { useStore } from '../store'
import type { AccountsResult, ConnectResult, DisconnectResult, DriveInfo } from '../types'
import { fmtBytes } from '../util'
import { EmptyState, Icon, Meter, Modal, Spinner, StatusChip } from '../ui'
import { AcctDot, Mark, acctColor } from '../brand'
import { GoogleSetup } from './GoogleSetup'

export function AccountsView(): ReactNode {
  const { api, toast, setJob, refreshUsage } = useStore()
  const [data, setData] = useState<AccountsResult | null>(null)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<string | null>(null)
  const [connecting, setConnecting] = useState(false)
  const [disconnecting, setDisconnecting] = useState<DriveInfo | null>(null)
  const clientInput = useRef<HTMLInputElement>(null)
  const [guide, setGuide] = useState(false)

  const reload = useCallback(async () => {
    if (!api) return
    setLoading(true)
    setError(null)
    try {
      setData(await api.accounts())
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e))
    } finally {
      setLoading(false)
    }
  }, [api])

  useEffect(() => {
    void reload()
  }, [reload])

  const connect = useCallback(
    async (accountId?: string) => {
      if (!api || connecting) return
      setConnecting(true)
      setJob({
        text: accountId
          ? 'Reconnecting: finish the sign-in in the browser tab that just opened…'
          : 'A Google sign-in tab has opened. Choose the account and approve access…',
        jobId: null
      })
      try {
        const job = await api.connectGoogle(accountId)
        setJob({ text: job.message || 'Waiting for Google sign-in…', jobId: job.id })
        const done = await pollJob(api, job.id, (m) =>
          setJob({ text: m, jobId: job.id })
        )
        setJob(null)
        if (done.status === 'done') {
          const r = done.result as ConnectResult
          toast(`Connected ${r.label}` + (r.restored ? ` · restored ${r.restored} file(s)` : ''))
        } else if (done.status === 'cancelled') {
          toast(done.message || 'Sign-in cancelled.')
        } else {
          toast(done.message || 'Sign-in failed.', true)
        }
      } catch (e) {
        setJob(null)
        toast(e instanceof Error ? e.message : 'Sign-in failed.', true)
      } finally {
        setConnecting(false)
        void reload()
        void refreshUsage()
      }
    },
    [api, connecting, setJob, toast, reload, refreshUsage]
  )

  if (loading && !data) {
    return (
      <div className="view view-loading">
        <Spinner /> Loading accounts…
      </div>
    )
  }

  return (
    <div className="view accounts-view">
      <div className="view-head">
        <div>
          <h2>Accounts</h2>
          <p className="sub">
            Google accounts that lend their storage to your pool. Disconnecting never moves or
            deletes files.
          </p>
        </div>
        <div className="view-head-actions">
          <button className="icon-btn" onClick={() => void reload()} title="Refresh" aria-label="Refresh">
            <Icon name="refresh" size={20} />
          </button>
          <button
            className="btn primary"
            disabled={connecting || !data?.client_configured}
            onClick={() => void connect()}
          >
            <Icon name="plus" size={14} /> Connect Google account
          </button>
        </div>
      </div>

      {error && (
        <div className="view-error">
          <Icon name="warning" size={18} /> {error}
        </div>
      )}

      {data && !data.client_configured && (
        <section className="card setup-card">
          <h3>
            <Icon name="warning" size={15} /> Google sign-in isn't set up yet
          </h3>
          <p>
            UniDrive signs in to Google through a client that you own, so your accounts and
            sign-in screen belong to you. It takes about 5 minutes and you do it once. Already
            paired another computer? Paste its code in <b>Settings → Pair this computer</b>{' '}
            instead: the code carries the client.
          </p>
          <button className="btn primary" onClick={() => setGuide(true)}>
            Start guided setup
          </button>
          <p className="gs-hint">Already have a client file?</p>
          <input
            ref={clientInput}
            type="file"
            accept=".json,application/json"
            hidden
            onChange={async (e) => {
              const file = e.target.files?.[0]
              e.target.value = ''
              if (!file || !api) return
              try {
                await api.uploadClient(file)
                toast('Google sign-in is set up. Now connect your accounts.')
                void reload()
              } catch (err) {
                toast(err instanceof Error ? err.message : 'That file was rejected.', true)
              }
            }}
          />
          <button className="btn" onClick={() => clientInput.current?.click()}>
            Upload client file…
          </button>
        </section>
      )}

      {guide && (
        <GoogleSetup
          onClose={() => setGuide(false)}
          onDone={() => {
            setGuide(false)
            void reload()
          }}
        />
      )}

      {data && data.accounts.length > 0 && (
        <div className="meter-legend acct-legend">
          <span>
            <i className="lg lg-mine" /> UniDrive
          </span>
          <span>
            <i className="lg lg-other" /> Other Google files
          </span>
          <span>
            <i className="lg lg-reserve" /> Kept free for Gmail and Photos
          </span>
          <span>
            <i className="lg lg-free" /> Free
          </span>
        </div>
      )}

      {data && data.accounts.length === 0 && data.client_configured && (
        <EmptyState
          mark
          icon="users"
          title="No accounts connected"
          hint={<>Press <b>Connect Google account</b> to add storage to the pool.</>}
        />
      )}

      <div className="acct-list">
        {data?.accounts.map((a, i) => (
          <div className="card acct-row" key={a.id}>
            <div className="acct-head">
              <AcctDot index={i} size={14} />
              <div className="acct-title">
                <span className="acct-label" title={a.label}>
                  {a.label}
                </span>
                <span className="acct-sub">
                  Account {i + 1} · {a.kind === 'gdrive' ? 'Google' : 'Simulated'}
                  {a.can_manage === false && ` · managed by ${a.owner}`}
                </span>
              </div>
              <StatusChip status={a.status} enabled={a.enabled} message={a.message} />
            </div>
            <Meter used={a.used ?? 0} total={a.total} overlay={a.unidrive_bytes} free={a.free} height={10} color={acctColor(i)} />
            <div className="acct-meta">
              <span>
                {a.total === null
                  ? 'Unlimited'
                  : `Google: ${fmtBytes(a.used ?? 0)} of ${fmtBytes(a.total)} used`}
              </span>
              <span>{fmtBytes(a.unidrive_bytes)} by UniDrive</span>
              <span>
                {a.files} file{a.files === 1 ? '' : 's'}
              </span>
              {a.only_here > 0 && (
                <span className="warn-text" title="Files with no complete copy on another account">
                  ⚠ {a.only_here} only here
                </span>
              )}
            </div>
            <div className="acct-actions">
              {a.status === 'auth_expired' && a.can_manage !== false && (
                <button className="btn primary sm" disabled={connecting} onClick={() => void connect(a.id)}>
                  Reconnect
                </button>
              )}
              {a.can_manage !== false && (
                <>
                  <button
                    className="btn sm"
                    onClick={async () => {
                      if (!api) return
                      try {
                        if (a.enabled) await api.pause(a.id)
                        else await api.resume(a.id)
                        void reload()
                      } catch (e) {
                        toast(e instanceof Error ? e.message : 'Action failed', true)
                      }
                    }}
                  >
                    {a.enabled ? 'Pause' : 'Resume'}
                  </button>
                  <button className="btn danger sm" onClick={() => setDisconnecting(a)}>
                    Disconnect
                  </button>
                </>
              )}
            </div>
          </div>
        ))}
        {data && data.accounts.length > 0 && data.client_configured && (
          <button className="acct-add" disabled={connecting} onClick={() => void connect()}>
            <Mark size={54} colors={['var(--ring)', 'var(--ring)', 'var(--ring)']} dot={null} />
            <b>Add another account</b>
            <span>Every account adds its free Google storage to the pool.</span>
          </button>
        )}
      </div>

      {disconnecting && api && (
        <DisconnectModal
          account={disconnecting}
          onClose={() => setDisconnecting(null)}
          onDone={async (r) => {
            setDisconnecting(null)
            toast(
              `Disconnected ${r.label}. ${r.files} file(s) left in the account; ` +
                `${r.unavailable} unavailable until you reconnect.`
            )
            void reload()
            void refreshUsage()
          }}
          toast={toast}
        />
      )}
    </div>
  )
}

function DisconnectModal({
  account,
  onClose,
  onDone,
  toast
}: {
  account: DriveInfo
  onClose: () => void
  onDone: (r: DisconnectResult) => Promise<void>
  toast: (m: string, err?: boolean) => void
}): ReactNode {
  const { api } = useStore()
  const [busy, setBusy] = useState(false)

  return (
    <Modal
      title={`Disconnect "${account.label}"?`}
      onClose={onClose}
      footer={
        <>
          <button className="btn" onClick={onClose}>
            Keep it
          </button>
          <button
            className="btn danger solid"
            disabled={busy}
            onClick={async () => {
              if (!api) return
              setBusy(true)
              try {
                await onDone(await api.disconnect(account.id))
              } catch (e) {
                toast(e instanceof Error ? e.message : 'Disconnect failed', true)
                setBusy(false)
              }
            }}
          >
            Disconnect
          </button>
        </>
      }
    >
      <p>UniDrive will stop using this account. Nothing is moved or deleted.</p>
      <ul className="modal-list">
        <li>Files stay in the Google account and come back when you reconnect it.</li>
        {account.only_here > 0 && (
          <li>
            <b>{account.only_here}</b> file(s) exist only here — they leave UniDrive until you
            reconnect.
          </li>
        )}
      </ul>
    </Modal>
  )
}
