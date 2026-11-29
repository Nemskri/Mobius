// Mirror of protocol/PROTOCOL.md (v1). Keep the two in sync.

export const PROTOCOL_VERSION = 1;

export const CLOSE_BAD_VERSION = 4000;
export const CLOSE_REPLACED = 4001;
export const CLOSE_MALFORMED = 4002;

export const DEVICE_ACTION_TIMEOUT_MS = 15_000;
export const RELAY_TIMEOUT_MS = 20_000;
export const RELAY_CONFIRMABLE_TIMEOUT_MS = 80_000;
export const PING_INTERVAL_MS = 25_000;
export const PONG_DEADLINE_MS = 60_000;
export const MAX_PAYLOAD_BYTES = 4 * 1024 * 1024;

export type ToolName =
  | "navigate"
  | "read_page"
  | "click"
  | "type"
  | "scroll"
  | "screenshot"
  | "get_url_and_title";

export type ScrollDirection = "up" | "down" | "left" | "right";

export interface ToolArgs {
  navigate: { url: string };
  read_page: Record<string, never>;
  click: { ref: string };
  type: { ref: string; text: string; submit?: boolean };
  scroll: { direction: ScrollDirection; amount?: number };
  screenshot: Record<string, never>;
  get_url_and_title: Record<string, never>;
}

export interface ToolResults {
  navigate: { url: string; title: string };
  read_page: { url: string; title: string; tree: string; truncated: boolean; refCount: number };
  click: { ok: true; navigated: boolean };
  type: { ok: true };
  scroll: { scrollX: number; scrollY: number };
  screenshot: { mime: "image/jpeg"; data: string; width: number; height: number };
  get_url_and_title: { url: string; title: string };
}

export type ErrorCode =
  | "DEVICE_OFFLINE"
  | "TIMEOUT"
  | "BAD_ARGS"
  | "REF_NOT_FOUND"
  | "NAV_ERROR"
  | "BLOCKED_BY_ALLOWLIST"
  | "USER_DECLINED"
  | "BUSY"
  | "INTERNAL";

export interface HelloMessage {
  type: "hello";
  v: number;
  app: string;
}

export interface RequestMessage<T extends ToolName = ToolName> {
  type: "req";
  id: string;
  tool: T;
  args: ToolArgs[T];
  timeoutMs: number;
}

export interface ResponseOk<T extends ToolName = ToolName> {
  type: "res";
  id: string;
  ok: true;
  result: ToolResults[T];
}

export interface ResponseErr {
  type: "res";
  id: string;
  ok: false;
  error: { code: ErrorCode; message: string };
}

export type ResponseMessage = ResponseOk | ResponseErr;
export type DeviceMessage = HelloMessage | ResponseMessage;
export type RelayMessage = RequestMessage;

export function relayTimeoutFor(tool: ToolName): number {
  return tool === "click" || tool === "type" ? RELAY_CONFIRMABLE_TIMEOUT_MS : RELAY_TIMEOUT_MS;
}
