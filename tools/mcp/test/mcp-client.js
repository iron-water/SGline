'use strict';

/* 测试用 MCP stdio 客户端：拉起 server.js 子进程，按行收发 JSON-RPC。 */
const { spawn } = require('node:child_process');
const path = require('node:path');

const SERVER = path.resolve(__dirname, '..', 'server.js');

function startMcp(env) {
  const child = spawn(process.execPath, [SERVER], {
    stdio: ['pipe', 'pipe', 'pipe'],
    env: Object.assign({}, process.env, env || {}),
  });
  const pending = new Map();
  const stray = [];
  const strayWaiters = [];
  let buf = '';
  let nextId = 1;
  let stderr = '';

  child.stdout.setEncoding('utf8');
  child.stdout.on('data', (chunk) => {
    buf += chunk;
    for (;;) {
      const nl = buf.indexOf('\n');
      if (nl < 0) break;
      const line = buf.slice(0, nl);
      buf = buf.slice(nl + 1);
      if (!line.trim()) continue;
      let msg;
      try {
        msg = JSON.parse(line);
      } catch {
        stray.push({ nonJson: line });
        continue;
      }
      if (msg && msg.id !== undefined && msg.id !== null && pending.has(msg.id)) {
        const p = pending.get(msg.id);
        pending.delete(msg.id);
        clearTimeout(p.timer);
        p.resolve(msg);
      } else {
        stray.push(msg);
        flushStray();
      }
    }
  });

  function flushStray() {
    for (const waiter of strayWaiters.slice()) {
      if (waiter()) {
        const i = strayWaiters.indexOf(waiter);
        if (i >= 0) strayWaiters.splice(i, 1);
      }
    }
  }
  child.stderr.setEncoding('utf8');
  child.stderr.on('data', (d) => {
    stderr += d;
  });

  const api = {
    child,
    stray,
    get stderr() {
      return stderr;
    },
    writeRaw(text) {
      child.stdin.write(text);
    },
    notify(method, params) {
      child.stdin.write(JSON.stringify({ jsonrpc: '2.0', method, params }) + '\n');
    },
    request(method, params, timeoutMs = 15000) {
      const id = nextId++;
      return new Promise((resolve, reject) => {
        const timer = setTimeout(() => {
          pending.delete(id);
          reject(new Error('timeout waiting for ' + method + ' (stderr: ' + stderr.slice(0, 500) + ')'));
        }, timeoutMs);
        pending.set(id, { resolve, timer });
        child.stdin.write(JSON.stringify({ jsonrpc: '2.0', id, method, params }) + '\n');
      });
    },
    async call(name, args) {
      return api.request('tools/call', { name, arguments: args || {} });
    },
    async init(protocolVersion = '2024-11-05') {
      const res = await api.request('initialize', {
        protocolVersion,
        capabilities: {},
        clientInfo: { name: 'sgline-mcp-test', version: '0.1.0' },
      });
      api.notify('notifications/initialized', {});
      return res;
    },
    waitStray(predicate, timeoutMs = 3000) {
      return new Promise((resolve, reject) => {
        const timer = setTimeout(() => reject(new Error('timeout waiting for stray message')), timeoutMs);
        const check = () => {
          const idx = stray.findIndex(predicate);
          if (idx >= 0) {
            clearTimeout(timer);
            resolve(stray[idx]);
            return true;
          }
          return false;
        };
        if (check()) return;
        strayWaiters.push(check);
      });
    },
    close(timeoutMs = 5000) {
      return new Promise((resolve) => {
        const timer = setTimeout(() => {
          child.kill();
          resolve('timeout');
        }, timeoutMs);
        child.once('exit', (code) => {
          clearTimeout(timer);
          resolve(code);
        });
        child.stdin.end();
      });
    },
  };
  return api;
}

function payloadOf(response) {
  const result = response && response.result;
  if (!result || !Array.isArray(result.content) || !result.content.length) {
    throw new Error('MCP 回应缺少 content：' + JSON.stringify(response).slice(0, 400));
  }
  return JSON.parse(result.content[0].text);
}

module.exports = { startMcp, payloadOf, SERVER };
