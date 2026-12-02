import { app, BrowserWindow, Menu, dialog, ipcMain, nativeTheme, shell } from 'electron'
import { writeFile } from 'node:fs/promises'
import { homedir } from 'node:os'
import { join } from 'node:path'
import type { BackendManager } from './backend'
import { loadSettings, saveSettings } from './settings'

export interface ContextMenuItem {
  id: string
  label?: string
  type?: 'separator'
  enabled?: boolean
  checked?: boolean
}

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
    const { canceled, filePath } = await dialog.showSaveDialog(win, {
      defaultPath: defaultName,
      properties: ['createDirectory', 'dontAddToRecent']
    })
    if (canceled || !filePath) return false
    await writeFile(filePath, Buffer.from(data))
    shell.showItemInFolder(filePath)
    return true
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

  ipcMain.handle('shell:open-data', async () => {
    const dir = process.env['UNIDRIVE_HOME'] || join(homedir(), '.unidrive')
    await shell.openPath(dir)
    return dir
  })

  ipcMain.handle('theme:set', (_e, mode: 'system' | 'light' | 'dark') => {
    nativeTheme.themeSource = mode
    return saveSettings({ theme: mode })
  })

  ipcMain.handle('settings:get', () => loadSettings())

  ipcMain.handle('settings:set', (_e, patch: object) => saveSettings(patch))

  ipcMain.handle('app:info', () => ({
    version: app.getVersion(),
    platform: process.platform,
    electron: process.versions.electron,
    chrome: process.versions.chrome
  }))
}
