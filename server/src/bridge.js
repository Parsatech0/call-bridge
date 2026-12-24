import { randomInt, randomUUID } from "node:crypto";
import { cleanText, isNonEmptyString, nowMs, randomToken, safeSend } from "./util.js";

const PAIR_CODE_TRIES = 100;
const CALLER_MAX_LENGTH = 64;
const DEVICE_NAME_MAX_LENGTH = 48;
const CALL_ID_MAX_LENGTH = 80;
const MAX_SIGNAL_BYTES = 128 * 1024;

/**
 * Core state machine of CallBridge: pairing rooms, call lifecycle and WebRTC
 * signaling relay. Transport-agnostic: every peer is a `ws` WebSocket.
 *
 * Room roles:
 *   - "line"     : the Android phone that owns the SIM line (creates the room)
 *   - "receiver" : the iPhone that should ring (joins with the 6-digit code)
 */
export class Bridge {
  constructor({ config, log = console }) {
    this.config = config;
    this.log = log;
    this.rooms = new Map(); // code -> Room
    this.tokens = new Map(); // token -> { code, role }
    this.sweeper = null;
  }

  startSweeper() {
    if (this.sweeper) return;
    this.sweeper = setInterval(() => this.sweepExpired(), 60_000);
    this.sweeper.unref?.();
  }

  stopSweeper() {
    if (this.sweeper) {
      clearInterval(this.sweeper);
      this.sweeper = null;
    }
  }

  sweepExpired() {
    const now = nowMs();
    for (const room of [...this.rooms.values()]) {
      if (room.expiresAt <= now) this.destroyRoom(room.code, "room_expired");
    }
  }

  shutdown() {
    this.stopSweeper();
    for (const room of [...this.rooms.values()]) {
      this.destroyRoom(room.code, "server_shutdown");
    }
  }

  // ---------------------------------------------------------------- helpers

  peerInfo(peer) {
    return { role: peer.role, deviceName: peer.deviceName, online: peer.online };
  }

  callInfo(call) {
    return { callId: call.callId, caller: call.caller, state: call.state, startedAt: call.startedAt };
  }

  otherPeer(room, role) {
    return role === "line" ? room.receiver : room.line;
  }

  sendError(ws, code, message) {
    safeSend(ws, { type: "error", code, message });
  }

  makePeer(role, token, deviceName, ws) {
    const fallback = role === "line" ? "Android" : "iPhone";
    return {
      role,
      token,
      deviceName: cleanText(deviceName, DEVICE_NAME_MAX_LENGTH, fallback),
      ws,
      online: true,
      connectedAt: nowMs(),
    };
  }

  attach(ws, room, peer) {
    ws.meta = { code: room.code, role: peer.role };
    peer.ws = ws;
    peer.online = true;
  }

  destroyRoom(code, reason) {
    const room = this.rooms.get(code);
    if (!room) return;
    this.rooms.delete(code);
    for (const peer of [room.line, room.receiver]) {
      if (!peer) continue;
      this.tokens.delete(peer.token);
      const ws = peer.ws;
      peer.ws = null;
      peer.online = false;
      if (ws) {
        ws.meta = null;
        safeSend(ws, { type: "room.closed", reason });
        try {
          ws.close(4000, reason);
        } catch {
          // ignore
        }
      }
    }
    this.log.info?.(`[room] closed ${code} (${reason}, rooms=${this.rooms.size})`);
  }

  refreshRoom(room) {
    room.expiresAt = nowMs() + this.config.roomTtlMs;
  }

  // ------------------------------------------------------------- pairing API

