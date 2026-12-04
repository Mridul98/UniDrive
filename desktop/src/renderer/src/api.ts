import type {
  AccountsResult,
  DisconnectResult,
  Entry,
  Job,
  LsResult,
  Me,
  Usage
} from './types'

export class ApiError extends Error {
  constructor(
    message: string,
    public status = 0
  ) {
    super(message)
  }
}

async function errorText(res: Response): Promise<string> {
  try {
    const j = (await res.json()) as { error?: string; detail?: string }
    return j.error || j.detail || `Request failed (${res.status})`
  } catch {
    return `Request failed (${res.status})`
  }
}

export function sleep(ms: number): Promise<void> {
  return new Promise((r) => setTimeout(r, ms))
}

export class Api {
  constructor(
    private baseUrl: string,
    private token: string
  ) {}

  private url(path: string): string {
    return this.baseUrl.replace(/\/+$/, '') + path
  }

  async req<T>(method: 'GET' | 'POST', path: string, body?: unknown): Promise<T> {
    const headers: Record<string, string> = { 'X-UniDrive-Token': this.token }
    if (body !== undefined) headers['Content-Type'] = 'application/json'
    const res = await fetch(this.url(path), {
      method,
      headers,
      body: body !== undefined ? JSON.stringify(body) : undefined
    })
    if (!res.ok) throw new ApiError(await errorText(res), res.status)
    return (await res.json()) as T
  }

  me(): Promise<Me> {
    return this.req<Me>('GET', '/api/me')
  }

  ls(path: string): Promise<LsResult> {
    return this.req<LsResult>('GET', '/api/ls?path=' + encodeURIComponent(path))
  }

  search(q: string): Promise<LsResult> {
    return this.req<LsResult>('GET', '/api/search?q=' + encodeURIComponent(q))
  }

  usage(): Promise<Usage> {
    return this.req<Usage>('GET', '/api/usage')
  }

  accounts(): Promise<AccountsResult> {
    return this.req<AccountsResult>('GET', '/api/accounts')
  }

  mkdir(path: string): Promise<Entry> {
    return this.req<Entry>('POST', '/api/mkdir', { path })
  }

  move(src: string, dst: string): Promise<Entry> {
    return this.req<Entry>('POST', '/api/move', { src, dst })
  }

  remove(path: string, recursive: boolean): Promise<{ deleted_files: number }> {
    return this.req('POST', '/api/delete', { path, recursive })
  }

  connectGoogle(accountId?: string): Promise<Job> {
    return this.req<Job>('POST', '/api/accounts/google', { account_id: accountId ?? null })
  }

  pause(id: string): Promise<{ ok: boolean }> {
    return this.req('POST', `/api/accounts/${id}/pause`)
  }

  resume(id: string): Promise<{ ok: boolean }> {
    return this.req('POST', `/api/accounts/${id}/resume`)
  }

  disconnect(id: string): Promise<DisconnectResult> {
    return this.req('POST', `/api/accounts/${id}/remove`)
  }

  setLocations(path: string, accountIds: string[]): Promise<Job> {
    return this.req<Job>('POST', '/api/locations', { path, account_ids: accountIds })
  }

  /** The pairing code that lets another of your computers read your files. Keep it private. */
  pairingCode(): Promise<{ code: string }> {
    return this.req<{ code: string }>('GET', '/api/pairing/code')
  }

  pairingImport(
    code: string,
    replace = false
  ): Promise<{ ok: boolean; client_installed: boolean }> {
    return this.req<{ ok: boolean; client_installed: boolean }>('POST', '/api/pairing/import', { code, replace })
  }

  keyBackup(): Promise<{ confirmed: boolean; has_files: boolean }> {
    return this.req('GET', '/api/pairing/backup')
  }

  confirmKeyBackup(): Promise<{ ok: boolean }> {
    return this.req<{ ok: boolean }>('POST', '/api/pairing/backup/confirm', {})
  }

