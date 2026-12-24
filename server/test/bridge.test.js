import test, { after, afterEach, before } from "node:test";
import assert from "node:assert/strict";
import { WebSocket } from "ws";
import { loadConfig } from "../src/config.js";
import { createBridgeServer } from "../src/server.js";

const QUIET_LOG = { info() {}, warn() {}, error() {} };

class Client {
  constructor(ws) {
    this.ws = ws;
    this.queue = [];
    this.waiters = [];
    this.closeInfo = null;
    ws.on("message", (data) => {
      let msg;
      try {
        msg = JSON.parse(data.toString());
      } catch {
        return;
      }
      const index = this.waiters.findIndex((w) => w.predicate(msg));
      if (index >= 0) {
        const [waiter] = this.waiters.splice(index, 1);
        clearTimeout(waiter.timer);
        waiter.resolve(msg);
      } else {
        this.queue.push(msg);
      }
    });
    ws.on("close", (code, reason) => {
      this.closeInfo = { code, reason: reason.toString() };
    });
  }

  static connect(url) {
    return new Promise((resolve, reject) => {
      const ws = new WebSocket(url);
      ws.once("open", () => resolve(new Client(ws)));
      ws.once("error", reject);
    });
  }

  send(obj) {
    this.ws.send(JSON.stringify(obj));
  }

  next(predicate = () => true, timeoutMs = 1500) {
    const index = this.queue.findIndex(predicate);
    if (index >= 0) return Promise.resolve(this.queue.splice(index, 1)[0]);
    return new Promise((resolve, reject) => {
      const waiter = { predicate, resolve, timer: null };
      waiter.timer = setTimeout(() => {
        const i = this.waiters.indexOf(waiter);
        if (i >= 0) this.waiters.splice(i, 1);
        reject(new Error(`Timed out waiting for message. queued=${JSON.stringify(this.queue)}`));
      }, timeoutMs);
      this.waiters.push(waiter);
    });
  }

  nextType(type, timeoutMs) {
    return this.next((m) => m.type === type, timeoutMs);
  }

  closed(timeoutMs = 1500) {
    if (this.closeInfo) return Promise.resolve(this.closeInfo);
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error("Timed out waiting for close")), timeoutMs);
      this.ws.once("close", (code, reason) => {
        clearTimeout(timer);
        resolve({ code, reason: reason.toString() });
      });
    });
  }

  close() {
    try {
      this.ws.close();
    } catch {
      // ignore
    }
  }
}

let server;
let wsUrl;
let httpUrl;
const openClients = [];

before(async () => {
  const config = { ...loadConfig({}), host: "127.0.0.1", port: 0, roomTtlMs: 60_000 };
  server = createBridgeServer({ config, log: QUIET_LOG });
  const address = await server.listen();
  wsUrl = `ws://127.0.0.1:${address.port}/ws`;
  httpUrl = `http://127.0.0.1:${address.port}`;
});

afterEach(() => {
  while (openClients.length > 0) openClients.pop().close();
});

after(async () => {
  await server.close();
});

async function connect() {
  const client = await Client.connect(wsUrl);
  openClients.push(client);
  return client;
}

async function createPairedRoom({ callerName = "Pixel 8", receiverName = "iPhone 15" } = {}) {
  const line = await connect();
  line.send({ type: "pair.create", deviceName: callerName });
  const created = await line.nextType("pair.created");

  const receiver = await connect();
  receiver.send({ type: "pair.join", code: created.code, deviceName: receiverName });
  const paired = await receiver.nextType("paired");
  const joined = await line.nextType("peer.joined");
  return { line, receiver, created, paired, joined, code: created.code, lineToken: created.token, receiverToken: paired.token };
}

async function startDemoCall(room, caller = "09121234567") {
  const callId = "c_test-1";
  room.line.send({ type: "call.start", callId, caller });
  const ringing = await room.line.nextType("call.ringing");
  const incoming = await room.receiver.nextType("call.incoming");
  return { callId, ringing, incoming };
}

