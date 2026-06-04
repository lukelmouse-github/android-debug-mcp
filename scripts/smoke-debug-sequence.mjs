#!/usr/bin/env node

import { spawn } from "node:child_process";

const deviceSerial = process.env.DEVICE_SERIAL;
const packageName = process.env.PACKAGE_NAME ?? "com.example.app";
const processName = process.env.PROCESS_NAME;
const className = process.env.CLASS_NAME ?? "com.example.app.MainActivity";
const line = Number(process.env.LINE ?? "236");
const port = Number(process.env.JDWP_PORT ?? "8701");

const server = spawn("build/install/android-debug-mcp/bin/android-debug-mcp", {
  cwd: new URL("..", import.meta.url).pathname,
  stdio: ["pipe", "pipe", "inherit"],
});

let buffer = Buffer.alloc(0);
let nextId = 1;
const pending = new Map();

server.stdout.on("data", chunk => {
  buffer = Buffer.concat([buffer, chunk]);
  while (true) {
    const sep = buffer.indexOf("\r\n\r\n");
    if (sep < 0) return;
    const header = buffer.subarray(0, sep).toString("utf8");
    const match = /Content-Length:\s*(\d+)/i.exec(header);
    if (!match) throw new Error(`Bad header: ${header}`);
    const length = Number(match[1]);
    const start = sep + 4;
    if (buffer.length < start + length) return;
    const body = buffer.subarray(start, start + length).toString("utf8");
    buffer = buffer.subarray(start + length);
    const message = JSON.parse(body);
    const waiter = pending.get(message.id);
    if (waiter) {
      pending.delete(message.id);
      waiter(message);
    }
  }
});

function send(method, params = {}) {
  const id = nextId++;
  const payload = JSON.stringify({ jsonrpc: "2.0", id, method, params });
  server.stdin.write(`Content-Length: ${Buffer.byteLength(payload)}\r\n\r\n${payload}`);
  return new Promise(resolve => pending.set(id, resolve));
}

async function tool(name, args = {}) {
  const response = await send("tools/call", { name, arguments: args });
  if (response.error) throw new Error(response.error.message);
  const text = response.result.content[0].text;
  return JSON.parse(text);
}

function log(title, value) {
  console.log(`\n## ${title}`);
  console.log(JSON.stringify(value, null, 2));
}

async function main() {
  await send("initialize", {});
  const devices = await tool("device_list");
  log("device_list", devices);

  const attachArgs = { packageName, port };
  if (deviceSerial) attachArgs.deviceSerial = deviceSerial;
  if (processName) attachArgs.processName = processName;
  const attached = await tool("debug_attach", attachArgs);
  log("debug_attach", attached);

  let shouldResume = false;
  try {
    const bp = await tool("debug_set_breakpoint", {
      sessionId: attached.sessionId,
      className,
      line,
    });
    log("debug_set_breakpoint", bp);

    const home = await tool("action_execute", {
      deviceSerial,
      action: { type: "home" },
    });
    log("action_home", home);

    await new Promise(resolve => setTimeout(resolve, 800));

    const launch = await tool("action_execute", {
      deviceSerial,
      action: { type: "launch", packageName },
    });
    log("action_launch", launch);

    const hit = await tool("debug_wait_event", {
      sessionId: attached.sessionId,
      timeoutMs: 15000,
      includeLocals: false,
      includeScreen: false,
    });
    log("debug_wait_event", hit);
    shouldResume = hit.event === "breakpoint_hit";

    if (hit.event === "breakpoint_hit") {
      const variables = await tool("debug_read_variables", {
        sessionId: attached.sessionId,
        frameId: 0,
        paths: ["this", "this.screenWidth", "this.screenHeight"],
        maxDepth: 1,
        maxFields: 8,
        maxArrayItems: 5,
        maxStringLength: 500,
      });
      log("debug_read_variables", variables);
    }

    if (shouldResume) {
      const resumed = await tool("debug_resume", { sessionId: attached.sessionId });
      log("debug_resume", resumed);
      shouldResume = false;
    }
  } finally {
    if (shouldResume) {
      const resumed = await tool("debug_resume", { sessionId: attached.sessionId });
      log("debug_resume", resumed);
    }

    const detached = await tool("debug_detach", { sessionId: attached.sessionId });
    log("debug_detach", detached);
  }
}

main().finally(() => {
  server.stdin.end();
  setTimeout(() => server.kill("SIGTERM"), 500);
});
