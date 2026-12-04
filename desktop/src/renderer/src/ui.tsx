import { useEffect, type ReactNode } from 'react'
import logoUrl from './assets/logo.jpg'

/* ---------------------------------------------------------------- icons */

const PATHS: Record<string, ReactNode> = {
  folder: <path d="M2 5.5A1.5 1.5 0 0 1 3.5 4h3.2c.5 0 .9.2 1.2.6l.9 1.1c.1.2.3.3.6.3h6.1A1.5 1.5 0 0 1 17 7.5v7A1.5 1.5 0 0 1 15.5 16h-12A1.5 1.5 0 0 1 2 14.5z" />,
  file: <path d="M5 2.5h6.5L16 7v10.5a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1v-15a1 1 0 0 1 1-1zm6.5 0V7H16" />,
  upload: <><path d="M10 13.5V3.5" /><path d="m5.5 8 4.5-4.5L14.5 8" /><path d="M3 14v3.5h14V14" /></>,
  download: <><path d="M10 3v10" /><path d="m5.5 8.5 4.5 4.5 4.5-4.5" /><path d="M3 14v3.5h14V14" /></>,
  refresh: <><path d="M16.5 10a6.5 6.5 0 1 1-1.9-4.6" /><path d="M16.8 2.8v3.4h-3.4" /></>,
  plus: <><path d="M10 4v12" /><path d="M4 10h12" /></>,
  kebab: <><circle cx="10" cy="4.5" r="1.3" /><circle cx="10" cy="10" r="1.3" /><circle cx="10" cy="15.5" r="1.3" /></>,
  chevron: <path d="m7.5 4 6 6-6 6" />,
  x: <><path d="m5 5 10 10" /><path d="M15 5 5 15" /></>,
  check: <path d="m4 10.5 4 4 8-9" />,
  trash: <><path d="M3.5 5.5h13" /><path d="M8 5.5V3.8c0-.7.6-1.3 1.3-1.3h1.4c.7 0 1.3.6 1.3 1.3v1.7" /><path d="M5.5 5.5 6.4 17a1 1 0 0 0 1 .9h5.2a1 1 0 0 0 1-.9l.9-11.5" /></>,
  pencil: <><path d="M13.5 3.5 16.5 6.5 7 16H4v-3z" /></>,
  move: <><path d="M3 10h9" /><path d="m8.5 6.5 3.5 3.5-3.5 3.5" /><path d="M13 3.5h3.5V17H13" /></>,
  layers: <><path d="m10 2.5 7.5 4-7.5 4-7.5-4z" /><path d="m3.5 10.5 6.5 3.5 6.5-3.5" /><path d="m3.5 14 6.5 3.5L16.5 14" /></>,
  chart: <><path d="M4 16.5V9" /><path d="M9 16.5V3.5" /><path d="M14 16.5v-5" /></>,
  users: <><circle cx="10" cy="6" r="3" /><path d="M4 16.5c0-3 2.7-5 6-5s6 2 6 5" /></>,
  gear: <><circle cx="10" cy="10" r="2.6" /><path d="M10 2.2 11.4 4a6.3 6.3 0 0 1 2 1.1l2.2-.5 1.2 2-1.4 1.7a6.5 6.5 0 0 1 0 2.3l1.4 1.7-1.2 2-2.2-.5a6.3 6.3 0 0 1-2 1.1L10 17.8 8.6 16a6.3 6.3 0 0 1-2-1.1l-2.2.5-1.2-2L4.6 11.7a6.5 6.5 0 0 1 0-2.3L3.2 7.7l1.2-2 2.2.5A6.3 6.3 0 0 1 8.6 4z" /></>,
  files: <><path d="M7 2.5h6L16.5 6v8a1 1 0 0 1-1 1H7a1 1 0 0 1-1-1v-10a1 1 0 0 1 1-1z" /><path d="M3.5 5.5v11a1 1 0 0 0 1 1h9" /></>,
  warning: <><path d="M10 2.8 18 17H2z" /><path d="M10 8v4" /><circle cx="10" cy="14.6" r=".7" fill="currentColor" /></>,
  search: <><circle cx="8.5" cy="8.5" r="5" /><path d="m12.5 12.5 4.5 4.5" /></>,
  home: <><path d="m3 9 7-6 7 6" /><path d="M5 8v9h10V8" /></>
}

export function Icon({ name, size = 16, className }: { name: string; size?: number; className?: string }): ReactNode {
  return (
    <svg
      className={className}
      width={size}
      height={size}
      viewBox="0 0 20 20"
      fill="none"
      stroke="currentColor"
      strokeWidth="1.5"
      strokeLinecap="round"
      strokeLinejoin="round"
      aria-hidden="true"
    >
      {PATHS[name]}
    </svg>
  )
}

export function Logo({ size = 26 }: { size?: number }): ReactNode {
  return (
    <img
      src={logoUrl}
      width={size}
      height={size}
      className="logo-img"
      alt="UniDrive"
      draggable={false}
    />
  )
}

