import { spawn, execFile, type ChildProcess } from 'node:child_process'
import { createInterface } from 'node:readline'
import { app } from 'electron'
import { existsSync } from 'node:fs'
import { join, resolve } from 'node:path'
import { baseHome, engineEnv } from './pools'

export type BackendState = 'starting' | 'ready' | 'crashed' | 'stopped'

export interface BackendInfo {
  url: string
  token: string
}

type Listener = (state: BackendState, detail?: string) => void

const READY_PREFIX = 'UNIDRIVE_READY '
const STARTUP_TIMEOUT_MS = 45_000

/**
 * Owns the Python backend child process: spawn with --machine, capture the
 * ready line (url + API token), restart on unexpected exit, stop gracefully
 * via POST /api/shutdown and fall back to killing the process tree.
 */
export class BackendManager {
  private proc: ChildProcess | null = null
  private info: BackendInfo | null = null
  private state: BackendState = 'stopped'
  private detail = ''
  private listeners = new Set<Listener>()
  private restarts = 0
  private stopping = false

  onState(listener: Listener): () => void {
    this.listeners.add(listener)
    return () => this.listeners.delete(listener)
  }

  /** How many uploads/downloads the engine is running right now (0 if it can't be asked). */
  async activeTransfers(): Promise<number> {
    const info = this.info
    if (!info) return 0
    try {
      const res = await fetch(`${info.url}api/transfers`, {
        headers: { 'X-UniDrive-Token': info.token },
        signal: AbortSignal.timeout(1500)
      })
      const j = (await res.json()) as { active?: number }
      return typeof j.active === 'number' ? j.active : 0
    } catch {
      return 0
    }
  }

  /** POST to the running engine; throws with its message on failure. */
  async post(path: string): Promise<void> {
    const info = this.info
    if (!info) throw new Error('The engine is not running.')
    const res = await fetch(`${info.url}${path}`, {
      method: 'POST',
      headers: { 'X-UniDrive-Token': info.token },
      signal: AbortSignal.timeout(30000)
    })
    if (!res.ok) {
      let msg = `The engine refused (${res.status}).`
      try {
        const j = (await res.json()) as { error?: string; detail?: string }
        msg = j.error || j.detail || msg
      } catch {
        /* keep the generic message */
      }
      throw new Error(msg)
    }
  }

  getInfo(): BackendInfo | null {
    return this.info
  }

  getState(): { state: BackendState; detail: string } {
    return { state: this.state, detail: this.detail }
  }

  private emit(state: BackendState, detail = ''): void {
    this.state = state
    this.detail = detail
    for (const l of this.listeners) l(state, detail)
  }

  private resolveCommand(): { cmd: string; args: string[] } {
    const exe = process.platform === 'win32' ? 'unidrive-server.exe' : 'unidrive-server'
    const bundled = join(process.resourcesPath ?? '', 'unidrive-server', exe)
    if (existsSync(bundled)) return { cmd: bundled, args: [] }
    const repoRoot = resolve(app.getAppPath(), '..')
    const venvPy = join(repoRoot, '.venv', 'Scripts', 'python.exe')
    if (existsSync(venvPy)) return { cmd: venvPy, args: ['-m', 'unidrive.cli'] }
    const venvUnix = join(repoRoot, '.venv', 'bin', 'python')
    if (existsSync(venvUnix)) return { cmd: venvUnix, args: ['-m', 'unidrive.cli'] }
    return { cmd: 'uv', args: ['run', 'unidrive'] }
  }

  /**
   * Point the engine at the Google sign-in client: one added on this computer (kept in the
   * first pool's folder, so every pool here uses it), else the one shipped with the app.
   */
  private clientEnv(): Record<string, string> {
    const candidates = [
      join(baseHome(), 'client_secret.json'),
      join(process.resourcesPath ?? '', 'client_secret.json'),
      join(app.getAppPath(), 'resources', 'client_secret.json')
    ]
    const found = candidates.find((p) => existsSync(p))
    return found ? { UNIDRIVE_DEFAULT_CLIENT_FILE: found } : {}
  }

  private corsOrigin(): string {
    return process.env['ELECTRON_RENDERER_URL'] || 'app://unidrive'
  }

