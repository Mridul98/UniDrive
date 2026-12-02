export interface Entry {
  path: string
  name: string
  is_dir: boolean
  size: number
  modified_at: number
  category: string | null
  mime: string | null
  locations: string[]
  copies: string[][]
}

export interface LsResult {
  path: string
  entries: Entry[]
}

export interface DriveInfo {
  id: string
  label: string
  kind: string
  enabled: boolean
  owner: string | null
  status: 'ok' | 'auth_expired' | 'error' | 'unreachable'
  message: string
  total: number | null
  used: number | null
  free: number | null
  by_type: Record<string, number>
  unidrive_bytes: number
  files: number
  only_here: number
  can_manage?: boolean
}

export interface Pool {
  total: number | null
  used: number
  free: number | null
}

export interface Usage {
  files: number
  stored_bytes: number
  pool: Pool
  drives: DriveInfo[]
  by_type: { category: string; files: number; bytes: number }[]
  largest: { path: string; size: number; category: string | null }[]
  labels: Record<string, string>
}

export interface AccountsResult {
  client_configured: boolean
  accounts: DriveInfo[]
  pool: Pool
}

export type JobStatus = 'running' | 'done' | 'error' | 'cancelled'

export interface Job {
  id: string
  kind: string
  status: JobStatus
  message: string
  result: unknown
  started_at: number
  finished_at: number | null
}

export interface ConnectResult {
  id: string
  label: string
  restored: number
}

export interface DisconnectResult {
  label: string
  files: number
  unavailable: number
}

export interface Me {
  mode: 'local' | 'hosted'
  email: string | null
  role: string
}