  createRoom(ws, msg) {
    if (ws.meta) return this.sendError(ws, "already_paired", "این اتصال از قبل داخل یک اتاق است");
    if (this.rooms.size >= this.config.maxRooms) {
      return this.sendError(ws, "server_busy", "ظرفیت سرور پر است؛ کمی بعد دوباره تلاش کنید");
    }
    let code = null;
    for (let i = 0; i < PAIR_CODE_TRIES; i += 1) {
      const candidate = String(randomInt(0, 1_000_000)).padStart(6, "0");
      if (!this.rooms.has(candidate)) {
        code = candidate;
        break;
      }
    }
    if (!code) return this.sendError(ws, "server_busy", "کد جفت‌سازی آزاد پیدا نشد؛ دوباره تلاش کنید");

    const token = `ln_${randomToken()}`;
    const room = {
      code,
      roomId: `room_${randomUUID()}`,
      createdAt: nowMs(),
      expiresAt: nowMs() + this.config.roomTtlMs,
      line: this.makePeer("line", token, msg.deviceName, ws),
      receiver: null,
      call: null,
    };
    this.rooms.set(code, room);
    this.tokens.set(token, { code, role: "line" });
    this.attach(ws, room, room.line);
    safeSend(ws, {
      type: "pair.created",
      code,
      roomId: room.roomId,
      role: "line",
      token,
      deviceName: room.line.deviceName,
      expiresAt: room.expiresAt,
      iceServers: this.config.iceServers,
      peer: null,
    });
    this.log.info?.(`[pair] room ${code} created by line "${room.line.deviceName}" (rooms=${this.rooms.size})`);
  }

  joinRoom(ws, msg) {
    if (ws.meta) return this.sendError(ws, "already_paired", "این اتصال از قبل داخل یک اتاق است");
    const code = cleanText(msg.code, 12);
    const room = /^\d{4,8}$/.test(code) ? this.rooms.get(code) : null;
    if (!room || room.expiresAt <= nowMs()) {
      return this.sendError(ws, "room_not_found", "کد جفت‌سازی پیدا نشد یا منقضی شده است");
    }
    if (room.receiver) {
      return this.sendError(ws, "room_full", "این اتاق قبلاً به یک گوشی گیرنده وصل شده است");
    }
    const token = `rc_${randomToken()}`;
    room.receiver = this.makePeer("receiver", token, msg.deviceName, ws);
    this.tokens.set(token, { code: room.code, role: "receiver" });
    this.attach(ws, room, room.receiver);
    safeSend(ws, {
      type: "paired",
      code: room.code,
      roomId: room.roomId,
      role: "receiver",
      token,
      deviceName: room.receiver.deviceName,
      expiresAt: room.expiresAt,
      iceServers: this.config.iceServers,
      peer: this.peerInfo(room.line),
      call: room.call ? this.callInfo(room.call) : null,
    });
    if (room.line.ws) safeSend(room.line.ws, { type: "peer.joined", peer: this.peerInfo(room.receiver) });
    this.log.info?.(`[pair] room ${room.code} joined by receiver "${room.receiver.deviceName}"`);
  }

  resume(ws, msg) {
    if (ws.meta) return this.sendError(ws, "already_paired", "این اتصال از قبل داخل یک اتاق است");
    const token = typeof msg.token === "string" ? msg.token : "";
    const entry = this.tokens.get(token);
    const room = entry ? this.rooms.get(entry.code) : null;
    if (!entry || !room || room.expiresAt <= nowMs()) {
      return this.sendError(ws, "invalid_token", "اتصال قبلی معتبر نیست؛ دوباره جفت‌سازی کنید");
    }
    const peer = room[entry.role];
    if (!peer || peer.token !== token) {
      return this.sendError(ws, "invalid_token", "اتصال قبلی معتبر نیست؛ دوباره جفت‌سازی کنید");
    }
    const oldWs = peer.ws;
    if (oldWs && oldWs !== ws) {
      oldWs.meta = null;
      try {
        oldWs.close(4001, "replaced");
      } catch {
        // ignore
      }
    }
    this.refreshRoom(room);
    this.attach(ws, room, peer);
    const other = this.otherPeer(room, entry.role);
    safeSend(ws, {
      type: "resumed",
      code: room.code,
      roomId: room.roomId,
      role: entry.role,
      token,
      deviceName: peer.deviceName,
      expiresAt: room.expiresAt,
      iceServers: this.config.iceServers,
      peer: other ? this.peerInfo(other) : null,
      call: room.call ? this.callInfo(room.call) : null,
    });
    if (other?.ws) safeSend(other.ws, { type: "peer.joined", peer: this.peerInfo(peer) });
    this.log.info?.(`[pair] room ${room.code} resumed by ${entry.role}`);
  }

