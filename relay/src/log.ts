// Tiny logger. SECURITY: callers must never pass headers, tokens, bodies, args or results.
function emit(level: string, msg: string, fields?: Record<string, string | number | boolean>): void {
  const line = JSON.stringify({ t: new Date().toISOString(), level, msg, ...fields });
  if (level === "error") console.error(line);
  else console.log(line);
}

export const log = {
  info: (msg: string, fields?: Record<string, string | number | boolean>) => emit("info", msg, fields),
  warn: (msg: string, fields?: Record<string, string | number | boolean>) => emit("warn", msg, fields),
  error: (msg: string, fields?: Record<string, string | number | boolean>) => emit("error", msg, fields),
};

/** Replace a token path segment so it never reaches logs. */
export function redactPath(path: string): string {
  return path.startsWith("/mcp/") ? "/mcp/***" : path;
}
