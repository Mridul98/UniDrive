import { Menu, app, type BrowserWindow } from 'electron'

export type MenuAction =
  | 'nav:files'
  | 'nav:storage'
  | 'nav:accounts'
  | 'nav:settings'
  | 'files:upload'
  | 'files:new-folder'
  | 'files:refresh'

function send(win: BrowserWindow | null, action: MenuAction): void {
  if (win && !win.isDestroyed() && !win.webContents.isDestroyed()) win.webContents.send('menu', action)
}

export function buildMenu(getWindow: () => BrowserWindow | null): void {
  const template: Electron.MenuItemConstructorOptions[] = [
    {
      label: 'File',
      submenu: [
        {
          label: 'Upload…',
          accelerator: 'CmdOrCtrl+U',
          click: () => send(getWindow(), 'files:upload')
        },
        {
          label: 'New folder…',
          accelerator: 'CmdOrCtrl+Shift+N',
          click: () => send(getWindow(), 'files:new-folder')
        },
        { type: 'separator' },
        process.platform === 'darwin' ? { role: 'close' } : { role: 'quit', label: 'Exit UniDrive' }
      ]
    },
    {
      label: 'Edit',
      submenu: [{ role: 'undo' }, { role: 'redo' }, { type: 'separator' }, { role: 'cut' }, { role: 'copy' }, { role: 'paste' }, { role: 'selectAll' }]
    },
    {
      label: 'View',
      submenu: [
        { role: 'reload' },
        { role: 'forceReload' },
        { role: 'toggleDevTools' },
        { type: 'separator' },
        { role: 'resetZoom' },
        { role: 'zoomIn' },
        { role: 'zoomOut' },
        { type: 'separator' },
        { role: 'togglefullscreen' }
      ]
    },
    {
      label: 'Navigate',
      submenu: [
        { label: 'Files', accelerator: 'CmdOrCtrl+1', click: () => send(getWindow(), 'nav:files') },
        { label: 'Storage', accelerator: 'CmdOrCtrl+2', click: () => send(getWindow(), 'nav:storage') },
        { label: 'Accounts', accelerator: 'CmdOrCtrl+3', click: () => send(getWindow(), 'nav:accounts') },
        { label: 'Settings', accelerator: 'CmdOrCtrl+4', click: () => send(getWindow(), 'nav:settings') }
      ]
    },
    {
      label: 'Window',
      submenu: [{ role: 'minimize' }, { role: 'zoom' }]
    },
    {
      label: 'Help',
      submenu: [
        {
          label: 'About UniDrive',
          click: () => send(getWindow(), 'nav:settings')
        }
      ]
    }
  ]
  Menu.setApplicationMenu(Menu.buildFromTemplate(template))
}

export function refreshTrayTitle(): void {
  if (process.platform === 'darwin') app.setBadgeCount(0)
}