  // ------------------------------------------------------------ call lifecycle

  /**
   * Start ringing the receiver. Used both by the line device (`call.start`) and
   * by the external HTTP hook (SIP/telephony integration).
   * @returns {{ok: true, call: object} | {error: string}}
   */
  startCall(room, { caller, callId } = {}) {
    const receiver = room.receiver;
    if (!receiver || !receiver.online || !receiver.ws) return { error: "receiver_offline" };
    if (room.call) return { error: "call_in_progress" };
    const id = isNonEmptyString(callId) ? cleanText(callId, CALL_ID_MAX_LENGTH) : `c_${randomUUID()}`;
    const call = {
      callId: id,
      caller: cleanText(caller, CALLER_MAX_LENGTH, "نامشخص"),
      state: "ringing",
      startedAt: nowMs(),
      from: "line",
    };
    room.call = call;
    this.refreshRoom(room);
    if (room.line.ws) safeSend(room.line.ws, { type: "call.ringing", callId: id, caller: call.caller });
    safeSend(receiver.ws, { type: "call.incoming", callId: id, caller: call.caller, from: "line" });
    this.log.info?.(`[call] room ${room.code}: ringing ${id} (caller=${call.caller})`);
    return { ok: true, call };
  }

  acceptCall(ws, room, role, msg) {
    if (role !== "receiver") return this.sendError(ws, "forbidden", "فقط گوشی گیرنده می‌تواند تماس را پاسخ دهد");
    const call = room.call;
    if (!call || call.callId !== msg.callId) return this.sendError(ws, "no_call", "تماس فعالی با این شناسه وجود ندارد");
    if (call.state !== "ringing") return; // duplicate accept: ignore
    call.state = "connected";
    call.answeredAt = nowMs();
    if (room.line.ws) safeSend(room.line.ws, { type: "call.accepted", callId: call.callId });
    this.log.info?.(`[call] room ${room.code}: accepted ${call.callId}`);
  }

  rejectCall(ws, room, role, msg) {
    if (role !== "receiver") return this.sendError(ws, "forbidden", "فقط گوشی گیرنده می‌تواند تماس را رد کند");
    const call = room.call;
    if (!call || call.callId !== msg.callId) return; // already gone
    room.call = null;
    const reason = cleanText(msg.reason, 24, "declined");
    if (room.line.ws) safeSend(room.line.ws, { type: "call.rejected", callId: call.callId, reason });
    this.log.info?.(`[call] room ${room.code}: rejected ${call.callId} (${reason})`);
  }

  endCall(ws, room, role, msg) {
    const call = room.call;
    if (!call || call.callId !== msg.callId) return; // already ended
    room.call = null;
    const other = this.otherPeer(room, role);
    const reason = role === "line" && call.state === "ringing" ? "canceled" : "hangup";
    if (other?.ws) safeSend(other.ws, { type: "call.ended", callId: call.callId, reason, by: role });
    this.log.info?.(`[call] room ${room.code}: ended ${call.callId} by ${role} (${reason})`);
  }

  relaySignal(ws, room, role, msg) {
    const call = room.call;
    if (!call || call.callId !== msg.callId) return this.sendError(ws, "no_call", "تماس فعالی با این شناسه وجود ندارد");
    const signal = msg.signal;
    if (!signal || typeof signal !== "object" || Array.isArray(signal)) {
      return this.sendError(ws, "bad_message", "ساختار سیگنال WebRTC نامعتبر است");
    }
    let size = 0;
    try {
      size = Buffer.byteLength(JSON.stringify(signal));
    } catch {
      return this.sendError(ws, "bad_message", "سیگنال WebRTC قابل ارسال نیست");
    }
    if (size > MAX_SIGNAL_BYTES) return this.sendError(ws, "signal_too_large", "سیگنال WebRTC بیش از حد بزرگ است");
    const other = this.otherPeer(room, role);
    if (!other?.ws) return this.sendError(ws, "peer_offline", "طرف مقابل به سرور وصل نیست");
    safeSend(other.ws, { type: "webrtc.signal", callId: call.callId, from: role, signal });
  }

