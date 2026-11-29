import { createHash, timingSafeEqual } from "node:crypto";

function digest(s: string): Buffer {
  return createHash("sha256").update(s).digest();
}

export function safeEqual(a: string, b: string): boolean {
  return timingSafeEqual(digest(a), digest(b));
}

export function bearerMatches(header: string | undefined, token: string): boolean {
  if (!header) return false;
  const m = /^Bearer (.+)$/i.exec(header);
  return m !== null && safeEqual(m[1] ?? "", token);
}

export function mcpAuthorized(authHeader: string | undefined, pathToken: string | undefined, mcpToken: string): boolean {
  const a = bearerMatches(authHeader, mcpToken);
  const b = pathToken !== undefined && safeEqual(pathToken, mcpToken);
  return a || b;
}
