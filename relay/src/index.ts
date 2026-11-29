import { createServer, type IncomingMessage, type ServerResponse } from "node:http";
import type { Duplex } from "node:stream";
import { WebSocketServer } from "ws";
import { StreamableHTTPServerTransport } from "@modelcontextprotocol/sdk/server/streamableHttp.js";
import { bearerMatches, mcpAuthorized } from "./auth.js";
import { DeviceBridge } from "./device.js";
import { log, redactPath } from "./log.js";
import { createMcpServer } from "./mcp.js";
import { MAX_PAYLOAD_BYTES } from "./protocol.js";

const MCP_TOKEN = process.env.MCP_TOKEN ?? "";
const DEVICE_TOKEN = process.env.DEVICE_TOKEN ?? "";
const PORT = Number(process.env.PORT ?? "8080");

const problems: string[] = [];
if (MCP_TOKEN.length < 32) problems.push("MCP_TOKEN must be set and at least 32 characters");
if (DEVICE_TOKEN.length < 32) problems.push("DEVICE_TOKEN must be set and at least 32 characters");
if (MCP_TOKEN && MCP_TOKEN === DEVICE_TOKEN) problems.push("MCP_TOKEN and DEVICE_TOKEN must differ");
if (!Number.isInteger(PORT) || PORT < 1 || PORT > 65535) problems.push("PORT must be an integer from 1 to 65535");
if (problems.length > 0) {
  for (const p of problems) log.error(`invalid configuration: ${p}`);
  process.exit(1);
}

const MAX_BODY_BYTES = 1024 * 1024;
const bridge = new DeviceBridge();
const wss = new WebSocketServer({ noServer: true, maxPayload: MAX_PAYLOAD_BYTES });

function sendJson(res: ServerResponse, status: number, body: unknown, headers: Record<string, string> = {}): void {
  if (res.headersSent) return;
  res.writeHead(status, { "Content-Type": "application/json", ...headers });
  res.end(JSON.stringify(body));
}

class TooLarge extends Error {}

function readBody(req: IncomingMessage): Promise<string> {
  return new Promise((resolve, reject) => {
    const chunks: Buffer[] = [];
    let size = 0;
    req.on("data", (c: Buffer) => {
      size += c.length;
      if (size > MAX_BODY_BYTES) {
        reject(new TooLarge());
        req.pause();
        return;
      }
      chunks.push(c);
    });
    req.on("end", () => resolve(Buffer.concat(chunks).toString("utf8")));
    req.on("error", reject);
  });
}

async function handleMcp(req: IncomingMessage, res: ServerResponse, pathToken: string | undefined): Promise<void> {
  if (!mcpAuthorized(req.headers.authorization, pathToken, MCP_TOKEN)) {
    sendJson(res, 401, { error: "unauthorized" });
    return;
  }
  if (req.method !== "POST") {
    sendJson(res, 405, { error: "method not allowed" }, { Allow: "POST" });
    return;
  }
  let parsed: unknown;
  try {
    parsed = JSON.parse(await readBody(req));
  } catch (e) {
    if (e instanceof TooLarge) {
      sendJson(res, 413, { error: "payload too large" }, { Connection: "close" });
    } else {
      sendJson(res, 400, { jsonrpc: "2.0", error: { code: -32700, message: "Parse error" }, id: null });
    }
    return;
  }
  const server = createMcpServer(bridge);
  const transport = new StreamableHTTPServerTransport({ sessionIdGenerator: undefined, enableJsonResponse: true });
  res.on("close", () => {
    void transport.close();
    void server.close();
  });
  await server.connect(transport);
  await transport.handleRequest(req, res, parsed);
}

const httpServer = createServer((req, res) => {
  const start = Date.now();
  const url = new URL(req.url ?? "/", "http://localhost");
  const path = url.pathname;
  res.on("finish", () => {
    log.info("http", { method: req.method ?? "?", path: redactPath(path), status: res.statusCode, ms: Date.now() - start });
  });
  const run = async (): Promise<void> => {
    if (path === "/healthz" && req.method === "GET") {
      res.writeHead(200, { "Content-Type": "text/plain" });
      res.end("ok");
    } else if (path === "/mcp") {
      await handleMcp(req, res, undefined);
    } else if (path.startsWith("/mcp/") && path.indexOf("/", 5) === -1 && path.length > 5) {
      let tok = path.slice(5);
      try {
        tok = decodeURIComponent(tok);
      } catch {
        /* keep raw */
      }
      await handleMcp(req, res, tok);
    } else {
      sendJson(res, 404, { error: "not found" });
    }
  };
  run().catch(() => {
    log.error("request handler failed");
    sendJson(res, 500, { error: "internal" });
    if (!res.writableEnded) res.end();
  });
});

httpServer.on("upgrade", (req: IncomingMessage, socket: Duplex, head: Buffer) => {
  const path = new URL(req.url ?? "/", "http://localhost").pathname;
  const reject = (line: string): void => {
    socket.write(`HTTP/1.1 ${line}\r\n\r\n`);
    socket.destroy();
    log.info("http", { method: "UPGRADE", path: redactPath(path), status: parseInt(line, 10) });
  };
  if (path !== "/device") return reject("404 Not Found");
  if (!bearerMatches(req.headers.authorization, DEVICE_TOKEN)) return reject("401 Unauthorized");
  wss.handleUpgrade(req, socket, head, (ws) => bridge.attach(ws));
});

httpServer.listen(PORT, () => log.info("listening", { port: PORT }));

let shuttingDown = false;
function shutdown(): void {
  if (shuttingDown) return;
  shuttingDown = true;
  log.info("shutting down");
  bridge.close();
  wss.close();
  httpServer.close(() => process.exit(0));
  httpServer.closeAllConnections();
  setTimeout(() => process.exit(0), 3000).unref();
}
process.on("SIGTERM", shutdown);
process.on("SIGINT", shutdown);