test("GET /health reports a healthy server", async () => {
  const res = await fetch(`${httpUrl}/health`);
  assert.equal(res.status, 200);
  const body = await res.json();
  assert.equal(body.ok, true);
  assert.equal(body.name, "call-bridge");
  assert.ok(body.rooms >= 0);
});

test("pairing flow: line creates a room and receiver joins with the code", async () => {
  const line = await connect();
  line.send({ type: "pair.create", deviceName: "Pixel 8" });
  const created = await line.nextType("pair.created");

  assert.match(created.code, /^\d{6}$/);
  assert.equal(created.role, "line");
  assert.match(created.token, /^ln_/);
  assert.equal(created.peer, null);
  assert.ok(Array.isArray(created.iceServers) && created.iceServers.length > 0);
  assert.equal(created.deviceName, "Pixel 8");

  const receiver = await connect();
  receiver.send({ type: "pair.join", code: created.code, deviceName: "iPhone 15" });
  const paired = await receiver.nextType("paired");

  assert.equal(paired.role, "receiver");
  assert.match(paired.token, /^rc_/);
  assert.equal(paired.code, created.code);
  assert.equal(paired.peer.role, "line");
  assert.equal(paired.peer.deviceName, "Pixel 8");
  assert.equal(paired.peer.online, true);
  assert.equal(paired.call, null);

  const joined = await line.nextType("peer.joined");
  assert.equal(joined.peer.role, "receiver");
  assert.equal(joined.peer.deviceName, "iPhone 15");
  assert.equal(joined.peer.online, true);
});

test("pairing errors: unknown code, full room, token resume", async () => {
  const a = await connect();
  a.send({ type: "pair.join", code: "000000", deviceName: "iPhone" });
  const notFound = await a.nextType("error");
  assert.equal(notFound.code, "room_not_found");

  const { created, paired } = await createPairedRoom();

  // third device cannot join an already paired room
  const third = await connect();
  third.send({ type: "pair.join", code: created.code, deviceName: "iPad" });
  const full = await third.nextType("error");
  assert.equal(full.code, "room_full");

  // resume with an unknown token
  const stray = await connect();
  stray.send({ type: "resume", token: "ln_does-not-exist" });
  const bad = await stray.nextType("error");
  assert.equal(bad.code, "invalid_token");

  assert.match(paired.token, /^rc_/);
});

test("demo call: start -> ringing -> accept -> WebRTC offer/answer/candidates -> hangup", async () => {
  const room = await createPairedRoom();
  const { callId, ringing, incoming } = await startDemoCall(room);

  assert.equal(ringing.callId, callId);
  assert.equal(ringing.caller, "09121234567");
  assert.equal(incoming.callId, callId);
  assert.equal(incoming.caller, "09121234567");
  assert.equal(incoming.from, "line");

  room.receiver.send({ type: "call.accept", callId });
  const accepted = await room.line.nextType("call.accepted");
  assert.equal(accepted.callId, callId);

  // Android (line) is the offerer; iPhone (receiver) answers.
  const offer = { kind: "offer", sdp: "v=0 fake-offer" };
  room.line.send({ type: "webrtc.signal", callId, signal: offer });
  const relayedOffer = await room.receiver.nextType("webrtc.signal");
  assert.equal(relayedOffer.from, "line");
  assert.equal(relayedOffer.callId, callId);
  assert.deepEqual(relayedOffer.signal, offer);

  const answer = { kind: "answer", sdp: "v=0 fake-answer" };
  room.receiver.send({ type: "webrtc.signal", callId, signal: answer });
  const relayedAnswer = await room.line.nextType("webrtc.signal");
  assert.equal(relayedAnswer.from, "receiver");
  assert.deepEqual(relayedAnswer.signal, answer);

  const candidate = { kind: "candidate", candidate: "candidate:1 1 udp 1 127.0.0.1 5000 typ host", sdpMid: "0", sdpMLineIndex: 0 };
  room.line.send({ type: "webrtc.signal", callId, signal: candidate });
  const relayedCandidate = await room.receiver.nextType("webrtc.signal");
  assert.deepEqual(relayedCandidate.signal, candidate);

  room.receiver.send({ type: "call.end", callId });
  const ended = await room.line.nextType("call.ended");
  assert.equal(ended.callId, callId);
  assert.equal(ended.reason, "hangup");
  assert.equal(ended.by, "receiver");
});

