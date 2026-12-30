import type {
  ApiErrorBody,
  DeviceDto,
  IceConfig,
  InboxItemDto,
  RegisterResponse,
  TransferDto,
} from './types'

export class ApiError extends Error {
  readonly status: number
  readonly code: string
  readonly fieldErrors?: Record<string, string>

  constructor(status: number, code: string, message: string, fieldErrors?: Record<string, string>) {
    super(message)
    this.name = 'ApiError'
    this.status = status
    this.code = code
    this.fieldErrors = fieldErrors
  }
}

async function errorFrom(response: Response): Promise<ApiError> {
  let body: ApiErrorBody | null = null
  try {
    body = (await response.json()) as ApiErrorBody
  } catch {
    // Non-JSON error body; keep the status text.
  }
  return new ApiError(
    response.status,
    body?.code ?? `HTTP_${response.status}`,
    body?.message ?? response.statusText ?? 'The request failed.',
    body?.fieldErrors,
  )
}

interface SavePickerWindow extends Window {
  showSaveFilePicker?: (options?: { suggestedName?: string }) => Promise<FileSystemFileHandle>
}

export interface DownloadResult {
  /** False when the user dismissed the save picker before anything was written. */
  saved: boolean
  /** True when this download completed every file in the relay transfer. */
  delivered: boolean
}

export class BeamApi {
  private readonly token: string | null

  constructor(token?: string | null) {
    this.token = token ?? null
  }

  private headers(extra?: HeadersInit): Headers {
    const headers = new Headers(extra)
    if (this.token) {
      headers.set('Authorization', `Bearer ${this.token}`)
    }
    return headers
  }

  private async request<T>(path: string, init: RequestInit = {}): Promise<T> {
    const headers = this.headers(init.headers)
    if (init.body && !(init.body instanceof FormData)) {
      headers.set('Content-Type', 'application/json')
    }
    const response = await fetch(path, { ...init, headers })
    if (!response.ok) {
      throw await errorFrom(response)
    }
    if (response.status === 204) {
      return undefined as T
    }
    return (await response.json()) as T
  }

  register(name?: string): Promise<RegisterResponse> {
    return this.request<RegisterResponse>('/api/devices/register', {
      method: 'POST',
      body: JSON.stringify(name ? { name } : {}),
    })
  }

  devices(): Promise<DeviceDto[]> {
    return this.request<DeviceDto[]>('/api/devices')
  }

  rename(deviceId: string, name: string): Promise<DeviceDto> {
    return this.request<DeviceDto>(`/api/devices/${encodeURIComponent(deviceId)}`, {
      method: 'PATCH',
      body: JSON.stringify({ name }),
    })
  }

  inbox(): Promise<InboxItemDto[]> {
    return this.request<InboxItemDto[]>('/api/inbox')
  }

  ack(transferId: string): Promise<TransferDto> {
    return this.request<TransferDto>(`/api/transfers/${encodeURIComponent(transferId)}/ack`, {
      method: 'POST',
    })
  }

  ice(): Promise<IceConfig> {
    return this.request<IceConfig>('/api/config/ice')
  }

  createText(text: string, recipientIds: string[]): Promise<TransferDto> {
    const form = new FormData()
    form.set('type', 'TEXT')
    form.set('text', text)
    for (const id of recipientIds) {
      form.append('recipientIds', id)
    }
    return this.request<TransferDto>('/api/transfers', { method: 'POST', body: form })
  }

  createFiles(files: File[], recipientIds: string[], onProgress?: (fraction: number) => void): Promise<TransferDto> {
    return new Promise<TransferDto>((resolve, reject) => {
      const xhr = new XMLHttpRequest()
      xhr.open('POST', '/api/transfers')
      if (this.token) {
        xhr.setRequestHeader('Authorization', `Bearer ${this.token}`)
      }
      xhr.upload.onprogress = (event) => {
        if (event.lengthComputable && onProgress) {
          onProgress(event.loaded / event.total)
        }
      }
      xhr.onload = () => {
        if (xhr.status >= 200 && xhr.status < 300) {
          resolve(JSON.parse(xhr.responseText) as TransferDto)
          return
        }
        let code = `HTTP_${xhr.status}`
        let message = 'The files could not be sent.'
        let fieldErrors: Record<string, string> | undefined
        try {
          const body = JSON.parse(xhr.responseText) as ApiErrorBody
          code = body.code ?? code
          message = body.message ?? message
          fieldErrors = body.fieldErrors
        } catch {
          // Keep the defaults.
        }
        reject(new ApiError(xhr.status, code, message, fieldErrors))
      }
      xhr.onerror = () => reject(new ApiError(0, 'NETWORK', 'The upload could not reach the server.'))
      xhr.onabort = () => reject(new ApiError(0, 'ABORTED', 'The upload was cancelled.'))
      const form = new FormData()
      form.set('type', 'FILE')
      for (const id of recipientIds) {
        form.append('recipientIds', id)
      }
      for (const file of files) {
        form.append('files', file)
      }
      xhr.send(form)
    })
  }

  addRecipients(transferId: string, deviceIds: string[]): Promise<TransferDto> {
    return this.request<TransferDto>(`/api/transfers/${encodeURIComponent(transferId)}/recipients`, {
      method: 'POST',
      body: JSON.stringify({ deviceIds }),
    })
  }

  /**
   * Downloads one relay file. When the File System Access API is available the
   * user picks a destination first (while the click still counts as a user
   * gesture) and the response body is streamed straight to disk; otherwise it
   * falls back to an in-memory blob. Returns `saved: false` when the save
   * picker was dismissed, so the caller can leave the item unacknowledged.
   */
  async download(transferId: string, fileId: string, fileName: string): Promise<DownloadResult> {
    let handle: FileSystemFileHandle | null = null
    const picker = (window as SavePickerWindow).showSaveFilePicker
    if (picker) {
      try {
        handle = await picker.call(window, { suggestedName: fileName })
      } catch (error) {
        if (error instanceof DOMException && error.name === 'AbortError') {
          return { saved: false, delivered: false }
        }
        handle = null
      }
    }
    const response = await fetch(
      `/api/transfers/${encodeURIComponent(transferId)}/files/${encodeURIComponent(fileId)}/download`,
      { headers: this.headers() },
    )
    if (!response.ok) {
      throw await errorFrom(response)
    }
    const delivered = response.headers.get('X-Beam-Delivered') === 'true'
    if (handle && response.body) {
      const writable = await handle.createWritable()
      await response.body.pipeTo(writable)
      return { saved: true, delivered }
    }
    const blob = await response.blob()
    saveBlob(blob, fileName)
    return { saved: true, delivered }
  }
}

export function saveBlob(blob: Blob, fileName: string): void {
  const url = URL.createObjectURL(blob)
  const anchor = document.createElement('a')
  anchor.href = url
  anchor.download = fileName
  anchor.rel = 'noopener'
  document.body.append(anchor)
  anchor.click()
  anchor.remove()
  window.setTimeout(() => URL.revokeObjectURL(url), 60_000)
}

export function errorMessage(error: unknown): string {
  if (error instanceof ApiError) {
    const fieldMessage = error.fieldErrors ? Object.values(error.fieldErrors)[0] : undefined
    return fieldMessage ?? error.message
  }
  if (error instanceof Error) {
    return error.message
  }
  return 'Something went wrong.'
}
