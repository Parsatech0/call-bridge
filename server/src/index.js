#!/usr/bin/env node
import { loadConfig } from "./config.js";
import { createBridgeServer } from "./server.js";

const config = loadConfig();
const server = createBridgeServer({ config });

const address = await server.listen();
const shownHost = address.address === "0.0.0.0" || address.address === "::" ? "localhost" : address.address;
console.log(`CallBridge server is listening on http://${shownHost}:${address.port}`);
console.log(`  WebSocket endpoint : ws://${shownHost}:${address.port}/ws`);
console.log(`  Health check       : http://${shownHost}:${address.port}/health`);
console.log(`  Telephony hook     : POST http://${shownHost}:${address.port}/api/v1/hooks/call`);
console.log(`  ICE servers        : ${JSON.stringify(config.iceServers)}`);

let shuttingDown = false;
async function shutdown(signal) {
  if (shuttingDown) return;
  shuttingDown = true;
  console.log(`\n${signal} received, shutting down...`);
  try {
    await server.close();
  } finally {
    process.exit(0);
  }
}
process.on("SIGINT", () => void shutdown("SIGINT"));
process.on("SIGTERM", () => void shutdown("SIGTERM"));