test("receiver can reject a call and the line phone is notified", async () => {
  const room = await createPairedRoom();
  const { callId } = await startDemoCall(room);

  room.receiver.send({ type: "call.reject", callId, reason: "declined" });
  const rejected = await room.line.nextType("call.rejected");
  assert.equal(rejected.callId, callId);
  assert.equal(rejected.reason, "declined");

  // a new call can be started afterwards
  const second = await startDemoCall(room);
  assert.equal(second.incoming.callId, "c_test-1");
});

test("line phone cancelling while ringing notifies the receiver", async () => {
  const room = await createPairedRoom();
  const { callId } = await startDemoCall(room);

  room.line.send({ type: "call.end", callId });
  const ended = await room.receiver.nextType("call.ended");
  assert.equal(ended.callId, callId);
  assert.equal(ended.reason, "canceled");

  room.receiver.send({ type: "call.accept", callId });
  const error = await room.receiver.nextType("error");
  assert.equal(error.code, "no_call");
});

test("receiver offline: call.start fails and disconnecting during a call ends it", async () => {
  const room = await createPairedRoom();
  room.receiver.close();
  const left = await room.line.nextType("peer.left");
  assert.equal(left.peer.role, "receiver");
  assert.equal(left.peer.online, false);

  room.line.send({ type: "call.start", callId: "c_offline", caller: "0912" });
  const failed = await room.line.nextType("call.failed");
  assert.equal(failed.callId, "c_offline");
  assert.equal(failed.reason, "receiver_offline");

  // pair a fresh receiver with the same room is not possible; create a new room and test mid-call disconnect
  const room2 = await createPairedRoom();
  await startDemoCall(room2);
  room2.receiver.close();
  const ended = await room2.line.nextType("call.ended");
  assert.equal(ended.reason, "peer_disconnected");
  const left2 = await room2.line.nextType("peer.left");
  assert.equal(left2.peer.online, false);
});

test("resume replaces the old connection and restores the peer state", async () => {
  const room = await createPairedRoom();
  const oldReceiver = room.receiver;

  const newReceiver = await connect();
  newReceiver.send({ type: "resume", token: room.receiverToken });
  const resumed = await newReceiver.nextType("resumed");
  assert.equal(resumed.role, "receiver");
  assert.equal(resumed.code, room.code);
  assert.equal(resumed.peer.role, "line");
  assert.equal(resumed.peer.deviceName, "Pixel 8");
  assert.equal(resumed.call, null);

  const oldClose = await oldReceiver.closed();
  assert.equal(oldClose.code, 4001);

  const rejoined = await room.line.nextType("peer.joined");
  assert.equal(rejoined.peer.role, "receiver");
  assert.equal(rejoined.peer.online, true);

  // the new socket can start receiving calls
  await startDemoCall({ ...room, receiver: newReceiver });

  // resuming the line side works too
  const newLine = await connect();
  newLine.send({ type: "resume", token: room.lineToken });
  const resumedLine = await newLine.nextType("resumed");
  assert.equal(resumedLine.role, "line");
  assert.equal(resumedLine.peer.role, "receiver");
  assert.equal(resumedLine.peer.online, true);
});

