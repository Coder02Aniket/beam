export interface Session {
  deviceId: string
  token: string
  name: string
  expiresAt: string
}

const KEY = 'beam.session.v1'

export function loadSession(): Session | null {
  try {
    const raw = localStorage.getItem(KEY)
    if (!raw) {
      return null
    }
    const parsed = JSON.parse(raw) as Partial<Session>
    if (
      typeof parsed.deviceId !== 'string' ||
      typeof parsed.token !== 'string' ||
      typeof parsed.name !== 'string'
    ) {
      return null
    }
    if (parsed.expiresAt && Date.parse(parsed.expiresAt) <= Date.now()) {
      localStorage.removeItem(KEY)
      return null
    }
    return {
      deviceId: parsed.deviceId,
      token: parsed.token,
      name: parsed.name,
      expiresAt: parsed.expiresAt ?? '',
    }
  } catch {
    return null
  }
}

export function saveSession(session: Session): void {
  localStorage.setItem(KEY, JSON.stringify(session))
}

export function clearSession(): void {
  localStorage.removeItem(KEY)
}
