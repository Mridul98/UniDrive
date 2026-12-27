import { safeStorage } from 'electron'
import { randomBytes } from 'node:crypto'
import { existsSync, mkdirSync, readFileSync, renameSync, rmSync, writeFileSync } from 'node:fs'
import { homedir } from 'node:os'
import { join, resolve, sep } from 'node:path'

/**
 * The pools this computer has opened. Each pool has its own engine folder and its own key in
 * the OS keychain (the engine picks the entry from UNIDRIVE_POOL_ID), so switching pools is
 * just restarting the engine with another folder. The name ("alias") is only on this computer.
 *
 * A saved passphrase is encrypted with Electron safeStorage (macOS Keychain, Windows DPAPI,
 * libsecret on Linux) and never written in plain text. If safeStorage isn't available,
 * passphrases are simply not saved.
 */
export interface Pool {
  id: string
  alias: string
  home: string
  passphrase?: string // safeStorage-encrypted, base64
}

interface PoolsFile {
  active: string
  pools: Pool[]
}

export interface PoolSummary {
  id: string
  alias: string
  active: boolean
  saved: boolean
}

const DEFAULT_ID = 'default'
const ID_RE = /^[a-z0-9]{8,32}$/
const MAX_ALIAS = 60

/** The first pool's folder; older versions kept everything here. */
export function baseHome(): string {
  return process.env['UNIDRIVE_HOME'] || join(homedir(), '.unidrive')
}

function file(): string {
  return join(baseHome(), 'pools.json')
}

function cleanAlias(alias: unknown): string {
  // eslint-disable-next-line no-control-regex
  const text = String(alias ?? '').replace(/[\u0000-\u001f\u007f]/g, ' ').trim().slice(0, MAX_ALIAS)
  if (!text) throw new Error('Give the pool a name.')
  return text
}

function validId(id: unknown): string {
  const s = String(id ?? '')
  if (s !== DEFAULT_ID && !ID_RE.test(s)) throw new Error('Unknown pool.')
  return s
}

function load(): PoolsFile {
  try {
    const raw = JSON.parse(readFileSync(file(), 'utf-8')) as PoolsFile
    const pools = (raw.pools ?? []).filter(
      (p) => p && (p.id === DEFAULT_ID || ID_RE.test(p.id)) && typeof p.alias === 'string'
    )
    // Folders always come from the id, never from the file, so a tampered file can't point
    // the engine (or a "forget") somewhere else.
    for (const p of pools) p.home = homeOf(p.id)
    if (pools.length > 0) {
      const active = pools.some((p) => p.id === raw.active) ? raw.active : pools[0].id
      return { active, pools }
    }
  } catch {
    /* first run of this version, or an unreadable file: start from the default pool */
  }
  return { active: DEFAULT_ID, pools: [{ id: DEFAULT_ID, alias: 'My pool', home: baseHome() }] }
}

function save(data: PoolsFile): void {
  mkdirSync(baseHome(), { recursive: true, mode: 0o700 })
  const tmp = file() + '.tmp'
  writeFileSync(tmp, JSON.stringify(data, null, 2), { mode: 0o600 })
  renameSync(tmp, file())
}

function homeOf(id: string): string {
  return id === DEFAULT_ID ? baseHome() : join(baseHome(), 'pools', id)
}

function find(data: PoolsFile, id: unknown): Pool {
  const pid = validId(id)
  const p = data.pools.find((x) => x.id === pid)
  if (!p) throw new Error('Unknown pool.')
  return p
}

export function list(): PoolSummary[] {
  const data = load()
  return data.pools.map((p) => ({
    id: p.id,
    alias: p.alias,
    active: p.id === data.active,
    saved: !!p.passphrase
  }))
}

export function active(): Pool {
  const data = load()
  return find(data, data.active)
}

/** Environment for the engine of the active pool. */
export function engineEnv(): Record<string, string> {
  const p = active()
  const env: Record<string, string> = { UNIDRIVE_HOME: p.home }
  if (p.id !== DEFAULT_ID) env['UNIDRIVE_POOL_ID'] = p.id
  return env
}

export function setActive(id: unknown): void {
  const data = load()
  data.active = find(data, id).id
  save(data)
}

/** A new, empty pool (its folder is created by the engine). Returns its id. */
export function add(alias: unknown): string {
  const data = load()
  const id = randomBytes(8).toString('hex') // 16 lowercase hex characters
  data.pools.push({ id, alias: cleanAlias(alias), home: homeOf(id) })
  save(data)
  return id
}

export function rename(id: unknown, alias: unknown): void {
  const data = load()
  find(data, id).alias = cleanAlias(alias)
  save(data)
}

export function canRemember(): boolean {
  return safeStorage.isEncryptionAvailable()
}

/** Save (or with null, clear) the passphrase for a pool. */
export function remember(id: unknown, passphrase: unknown): void {
  const data = load()
  const p = find(data, id)
  if (passphrase === null) {
    delete p.passphrase
  } else {
    const text = String(passphrase ?? '')
    if (!text || text.length > 200) throw new Error('Invalid passphrase.')
    if (!canRemember()) throw new Error("This computer can't store the passphrase securely.")
    p.passphrase = safeStorage.encryptString(text).toString('base64')
  }
  save(data)
}

export function passphraseOf(id: unknown): string {
  const p = find(load(), id)
  if (!p.passphrase) throw new Error('No passphrase is saved for this pool.')
  return safeStorage.decryptString(Buffer.from(p.passphrase, 'base64'))
}

/**
 * Forget a pool on this computer. The engine has already removed its key and file list; this
 * drops it from the list and, for added pools, deletes its folder. Returns the new active id,
 * or null if no pool is left (the default pool is then started fresh).
 */
export function forget(id: unknown): string | null {
  const data = load()
  const p = find(data, id)
  if (p.id !== DEFAULT_ID) {
    const root = resolve(baseHome(), 'pools')
    const dir = resolve(p.home)
    if (dir.startsWith(root + sep) && existsSync(dir)) rmSync(dir, { recursive: true, force: true })
  }
  const rest = data.pools.filter((x) => x.id !== p.id)
  if (rest.length === 0) {
    save({ active: DEFAULT_ID, pools: [{ id: DEFAULT_ID, alias: 'My pool', home: baseHome() }] })
    return null
  }
  data.pools = rest
  if (data.active === p.id) data.active = rest[0].id
  save(data)
  return data.active
}
