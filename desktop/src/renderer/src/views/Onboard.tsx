import { useCallback, useEffect, useState, type ReactNode } from 'react'
import { pollJob } from '../api'
import { Mark } from '../brand'
import { useStore } from '../store'
import { Icon, Spinner } from '../ui'

export interface PoolState {
  accounts: number
  passphrase_set: boolean
  slots_found: number
  has_files: boolean
}

interface PoolSummary {
  id: string
  alias: string
  active: boolean
  saved: boolean
}

const COMMON = ['password', 'qwerty', 'letmein', '123456', 'unidrive', 'iloveyou']

/** Same rules as the engine (keyslot.check_passphrase), plus a rough strength for the meter. */
export function strength(p: string): { score: 0 | 1 | 2 | 3 | 4; text: string } {
  const t = p.normalize('NFKC').trim()
  if (!t) return { score: 0, text: 'At least 14 characters. Four or five unrelated words work well.' }
  if (t.length < 14 || new Set(t.toLowerCase()).size < 6) return { score: 1, text: 'Too short or too repetitive' }
  if (/^\d+$/.test(t) || COMMON.some((w) => t.toLowerCase().includes(w))) return { score: 1, text: 'Too easy to guess' }
  if (t.length < 18) return { score: 2, text: 'OK' }
  if (t.length < 24) return { score: 3, text: 'Strong' }
  return { score: 4, text: 'Very strong' }
}

export function StrengthMeter({ value }: { value: string }): ReactNode {
  const s = strength(value)
  return (
    <>
      <div className={`strength s${s.score}`} aria-hidden>
        <span />
        <span />
        <span />
        <span />
      </div>
      <div className="strength-text">{s.text}</div>
    </>
  )
}

/** Fills a passphrase field from one saved on this computer (Touch ID or a confirmation first). */
function SavedPicker({ pools, onPick }: { pools: PoolSummary[]; onPick: (p: string) => void }): ReactNode {
  const { toast } = useStore()
  const saved = pools.filter((p) => p.saved && !p.active)
  if (saved.length === 0) return null
  return (
    <div className="saved-chips">
      <span>Use a saved passphrase:</span>
      {saved.map((p) => (
        <button
          key={p.id}
          type="button"
          className="saved-chip"
          onClick={async () => {
            try {
              const value = await window.ud.pools.passphrase(p.id)
              if (value) onPick(value)
            } catch (e) {
              toast(e instanceof Error ? e.message : 'Could not read the saved passphrase.', true)
            }
          }}
        >
          <Icon name="key" size={12} /> {p.alias}
        </button>
      ))}
    </div>
  )
}

/**
 * Shown instead of the app while the open pool has no Google account yet (first run, or a pool
 * being added), or has one but no passphrase. A passphrase is the only way to open a pool on
 * another device, so this step can't be skipped.
 */
