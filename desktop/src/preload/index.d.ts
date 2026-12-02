import type { UniDriveBridge } from './index'

declare global {
  interface Window {
    ud: UniDriveBridge
  }
}

export {}