test("role enforcement and protocol errors", async () => {
  const room = await createPairedRoom();

  room.receiver.send({ type: "call.start", callId: "c_x", caller: "1" });
  const forbidden = await room.receiver.nextType("error");
  assert.equal(forbidden.code, "forbidden");

  room.line.send({ type: "call.accept", callId: "c_x" });
  const forbidden2 = await room.line.nextType("error");
  assert.equal(forbidden2.code, "forbidden");

  room.line.send({ type: "webrtc.signal", callId: "c_none", signal: { kind: "offer", sdp: "x" } });
  const noCall = await room.line.nextType("error");
  assert.equal(noCall.code, "no_call");

  room.line.send({ type: "nonsense" });
  const unknown = await room.line.nextType("error");
  assert.equal(unknown.code, "unknown_type");

  room.line.ws.send("{not json");
  const badJson = await room.line.nextType("error");
  assert.equal(badJson.code, "bad_json");

  const unattached = await connect();
  unattached.send({ type: "call.start", callId: "c_1", caller: "1" });
  const notAttached = await unattached.nextType("error");
  assert.equal(notAttached.code, "not_attached");
});

test("HTTP hook rings the receiver using the line token", async () => {
  const room = await createPairedRoom();

  const ok = await fetch(`${httpUrl}/api/v1/hooks/call`, {
    method: "POST",
    headers: { "content-type": "application/json", authorization: `Bearer ${room.lineToken}` },
    body: JSON.stringify({ caller: "+989121234567" }),
  });
  assert.equal(ok.status, 200);
  const okBody = await ok.json();
  assert.equal(okBody.ok, true);
  assert.ok(typeof okBody.callId === "string" && okBody.callId.length > 0);

  const incoming = await room.receiver.nextType("call.incoming");
  assert.equal(incoming.callId, okBody.callId);
  assert.equal(incoming.caller, "+989121234567");
  const ringing = await room.line.nextType("call.ringing");
  assert.equal(ringing.callId, okBody.callId);

  // a second call while one is active is rejected
  const busy = await fetch(`${httpUrl}/api/v1/hooks/call`, {
    method: "POST",
    headers: { authorization: `Bearer ${room.lineToken}` },
    body: JSON.stringify({ caller: "+98912" }),
  });
  assert.equal(busy.status, 409);
  assert.equal((await busy.json()).error, "call_in_progress");

  // unauthorized requests are rejected
  const noToken = await fetch(`${httpUrl}/api/v1/hooks/call`, { method: "POST", body: "{}" });
  assert.equal(noToken.status, 401);
  const badToken = await fetch(`${httpUrl}/api/v1/hooks/call`, {
    method: "POST",
    headers: { authorization: `Bearer ${room.receiverToken}` },
    body: "{}",
  });
  assert.equal(badToken.status, 401);

  // receiver offline -> conflict
  room.receiver.close();
  await room.line.nextType("peer.left");
  const offline = await fetch(`${httpUrl}/api/v1/hooks/call`, {
    method: "POST",
    headers: { authorization: `Bearer ${room.lineToken}` },
    body: JSON.stringify({ caller: "+98912" }),
  });
  assert.equal(offline.status, 409);
  assert.equal((await offline.json()).error, "receiver_offline");
});

test("server refuses new rooms once maxRooms is reached", async () => {
  const config = { ...loadConfig({}), host: "127.0.0.1", port: 0, maxRooms: 1, roomTtlMs: 60_000 };
  const tiny = createBridgeServer({ config, log: QUIET_LOG });
  const address = await tiny.listen();
  const url = `ws://127.0.0.1:${address.port}/ws`;
  const a = await Client.connect(url);
  const b = await Client.connect(url);
  try {
    a.send({ type: "pair.create", deviceName: "A" });
    const created = await a.nextType("pair.created");
    assert.match(created.code, /^\d{6}$/);
    b.send({ type: "pair.create", deviceName: "B" });
    const err = await b.nextType("error");
    assert.equal(err.code, "server_busy");
  } finally {
    a.close();
    b.close();
    await tiny.close();
  }
});
