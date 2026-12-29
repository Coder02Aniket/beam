import { Client } from '@stomp/stompjs'
import type { TransferDto, TransferStatusEvent } from '../api/types'
import type { SignalEnvelope } from '../webrtc/PeerManager'

export type ConnectionState = 'connecting' | 'online' | 'offline'

export interface RealtimeHandlers {
  onDevicesChanged: () => void
  onIncoming: (transfer: TransferDto) => void
  onStatus: (event: TransferStatusEvent) => void
  onSignal: (signal: SignalEnvelope) => void
  onState: (state: ConnectionState) => void
}

/** Thin wrapper around the STOMP client with Beam's destinations baked in. */
export class RealtimeClient {
  private readonly client: Client

  constructor(token: string, handlers: RealtimeHandlers) {
    const scheme = window.location.protocol === 'https:' ? 'wss' : 'ws'
    this.client = new Client({
      brokerURL: `${scheme}://${window.location.host}/ws`,
      connectHeaders: { Authorization: `Bearer ${token}` },
      reconnectDelay: 4000,
      heartbeatIncoming: 10_000,
      heartbeatOutgoing: 10_000,
      onConnect: () => {
        this.client.subscribe('/topic/devices', () => handlers.onDevicesChanged())
        this.client.subscribe('/user/queue/incoming', (message) =>
          handlers.onIncoming(JSON.parse(message.body) as TransferDto),
        )
        this.client.subscribe('/user/queue/status', (message) =>
          handlers.onStatus(JSON.parse(message.body) as TransferStatusEvent),
        )
        this.client.subscribe('/user/queue/signal', (message) =>
          handlers.onSignal(JSON.parse(message.body) as SignalEnvelope),
        )
        handlers.onState('online')
      },
      onWebSocketClose: () => handlers.onState('offline'),
      onStompError: () => handlers.onState('offline'),
    })
    handlers.onState('connecting')
  }

  start(): void {
    this.client.activate()
  }

  stop(): void {
    void this.client.deactivate()
  }

  signal(targetDeviceId: string, message: { type: string; transferId: string; payload: unknown }): boolean {
    if (!this.client.connected) {
      return false
    }
    this.client.publish({
      destination: `/app/signal/${targetDeviceId}`,
      body: JSON.stringify(message),
    })
    return true
  }
}
