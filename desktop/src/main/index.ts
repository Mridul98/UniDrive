import {
  app,
  BrowserWindow,
  Menu,
  Tray,
  nativeImage,
  nativeTheme,
  net,
  dialog,
  protocol,
  shell
} from 'electron'
import { existsSync } from 'node:fs'
import { join } from 'node:path'
import { pathToFileURL } from 'node:url'
import { BackendManager } from './backend'
import { registerIpc } from './ipc'
import { buildMenu } from './menu'
import { loadSettings } from './settings'

const backend = new BackendManager()
let win: BrowserWindow | null = null
let tray: Tray | null = null
let quitting = false
let quitConfirmed = false
let confirmingQuit = false

const getWindow = (): BrowserWindow | null => win

function iconPath(name: string): string {
  const candidates = app.isPackaged
    ? [join(process.resourcesPath, name)]
    : [join(app.getAppPath(), 'resources', name)]
  return candidates.find((p) => existsSync(p)) ?? ''
}

// Custom scheme the production renderer is served from, so its origin is stable
// and the backend's CORS allow-list can name it exactly.
protocol.registerSchemesAsPrivileged([
  {
    scheme: 'app',
    privileges: { standard: true, secure: true, supportFetchAPI: true, corsEnabled: true, stream: true }
  }
])

function createWindow(): void {
  const settings = loadSettings()
  nativeTheme.themeSource = settings.theme

  const icon = iconPath(process.platform === 'win32' ? 'tray.ico' : 'icon.png')
  win = new BrowserWindow({
    width: 1280,
    height: 820,
    minWidth: 960,
    minHeight: 620,
    show: false,
    icon: icon || undefined,
    backgroundColor: nativeTheme.shouldUseDarkColors ? '#0b0b0b' : '#f9f9f9',
    webPreferences: {
      preload: join(__dirname, '../preload/index.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: false,
      spellcheck: false
    }
  })

  win.once('ready-to-show', () => {
    if (win && !win.isDestroyed()) win.show()
  })

  win.on('closed', () => {
    // Drop the reference: touching a closed window throws "Object has been destroyed".
    win = null
  })

  win.on('close', (e) => {
    if (!quitting && loadSettings().minimizeToTray && tray) {
      e.preventDefault()
      win?.hide()
    }
  })

  win.webContents.setWindowOpenHandler(({ url }) => {
    if (url.startsWith('https://') || url.startsWith('http://')) void shell.openExternal(url)
    return { action: 'deny' }
  })

  const devUrl = process.env['ELECTRON_RENDERER_URL']
  if (devUrl) {
    void win.loadURL(devUrl)
  } else {
    void win.loadURL('app://unidrive/index.html')
  }
}

function createTray(): void {
  const icon = iconPath(process.platform === 'win32' ? 'tray.ico' : 'icon.png')
  if (!icon) return
  const image = nativeImage.createFromPath(icon)
  tray = new Tray(process.platform === 'win32' ? image : image.resize({ width: 18, height: 18 }))
  tray.setToolTip('UniDrive')
  const restore = (): void => {
    if (!win || win.isDestroyed()) createWindow()
    win?.show()
    if (win?.isMinimized()) win.restore()
    win?.focus()
  }
  tray.on('double-click', restore)
  tray.setContextMenu(
    Menu.buildFromTemplate([
      { label: 'Open UniDrive', click: restore },
      { type: 'separator' },
      {
        label: 'Quit',
        click: () => app.quit()
      }
    ])
  )
}

const gotLock = app.requestSingleInstanceLock()
if (!gotLock) {
  app.quit()
} else {
  app.on('second-instance', () => {
    if (!win || win.isDestroyed()) createWindow()
    win?.show()
    if (win?.isMinimized()) win.restore()
    win?.focus()
  })

  app.whenReady().then(async () => {
    // Serve the built renderer from the app:// scheme in production.
    protocol.handle('app', (req) => {
      const url = new URL(req.url)
      const rel = url.pathname === '/' ? 'index.html' : url.pathname.replace(/^\/+/, '')
      return net.fetch(pathToFileURL(join(__dirname, '../renderer', rel)).toString())
    })

    buildMenu(getWindow)
    createWindow()
    createTray()
    registerIpc(backend, getWindow)

    backend.onState((state, detail) => {
      if (win && !win.isDestroyed() && !win.webContents.isDestroyed())
        win.webContents.send('backend-state', { state, detail })
    })
    await backend.start()

    app.on('activate', () => {
      if (BrowserWindow.getAllWindows().length === 0) createWindow()
      else win?.show()
    })
  })

  /** Returns true if it is fine to quit now, after asking when transfers are running. */
  const confirmQuit = async (): Promise<boolean> => {
    const active = await backend.activeTransfers()
    if (active === 0) return true
    const parent = win && !win.isDestroyed() ? win : undefined
    const options = {
      type: 'question' as const,
      title: 'UniDrive',
      message: `${active} transfer${active === 1 ? ' is' : 's are'} still running`,
      detail:
        'If you quit now they are cancelled: unfinished uploads are removed from your drives ' +
        'and you will need to upload those files again. You can also let UniDrive keep ' +
        'running in the background until they finish.',
      buttons: ['Keep running in background', 'Cancel transfers and quit', 'Stay'],
      defaultId: 0,
      cancelId: 2,
      noLink: true
    }
    const { response } = parent
      ? await dialog.showMessageBox(parent, options)
      : await dialog.showMessageBox(options)
    if (response === 1) return true
    if (response === 0) {
      // Hide the window (it can be reopened from the tray icon); the engine carries on.
      if (win && !win.isDestroyed()) win.hide()
    }
    return false
  }

  app.on('before-quit', (e) => {
    if (!quitConfirmed) {
      e.preventDefault()
      if (confirmingQuit) return
      confirmingQuit = true
      void confirmQuit()
        .then((go) => {
          if (go) {
            quitConfirmed = true
            app.quit()
          }
        })
        .finally(() => {
          confirmingQuit = false
        })
      return
    }
    if (quitting && !backend.getInfo()) return
    quitting = true
    e.preventDefault()
    void backend.stop().finally(() => {
      tray?.destroy()
      tray = null
      app.exit(0)
    })
  })

  app.on('window-all-closed', () => {
    if (process.platform !== 'darwin') app.quit()
  })
}
