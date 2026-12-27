import { app, BrowserWindow, Menu, dialog, ipcMain, nativeTheme, shell, systemPreferences } from 'electron'
import { access, mkdir, writeFile } from 'node:fs/promises'
import { basename, dirname, extname, resolve, sep } from 'node:path'
import type { BackendManager } from './backend'
import { loadSettings, saveSettings } from './settings'
import { checkForUpdate } from './updates'
import * as pools from './pools'

export interface ContextMenuItem {
  id: string
  label?: string
  type?: 'separator'
  enabled?: boolean
  checked?: boolean
}

/** Make one path segment safe to use as a file or folder name on any OS. */
function safeSegment(name: string): string {
  const cleaned = name
    // eslint-disable-next-line no-control-regex
    .replace(/[<>:"|?*\\/\u0000-\u001f]/g, '_')
    .replace(/[. ]+$/, '')
    .trim()
  return cleaned && cleaned !== '.' && cleaned !== '..' ? cleaned.slice(0, 200) : '_'
}

async function freeName(path: string): Promise<string> {
  const ext = extname(path)
  const stem = path.slice(0, path.length - ext.length)
  let candidate = path
  for (let n = 1; n < 1000; n++) {
    try {
      await access(candidate)
    } catch {
      return candidate
    }
    candidate = `${stem} (${n})${ext}`
  }
  return candidate
}

// The folder the person picked for a multi-file download. Files are only ever written inside it.
let downloadDir: string | null = null

export function registerIpc(backend: BackendManager, getWindow: () => BrowserWindow | null): void {
  ipcMain.handle('backend:get', () => backend.getInfo())

  ipcMain.handle('backend:state', () => backend.getState())

  ipcMain.handle('backend:restart', async () => {
    await backend.stop()
    await backend.start()
    return backend.getState()
  })

  ipcMain.handle('dialog:save', async (_e, defaultName: string, data: ArrayBuffer) => {
    const win = getWindow()
    if (!win) return false
    // Keep the file's extension: with a filter for its type, macOS and Windows add it back if
    // the name is edited, and a name chosen with no extension at all gets the original one.
    const dot = defaultName.lastIndexOf('.')
    const ext = dot > 0 ? defaultName.slice(dot + 1) : ''
    const { canceled, filePath } = await dialog.showSaveDialog(win, {
      defaultPath: defaultName,
      filters: ext ? [{ name: `${ext.toUpperCase()} file`, extensions: [ext] }, { name: 'All files', extensions: ['*'] }] : [],
      properties: ['createDirectory', 'dontAddToRecent', 'showOverwriteConfirmation']
    })
    if (canceled || !filePath) return false
    const target = ext && extname(filePath) === '' ? `${filePath}.${ext}` : filePath
    await writeFile(target, Buffer.from(data))
    shell.showItemInFolder(target)
    return true
  })

  ipcMain.handle('dialog:choose-folder', async () => {
    const win = getWindow()
    if (!win) return null
    const { canceled, filePaths } = await dialog.showOpenDialog(win, {
      title: 'Choose where to save the files',
      properties: ['openDirectory', 'createDirectory']
    })
    downloadDir = canceled || !filePaths[0] ? null : filePaths[0]
    return downloadDir
  })

  ipcMain.handle('file:write-into', async (_e, relPath: string, data: ArrayBuffer) => {
    if (!downloadDir) throw new Error('No download folder was chosen.')
    const segments = String(relPath).split('/').filter(Boolean).map(safeSegment)
    if (segments.length === 0) throw new Error('Invalid file name.')
    const target = resolve(downloadDir, ...segments)
    if (!target.startsWith(downloadDir + sep)) throw new Error('Invalid file name.')
    await mkdir(dirname(target), { recursive: true })
    const finalPath = await freeName(target)
    await writeFile(finalPath, Buffer.from(data))
    return basename(finalPath)
  })

  ipcMain.handle('file:open-download-folder', async () => {
    if (downloadDir) await shell.openPath(downloadDir)
  })

  ipcMain.handle('menu:context', (e, items: ContextMenuItem[]) => {
    return new Promise<string | null>((res) => {
      const win = BrowserWindow.fromWebContents(e.sender)
      if (!win) return res(null)
      let clicked: string | null = null
      const template: Electron.MenuItemConstructorOptions[] = items.map((it) =>
        it.type === 'separator'
          ? { type: 'separator' }
          : {
              id: it.id,
              label: it.label,
              enabled: it.enabled !== false,
              type: it.checked === undefined ? undefined : 'checkbox',
              checked: it.checked,
              click: () => {
                clicked = it.id
              }
            }
      )
      const menu = Menu.buildFromTemplate(template)
      menu.popup({ window: win, callback: () => res(clicked) })
    })
  })

  // ---------------------------------------------------------------- pools
  const poolList = (): { pools: pools.PoolSummary[]; canRemember: boolean } => ({
    pools: pools.list(),
    canRemember: pools.canRemember()
  })

  const idle = async (): Promise<void> => {
    if ((await backend.activeTransfers()) > 0)
      throw new Error('Wait for uploads and downloads to finish, then try again.')
  }

  /** Touch ID where the Mac has it, otherwise a plain confirmation. */
  const confirmOwner = async (alias: string): Promise<boolean> => {
    const reason = `show the passphrase for “${alias}”`
    if (process.platform === 'darwin' && systemPreferences.canPromptTouchID()) {
      try {
        await systemPreferences.promptTouchID(reason)
        return true
      } catch {
        return false
      }
    }
    const win = getWindow()
    const options = {
      type: 'warning' as const,
      title: 'UniDrive',
      message: `Show the passphrase for “${alias}”?`,
      detail: 'Anyone who sees it and can sign in to one of your Google accounts can open your files.',
      buttons: ['Show', 'Cancel'],
      defaultId: 1,
      cancelId: 1,
      noLink: true
    }
    const { response } = win ? await dialog.showMessageBox(win, options) : await dialog.showMessageBox(options)
    return response === 0
  }

  ipcMain.handle('pools:list', () => poolList())

  ipcMain.handle('pools:switch', async (_e, id: unknown) => {
    await idle()
    pools.setActive(id)
    await backend.restartForPool()
    return poolList()
  })

  // A new, empty pool becomes active; the app then shows sign-in and passphrase for it.
  ipcMain.handle('pools:add', async () => {
    await idle()
    const id = pools.add('New pool')
    pools.setActive(id)
    await backend.restartForPool()
    return { id, ...poolList() }
  })

  // Leave an unfinished "add pool" and go back to the pool that was open before.
  ipcMain.handle('pools:discard', async (_e, id: unknown, back: unknown) => {
    if (String(id) === 'default') throw new Error('Unknown pool.')
    await backend.stop()
    pools.forget(id)
    try {
      pools.setActive(back)
    } catch {
      /* the earlier pool is gone; the first one stays active */
    }
    await backend.restartForPool()
    return poolList()
  })

  ipcMain.handle('pools:rename', (_e, id: unknown, alias: unknown) => {
    pools.rename(id, alias)
    return poolList()
  })

  ipcMain.handle('pools:remember', (_e, id: unknown, passphrase: unknown) => {
    pools.remember(id, passphrase === null ? null : passphrase)
    return poolList()
  })

  // Returns a saved passphrase: to show it ('show'), or to fill a field ('use'). Both need Touch
  // ID or a confirmation, so a stranger at an unlocked computer can't read it in one click.
  ipcMain.handle('pools:passphrase', async (_e, id: unknown) => {
    const alias = pools.list().find((p) => p.id === String(id))?.alias ?? 'this pool'
    if (!(await confirmOwner(alias))) return null
    return pools.passphraseOf(id)
  })

  // Forget the open pool on this computer. The pool stays in Google Drive.
  ipcMain.handle('pools:forget', async () => {
    await idle()
    const current = pools.active()
    await backend.post('api/pool/forget')
    await backend.stop()
    pools.forget(current.id)
    await backend.restartForPool()
    return poolList()
  })

  // Unfinished setup: drop this computer's sign-in (nothing in Google Drive changes) and go back
  // to "Sign in with Google". The engine refuses once the pool is open here.
  ipcMain.handle('pools:start-over', async () => {
    await idle()
    await backend.post('api/pool/start-over')
    await backend.restartForPool()
    return poolList()
  })

  ipcMain.handle('shell:open-data', async () => {
    const dir = pools.active().home
    await shell.openPath(dir)
    return dir
  })

  ipcMain.handle('theme:set', (_e, mode: 'system' | 'light' | 'dark') => {
    nativeTheme.themeSource = mode
    return saveSettings({ theme: mode })
  })

  ipcMain.handle('settings:get', () => loadSettings())

  ipcMain.handle('settings:set', (_e, patch: object) => saveSettings(patch))

  ipcMain.handle('app:check-update', async () => {
    try {
      return { ok: true as const, info: await checkForUpdate() }
    } catch (e) {
      return { ok: false as const, error: e instanceof Error ? e.message : String(e) }
    }
  })

  ipcMain.handle('app:info', () => ({
    version: app.getVersion(),
    platform: process.platform,
    electron: process.versions.electron,
    chrome: process.versions.chrome
  }))
}
