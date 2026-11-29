import { randomUUID } from "node:crypto";
import type { WebSocket } from "ws";
import {
  CLOSE_BAD_VERSION,
  CLOSE_MALFORMED,
  CLOSE_REPLACED,
  DEVICE_ACTION_TIMEOUT_MS,
  PING_INTERVAL_MS,
  PONG_DEADLINE_MS,
  PROTOCOL_VERSION,
  relayTimeoutFor,
  type ErrorCode,
  type RequestMessage,
  type ToolName,
} from "./protocol.js";
import { log } from "./log.js";

const HELLO_TIMEOUT_MS = 10_000;

export type CallResult =
  | { ok: true; result: unknown }
  | { ok: false; error: { code: ErrorCode; message: string } };

interface Pending {
  id: string;
  resolve: (r: CallResult) => void;
  timer: NodeJS.Timeout;
}

const offline = (message: string): CallResult => ({ ok: false, error: { code: "DEVICE_OFFLINE", message } });

export class DeviceBridge {
  private ws: WebSocket | null = null;
  private online = false;
  private pending: Pending | null = null;
  private chain: Promise<unknown> = Promise.resolve();
  private timers = new Map<WebSocket, NodeJS.Timeout[]>();

  attach(ws: WebSocket): void {
    const old = this.ws;
    if (old) {
      log.info("device replaced", { code: CLOSE_REPLACED });
      this.failPending(offline("Phone disconnected during the request."));
      this.online = false;
      this.ws = null;
      this.clearTimers(old);
      old.close(CLOSE_REPLACED, "replaced");
    }
    this.ws = ws;
    this.online = false;
    log.info("device connected");

    let lastPong = Date.now();
    const helloTimer = setTimeout(() => {
      if (!this.online) ws.close(CLOSE_MALFORMED, "no hello");
    }, HELLO_TIMEOUT_MS);
    const pingTimer = setInterval(() => {
      if (Date.now() - lastPong > PONG_DEADLINE_MS) {
        ws.terminate();
        return;
      }
      try {
        ws.ping();
      } catch {
        ws.terminate();
      }
    }, PING_INTERVAL_MS);
    this.timers.set(ws, [helloTimer, pingTimer]);
    ws.on("pong", () => {
      lastPong = Date.now();
    });

    ws.on("message", (data, isBinary) => {
      if (this.ws !== ws) return;
      if (isBinary) {
        ws.close(CLOSE_MALFORMED, "binary frame");
        return;
      }
      let msg: unknown;
      try {
        msg = JSON.parse(data.toString("utf8"));
      } catch {
        ws.close(CLOSE_MALFORMED, "not json");
        return;
      }
      if (typeof msg !== "object" || msg === null) {
        ws.close(CLOSE_MALFORMED, "bad frame");
        return;
      }
      const m = msg as Record<string, unknown>;
      if (m.type === "hello") {
        if (m.v !== PROTOCOL_VERSION) {
          ws.close(CLOSE_BAD_VERSION, "unsupported version");
          return;
        }
        this.online = true;
        clearTimeout(helloTimer);
        log.info("device online");
      } else if (m.type === "res") {
        if (!this.online) {
          ws.close(CLOSE_MALFORMED, "res before hello");
          return;
        }
        this.handleRes(m);
      } else {
        ws.close(CLOSE_MALFORMED, "unknown type");
      }
    });

    ws.on("error", () => {
      /* close follows */
    });
    ws.on("close", (code) => {
      this.clearTimers(ws);
      if (this.ws === ws) {
        this.ws = null;
        this.online = false;
        log.info("device disconnected", { code });
        this.failPending(offline("Phone disconnected during the request."));
      }
    });
  }

  private clearTimers(ws: WebSocket): void {
    const t = this.timers.get(ws);
    if (t) {
      clearTimeout(t[0]);
      clearInterval(t[1]);
      this.timers.delete(ws);
    }
  }

  private handleRes(m: Record<string, unknown>): void {
    const p = this.pending;
    if (!p || m.id !== p.id) return; // late/unknown
    clearTimeout(p.timer);
    this.pending = null;
    if (m.ok === true) {
      p.resolve({ ok: true, result: m.result });
    } else {
      const e = m.error as { code?: unknown; message?: unknown } | undefined;
      const code = typeof e?.code === "string" ? (e.code as ErrorCode) : "INTERNAL";
      const message = typeof e?.message === "string" ? e.message : "Malformed response from phone.";
      p.resolve({ ok: false, error: { code, message } });
    }
  }

  private failPending(r: CallResult): void {
    const p = this.pending;
    if (!p) return;
    clearTimeout(p.timer);
    this.pending = null;
    p.resolve(r);
  }

  call(tool: ToolName, args: object): Promise<CallResult> {
    const run = (): Promise<CallResult> => this.send(tool, args);
    const next = this.chain.then(run, run);
    this.chain = next.catch(() => undefined);
    return next;
  }

  private send(tool: ToolName, args: object): Promise<CallResult> {
    const ws = this.ws;
    if (!ws || !this.online) {
      return Promise.resolve(offline("No phone connected. Open Mobius on the phone and start a session."));
    }
    const id = randomUUID();
    const req = { type: "req", id, tool, args, timeoutMs: DEVICE_ACTION_TIMEOUT_MS } as RequestMessage;
    return new Promise<CallResult>((resolve) => {
      const timer = setTimeout(() => {
        if (this.pending?.id === id) this.pending = null;
        resolve({ ok: false, error: { code: "TIMEOUT", message: "The phone did not respond in time." } });
      }, relayTimeoutFor(tool));
      this.pending = { id, resolve, timer };
      try {
        ws.send(JSON.stringify(req));
      } catch {
        this.failPending(offline("Phone disconnected during the request."));
      }
    });
  }

  close(): void {
    const ws = this.ws;
    this.failPending(offline("Relay shutting down."));
    if (ws) {
      this.clearTimers(ws);
      ws.close(1001, "shutdown");
    }
  }
}
