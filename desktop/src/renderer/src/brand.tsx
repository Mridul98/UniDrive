import type { ReactNode } from 'react'

/*
 * The UniDrive mark: a U cut into three pieces with a key dot in its bowl. Each piece stands for
 * an account, the gaps say no account holds a whole file, and the dot is your key. These are
 * the exact outlines used by the Android app and the design boards (100 x 100 box).
 */
const LEFT = 'M19 56 V18 A9 9 0 0 1 37 18 V56 A13 13 0 0 0 39.21 63.25 L26.38 76.08 A31 31 0 0 1 19 56 Z'
const BOTTOM = 'M29.92 79.62 A31 31 0 0 0 70.08 79.62 L57.25 66.79 A13 13 0 0 1 42.75 66.79 Z'
const RIGHT = 'M81 56 V18 A9 9 0 0 0 63 18 V56 A13 13 0 0 1 60.79 63.25 L73.62 76.08 A31 31 0 0 0 81 56 Z'

/** Piece colours: on ink (dark backgrounds) and on light backgrounds. */
export const ON_INK = ['#6B8BFF', '#2DD4BF', '#B79CFF'] as const
export const ON_LIGHT = ['#2F5BEA', '#0D9488', '#7C3AED'] as const
export const INK = '#0E1525'

/**
 * seal: pieces arrive and the key locks them (opening, splash). split: pieces leave for the
 * accounts (upload). gather: pieces come back and the key opens them (download). work: the
 * pieces glow in turn (busy). Reduced motion shows the still mark (see styles.css).
 */
export type MarkMotion = 'seal' | 'split' | 'gather' | 'work'

export function Mark({
  size = 24,
  colors,
  dot,
  motion,
  label,
  className
}: {
  size?: number
  /** Defaults follow the theme through CSS variables. */
  colors?: readonly [string, string, string] | readonly string[]
  dot?: string | null
  motion?: MarkMotion
  /** Spoken name; without one the mark is decoration and hidden from screen readers. */
  label?: string
  className?: string
}): ReactNode {
  const [l, b, r] = colors ?? ['var(--m1)', 'var(--m2)', 'var(--m3)']
  const cls = ['mark', motion ? `m-${motion}` : '', className ?? ''].filter(Boolean).join(' ')
  return (
    <svg
      className={cls}
      width={size}
      height={size}
      viewBox="0 0 100 100"
      {...(label ? { role: 'img', 'aria-label': label } : { 'aria-hidden': true })}
    >
      <path className="pc pL" d={LEFT} fill={l} />
      <path className="pc pB" d={BOTTOM} fill={b} />
      <path className="pc pR" d={RIGHT} fill={r} />
      {dot !== null && <circle className="kd" cx="50" cy="56" r="7" fill={dot ?? 'var(--m-dot)'} />}
    </svg>
  )
}

/** The app icon: the mark on an ink tile (the same tile as the Android launcher and Mac icon). */
export function AppIcon({ size = 32, label }: { size?: number; label?: string }): ReactNode {
  return (
    <svg
      className="app-icon"
      width={size}
      height={size}
      viewBox="0 0 100 100"
      {...(label ? { role: 'img', 'aria-label': label } : { 'aria-hidden': true })}
    >
      <rect width="100" height="100" rx="24" fill={INK} />
      <g transform="translate(13 13) scale(.74)">
        <path d={LEFT} fill={ON_INK[0]} />
        <path d={BOTTOM} fill={ON_INK[1]} />
        <path d={RIGHT} fill={ON_INK[2]} />
        <circle cx="50" cy="56" r="7" fill="#FFFFFF" />
      </g>
    </svg>
  )
}

/** A small busy mark, used wherever a spinner would be. */
export function Working({ size = 16, label }: { size?: number; label?: string }): ReactNode {
  return <Mark size={size} motion="work" label={label} className="working" />
}

/** Account colours, in the order accounts appear (Account 1, 2, 3, ...). Set in styles.css. */
export function acctColor(index: number): string {
  const n = ((index % 8) + 8) % 8
  return `var(--a${n + 1})`
}

/** A small square in an account's colour. */
export function AcctDot({ index, size = 10 }: { index: number; size?: number }): ReactNode {
  return (
    <span
      className="acct-dot"
      style={{ width: size, height: size, background: acctColor(index) }}
      aria-hidden="true"
    />
  )
}
