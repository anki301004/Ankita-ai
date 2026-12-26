import type { WebSocket, WebSocketServer } from "ws";

export const DEFAULT_WS_MAX_PAYLOAD_BYTES = 1_048_576; // 1 MB (covers PCM audio + 1280px JPEG frames)
export const DEFAULT_WS_HEARTBEAT_INTERVAL_MS = 30_000; // 30s ping/pong liveness sweep

function parsePositiveInt(raw: string | undefined, fallback: number, min: number, max: number): number {
  if (!raw || !raw.trim()) return fallback;
  const parsed = Number(raw.trim());
  if (!Number.isFinite(parsed) || !Number.isInteger(parsed)) return fallback;
  return Math.max(min, Math.min(max, parsed));
}

export interface WsSecurityConfig {
  maxPayloadBytes: number;
  heartbeatIntervalMs: number;
}

export function resolveWsSecurityConfig(env: NodeJS.ProcessEnv = process.env): WsSecurityConfig {
  return {
    maxPayloadBytes: parsePositiveInt(
      env.WS_MAX_PAYLOAD_BYTES,
      DEFAULT_WS_MAX_PAYLOAD_BYTES,
      16 * 1024,
      10 * 1024 * 1024
    ),
    heartbeatIntervalMs: parsePositiveInt(
      env.WS_HEARTBEAT_INTERVAL_MS,
      DEFAULT_WS_HEARTBEAT_INTERVAL_MS,
      1_000,
      300_000
    ),
  };
}

export interface WsHeartbeatSocket {
  readyState: number;
  OPEN: number;
  ping: () => void;
  terminate: () => void;
  on: (event: "pong" | "close", listener: () => void) => unknown;
}

export interface WsHeartbeatHandle {
  sweep: () => number;
  stop: () => void;
}

/**
 * Attaches ping/pong heartbeat monitoring to a WebSocketServer so stale or half-open
 * connections are terminated and their rate-limit concurrency slots are released.
 */
export function attachWsHeartbeat(
  wss: Pick<WebSocketServer, "clients" | "on">,
  intervalMs: number,
  onStale?: (ws: WsHeartbeatSocket) => void
): WsHeartbeatHandle {
  const aliveMap = new WeakMap<object, boolean>();

  const registerClient = (ws: WsHeartbeatSocket) => {
    aliveMap.set(ws, true);
    ws.on("pong", () => {
      aliveMap.set(ws, true);
    });
  };

  wss.on("connection", (ws: WebSocket) => {
    registerClient(ws as unknown as WsHeartbeatSocket);
  });

  const sweep = (): number => {
    let terminated = 0;
    for (const rawClient of wss.clients) {
      const ws = rawClient as unknown as WsHeartbeatSocket;
      if (ws.readyState !== ws.OPEN) continue;
      if (aliveMap.get(ws) === false) {
        terminated += 1;
        try {
          onStale?.(ws);
        } catch {
          // Ignore cleanup errors during stale sweep
        }
        try {
          ws.terminate();
        } catch {
          // Ignore terminate errors
        }
        continue;
      }
      aliveMap.set(ws, false);
      try {
        ws.ping();
      } catch {
        terminated += 1;
        try {
          onStale?.(ws);
        } catch {
          // Ignore cleanup errors
        }
        try {
          ws.terminate();
        } catch {
          // Ignore terminate errors
        }
      }
    }
    return terminated;
  };

  const timer = setInterval(sweep, intervalMs);
  if (typeof timer.unref === "function") {
    timer.unref();
  }

  const stop = () => {
    clearInterval(timer);
  };

  wss.on("close", stop);

  return { sweep, stop };
}

/**
 * Parses an incoming WebSocket message safely into a plain object while rejecting
 * oversized buffers, non-object JSON payloads, and prototype pollution keys.
 */
export function parseSafeWsJsonMessage(
  rawData: unknown,
  maxBytes = DEFAULT_WS_MAX_PAYLOAD_BYTES
): Record<string, unknown> | null {
  let text: string;
  if (typeof rawData === "string") {
    if (Buffer.byteLength(rawData, "utf8") > maxBytes) return null;
    text = rawData;
  } else if (Buffer.isBuffer(rawData)) {
    if (rawData.byteLength > maxBytes) return null;
    text = rawData.toString("utf8");
  } else if (rawData instanceof ArrayBuffer) {
    if (rawData.byteLength > maxBytes) return null;
    text = Buffer.from(rawData).toString("utf8");
  } else {
    text = String(rawData ?? "");
    if (Buffer.byteLength(text, "utf8") > maxBytes) return null;
  }

  let parsed: unknown;
  try {
    parsed = JSON.parse(text);
  } catch {
    return null;
  }

  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
    return null;
  }

  const proto = Object.getPrototypeOf(parsed);
  if (proto !== Object.prototype && proto !== null) {
    return null;
  }

  const obj = parsed as Record<string, unknown>;
  if (Object.prototype.hasOwnProperty.call(obj, "__proto__")) return null;
  if (Object.prototype.hasOwnProperty.call(obj, "constructor")) return null;
  if (Object.prototype.hasOwnProperty.call(obj, "prototype")) return null;
  return obj;
}

export interface WsSendableSocket {
  readyState: number;
  OPEN: number;
  send: (data: string) => void;
}

/**
 * Safely serializes and sends a JSON payload over a WebSocket connection.
 * Returns false and invokes onError if serialization or socket send fails,
 * preventing broken sockets from throwing uncaught errors.
 */
export function safeSendWsJson(
  ws: WsSendableSocket,
  payload: Record<string, unknown>,
  onError?: () => void
): boolean {
  if (ws.readyState !== ws.OPEN) return false;
  try {
    ws.send(JSON.stringify(payload));
    return true;
  } catch {
    onError?.();
    return false;
  }
}

