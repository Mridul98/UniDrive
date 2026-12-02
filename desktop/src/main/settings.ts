import { app } from 'electron'
import { readFileSync, writeFileSync, mkdirSync } from 'node:fs'
import { join } from 'node:path'

export interface Settings {
  theme: 'system' | 'light' | 'dark'
  minimizeToTray: boolean
}

const DEFAULTS: Settings = { theme: 'system', minimizeToTray: false }

function file(): string {
  return join(app.getPath('userData'), 'settings.json')
}

export function loadSettings(): Settings {
  try {
    return { ...DEFAULTS, ...(JSON.parse(readFileSync(file(), 'utf-8')) as object) }
  } catch {
    return { ...DEFAULTS }
  }
}

export function saveSettings(patch: Partial<Settings>): Settings {
  const next = { ...loadSettings(), ...patch }
  mkdirSync(app.getPath('userData'), { recursive: true })
  writeFileSync(file(), JSON.stringify(next, null, 2))
  return next
}
