// ============================================================================
// Bounded, TTL-expiring in-memory Android Companion Bridge channel store.
// Prevents random pairCode requests from causing unbounded memory growth
// while preserving legitimate pairing, enqueue deduplication, poll, and ack.
// ============================================================================

export interface BridgeCommand {
  id: string;
  action: string;
  x?: number;
  y?: number;
  endX?: number;
  endY?: number;
  text?: string;
  durationMs?: number;
  reason?: string;
  createdAt: number;
}

export interface BridgeAck {
  id: string;
  status: string;
  errorCode?: string;
  message: string;
  at: number;
}

export interface BridgeChannel {
  queue: BridgeCommand[];
  lastSeenAt: number;
  lastTouchedAt: number;
  lastAck?: BridgeAck;
}

export interface BridgeStoreConfig {
  maxChannels: number;
  channelTtlMs: number;
  commandTtlMs: number;
  maxCommandsPerChannel: number;
  onlineWindowMs: number;
  sweepIntervalMs: number;
}

export const DEFAULT_BRIDGE_STORE_CONFIG: BridgeStoreConfig = {
  maxChannels: 1_000,
  channelTtlMs: 5 * 60 * 1_000, // 5 minutes idle TTL
  commandTtlMs: 30_000, // 30 seconds command TTL (matches existing behavior)
  maxCommandsPerChannel: 20,
  onlineWindowMs: 6_000,
  sweepIntervalMs: 60_000,
};

function parseBoundedInt(raw: string | undefined, fallback: number, min: number, max: number): number {
  if (!raw || !raw.trim()) return fallback;
  const parsed = Number(raw.trim());
  if (!Number.isFinite(parsed) || !Number.isInteger(parsed)) return fallback;
  return Math.max(min, Math.min(max, parsed));
}

export function resolveBridgeStoreConfig(env: NodeJS.ProcessEnv = process.env): BridgeStoreConfig {
  return {
    maxChannels: parseBoundedInt(env.BRIDGE_MAX_CHANNELS, DEFAULT_BRIDGE_STORE_CONFIG.maxChannels, 10, 50_000),
    channelTtlMs: parseBoundedInt(env.BRIDGE_CHANNEL_TTL_MS, DEFAULT_BRIDGE_STORE_CONFIG.channelTtlMs, 10_000, 3_600_000),
    commandTtlMs: parseBoundedInt(env.BRIDGE_COMMAND_TTL_MS, DEFAULT_BRIDGE_STORE_CONFIG.commandTtlMs, 5_000, 300_000),
    maxCommandsPerChannel: DEFAULT_BRIDGE_STORE_CONFIG.maxCommandsPerChannel,
    onlineWindowMs: DEFAULT_BRIDGE_STORE_CONFIG.onlineWindowMs,
    sweepIntervalMs: DEFAULT_BRIDGE_STORE_CONFIG.sweepIntervalMs,
  };
}

export class BridgeChannelStore {
  private readonly channels = new Map<string, BridgeChannel>();
  private readonly config: BridgeStoreConfig;
  private opsSinceSweep = 0;
  private sweepTimer: ReturnType<typeof setInterval> | null = null;

  constructor(config: Partial<BridgeStoreConfig> = {}) {
    this.config = { ...DEFAULT_BRIDGE_STORE_CONFIG, ...config };
  }

  public startPeriodicCleanup(): void {
    if (this.sweepTimer) return;
    this.sweepTimer = setInterval(() => {
      this.sweep();
    }, this.config.sweepIntervalMs);
    if (typeof this.sweepTimer.unref === "function") {
      this.sweepTimer.unref();
    }
  }

  public stopPeriodicCleanup(): void {
    if (!this.sweepTimer) return;
    clearInterval(this.sweepTimer);
    this.sweepTimer = null;
  }

  public get size(): number {
    return this.channels.size;
  }