  devices(): Promise<{
    devices: { id: string; name: string; platform: string; added_at: number; last_seen: number; this: boolean }[]
    enabled: boolean
  }> {
    return this.req('GET', '/api/devices')
  }

  passphraseStatus(): Promise<{ set: boolean; found: number }> {
    return this.req('GET', '/api/passphrase')
  }

  setPassphrase(passphrase: string): Promise<{ ok: boolean; written: number }> {
    return this.req('POST', '/api/passphrase/set', { passphrase })
  }

  unlockWithPassphrase(passphrase: string): Promise<{ ok: boolean }> {
    return this.req('POST', '/api/passphrase/unlock', { passphrase })
  }

  removePassphrase(): Promise<{ ok: boolean; removed: number }> {
    return this.req('POST', '/api/passphrase/remove', {})
  }

  /** New computer: ask your other computer to let this one in. */
  pairingJoin(): Promise<{ id: string; code: string }> {
    return this.req<{ id: string; code: string }>('POST', '/api/pairing/join', {})
  }

  pairingJoinStatus(replace = false): Promise<{ status: 'waiting' | 'approved' | 'expired' | 'none' }> {
    return this.req('GET', '/api/pairing/join/status?replace=' + (replace ? 'true' : 'false'))
  }

  pairingJoinCancel(): Promise<{ ok: boolean }> {
    return this.req<{ ok: boolean }>('POST', '/api/pairing/join/cancel', {})
  }

  /** Computers waiting to be let in (shown on a computer that already has the key). */
  pairingRequests(): Promise<{ requests: { id: string; name: string }[] }> {
    return this.req('GET', '/api/pairing/requests')
  }

  pairingApprove(id: string, code: string): Promise<{ ok: boolean }> {
    return this.req<{ ok: boolean }>('POST', '/api/pairing/approve', { id, code })
  }

  pairingDeny(id: string): Promise<{ ok: boolean }> {
    return this.req<{ ok: boolean }>('POST', '/api/pairing/deny', { id })
  }

  /** Pick up changes made from other computers (new, renamed, moved, deleted files). */
  sync(): Promise<Job> {
    return this.req<Job>('POST', '/api/sync')
  }

  job(id: string): Promise<Job> {
    return this.req<Job>('GET', `/api/jobs/${id}`)
  }

  cancelJob(id: string): Promise<Job> {
    return this.req<Job>('POST', `/api/jobs/${id}/cancel`)
  }

  async uploadClient(file: File): Promise<{ client_configured: boolean }> {
    const fd = new FormData()
    fd.append('file', file, 'client.json')
    const res = await fetch(this.url('/api/setup/client'), {
      method: 'POST',
      headers: { 'X-UniDrive-Token': this.token },
      body: fd
    })
    if (!res.ok) throw new ApiError(await errorText(res))
    return (await res.json()) as { client_configured: boolean }
  }

