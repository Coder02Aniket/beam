export function formatBytes(bytes: number | null | undefined): string {
  if (bytes == null || Number.isNaN(bytes)) {
    return '—'
  }
  if (bytes < 1024) {
    return `${bytes} B`
  }
  const units = ['KB', 'MB', 'GB', 'TB']
  let value = bytes / 1024
  let unit = 0
  while (value >= 1024 && unit < units.length - 1) {
    value /= 1024
    unit += 1
  }
  return `${value >= 100 ? value.toFixed(0) : value.toFixed(1)} ${units[unit]}`
}

export function totalBytes(files: ReadonlyArray<{ sizeBytes: number }>): number {
  return files.reduce((sum, file) => sum + file.sizeBytes, 0)
}

export function formatClock(iso: string | null | undefined): string {
  if (!iso) {
    return '--:--'
  }
  const date = new Date(iso)
  if (Number.isNaN(date.getTime())) {
    return '--:--'
  }
  return date.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })
}

export function formatRelative(iso: string | null | undefined): string {
  if (!iso) {
    return 'unknown'
  }
  const then = new Date(iso).getTime()
  if (Number.isNaN(then)) {
    return 'unknown'
  }
  const seconds = Math.round((then - Date.now()) / 1000)
  const abs = Math.abs(seconds)
  if (abs < 45) {
    return seconds >= 0 ? 'just now' : 'moments ago'
  }
  const minutes = Math.round(seconds / 60)
  if (Math.abs(minutes) < 60) {
    return minutes >= 0 ? `in ${minutes} min` : `${Math.abs(minutes)} min ago`
  }
  const hours = Math.round(minutes / 60)
  if (Math.abs(hours) < 24) {
    return hours >= 0 ? `in ${hours} h` : `${Math.abs(hours)} h ago`
  }
  const days = Math.round(hours / 24)
  return days >= 0 ? `in ${days} d` : `${Math.abs(days)} d ago`
}
