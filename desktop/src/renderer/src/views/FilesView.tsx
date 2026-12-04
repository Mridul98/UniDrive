import {
  useCallback,
  useEffect,
  useRef,
  useState,
  type DragEvent as ReactDragEvent,
  type ReactNode
} from 'react'
import { Api, ApiError, pollJob } from '../api'
import { useStore, type UploadItem } from '../store'
import type { DriveInfo, Entry } from '../types'
import { fmtBytes, fmtDate, joinPath, parentOf, sortEntries } from '../util'
import { EmptyState, Icon, Logo, Modal, Spinner, catDot } from '../ui'

type ModalState =
  | null
  | { kind: 'mkdir' }
  | { kind: 'rename'; entry: Entry }
  | { kind: 'move'; entry: Entry }
  | { kind: 'delete'; entry: Entry }
  | { kind: 'locations'; entry: Entry }

let uploadSeq = 1

export function FilesView(): ReactNode {
  const store = useStore()
  const { api, toast, setJob, refreshUsage, filesTarget, bindMenuAction, setUploads } = store
  const [cwd, setCwd] = useState('/')
  const [entries, setEntries] = useState<Entry[]>([])
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<string | null>(null)
  const [selected, setSelected] = useState<string | null>(null)
  const [accounts, setAccounts] = useState<DriveInfo[]>([])
  const [targets, setTargets] = useState<string[]>([])
  const [showTargets, setShowTargets] = useState(false)
  const [dragging, setDragging] = useState(false)
  const [modal, setModal] = useState<ModalState>(null)
  const inputRef = useRef<HTMLInputElement>(null)
  const dragDepth = useRef(0)

  const reload = useCallback(
    async (path: string) => {
      if (!api) return
      setLoading(true)
      setError(null)
      try {
        const r = await api.ls(path)
        setEntries(sortEntries(r.entries))
        setSelected(null)
      } catch (e) {
        setError(e instanceof Error ? e.message : String(e))
      } finally {
        setLoading(false)
      }
    },
    [api]
  )

  useEffect(() => {
    void reload(cwd)
  }, [cwd, reload])

  useEffect(() => {
    if (!api) return
    void api.accounts().then((r) => setAccounts(r.accounts)).catch(() => undefined)
  }, [api])

  /* Pick up changes other computers made: the engine syncs in the background, so quietly
     redraw the list now and then (no spinner, no lost selection) and when the window
     regains focus. */
  useEffect(() => {
    if (!api) return
    const quiet = async (): Promise<void> => {
      if (document.hidden || modal) return
      try {
        const r = await api.ls(cwd)
        const next = sortEntries(r.entries)
        setEntries((cur) => (JSON.stringify(cur) === JSON.stringify(next) ? cur : next))
        void refreshUsage()
      } catch {
        /* the next manual refresh reports problems */
      }
    }
    const timer = window.setInterval(() => void quiet(), 20000)
    window.addEventListener('focus', quiet)
    return () => {
      window.clearInterval(timer)
      window.removeEventListener('focus', quiet)
    }
  }, [api, cwd, modal, refreshUsage])

  useEffect(() => {
    if (filesTarget) setCwd(filesTarget.path)
  }, [filesTarget])

  /* ------------------------------------------------------------ uploads */

  const uploadFiles = useCallback(
    async (files: File[]) => {
      if (!api || files.length === 0) return
      for (const f of files) {
        const id = uploadSeq++
        setUploads((u) => [...u, { id, name: f.name, loaded: 0, total: f.size }])
        const patch = (p: Partial<UploadItem>): void =>
          setUploads((u) => u.map((x) => (x.id === id ? { ...x, ...p } : x)))
        const explain = (e: unknown): string => {
          const msg = e instanceof Error ? e.message : String(e)
          return `Couldn't upload "${f.name}" (${fmtBytes(f.size)}) to ${cwd}: ${msg}`
        }
        const onStored = (stored: number, storedTotal: number): void => patch({ stored, storedTotal })
        try {
          await api.upload(f, cwd, targets, false, (loaded, total) => patch({ loaded, total }), undefined, onStored)
          patch({ done: true })
        } catch (e) {
          const msg = e instanceof Error ? e.message : String(e)
          if (e instanceof ApiError && /already exists/i.test(msg)) {
            if (window.confirm(`"${f.name}" already exists here. Replace it?`)) {
              try {
                await api.upload(f, cwd, targets, true, (loaded, total) => patch({ loaded, total }), undefined, onStored)
                patch({ done: true })
              } catch (e2) {
                patch({ error: explain(e2), done: true })
              }
            } else {
              patch({ error: 'Skipped (already exists)', done: true })
            }
          } else {
            patch({ error: explain(e), done: true })
          }
        }
      }
      setTimeout(() => {
        setUploads((u) => (u.every((x) => x.done) ? [] : u))
      }, 2500)
      void reload(cwd)
      void refreshUsage()
    },
    [api, cwd, targets, reload, refreshUsage, setUploads]
  )

  /** Refresh = pick up other computers' changes from the drives, then reload the list. */
  const syncNow = useCallback(async () => {
    if (!api) return
    setJob({ text: 'Checking your drives for changes from other computers…', jobId: null })
    try {
      const job = await api.sync()
      const done = await pollJob(api, job.id, (m) => setJob({ text: m, jobId: null }))
      if (done.status !== 'done') toast(done.message || 'Could not check for changes.', true)
      else {
        const r = done.result as { unreadable?: number; unreachable?: string[] } | null
        if (r?.unreadable)
          toast(
            `${r.unreadable} stored piece(s) can't be read with this computer's key. ` +
              'Run "unidrive key import" with the key from the other computer.',
            true
          )
        else if (r?.unreachable?.length)
          toast(`Couldn't read: ${r.unreachable.join(', ')}. Their files were left as they were.`, true)
      }
    } catch (e) {
      toast(e instanceof Error ? e.message : 'Could not check for changes.', true)
    } finally {
      setJob(null)
      void reload(cwd)
      void refreshUsage()
    }
  }, [api, cwd, reload, refreshUsage, setJob, toast])

  /* ----------------------------------------------------------- download */

  const download = useCallback(
    async (entry: Entry) => {
      if (!api) return
      toast(`Downloading "${entry.name}"…`)
      try {
        const { name, data } = await api.download(entry.path)
        const saved = await window.ud.saveFile(name, data)
        toast(saved ? `Saved ${name}` : 'Download cancelled')
      } catch (e) {
        toast(e instanceof Error ? e.message : 'Download failed', true)
      }
    },
    [api, toast]
  )

  const open = useCallback(
    (entry: Entry) => {
      if (entry.is_dir) setCwd(entry.path)
      else void download(entry)
    },
    [download]
  )

  /* ------------------------------------------------------ context menus */

  const rowMenu = useCallback(
    async (entry: Entry) => {
      const items = [
        { id: 'open', label: entry.is_dir ? 'Open' : 'Download' },
        { id: 'rename', label: 'Rename…' },
        { id: 'move', label: 'Move to…' },
        ...(entry.is_dir ? [] : [{ id: 'locations', label: 'Save to… (copies)' }]),
        { id: 'sep', type: 'separator' as const },
        { id: 'delete', label: 'Delete' }
      ]
      const clicked = await window.ud.contextMenu(items)
      if (clicked === 'open') open(entry)
      else if (clicked === 'rename') setModal({ kind: 'rename', entry })
      else if (clicked === 'move') setModal({ kind: 'move', entry })
      else if (clicked === 'locations') setModal({ kind: 'locations', entry })
      else if (clicked === 'delete') setModal({ kind: 'delete', entry })
    },
    [open]
  )

  const blankMenu = useCallback(async () => {
    const clicked = await window.ud.contextMenu([
      { id: 'upload', label: 'Upload…' },
      { id: 'mkdir', label: 'New folder…' },
      { id: 'sep', type: 'separator' },
      { id: 'refresh', label: 'Refresh' }
    ])
    if (clicked === 'upload') inputRef.current?.click()
    else if (clicked === 'mkdir') setModal({ kind: 'mkdir' })
    else if (clicked === 'refresh') void reload(cwd)
  }, [reload, cwd])

  /* --------------------------------------------------------- menu binds */

  useEffect(() => {
    const offs = [
      bindMenuAction('files:upload', () => inputRef.current?.click()),
      bindMenuAction('files:new-folder', () => setModal({ kind: 'mkdir' })),
      bindMenuAction('files:refresh', () => void syncNow())
    ]
    return () => offs.forEach((f) => f())
  }, [bindMenuAction, syncNow])

  /* ------------------------------------------------------------ keyboard */

  useEffect(() => {
    const h = (e: KeyboardEvent): void => {
      if (modal) return
      const target = e.target as HTMLElement
      if (target.tagName === 'INPUT' || target.tagName === 'TEXTAREA') return
      const sel = entries.find((x) => x.path === selected)
      if (e.key === 'F5') {
        e.preventDefault()
        void syncNow()
      } else if (sel && e.key === 'Enter') {
        e.preventDefault()
        open(sel)
      } else if (sel && e.key === 'F2') {
        e.preventDefault()
        setModal({ kind: 'rename', entry: sel })
      } else if (sel && e.key === 'Delete') {
        e.preventDefault()
        setModal({ kind: 'delete', entry: sel })
      } else if (e.key === 'Backspace') {
        e.preventDefault()
        if (cwd !== '/') setCwd(parentOf(cwd))
      }
    }
    window.addEventListener('keydown', h)
    return () => window.removeEventListener('keydown', h)
  }, [entries, selected, cwd, modal, open, syncNow])

  /* ---------------------------------------------------------------- dnd */

  const onDragEnter = (e: ReactDragEvent): void => {
    if (!e.dataTransfer.types.includes('Files')) return
    dragDepth.current++
    setDragging(true)
  }
  const onDragLeave = (): void => {
    dragDepth.current--
    if (dragDepth.current <= 0) setDragging(false)
  }
  const onDrop = (e: ReactDragEvent): void => {
    e.preventDefault()
    dragDepth.current = 0
    setDragging(false)
    void uploadFiles(Array.from(e.dataTransfer.files))
  }

  /* -------------------------------------------------------------- render */

  const crumbs = cwd === '/' ? [''] : cwd.split('/')
  const enabledAccounts = accounts.filter((a) => a.enabled && a.status === 'ok')

  return (
    <div
      className="view files-view"
      onDragEnter={onDragEnter}
      onDragOver={(e) => e.preventDefault()}
      onDragLeave={onDragLeave}
      onDrop={onDrop}
    >
      <input
        ref={inputRef}
        type="file"
        multiple
        hidden
        onChange={(e) => {
          const files = Array.from(e.target.files ?? [])
          e.target.value = ''
          void uploadFiles(files)
        }}
      />

      <div className="toolbar">
        <nav className="breadcrumbs" aria-label="Path">
          {crumbs.map((c, i) => {
            const path = i === 0 ? '/' : '/' + crumbs.slice(1, i + 1).filter(Boolean).join('/')
            const label = i === 0 ? 'My drive' : c
            return (
              <span key={i}>
                {i > 0 && <span className="crumb-sep">›</span>}
                <button
                  className={`crumb${i === crumbs.length - 1 ? ' current' : ''}`}
                  onClick={() => setCwd(path)}
                >
                  {label}
                </button>
              </span>
            )
          })}
        </nav>
        <div className="toolbar-actions">
          <div className="save-to">
            <button
              className="btn"
              onClick={() => setShowTargets((v) => !v)}
              title="Choose which accounts new uploads go to"
            >
              <Icon name="layers" size={14} />
              {targets.length === 0 ? 'Save to: Auto' : `Save to: ${targets.length}`}
            </button>
            {showTargets && (
              <div className="popover" onMouseLeave={() => setShowTargets(false)}>
                <label className="pop-row">
                  <input type="checkbox" checked={targets.length === 0} onChange={() => setTargets([])} />
                  <span>Automatic (most free space)</span>
                </label>
                <div className="pop-sep" />
                {enabledAccounts.length === 0 && <div className="pop-empty">No connected accounts</div>}
                {enabledAccounts.map((a) => (
                  <label className="pop-row" key={a.id}>
                    <input
                      type="checkbox"
                      checked={targets.includes(a.id)}
                      onChange={(e) =>
                        setTargets((t) => (e.target.checked ? [...t, a.id] : t.filter((x) => x !== a.id)))
                      }
                    />
                    <span>{a.label}</span>
                  </label>
                ))}
                {targets.length > 1 && <p className="pop-note">A full copy is kept on each ticked account.</p>}
              </div>
            )}
          </div>
          <button className="btn" onClick={() => setModal({ kind: 'mkdir' })}>
            <Icon name="plus" size={14} /> New folder
          </button>
          <button className="btn" onClick={() => void syncNow()} title="Refresh and check for changes from other computers (F5)">
            <Icon name="refresh" size={14} />
          </button>
          <button className="btn primary" onClick={() => inputRef.current?.click()}>
            <Icon name="upload" size={14} /> Upload
          </button>
        </div>
      </div>

      {error ? (
        <div className="view-error">
          <Icon name="warning" size={18} /> {error}
        </div>
      ) : loading ? (
        <div className="view-loading">
          <Spinner /> Loading…
        </div>
      ) : entries.length === 0 ? (
        <EmptyState
          icon="files"
          title="This folder is empty"
          hint={
            <>
              Drop files anywhere in this window, or press <b>Upload</b>.
            </>
          }
        />
      ) : (
        <table
          className="file-table"
          onContextMenu={(e) => {
            e.preventDefault()
            void blankMenu()
          }}
        >
          <thead>
            <tr>
              <th className="col-name">Name</th>
              <th className="col-size">Size</th>
              <th className="col-mod">Modified</th>
              <th className="col-loc">Stored on</th>
              <th className="col-act" />
            </tr>
          </thead>
          <tbody>
            {entries.map((e) => (
              <tr
                key={e.path}
                className={selected === e.path ? 'sel' : undefined}
                onClick={() => setSelected(e.path)}
                onDoubleClick={() => open(e)}
                onContextMenu={(ev) => {
                  ev.preventDefault()
                  ev.stopPropagation()
                  setSelected(e.path)
                  void rowMenu(e)
                }}
              >
                <td className="col-name">
                  <span className="name-cell">
                    {e.is_dir ? <Icon name="folder" size={17} className="dir-icon" /> : catDot(e.category)}
                    <span className="fname" title={e.name}>
                      {e.name}
                    </span>
                  </span>
                </td>
                <td className="col-size num">{e.is_dir ? '—' : fmtBytes(e.size)}</td>
                <td className="col-mod">{fmtDate(e.modified_at)}</td>
                <td className="col-loc">
                  {!e.is_dir && e.copies.length > 0 && (
                    <span className="loc-chips">
                      {e.copies.slice(0, 2).map((copy, i) => (
                        <span className="chip loc" key={i}>
                          {copy.map((id) => store.usage?.labels[id] ?? id.slice(0, 6)).join(' + ')}
                        </span>
                      ))}
                      {e.copies.length > 2 && <span className="chip loc">+{e.copies.length - 2}</span>}
                    </span>
                  )}
                </td>
                <td className="col-act">
                  <button
                    className="icon-btn"
                    aria-label={`Actions for ${e.name}`}
                    onClick={(ev) => {
                      ev.stopPropagation()
                      setSelected(e.path)
                      void rowMenu(e)
                    }}
                  >
                    <Icon name="kebab" size={15} />
                  </button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}

      {dragging && (
        <div className="drop-overlay">
          <div className="drop-card">
            <Logo size={40} />
            <p>
              Drop to upload to <b>{cwd === '/' ? 'My drive' : cwd}</b>
            </p>
          </div>
        </div>
      )}

      {modal?.kind === 'mkdir' && (
        <NameModal
          title="New folder"
          initial=""
          placeholder="Folder name"
          onClose={() => setModal(null)}
          onSubmit={async (name) => {
            if (!api) return
            await api.mkdir(joinPath(cwd, name))
            void reload(cwd)
            toast(`Created "${name}"`)
          }}
        />
      )}

      {modal?.kind === 'rename' && (
        <NameModal
          title={`Rename "${modal.entry.name}"`}
          initial={modal.entry.name}
          placeholder="New name"
          onClose={() => setModal(null)}
          onSubmit={async (name) => {
            if (!api) return
            const e = modal.entry
            if (name === e.name) return
            await api.move(e.path, joinPath(parentOf(e.path), name))
            void reload(cwd)
            void refreshUsage()
            toast('Renamed')
          }}
        />
      )}

      {modal?.kind === 'delete' && (
        <Modal
          title={`Delete "${modal.entry.name}"?`}
          onClose={() => setModal(null)}
          footer={
            <>
              <button className="btn" onClick={() => setModal(null)}>Cancel</button>
              <button
                className="btn danger solid"
                onClick={async () => {
                  if (!api) return
                  const e = modal.entry
                  setModal(null)
                  try {
                    const r = await api.remove(e.path, e.is_dir)
                    void reload(cwd)
                    void refreshUsage()
                    toast(`Deleted ${r.deleted_files} file${r.deleted_files === 1 ? '' : 's'} from every drive`)
                  } catch (err) {
                    toast(err instanceof Error ? err.message : 'Delete failed', true)
                  }
                }}
              >
                Delete
              </button>
            </>
          }
        >
          <p>
            {modal.entry.is_dir
              ? 'This folder and everything inside it will be deleted from every drive in the pool.'
              : 'This file will be deleted from every drive in the pool (including extra copies).'}
          </p>
        </Modal>
      )}

      {modal?.kind === 'move' && api && (
        <MoveModal
          api={api}
          entry={modal.entry}
          onClose={() => setModal(null)}
          onMoved={() => {
            void reload(cwd)
            void refreshUsage()
            toast('Moved')
          }}
        />
      )}

      {modal?.kind === 'locations' && api && (
        <LocationsModal
          api={api}
          entry={modal.entry}
          accounts={accounts}
          onClose={() => setModal(null)}
          toast={toast}
          setJob={setJob}
          onDone={() => {
            void reload(cwd)
            void refreshUsage()
          }}
        />
      )}
    </div>
  )
}

/* ------------------------------------------------------------- modals */

function NameModal({
  title,
  initial,
  placeholder,
  onClose,
  onSubmit
}: {
  title: string
  initial: string
  placeholder: string
  onClose: () => void
  onSubmit: (name: string) => Promise<void>
}): ReactNode {
  const [name, setName] = useState(initial)
  const [busy, setBusy] = useState(false)
  const [err, setErr] = useState<string | null>(null)
  const ref = useRef<HTMLInputElement>(null)

  useEffect(() => {
    ref.current?.focus()
    ref.current?.select()
  }, [])

  const submit = async (): Promise<void> => {
    const n = name.trim()
    if (!n || n === initial || busy) return
    setBusy(true)
    setErr(null)
    try {
      await onSubmit(n)
      onClose()
    } catch (e) {
      setErr(e instanceof Error ? e.message : String(e))
    } finally {
      setBusy(false)
    }
  }

  return (
    <Modal
      title={title}
      onClose={onClose}
      footer={
        <>
          <button className="btn" onClick={onClose}>
            Cancel
          </button>
          <button className="btn primary" disabled={busy || !name.trim()} onClick={() => void submit()}>
            {busy ? 'Working…' : 'OK'}
          </button>
        </>
      }
    >
      <input
        ref={ref}
        className="text-input"
        value={name}
        placeholder={placeholder}
        onChange={(e) => setName(e.target.value)}
        onKeyDown={(e) => e.key === 'Enter' && void submit()}
      />
      {err && <p className="form-error">{err}</p>}
    </Modal>
  )
}

function MoveModal({
  api,
  entry,
  onClose,
  onMoved
}: {
  api: Api
  entry: Entry
  onClose: () => void
  onMoved: () => void
}): ReactNode {
  const [dir, setDir] = useState(parentOf(entry.path))
  const [dirs, setDirs] = useState<Entry[]>([])
  const [busy, setBusy] = useState(false)
  const [err, setErr] = useState<string | null>(null)

  useEffect(() => {
    let live = true
    void api
      .ls(dir)
      .then((r) => {
        if (live) setDirs(r.entries.filter((e) => e.is_dir && e.path !== entry.path))
      })
      .catch(() => undefined)
    return () => {
      live = false
    }
  }, [dir, api, entry.path])

  const submit = async (): Promise<void> => {
    setBusy(true)
    setErr(null)
    try {
      const dst = joinPath(dir, entry.name)
      if (dst === entry.path) {
        onClose()
        return
      }
      await api.move(entry.path, dst)
      onMoved()
      onClose()
    } catch (e) {
      setErr(e instanceof Error ? e.message : String(e))
    } finally {
      setBusy(false)
    }
  }

  return (
    <Modal
      title={`Move "${entry.name}" to…`}
      onClose={onClose}
      footer={
        <>
          <button className="btn" onClick={onClose}>
            Cancel
          </button>
          <button className="btn primary" disabled={busy} onClick={() => void submit()}>
            Move here
          </button>
        </>
      }
    >
      <div className="picker-path">
        <button className="crumb" onClick={() => setDir(parentOf(dir))} disabled={dir === '/'}>
          <Icon name="home" size={13} />
        </button>
        <span className="picker-cwd">{dir}</span>
      </div>
      <div className="picker-list">
        {dirs.length === 0 && <div className="pop-empty">No subfolders</div>}
        {dirs.map((d) => (
          <button className="picker-row" key={d.path} onClick={() => setDir(d.path)}>
            <Icon name="folder" size={15} className="dir-icon" /> {d.name}
          </button>
        ))}
      </div>
      <p className="pop-note">
        Click a folder to open it. The file moves into <b>{dir}</b>.
      </p>
      {err && <p className="form-error">{err}</p>}
    </Modal>
  )
}

function LocationsModal({
  api,
  entry,
  accounts,
  onClose,
  toast,
  setJob,
  onDone
}: {
  api: Api
  entry: Entry
  accounts: DriveInfo[]
  onClose: () => void
  toast: (m: string, err?: boolean) => void
  setJob: (j: { text: string; jobId: string | null } | null) => void
  onDone: () => void
}): ReactNode {
  // The file reports its drives by label; the checkboxes work with account ids.
  const [picked, setPicked] = useState<string[]>(
    accounts.filter((a) => entry.locations.includes(a.label)).map((a) => a.id)
  )
  const split = entry.copies.length > 1

  const submit = async (): Promise<void> => {
    if (picked.length === 0) return
    onClose()
    setJob({ text: `Updating where "${entry.name}" is kept…`, jobId: null })
    try {
      const job = await api.setLocations(entry.path, picked)
      const done = await pollJob(api, job.id, (m) => setJob({ text: m, jobId: null }))
      setJob(null)
      if (done.status === 'done') {
        toast(`"${entry.name}" now kept on ${picked.length} account${picked.length === 1 ? '' : 's'}`)
        onDone()
      } else {
        toast(done.message || 'Could not update locations.', true)
      }
    } catch (e) {
      setJob(null)
      toast(e instanceof Error ? e.message : 'Could not update locations.', true)
    }
  }

  return (
    <Modal
      title={`Where "${entry.name}" is kept`}
      onClose={onClose}
      footer={
        <>
          <button className="btn" onClick={onClose}>
            Cancel
          </button>
          <button className="btn primary" disabled={picked.length === 0} onClick={() => void submit()}>
            Apply
          </button>
        </>
      }
    >
      {split && (
        <p className="pop-note">
          This file is split across accounts. Ticking accounts keeps a <b>full copy</b> on each
          one instead; untick to remove copies.
        </p>
      )}
      <p className="pop-note">
        To move the file to another drive, tick the new drive and untick the current one.
      </p>
      <div className="check-list">
        {accounts
          .filter((a) => a.enabled || picked.includes(a.id))
          .map((a) => (
            <label className="pop-row" key={a.id}>
              <input
                type="checkbox"
                checked={picked.includes(a.id)}
                disabled={!a.enabled}
                onChange={(e) =>
                  setPicked((p) => (e.target.checked ? [...p, a.id] : p.filter((x) => x !== a.id)))
                }
              />
              <span>{a.label}</span>
              {!a.enabled && <span className="chip">paused</span>}
              {a.status !== 'ok' && (
                <span className="chip bad">{a.status === 'auth_expired' ? 'expired' : 'unreachable'}</span>
              )}
            </label>
          ))}
      </div>
    </Modal>
  )
}