export function Onboard({ state, onDone }: { state: PoolState; onDone: () => void }): ReactNode {
  const { api, toast, refreshUsage, go } = useStore()
  const [pools, setPools] = useState<PoolSummary[]>([])
  const [canRemember, setCanRemember] = useState(false)
  const [email, setEmail] = useState('')
  const [busy, setBusy] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [one, setOne] = useState('')
  const [two, setTwo] = useState('')
  const [alias, setAlias] = useState('')
  const [remember, setRemember] = useState(true)
  const [makeNew, setMakeNew] = useState(false)

  const active = pools.find((p) => p.active)
  const adding = pools.length > 1 && state.accounts === 0
  const existing = state.accounts > 0 && (state.has_files || state.slots_found === 0)
  const mode: 'signin' | 'unlock' | 'create' =
    state.accounts === 0 ? 'signin' : state.slots_found > 0 && !state.has_files && !makeNew ? 'unlock' : 'create'

  const loadPools = useCallback(async () => {
    const r = await window.ud.pools.list()
    setPools(r.pools)
    setCanRemember(r.canRemember)
    if (!r.canRemember) setRemember(false)
    const a = r.pools.find((p) => p.active)
    if (a && a.alias !== 'New pool' && a.alias !== 'My pool') setAlias((v) => v || a.alias)
  }, [])

  useEffect(() => {
    void loadPools()
  }, [loadPools])

  useEffect(() => {
    if (!api || state.accounts === 0) return
    void api
      .accounts()
      .then((r) => {
        const first = r.accounts[0]?.label ?? ''
        setEmail(first)
        setAlias((v) => v || first)
      })
      .catch(() => undefined)
  }, [api, state.accounts])

  const signIn = async (): Promise<void> => {
    if (!api) return
    setError(null)
    setBusy('A Google sign-in tab has opened. Choose the account and approve access…')
    try {
      const job = await api.connectGoogle()
      const done = await pollJob(api, job.id, (m) => setBusy(m))
      if (done.status === 'done') {
        onDone()
      } else {
        setError(done.message || (done.status === 'cancelled' ? 'Sign-in was cancelled.' : 'Sign-in failed.'))
      }
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Sign-in failed.')
    } finally {
      setBusy(null)
    }
  }

  /** After the pool opens: keep the name, and the passphrase if asked to. */
  const finish = async (passphrase: string): Promise<void> => {
    if (!active) return
    const name = alias.trim() || email || 'My pool'
    await window.ud.pools.rename(active.id, name)
    await window.ud.pools.remember(active.id, remember && canRemember ? passphrase : null)
  }

  const unlock = async (): Promise<void> => {
    if (!api || !one) return
    setError(null)
    setBusy('Unlocking with your passphrase…')
    try {
      await api.unlockWithPassphrase(one)
      await finish(one)
      setBusy('Fetching your files…')
      await api.sync().catch(() => undefined)
      toast('Your pool is open.')
      void refreshUsage()
      go('files')
      onDone()
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Could not unlock.')
    } finally {
      setBusy(null)
    }
  }

  const create = async (): Promise<void> => {
    if (!api) return
    if (one !== two) {
      setError('The two passphrases are different.')
      return
    }
    if (strength(one).score < 2) {
      setError(strength(one).text + '. Use at least 14 characters; four or five unrelated words work well.')
      return
    }
    setError(null)
    setBusy('Saving your passphrase on your Google accounts…')
    try {
      await api.setPassphrase(one)
      await finish(one)
      toast('Passphrase set. Use it with Google sign-in to open this pool on another device.')
      void refreshUsage()
      onDone()
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Could not save the passphrase.')
    } finally {
      setBusy(null)
    }
  }

  const back = async (): Promise<void> => {
    const prev = pools.find((p) => !p.active)
    if (!active || !prev) return
    setBusy('Going back…')
    try {
      await window.ud.pools.discard(active.id, prev.id)
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Could not go back.')
      setBusy(null)
    }
  }

  // Signed in but not open yet: offer a way out. Never on "Set a passphrase for your pool"
  // (files here depend on this computer's key; the engine refuses then as well).
  const unfinished = state.accounts > 0 && !state.has_files && !state.passphrase_set
  const prevPool = pools.find((p) => !p.active)

  const startOver = async (): Promise<void> => {
    setBusy('Signing out…')
    setError(null)
    try {
      await window.ud.pools.startOver()
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Could not sign out.')
      setBusy(null)
    }
  }

  const ways = unfinished && (
    <div className="onboard-ways">
      <button className="link" disabled={!!busy} onClick={() => void startOver()}>
        Use a different Google account
      </button>
      {prevPool && (
        <button className="link" disabled={!!busy} onClick={() => void back()}>
          Cancel and go back to {prevPool.alias}
        </button>
      )}
    </div>
  )

  const nameAndRemember = (
    <>
      <label className="field">
        Name for this pool
        <input
          className="text-input"
          maxLength={60}
          placeholder={email || 'e.g. Family photos'}
          value={alias}
          onChange={(e) => setAlias(e.target.value)}
        />
      </label>
      <label className="check-row">
        <input
          type="checkbox"
          role="switch"
          className="switch"
          checked={remember}
          disabled={!canRemember}
          onChange={(e) => setRemember(e.target.checked)}
        />
        <span>
          <b>Remember the passphrase on this computer</b>
          <br />
          {canRemember
            ? 'Kept locked in this computer\u2019s keychain, so you can look it up later.'
            : 'This computer has no secure place to keep it, so it isn\u2019t saved.'}
        </span>
      </label>
    </>
  )

  const problem = error && (
    <div className="view-error" role="alert">
      <Icon name="warning" size={18} /> {error}
    </div>
  )

  return (
    <div className="onboard">
      <div className="onboard-card">
        {mode === 'signin' && (
          <>
            <div className="onboard-head">
              <Mark size={84} motion={busy ? 'work' : 'seal'} label="UniDrive" />
              <h2>{adding ? 'Add another pool' : 'Welcome to UniDrive'}</h2>
              <p>
                Sign in with any Google account in the pool you want to open. If it has no pool yet,
                you&rsquo;ll start one.
              </p>
            </div>
            {problem}
            <button className="btn primary wide" disabled={!!busy || !api} onClick={() => void signIn()}>
              {busy ? <Spinner /> : <Icon name="people" size={16} />} {busy ? 'Waiting for Google…' : 'Sign in with Google'}
            </button>
            {busy && <p>{busy}</p>}
            {adding && (
              <button className="link" disabled={!!busy} onClick={() => void back()}>
                Cancel and go back to {pools.find((p) => !p.active)?.alias}
              </button>
            )}
          </>
        )}

        {mode === 'unlock' && (
          <>
            <div className="onboard-head">
              <Mark size={64} motion={busy ? 'gather' : undefined} />
              <h2>Enter your passphrase</h2>
              <p>
                {email ? <b>{email}</b> : 'This account'} is part of a pool. Its passphrase opens it
                here. If the account has several pools, the passphrase picks which one.
              </p>
            </div>
            <label className="field">
              Passphrase
              <input
                className="text-input pair-input"
                type="password"
                autoComplete="off"
                spellCheck={false}
                autoFocus
                maxLength={200}
                value={one}
                onChange={(e) => setOne(e.target.value)}
                onKeyDown={(e) => e.key === 'Enter' && void unlock()}
              />
            </label>
            <SavedPicker pools={pools} onPick={setOne} />
            {nameAndRemember}
            {problem}
            <button className="btn primary wide" disabled={!!busy || !one} onClick={() => void unlock()}>
              {busy ? <Spinner /> : null} {busy ?? 'Open pool'}
            </button>
            <button className="link" disabled={!!busy} onClick={() => { setMakeNew(true); setError(null); setOne('') }}>
              Start a new pool on this account instead
            </button>
            {ways}
          </>
        )}

        {mode === 'create' && (
          <>
            <div className="onboard-head">
              <Mark size={64} motion={busy ? 'work' : undefined} />
              <h2>{existing && state.has_files ? 'Set a passphrase for your pool' : 'Choose a passphrase'}</h2>
              <p>
                {existing && state.has_files
                  ? 'Pairing codes are gone: a passphrase is now the only way to open your files on another computer or phone. Set one to keep going.'
                  : 'On another computer or phone you\u2019ll sign in to Google and type this passphrase to open your pool.'}
              </p>
            </div>
            <label className="field">
              Passphrase
              <input
                className="text-input pair-input"
                type="password"
                autoComplete="new-password"
                spellCheck={false}
                autoFocus
                maxLength={200}
                value={one}
                onChange={(e) => setOne(e.target.value)}
              />
            </label>
            <StrengthMeter value={one} />
            <label className="field">
              Type it again
              <input
                className="text-input pair-input"
                type="password"
                autoComplete="new-password"
                spellCheck={false}
                maxLength={200}
                value={two}
                onChange={(e) => setTwo(e.target.value)}
                onKeyDown={(e) => e.key === 'Enter' && void create()}
              />
            </label>
            {nameAndRemember}
            {problem}
            <button className="btn primary wide" disabled={!!busy || !one || !two} onClick={() => void create()}>
              {busy ? <Spinner /> : null} {busy ?? 'Set passphrase'}
            </button>
            <p className="pop-note">
              Nobody can reset or recover it, not even UniDrive. If you forget it and lose every
              device that has this pool open, the files can&rsquo;t be opened. Don&rsquo;t reuse a
              passphrase from elsewhere.
            </p>
            {makeNew && (
              <button className="link" disabled={!!busy} onClick={() => { setMakeNew(false); setError(null) }}>
                Open the existing pool instead
              </button>
            )}
            {ways}
          </>
        )}
      </div>
    </div>
  )
}