/* ---------------------------------------------------------------- pieces */

/**
 * Space bar for one account (or the whole pool), split into what is actually in it:
 * UniDrive's own data, everything else on the Google account (Gmail, Photos, other Drive
 * files), the safety reserve kept free for Gmail/Photos, and what is still free for UniDrive.
 */
export function Meter({
  used,
  total,
  overlay,
  free,
  height = 6
}: {
  used: number
  total: number | null
  /** Bytes UniDrive itself stores. */
  overlay?: number
  /** Bytes still available for new UniDrive files (after the reserve). */
  free?: number | null
  height?: number
}): ReactNode {
  if (!total) return <div className="meter" style={{ height }} />
  const pct = (n: number): number => Math.max(0, Math.min(100, (n / total) * 100))
  const mine = Math.min(overlay ?? 0, used)
  const other = Math.max(0, used - mine)
  const reserved = free === null || free === undefined ? 0 : Math.max(0, total - used - free)
  // Keep a small but real stripe visible for tiny amounts, so "something is stored" shows.
  const minePct = mine > 0 ? Math.max(pct(mine), 1.2) : 0
  return (
    <div
      className="meter meter-seg"
      style={{ height }}
      role="img"
      aria-label={`UniDrive ${Math.round(pct(mine))}%, other Google data ${Math.round(pct(other))}%`}
    >
      <div className="seg seg-mine" style={{ width: `${minePct}%` }} />
      <div className="seg seg-other" style={{ width: `${pct(other)}%` }} />
      <div className="seg seg-reserve" style={{ width: `${pct(reserved)}%` }} />
    </div>
  )
}

/** The key that explains the colours in a Meter. */
export function MeterLegend({
  mine,
  other,
  free,
  reserved
}: {
  mine: string
  other: string
  free: string | null
  reserved?: string | null
}): ReactNode {
  return (
    <div className="meter-legend">
      <span>
        <i className="lg lg-mine" /> UniDrive {mine}
      </span>
      <span>
        <i className="lg lg-other" /> Other Google data {other}
      </span>
      {reserved && (
        <span title="Space UniDrive leaves free so Gmail and Photos keep working">
          <i className="lg lg-reserve" /> Reserved {reserved}
        </span>
      )}
      {free !== null && (
        <span>
          <i className="lg lg-free" /> Free for UniDrive {free}
        </span>
      )}
    </div>
  )
}

export function StatusChip({ status, enabled, message }: { status: string; enabled: boolean; message?: string }): ReactNode {
  if (!enabled) return <span className="chip paused">⏸ Paused</span>
  if (status === 'ok') return <span className="chip ok">✓ Connected</span>
  if (status === 'auth_expired') return <span className="chip bad">⚠ Sign-in expired</span>
  return <span className="chip bad" title={message}>⚠ {message || 'Unreachable'}</span>
}

export function Spinner(): ReactNode {
  return <span className="spinner" aria-hidden="true" />
}

export function EmptyState({ icon, title, hint }: { icon: string; title: string; hint?: ReactNode }): ReactNode {
  return (
    <div className="empty">
      <Icon name={icon} size={40} />
      <h3>{title}</h3>
      {hint && <p>{hint}</p>}
    </div>
  )
}

/* ---------------------------------------------------------------- modal */

export function Modal({
  title,
  onClose,
  children,
  footer,
  width = 460
}: {
  title: string
  onClose: () => void
  children: ReactNode
  footer?: ReactNode
  width?: number
}): ReactNode {
  useEffect(() => {
    const h = (e: KeyboardEvent): void => {
      if (e.key === 'Escape') onClose()
    }
    window.addEventListener('keydown', h)
    return () => window.removeEventListener('keydown', h)
  }, [onClose])

  return (
    <div className="modal-overlay" onMouseDown={(e) => e.target === e.currentTarget && onClose()}>
      <div className="modal" style={{ width }} role="dialog" aria-modal="true" aria-label={title}>
        <div className="modal-head">
          <h2>{title}</h2>
          <button className="icon-btn" onClick={onClose} aria-label="Close">
            <Icon name="x" />
          </button>
        </div>
        <div className="modal-body">{children}</div>
        {footer && <div className="modal-foot">{footer}</div>}
      </div>
    </div>
  )
}

/* ---------------------------------------------------------------- misc */

export function catDot(category: string | null): ReactNode {
  return <span className="cat-dot" style={{ background: catColorOf(category) }} aria-hidden="true" />
}

function catColorOf(category: string | null): string {
  const vars: Record<string, string> = {
    Images: 'var(--c-images)',
    Videos: 'var(--c-videos)',
    Audio: 'var(--c-audio)',
    Documents: 'var(--c-documents)',
    Spreadsheets: 'var(--c-spreadsheets)',
    Presentations: 'var(--c-presentations)',
    Archives: 'var(--c-archives)',
    Code: 'var(--c-code)'
  }
  return vars[category ?? ''] ?? 'var(--c-other)'
}