  // -------------------------------------------------------- external HTTP hook

  /**
   * Ring the receiver through the HTTP hook. Auth uses the line device's token,
   * which is exactly what a SIP bridge / telephony adapter needs.
   */
  startCallFromHook(token, body) {
    const entry = this.tokens.get(typeof token === "string" ? token : "");
    if (!entry || entry.role !== "line") return { status: 401, body: { ok: false, error: "invalid_token" } };
    const room = this.rooms.get(entry.code);
    if (!room) return { status: 404, body: { ok: false, error: "room_not_found" } };
    const payload = body && typeof body === "object" ? body : {};
    const result = this.startCall(room, { caller: payload.caller, callId: payload.callId });
    if (result.error) return { status: 409, body: { ok: false, error: result.error } };
    return { status: 200, body: { ok: true, callId: result.call.callId } };
  }

  // -------------------------------------------------------------- WS dispatch

  handleClose(ws) {
    const meta = ws.meta;
    if (!meta) return;
    ws.meta = null;
    const room = this.rooms.get(meta.code);
    if (!room) return;
    const peer = room[meta.role];
    if (!peer || peer.ws !== ws) return; // superseded by a newer connection
    peer.ws = null;
    peer.online = false;
    const other = this.otherPeer(room, meta.role);
    if (room.call) {
      const call = room.call;
      room.call = null;
      if (other?.ws) safeSend(other.ws, { type: "call.ended", callId: call.callId, reason: "peer_disconnected" });
    }
    if (other?.ws) safeSend(other.ws, { type: "peer.left", peer: this.peerInfo(peer) });
    this.log.info?.(`[pair] room ${room.code}: ${meta.role} disconnected`);
  }

  onMessage(ws, data, isBinary = false) {
    if (isBinary) return this.sendError(ws, "bad_message", "فقط پیام متنی JSON پشتیبانی می‌شود");
    let msg;
    try {
      msg = JSON.parse(data.toString("utf8"));
    } catch {
      return this.sendError(ws, "bad_json", "پیام JSON نامعتبر است");
    }
    if (!msg || typeof msg !== "object" || Array.isArray(msg) || typeof msg.type !== "string") {
      return this.sendError(ws, "bad_message", "پیام باید یک شیء JSON با فیلد type باشد");
    }

    const meta = ws.meta;
    if (!meta) {
      switch (msg.type) {
        case "pair.create":
          return this.createRoom(ws, msg);
        case "pair.join":
          return this.joinRoom(ws, msg);
        case "resume":
          return this.resume(ws, msg);
        case "ping":
          return safeSend(ws, { type: "pong" });
        default:
          return this.sendError(ws, "not_attached", "ابتدا جفت‌سازی یا اتصال مجدد انجام دهید");
      }
    }

    const room = this.rooms.get(meta.code);
    if (!room) return this.sendError(ws, "room_not_found", "اتاق دیگر وجود ندارد؛ دوباره جفت‌سازی کنید");
    const role = meta.role;

    switch (msg.type) {
      case "ping":
        return safeSend(ws, { type: "pong" });
      case "call.start": {
        if (role !== "line") return this.sendError(ws, "forbidden", "فقط گوشی خط‌دار می‌تواند تماس را شروع کند");
        const result = this.startCall(room, { caller: msg.caller, callId: msg.callId });
        if (result.error) {
          safeSend(ws, { type: "call.failed", callId: msg.callId ?? null, reason: result.error });
        }
        return;
      }
      case "call.accept":
        return this.acceptCall(ws, room, role, msg);
      case "call.reject":
        return this.rejectCall(ws, room, role, msg);
      case "call.end":
        return this.endCall(ws, room, role, msg);
      case "webrtc.signal":
        return this.relaySignal(ws, room, role, msg);
      default:
        return this.sendError(ws, "unknown_type", `نوع پیام ناشناخته است: ${msg.type}`);
    }
  }
}
