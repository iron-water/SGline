'use strict';

/*
 * MCP stdio 传输与 JSON-RPC 2.0 分发（无第三方依赖）。
 *
 * 分帧：MCP stdio 用换行分隔的 JSON（每行一条消息）；同时容忍 LSP 风格的
 *       Content-Length: N + 空行 + N 字节，避免少数客户端连不上。
 * 约定：stdout 只写协议消息（每条一行 JSON）；诊断信息只走 stderr。
 * 方法：initialize / notifications/initialized / ping / tools/list / tools/call。
 */
const { TOOLS, hasTool, callTool } = require('./tools');

const SUPPORTED_VERSIONS = ['2025-06-18', '2025-03-26', '2024-11-05'];
const DEFAULT_VERSION = '2024-11-05';
const SERVER_INFO = { name: 'sgline-mcp', version: '0.1.0' };
const INSTRUCTIONS =
  'SGline MCP：经区网配对读写平板正面（sgline_*，协议 v1，只允许本机/局域网 HTTP，无外发），' +
  '并对用户明确指定的本地 Starry 资料目录重算与倒查（starry_*，只读）。';

class RpcError extends Error {
  constructor(code, message, data) {
    super(message);
    this.name = 'RpcError';
    this.code = code;
    this.data = data;
  }
}

class FrameParser {
  constructor(onMessage) {
    this.onMessage = onMessage;
    this.buf = Buffer.alloc(0);
    this.mode = 'line'; // line | headers | body
    this.contentLength = -1;
  }

  push(chunk) {
    this.buf = this.buf.length ? Buffer.concat([this.buf, chunk]) : chunk;
    this.pump();
  }

  pump() {
    for (;;) {
      if (this.mode === 'body') {
        if (this.buf.length < this.contentLength) return;
        const body = this.buf.subarray(0, this.contentLength).toString('utf8');
        this.buf = this.buf.subarray(this.contentLength);
        this.mode = 'line';
        this.contentLength = -1;
        if (this.buf.length && this.buf[0] === 0x0a) this.buf = this.buf.subarray(1);
        else if (this.buf.length >= 2 && this.buf[0] === 0x0d && this.buf[1] === 0x0a) this.buf = this.buf.subarray(2);
        this.onMessage(body);
        continue;
      }
      const nl = this.buf.indexOf(0x0a);
      if (nl < 0) return;
      const line = this.buf.subarray(0, nl).toString('utf8').replace(/\r$/, '');
      this.buf = this.buf.subarray(nl + 1);
      if (this.mode === 'line') {
        if (!line.trim()) continue;
        const cl = /^content-length\s*:\s*(\d+)\s*$/i.exec(line);
        if (cl) {
          this.contentLength = parseInt(cl[1], 10);
          this.mode = 'headers';
          continue;
        }
        if (/^content-type\s*:/i.test(line)) {
          this.mode = 'headers';
          continue;
        }
        this.onMessage(line);
      } else {
        if (!line.trim()) {
          if (this.contentLength >= 0) this.mode = 'body';
          else this.mode = 'line';
          continue;
        }
        const cl = /^content-length\s*:\s*(\d+)\s*$/i.exec(line);
        if (cl) this.contentLength = parseInt(cl[1], 10);
      }
    }
  }
}

function serve(options = {}) {
  const input = options.input || process.stdin;
  const output = options.output || process.stdout;

  const write = (obj) => {
    try {
      output.write(JSON.stringify(obj) + '\n');
    } catch {
      /* 对端已关，忽略 */
    }
  };
  const sendResult = (id, result) => write({ jsonrpc: '2.0', id, result });
  const sendError = (id, code, message, data) => {
    const error = { code, message };
    if (data !== undefined) error.data = data;
    write({ jsonrpc: '2.0', id, error });
  };

  async function dispatch(method, params) {
    switch (method) {
      case 'initialize': {
        const asked = params && typeof params.protocolVersion === 'string' ? params.protocolVersion : '';
        return {
          protocolVersion: SUPPORTED_VERSIONS.includes(asked) ? asked : DEFAULT_VERSION,
          capabilities: { tools: { listChanged: false } },
          serverInfo: SERVER_INFO,
          instructions: INSTRUCTIONS,
        };
      }
      case 'notifications/initialized':
      case 'notifications/cancelled':
        return {};
      case 'ping':
        return {};
      case 'tools/list':
        return { tools: TOOLS };
      case 'tools/call': {
        const name = params && typeof params.name === 'string' ? params.name : '';
        if (!name || !hasTool(name)) throw new RpcError(-32602, 'Unknown tool: ' + String(name));
        const args = params.arguments === undefined || params.arguments === null ? {} : params.arguments;
        if (typeof args !== 'object' || Array.isArray(args)) {
          throw new RpcError(-32602, 'Tool arguments must be an object');
        }
        const payload = await callTool(name, args);
        return {
          content: [{ type: 'text', text: JSON.stringify(payload, null, 2) }],
          structuredContent: payload,
          isError: !!(payload && payload.ok === false),
        };
      }
      default:
        throw new RpcError(-32601, 'Method not found: ' + method);
    }
  }

  async function handle(raw) {
    let msg;
    try {
      msg = JSON.parse(raw);
    } catch {
      sendError(null, -32700, 'Parse error');
      return;
    }
    if (Array.isArray(msg)) {
      sendError(null, -32600, 'Batch requests are not supported');
      return;
    }
    if (!msg || typeof msg !== 'object' || msg.jsonrpc !== '2.0' || typeof msg.method !== 'string') {
      const id = msg && typeof msg === 'object' && msg.id !== undefined ? msg.id : null;
      sendError(id, -32600, 'Invalid Request');
      return;
    }
    const id = msg.id;
    const isRequest = id !== undefined && id !== null;
    const params = msg.params && typeof msg.params === 'object' ? msg.params : {};
    try {
      const result = await dispatch(msg.method, params);
      if (isRequest) sendResult(id, result === undefined ? {} : result);
    } catch (e) {
      if (!isRequest) return; // 通知永远不回
      if (e instanceof RpcError) sendError(id, e.code, e.message, e.data);
      else sendError(id, -32603, 'Internal error: ' + ((e && e.message) || String(e)));
    }
  }

  let chain = Promise.resolve();
  const parser = new FrameParser((raw) => {
    chain = chain.then(() => handle(raw)).catch((e) => {
      try {
        process.stderr.write('[sgline-mcp] ' + ((e && e.stack) || e) + '\n');
      } catch {
        /* 忽略 */
      }
    });
  });

  output.on('error', () => {});
  input.on('error', () => {});
  input.on('data', (chunk) => parser.push(typeof chunk === 'string' ? Buffer.from(chunk, 'utf8') : chunk));

  return new Promise((resolve) => {
    let finished = false;
    const finish = () => {
      if (finished) return;
      finished = true;
      chain.then(() => resolve());
    };
    input.on('end', finish);
    input.on('close', finish);
    if (input.readableEnded) finish();
  });
}

module.exports = { serve, FrameParser, RpcError, SUPPORTED_VERSIONS, SERVER_INFO };