  public sweep(now = Date.now()): number {
    let evicted = 0;
    for (const [code, ch] of this.channels.entries()) {
      ch.queue = ch.queue.filter((cmd) => now - cmd.createdAt < this.config.commandTtlMs);
      const expired = now - ch.lastTouchedAt >= this.config.channelTtlMs;
      if (expired) {
        this.channels.delete(code);
        evicted += 1;
      }
    }
    return evicted;
  }

  private maybeSweep(now: number): void {
    this.opsSinceSweep += 1;
    if (this.opsSinceSweep >= 100 || this.channels.size >= this.config.maxChannels) {
      this.sweep(now);
      this.opsSinceSweep = 0;
    }
  }

  private evictOldestIfFull(): void {
    while (this.channels.size >= this.config.maxChannels) {
      const oldestKey = this.channels.keys().next().value;
      if (oldestKey === undefined) break;
      this.channels.delete(oldestKey);
    }
  }

  private touch(code: string, ch: BridgeChannel, now: number): void {
    ch.lastTouchedAt = now;
    // Refresh insertion order for LRU eviction
    this.channels.delete(code);
    this.channels.set(code, ch);
  }

  /**
   * Read-only lookup for /api/bridge/status. Does NOT allocate channels for unknown pairCodes.
   */
  public getStatus(code: string, now = Date.now()): {
    online: boolean;
    lastSeenAt: number;
    pending: number;
    lastAck: BridgeAck | null;
  } {
    const ch = this.channels.get(code);
    if (!ch) {
      return { online: false, lastSeenAt: 0, pending: 0, lastAck: null };
    }
    if (now - ch.lastTouchedAt >= this.config.channelTtlMs) {
      this.channels.delete(code);
      return { online: false, lastSeenAt: 0, pending: 0, lastAck: null };
    }
    ch.queue = ch.queue.filter((cmd) => now - cmd.createdAt < this.config.commandTtlMs);
    const lastSeenAt = ch.lastSeenAt;
    const online = lastSeenAt > 0 && now - lastSeenAt < this.config.onlineWindowMs;
    return {
      online,
      lastSeenAt,
      pending: ch.queue.length,
      lastAck: ch.lastAck ?? null,
    };
  }

  public getOrCreate(code: string, now = Date.now()): BridgeChannel {
    this.maybeSweep(now);
    let ch = this.channels.get(code);
    if (ch && now - ch.lastTouchedAt >= this.config.channelTtlMs) {
      this.channels.delete(code);
      ch = undefined;
    }
    if (!ch) {
      this.evictOldestIfFull();
      ch = { queue: [], lastSeenAt: 0, lastTouchedAt: now };
      this.channels.set(code, ch);
    } else {
      ch.queue = ch.queue.filter((cmd) => now - cmd.createdAt < this.config.commandTtlMs);
      this.touch(code, ch, now);
    }
    return ch;
  }

  public enqueue(code: string, cmd: BridgeCommand, now = Date.now()): {
    duplicate: boolean;
    online: boolean;
    queued: number;
  } {
    const ch = this.getOrCreate(code, now);
    const duplicate = ch.queue.some((item) => item.id === cmd.id);
    if (!duplicate) {
      ch.queue.push(cmd);
      if (ch.queue.length > this.config.maxCommandsPerChannel) {
        ch.queue.shift();
      }
    }
    const online = ch.lastSeenAt > 0 && now - ch.lastSeenAt < this.config.onlineWindowMs;
    return { duplicate, online, queued: ch.queue.length };
  }

  public poll(code: string, now = Date.now()): BridgeCommand | null {
    const ch = this.getOrCreate(code, now);
    ch.lastSeenAt = now;
    return ch.queue.shift() ?? null;
  }

  public ack(code: string, ack: BridgeAck, now = Date.now()): void {
    const ch = this.getOrCreate(code, now);
    ch.lastSeenAt = now;
    ch.lastAck = ack;
  }
}
