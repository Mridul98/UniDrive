import { useEffect, useState, type ReactNode } from 'react'
import { useStore } from '../store'
import { fmtBytes, parentOf, catColor } from '../util'
import { EmptyState, Icon, KindTile, Meter, PartsMeter, Spinner, StatusChip } from '../ui'
import { AcctDot, acctColor } from '../brand'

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

  const other = Math.max(0, usage.pool.used - usage.drives.reduce((n, d) => n + (d.unidrive_bytes || 0), 0))

  return (
    <div className="view storage-view">
      <div className="view-head">
        <h2>Storage</h2>
        <div className="view-head-actions">
          <button className="icon-btn" onClick={() => void refreshUsage()} title="Refresh" aria-label="Refresh">
            <Icon name="refresh" size={20} />
          </button>
        </div>
      </div>

      <div className="storage-grid">
        <div className="pool-card">
          <div className="pool-label">Free in your pool</div>
          <div className="pool-numbers">
            <span className="pool-free">
              {usage.pool.total === null ? 'Unlimited' : fmtBytes(usage.pool.free)}
            </span>
            {usage.pool.total !== null && (
              <span className="pool-sub">
                of {fmtBytes(usage.pool.total)} · {poolPct.toFixed(0)}% of all Google storage in use
              </span>
            )}
          </div>
          {usage.pool.total !== null && usage.pool.total > 0 && (
            <>
              <PartsMeter
                parts={[
                  ...usage.drives.map((d, i): [number, string] => [d.unidrive_bytes || 0, acctColor(i)]),
                  [other, 'var(--axis)']
                ]}
                total={usage.pool.total}
                height={14}
                label={`${fmtBytes(usage.pool.used)} of ${fmtBytes(usage.pool.total)} used`}
              />
              <div className="meter-legend">
                {usage.drives.map((d, i) => (
                  <span key={d.id} title={d.label}>
                    <AcctDot index={i} size={8} /> Account {i + 1}
                  </span>
                ))}
                <span>
                  <i className="lg lg-other" /> Other Google files {fmtBytes(other)}
                </span>
              </div>
            </>
          )}
          <p className="pool-sub2">
            {usage.files.toLocaleString()} file{usage.files === 1 ? '' : 's'} · {fmtBytes(usage.stored_bytes)} stored by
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
      </div>

      <div className="storage-grid alt">
        <section className="card">
          <h3>Accounts</h3>
          <div className="drive-list">
            {usage.drives.map((d, i) => (
              <div className="drive-row" key={d.id}>
                <div className="drive-head">
                  <AcctDot index={i} />
                  <span className="drive-label" title={d.label}>
                    {d.label}
                  </span>
                  <StatusChip status={d.status} enabled={d.enabled} message={d.message} />
                </div>
                <Meter used={d.used ?? 0} total={d.total} overlay={d.unidrive_bytes} free={d.free} height={8} color={acctColor(i)} />
                <div className="drive-meta">
                  <span>
                    {fmtBytes(d.unidrive_bytes)} by UniDrive
                    {d.total !== null && ` · Google: ${fmtBytes(d.used ?? 0)} of ${fmtBytes(d.total)}`}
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
          <h3>
            Largest files <span className="h3-note">· click to show in Files</span>
          </h3>
          {usage.largest.length === 0 ? (
            <p className="pop-empty">Nothing stored yet.</p>
          ) : (
            <div className="big-list">
              {usage.largest.map((f) => (
                <button
                  key={f.path}
                  className="big-row"
                  title="Show in Files"
                  onClick={() => openFolder(parentOf(f.path))}
                >
                  <KindTile name={f.path} category={f.category} />
                  <span className="big-main">
                    <span className="big-name">{f.path.split('/').pop()}</span>
                    <span className="big-path">{parentOf(f.path) === '/' ? 'My drive' : `My drive › ${parentOf(f.path).replace(/^\//, '').split('/').join(' › ')}`}</span>
                  </span>
                  <b className="num">{fmtBytes(f.size)}</b>
                </button>
              ))}
            </div>
          )}
        </section>
      </div>
    </div>
  )
}