  async start(): Promise<void> {
    if (this.state === 'starting' || this.state === 'ready') return
    this.stopping = false
    this.emit('starting')

    const { cmd, args } = this.resolveCommand()
    let proc: ChildProcess
    try {
      proc = spawn(
        cmd,
        [...args, 'serve', '--machine', '--port', '0', '--cors-origin', this.corsOrigin()],
        {
          // Inside the packaged app, getAppPath() is app.asar (a file, not a folder), which makes
          // spawn fail with ENOENT; run from the user's home folder instead.
          cwd: app.isPackaged ? app.getPath('home') : app.getAppPath(),
          env: { ...process.env, ...this.clientEnv(), ...engineEnv(), PYTHONIOENCODING: 'utf-8', PYTHONUNBUFFERED: '1' },
          windowsHide: true,
          stdio: ['ignore', 'pipe', 'pipe']
        }
      )
    } catch (err) {
      this.emit('crashed', `Could not start the UniDrive engine: ${String(err)}`)
      return
    }
    this.proc = proc
    // A missing or unrunnable engine reports here, not through the try/catch above.
    proc.on('error', (err) => {
      if (this.proc === proc) this.proc = null
      this.emit('crashed', `Could not start the UniDrive engine (${cmd}): ${err.message}`)
    })

    let readyLine: string | null = null
    const tail: string[] = []
    const stdout = createInterface({ input: proc.stdout! })
    stdout.on('line', (line) => {
      if (line.startsWith(READY_PREFIX)) readyLine = line.slice(READY_PREFIX.length)
      else {
        console.log('[backend]', line)
        tail.push(line)
        if (tail.length > 20) tail.shift()
      }
    })
    proc.stderr?.on('data', (d) => {
      const s = String(d)
      console.error('[backend:err]', s)
      tail.push(s.trim())
      if (tail.length > 20) tail.shift()
    })

    proc.on('exit', (code) => {
      this.proc = null
      if (this.stopping) {
        this.info = null
        this.emit('stopped')
        return
      }
      this.info = null
      if (this.restarts < 2) {
        this.restarts += 1
        this.emit('starting', 'The engine stopped unexpectedly; restarting…')
        setTimeout(() => void this.start(), 400 * this.restarts)
      } else {
        this.emit('crashed', `The UniDrive engine stopped (exit ${code}).\n${tail.slice(-6).join('\n')}`)
      }
    })

    const deadline = Date.now() + STARTUP_TIMEOUT_MS
    while (!readyLine && proc.exitCode === null && Date.now() < deadline) {
      await new Promise((r) => setTimeout(r, 80))
    }
    if (!readyLine) {
      if (proc.exitCode === null) this.killTree(proc)
      return // the exit handler reports the failure
    }
    try {
      this.info = JSON.parse(readyLine) as BackendInfo
    } catch {
      this.killTree(proc)
      this.emit('crashed', 'The engine sent an unreadable startup message.')
      return
    }
    this.restarts = 0
    this.emit('ready')
  }

  /** Stop the engine and start it again for the (newly) active pool. */
  async restartForPool(): Promise<void> {
    await this.stop()
    this.restarts = 0
    await this.start()
  }

  async stop(): Promise<void> {
    this.stopping = true
    const proc = this.proc
    const info = this.info
    if (!proc || proc.exitCode !== null) {
      this.info = null
      this.emit('stopped')
      return
    }
    if (info) {
      try {
        await fetch(`${info.url}api/shutdown`, {
          method: 'POST',
          headers: { 'X-UniDrive-Token': info.token },
          signal: AbortSignal.timeout(3000)
        })
      } catch {
        /* not up or already gone: fall through to kill */
      }
      const exited = await new Promise<boolean>((res) => {
        // Running transfers stop and remove their partial uploads first, which takes a moment.
        const t = setTimeout(() => res(false), 15000)
        proc.once('exit', () => {
          clearTimeout(t)
          res(true)
        })
      })
      if (exited) return // exit handler emits 'stopped'
    }
    this.killTree(proc)
  }

  private killTree(proc: ChildProcess): void {
    if (proc.pid == null) return
    if (process.platform === 'win32') {
      execFile('taskkill', ['/pid', String(proc.pid), '/T', '/F'], () => undefined)
    } else {
      proc.kill('SIGTERM')
    }
  }
}
