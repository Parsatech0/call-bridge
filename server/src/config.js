const DEFAULT_ICE_SERVERS = [{ urls: ["stun:stun.l.google.com:19302"] }];

function toInt(value, fallback) {
  const n = Number.parseInt(value ?? "", 10);
  return Number.isFinite(n) && n > 0 ? n : fallback;
}

function parseIceServers(raw) {
  if (!raw || typeof raw !== "string" || raw.trim() === "") return DEFAULT_ICE_SERVERS;
  const text = raw.trim();
  // Either a JSON array (supports TURN credentials) or a comma-separated list of URLs.
  if (text.startsWith("[")) {
    try {
      const parsed = JSON.parse(text);
      if (Array.isArray(parsed) && parsed.length > 0) {
        return parsed
          .map((entry) => {
            if (!entry || typeof entry !== "object") return null;
            const urls = entry.urls ?? entry.url;
            const list = Array.isArray(urls) ? urls.filter((u) => typeof u === "string") : typeof urls === "string" ? [urls] : [];
            if (list.length === 0) return null;
            const server = { urls: list };
            if (typeof entry.username === "string") server.username = entry.username;
            if (typeof entry.credential === "string") server.credential = entry.credential;
            if (typeof entry.password === "string" && !server.credential) server.credential = entry.password;
            return server;
          })
          .filter(Boolean);
      }
    } catch {
      // fall through to comma-separated parsing
    }
  }
  const urls = text
    .split(",")
    .map((s) => s.trim())
    .filter(Boolean);
  return urls.length > 0 ? urls.map((u) => ({ urls: [u] })) : DEFAULT_ICE_SERVERS;
}

export function loadConfig(env = process.env) {
  return {
    host: env.HOST || "0.0.0.0",
    port: toInt(env.PORT, 8787),
    roomTtlMs: toInt(env.ROOM_TTL_MINUTES, 720) * 60_000,
    maxRooms: toInt(env.MAX_ROOMS, 500),
    heartbeatMs: toInt(env.HEARTBEAT_MS, 30_000),
    maxPayloadBytes: toInt(env.MAX_WS_PAYLOAD_BYTES, 256 * 1024),
    maxHttpBodyBytes: toInt(env.MAX_HTTP_BODY_BYTES, 16 * 1024),
    iceServers: parseIceServers(env.ICE_SERVERS),
  };
}

export { DEFAULT_ICE_SERVERS };
