import http from "node:http";
import { WebSocketServer } from "ws";
import { Bridge } from "./bridge.js";

const JSON_HEADERS = { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" };

function sendJson(res, status, body) {
  const text = JSON.stringify(body);
  res.writeHead(status, { ...JSON_HEADERS, "content-length": Buffer.byteLength(text) });
  res.end(text);
}

function readJsonBody(req, limitBytes) {
  return new Promise((resolve) => {
    const chunks = [];
    let size = 0;
    let done = false;
    const finish = (result) => {
      if (done) return;
      done = true;
      resolve(result);
    };
    req.on("data", (chunk) => {
      size += chunk.length;
      if (size > limitBytes) {
        finish({ ok: false, status: 413, error: "payload_too_large" });
        req.resume();
        return;
      }
      chunks.push(chunk);
    });
    req.on("end", () => {
      if (size === 0) return finish({ ok: true, body: {} });
      try {
        const parsed = JSON.parse(Buffer.concat(chunks).toString("utf8"));
        if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
          return finish({ ok: false, status: 400, error: "bad_json" });
        }
        finish({ ok: true, body: parsed });
      } catch {
        finish({ ok: false, status: 400, error: "bad_json" });
      }
    });
    req.on("error", () => finish({ ok: false, status: 400, error: "bad_request" }));
  });
}

async function handleHttp(req, res, bridge, config, startedAt) {
  let url;
  try {
    url = new URL(req.url, "http://localhost");
  } catch {
    return sendJson(res, 400, { ok: false, error: "bad_request" });
  }

  if (req.method === "GET" && url.pathname === "/health") {
    return sendJson(res, 200, {
      ok: true,
      name: "call-bridge",
      rooms: bridge.rooms.size,
      uptimeSeconds: Math.round((Date.now() - startedAt) / 1000),
    });
  }

  if (req.method === "GET" && url.pathname === "/") {
    return sendJson(res, 200, {
      ok: true,
      name: "call-bridge",
      description: "Pairing + WebRTC signaling server for CallBridge (Android line phone -> iPhone receiver)",
      websocket: "/ws",
      endpoints: ["GET /health", "POST /api/v1/hooks/call"],
    });
  }

  if (req.method === "POST" && url.pathname === "/api/v1/hooks/call") {
    const match = /^Bearer\s+(.+)$/i.exec(req.headers.authorization || "");
    const token = match ? match[1].trim() : "";
    if (!token) return sendJson(res, 401, { ok: false, error: "missing_token" });
    const parsed = await readJsonBody(req, config.maxHttpBodyBytes);
    if (!parsed.ok) return sendJson(res, parsed.status, { ok: false, error: parsed.error });
    const result = bridge.startCallFromHook(token, parsed.body);
    return sendJson(res, result.status, result.body);
  }

  if (req.method === "OPTIONS") {
    res.writeHead(204, { "access-control-allow-origin": "*", "access-control-allow-headers": "authorization, content-type", "access-control-allow-methods": "GET, POST, OPTIONS" });
    return res.end();
  }

  return sendJson(res, 404, { ok: false, error: "not_found" });
}

/**
 * Create the HTTP + WebSocket server (does not listen until `listen()` is called).
 */
export function createBridgeServer({ config, log = console }) {
  const startedAt = Date.now();
  const bridge = new Bridge({ config, log });

  const httpServer = http.createServer((req, res) => {
    handleHttp(req, res, bridge, config, startedAt).catch((error) => {
      log.error?.("[http] unhandled error:", error);
      if (!res.headersSent) sendJson(res, 500, { ok: false, error: "internal_error" });
      else res.end();
    });
  });

  const wss = new WebSocketServer({ noServer: true, maxPayload: config.maxPayloadBytes });

  httpServer.on("upgrade", (req, socket, head) => {
    let pathname = "";
    try {
      pathname = new URL(req.url, "http://localhost").pathname;
    } catch {
      socket.destroy();
      return;
    }
    if (pathname !== "/ws" && pathname !== "/") {
      socket.write("HTTP/1.1 404 Not Found\r\nConnection: close\r\n\r\n");
      socket.destroy();
      return;
    }
    wss.handleUpgrade(req, socket, head, (ws) => wss.emit("connection", ws, req));
  });

  wss.on("connection", (ws) => {
    ws.isAlive = true;
    ws.meta = null;
    ws.on("pong", () => {
      ws.isAlive = true;
    });
    ws.on("message", (data, isBinary) => bridge.onMessage(ws, data, isBinary));
    ws.on("close", () => bridge.handleClose(ws));
    ws.on("error", (error) => log.warn?.(`[ws] socket error: ${error.message}`));
  });

  const heartbeat = setInterval(() => {
    for (const ws of wss.clients) {
      if (ws.isAlive === false) {
        ws.terminate();
        continue;
      }
      ws.isAlive = false;
      try {
        ws.ping();
      } catch {
        // ignore
      }
    }
  }, config.heartbeatMs);
  heartbeat.unref?.();
  bridge.startSweeper();

  return {
    bridge,
    httpServer,
    wss,
    listen() {
      return new Promise((resolve, reject) => {
        const onError = (error) => reject(error);
        httpServer.once("error", onError);
        httpServer.listen(config.port, config.host, () => {
          httpServer.off("error", onError);
          resolve(httpServer.address());
        });
      });
    },
    async close() {
      clearInterval(heartbeat);
      bridge.shutdown();
      for (const ws of wss.clients) {
        try {
          ws.terminate();
        } catch {
          // ignore
        }
      }
      await new Promise((resolve) => wss.close(() => resolve()));
      await new Promise((resolve) => {
        httpServer.close(() => resolve());
        httpServer.closeAllConnections?.();
      });
    },
  };
}
