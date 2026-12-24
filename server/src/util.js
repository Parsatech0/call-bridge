import { randomBytes } from "node:crypto";

/** URL-safe random token. */
export function randomToken(bytes = 24) {
  return randomBytes(bytes).toString("base64url");
}

export function nowMs() {
  return Date.now();
}

/** Send a JSON message over an open WebSocket without throwing. */
export function safeSend(ws, obj) {
  if (!ws || ws.readyState !== 1) return false;
  try {
    ws.send(JSON.stringify(obj));
    return true;
  } catch {
    return false;
  }
}

export function isNonEmptyString(value) {
  return typeof value === "string" && value.trim().length > 0;
}

export function cleanText(value, maxLength, fallback = "") {
  if (typeof value !== "string") return fallback;
  const trimmed = value.trim().slice(0, maxLength);
  return trimmed.length > 0 ? trimmed : fallback;
}