  upload(
    file: File,
    dir: string,
    targets: string[],
    overwrite: boolean,
    onProgress?: (loaded: number, total: number) => void,
    register?: (xhr: XMLHttpRequest) => void,
    onStored?: (stored: number, total: number) => void
  ): Promise<Entry> {
    return new Promise((resolve, reject) => {
      const xhr = new XMLHttpRequest()
      const uploadId = Array.from(crypto.getRandomValues(new Uint8Array(12)), (b) =>
        b.toString(16).padStart(2, '0')
      ).join('')
      let timer: ReturnType<typeof setInterval> | null = null
      const stopPolling = (): void => {
        if (timer) clearInterval(timer)
        timer = null
      }
      register?.(xhr)
      const fd = new FormData()
      fd.append('file', file, file.name)
      fd.append('dir', dir)
      fd.append('overwrite', overwrite ? 'true' : 'false')
      fd.append('targets', targets.join(','))
      fd.append('upload_id', uploadId)
      xhr.open('POST', this.url('/api/upload'))
      xhr.setRequestHeader('X-UniDrive-Token', this.token)
      xhr.upload.onprogress = (e) => {
        if (e.lengthComputable) onProgress?.(e.loaded, e.total)
      }
      // The bar above only covers the copy to the engine on this computer. Once that is done,
      // ask the engine how much it has actually stored on the drives.
      xhr.upload.onload = () => {
        if (!onStored || timer) return
        timer = setInterval(() => {
          fetch(this.url('/api/upload/progress?id=' + uploadId), {
            headers: { 'X-UniDrive-Token': this.token }
          })
            .then((r) => (r.ok ? r.json() : null))
            .then((p: { sent: number; total: number } | null) => {
              if (p && p.total > 0 && timer) onStored(p.sent, p.total)
            })
            .catch(() => {
              /* the next tick tries again */
            })
        }, 700)
      }
      xhr.onload = () => {
        stopPolling()
        if (xhr.status >= 200 && xhr.status < 300) {
          try {
            resolve(JSON.parse(xhr.responseText) as Entry)
          } catch {
            reject(new ApiError('Upload succeeded but the response was unreadable.'))
          }
        } else {
          void errorText(new Response(xhr.responseText, { status: xhr.status })).then((m) =>
            reject(new ApiError(m))
          )
        }
      }
      xhr.onerror = () => {
        stopPolling()
        // A network error does not always mean the engine is down: the browser also raises it when
        // the file itself can't be read (moved, deleted, a folder, locked by another program).
        // Ask the engine, so the message points at the real problem.
        fetch(this.url('/api/transfers'), { headers: { 'X-UniDrive-Token': this.token } })
          .then((r) => {
            if (r.status === 401 || r.status === 403) throw new Error('auth')
            reject(
              new ApiError(
                'The upload failed before the file reached UniDrive, but the engine is running. ' +
                  'The file may have been moved, deleted or be in use by another program, or it ' +
                  'may be a folder or a cloud-only file that is not downloaded to this computer. ' +
                  'Check that it still opens normally, then try again.'
              )
            )
          })
          .catch(() =>
            reject(
              new ApiError(
                'Lost contact with the UniDrive engine on this computer. It may have stopped or ' +
                  'restarted, or the computer went to sleep during a long upload. Restart ' +
                  'UniDrive, then try again.'
              )
            )
          )
      }
      xhr.onabort = () => {
        stopPolling()
        reject(new ApiError('Upload cancelled before it finished.'))
      }
      xhr.send(fd)
    })
  }

  async download(
    path: string,
    onProgress?: (done: number, total: number) => void
  ): Promise<{ name: string; data: ArrayBuffer }> {
    const id = Array.from(crypto.getRandomValues(new Uint8Array(12)), (b) =>
      b.toString(16).padStart(2, '0')
    ).join('')
    // The engine first gathers the file from your drives, then hands it over. While it does,
    // ask it how far along it is.
    const timer = onProgress
      ? setInterval(() => {
          fetch(this.url('/api/download/progress?id=' + id), {
            headers: { 'X-UniDrive-Token': this.token }
          })
            .then((r) => (r.ok ? r.json() : null))
            .then((p: { sent: number; total: number } | null) => {
              if (p && p.total > 0) onProgress?.(p.sent, p.total)
            })
            .catch(() => undefined)
        }, 700)
      : null
    try {
      const res = await fetch(
        this.url('/api/download?path=' + encodeURIComponent(path) + '&download_id=' + id),
        { headers: { 'X-UniDrive-Token': this.token } }
      )
      if (!res.ok) throw new ApiError(await errorText(res))
      const blob = await res.blob()
      const name = path.split('/').pop() || 'download'
      return { name, data: await blob.arrayBuffer() }
    } finally {
      if (timer) clearInterval(timer)
    }
  }
}

/** Start a job, then follow it to a terminal state, reporting messages on the way. */
export async function pollJob(
  api: Api,
  jobId: string,
  onMessage?: (m: string) => void
): Promise<Job> {
  let job = await api.job(jobId)
  while (job.status === 'running') {
    await sleep(1200)
    job = await api.job(jobId)
    if (job.status === 'running' && job.message) onMessage?.(job.message)
  }
  return job
}
