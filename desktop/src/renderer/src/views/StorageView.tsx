import { useEffect, useState, type ReactNode } from 'react'
import { useStore } from '../store'
import { fmtBytes, parentOf, catColor } from '../util'
import { EmptyState, Icon, Meter, MeterLegend, Spinner, StatusChip } from '../ui'

export function StorageView(): ReactNode {
  const { api, usage, refreshUsage, openFolder } = useStore()
  const [loading, setLoading] = useState(!usage)

  useEffect(() => {
    let live = true
    setLoading(true)
    void refreshUsage().finally(() => {
      if (live) setLoading(false)
    })
    return () => {
      live = false
    }
  }, [refreshUsage, api])

  if (loading && !usage) {
    return (
      <div className="view view-loading">
        <Spinner /> Loading storage…
      </div>
    )
  }

  if (!usage) {
    return <div className="view"><EmptyState icon="warning" title="Storage unavailable" /></div>
  }

  const maxType = Math.max(1, ...usage.by_type.map((t) => t.bytes))
  const poolPct = usage.pool.total ? Math.min(100, (usage.pool.used / usage.pool.total) * 100) : 0

  return (
    <div className="view storage-view">
      <div className="pool-card">
        <div className="pool-head">
          <h2>Pool</h2>
          <button className="btn" onClick={() => void refreshUsage()} title="Refresh">
            <Icon name="refresh" size={14} />
          </button>
        </div>
        <div className="pool-numbers">
          <span className="pool-free">
            {usage.pool.total === null ? 'Unlimited' : fmtBytes(usage.pool.free)} free
          </span>
          <span className="pool-sub">
            of {usage.pool.total === null ? '∞' : fmtBytes(usage.pool.total)} ·{' '}
            {poolPct.toFixed(0)}% of all Google storage in use
          </span>
        </div>
        {usage.pool.total !== null && (
          <>
            <Meter
              used={usage.pool.used}
              total={usage.pool.total}
              overlay={usage.drives.reduce((n, d) => n + (d.unidrive_bytes || 0), 0)}
              free={usage.pool.free}
              height={8}
            />
            <MeterLegend
              mine={fmtBytes(usage.drives.reduce((n, d) => n + (d.unidrive_bytes || 0), 0))}
              other={fmtBytes(
                Math.max(0, usage.pool.used - usage.drives.reduce((n, d) => n + (d.unidrive_bytes || 0), 0))
              )}
              free={fmtBytes(usage.pool.free)}
              reserved={fmtBytes(Math.max(0, usage.pool.total - usage.pool.used - (usage.pool.free ?? 0)))}
            />
          </>
        )}
        <p className="pool-sub2">
          {usage.files} file{usage.files === 1 ? '' : 's'} · {fmtBytes(usage.stored_bytes)} stored by
          UniDrive across {usage.drives.length} account{usage.drives.length === 1 ? '' : 's'}
        </p>
      </div>

      <section className="card">
        <h3>Space used by file type</h3>
        {usage.by_type.length === 0 ? (
          <p className="pop-empty">Nothing stored yet.</p>
        ) : (
          <div className="type-list">
            {usage.by_type.map((t) => (
              <div className="type-row" key={t.category}>
                <span className="type-name">
                  <span className="cat-dot" style={{ background: catColor(t.category) }} />
                  {t.category}
                </span>
                <div className="type-bar">
                  <div
                    className="type-fill"
                    style={{ width: `${(t.bytes / maxType) * 100}%`, background: catColor(t.category) }}
                  />
                </div>
                <span className="type-bytes num">{fmtBytes(t.bytes)}</span>
                <span className="type-files num">{t.files} files</span>
              </div>
            ))}
          </div>
        )}
      </section>

      <section className="card">
        <h3>Accounts</h3>
        <div className="drive-list">
          {usage.drives.map((d) => (
            <div className="drive-row" key={d.id}>
              <div className="drive-head">
                <span className="drive-label" title={d.label}>
                  {d.label}
                </span>
                <StatusChip status={d.status} enabled={d.enabled} message={d.message} />
              </div>
              <Meter used={d.used ?? 0} total={d.total} overlay={d.unidrive_bytes} free={d.free} />
              <MeterLegend
                mine={fmtBytes(d.unidrive_bytes)}
                other={fmtBytes(Math.max(0, (d.used ?? 0) - d.unidrive_bytes))}
                free={d.total === null ? null : fmtBytes(d.free ?? 0)}
                reserved={
                  d.total === null || d.free === null
                    ? null
                    : fmtBytes(Math.max(0, d.total - (d.used ?? 0) - d.free))
                }
              />
              <div className="drive-meta">
                <span>
                  {d.total === null
                    ? 'Unlimited'
                    : `Google account: ${fmtBytes(d.used ?? 0)} of ${fmtBytes(d.total)} used`}
                </span>
                <span>
                  {d.files} file{d.files === 1 ? '' : 's'}
                </span>
                {d.only_here > 0 && (
                  <span className="warn-text" title="Files with no complete copy on another account">
                    ⚠ {d.only_here} only here
                  </span>
                )}
              </div>
            </div>
          ))}
        </div>
      </section>

      <section className="card">
        <h3>Largest files</h3>
        {usage.largest.length === 0 ? (
          <p className="pop-empty">Nothing stored yet.</p>
        ) : (
          <table className="plain-table">
            <tbody>
              {usage.largest.map((f) => (
                <tr
                  key={f.path}
                  className="clickable"
                  title="Show in Files"
                  onClick={() => openFolder(parentOf(f.path))}
                >
                  <td>
                    <span className="cat-dot" style={{ background: catColor(f.category) }} />
                    {f.path}
                  </td>
                  <td className="num">{fmtBytes(f.size)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </section>
    </div>
  )
}
