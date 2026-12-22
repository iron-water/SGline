'use strict';

/*
 * 测试用 G-lan 模拟服务，逐条对照 app/src/main/kotlin/sgline/app/transfer/
 * PROTOCOL.md v1 与 TransferServer.kt 的实际行为（状态码、错误 key、档名、限额）：
 *   POST   /api/pair             {"code":"012345"} → 200 {"token","expiresIn"} / 401 bad_code / 409 pair_used / 415
 *   POST   /api/upload           Bearer + 原始内容（需 Content-Length），X-SGline-Pin: true → 204 / 401 / 413 / 415 / 422
 *   GET    /api/download?type=…  Bearer，png|pdf|md|tex → 200 原始导出（Content-Type + 附件档名 sgline.<type>） / 401 / 404
 *   DELETE /api/pair             Bearer → 204（令牌失效；同次开启只配对一次，再配对 409）
 * 另加测试开关：failNext（错误/限流注入）、empty（没有可导出内容）。
 */
const http = require('node:http');
const crypto = require('node:crypto');

const LIMIT_TEXT = 256 * 1024;
const LIMIT_FILE = 16 * 1024 * 1024;
const BODY_CAP = 18 * 1024 * 1024;
const TYPES = {
  png: { mime: 'image/png', name: 'sgline.png' },
  pdf: { mime: 'application/pdf', name: 'sgline.pdf' },
  md: { mime: 'text/markdown; charset=utf-8', name: 'sgline.md' },
  tex: { mime: 'application/x-tex; charset=utf-8', name: 'sgline.tex' },
};
const UPLOAD_MIMES = ['text/plain', 'image/png', 'image/jpeg', 'image/webp', 'image/gif', 'application/pdf'];

function sendJson(res, status, obj, extraHeaders) {
  const body = Buffer.from(JSON.stringify(obj), 'utf8');
  res.writeHead(status, Object.assign({
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': String(body.length),
  }, extraHeaders || {}));
  res.end(body);
}

function matchesMime(mime, data) {
  const starts = (bytes, offset = 0) => data.length >= bytes.length + offset && bytes.every((b, i) => data[i + offset] === b);
  const ascii = (s, offset = 0) => starts(Buffer.from(s, 'latin1'), offset);
  switch (mime) {
    case 'text/plain':
      try {
        new TextDecoder('utf-8', { fatal: true }).decode(data);
        return true;
      } catch {
        return false;
      }
    case 'image/png':
      return starts([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
    case 'image/jpeg':
      return starts([0xff, 0xd8, 0xff]);
    case 'image/gif':
      return ascii('GIF87a') || ascii('GIF89a');
    case 'image/webp':
      return ascii('RIFF') && ascii('WEBP', 8);
    case 'application/pdf':
      return ascii('%PDF-');
    default:
      return false;
  }
}

function createMockGlan(options = {}) {
  const state = {
    code: options.code || '012345',
    token: null,
    paired: false,
    empty: false,
    content: {
      md: Buffer.from('# 逐项积分定理\n\n每项连续且一致收敛，则积分与求和可交换。\n', 'utf8'),
      tex: Buffer.from('\\sum_{n=1}^{\\infty}\\int_I u_n(x)\\,dx=\\int_I\\sum_{n=1}^{\\infty}u_n(x)\\,dx\n', 'utf8'),
      png: Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0x00, 0x00, 0x00, 0x0d]),
      pdf: Buffer.from('%PDF-1.4\n% mock export\n', 'latin1'),
    },
    uploads: [],
    downloads: [],
    requests: [],
    failNext: null,
  };
  if (options.content) Object.assign(state.content, options.content);

  function authed(req) {
    const header = req.headers['authorization'] || '';
    if (!header.startsWith('Bearer ')) return false;
    return !!state.token && header.slice(7) === state.token;
  }

  function handle(req, res, body) {
    const url = new URL(req.url, 'http://mock');
    state.requests.push({ method: req.method, path: url.pathname, query: url.search, headers: req.headers });

    if (state.failNext && state.failNext.times > 0) {
      const f = state.failNext;
      f.times -= 1;
      if (f.times === 0) state.failNext = null;
      const headers = {};
      if (f.retryAfter !== undefined) headers['Retry-After'] = String(f.retryAfter);
      sendJson(res, f.status, { error: f.key || 'mock_busy' }, headers);
      return;
    }

    if (req.method === 'POST' && url.pathname === '/api/pair') {
      const ct = String(req.headers['content-type'] || '').toLowerCase();
      if (ct.split(';')[0].trim() !== 'application/json') {
        sendJson(res, 415, { error: 'unsupported_media_type' });
        return;
      }
      if (state.paired) {
        sendJson(res, 409, { error: 'pair_used' });
        return;
      }
      let code = null;
      try {
        code = JSON.parse(body.toString('utf8')).code;
      } catch {
        code = null;
      }
      if (typeof code !== 'string' || !/^\d{6}$/.test(code)) {
        sendJson(res, 400, { error: 'bad_pair_body' });
        return;
      }
      if (code !== state.code) {
        sendJson(res, 401, { error: 'bad_code' });
        return;
      }
      state.token = crypto.randomBytes(32).toString('base64url');
      state.paired = true;
      sendJson(res, 200, { token: state.token, expiresIn: options.expiresIn || 600 });
      return;
    }

    if (req.method === 'POST' && url.pathname === '/api/upload') {
      if (!authed(req)) {
        sendJson(res, 401, { error: 'pair_required' });
        return;
      }
      if (req.headers['content-length'] === undefined) {
        sendJson(res, 411, { error: 'length_required' });
        return;
      }
      const contentType = String(req.headers['content-type'] || '').toLowerCase();
      const base = contentType.split(';')[0].trim();
      if (!UPLOAD_MIMES.includes(base)) {
        sendJson(res, 415, { error: 'unsupported_media_type' });
        return;
      }
      const limit = base === 'text/plain' ? LIMIT_TEXT : LIMIT_FILE;
      if (body.length === 0) {
        sendJson(res, 400, { error: 'empty_body' });
        return;
      }
      if (body.length > limit) {
        sendJson(res, 413, { error: 'body_too_large' });
        return;
      }
      if (!matchesMime(base, body)) {
        sendJson(res, 422, { error: 'invalid_content' });
        return;
      }
      const pinHeader = req.headers['x-sgline-pin'];
      if (pinHeader !== undefined && pinHeader !== 'true' && pinHeader !== 'false') {
        sendJson(res, 400, { error: 'bad_pin' });
        return;
      }
      state.uploads.push({
        contentType,
        mime: base,
        pin: pinHeader === 'true',
        bytes: body.length,
        text: base === 'text/plain' ? body.toString('utf8') : null,
        at: Date.now(),
      });
      res.writeHead(204);
      res.end();
      return;
    }

    if (req.method === 'GET' && url.pathname === '/api/download') {
      if (!authed(req)) {
        sendJson(res, 401, { error: 'pair_required' });
        return;
      }
      const type = url.searchParams.get('type');
      if (!type || !TYPES[type]) {
        sendJson(res, 400, { error: 'bad_export_type' });
        return;
      }
      state.downloads.push({ type });
      if (state.empty) {
        sendJson(res, 404, { error: 'nothing_to_export' });
        return;
      }
      const bytes = state.content[type];
      res.writeHead(200, {
        'Content-Type': TYPES[type].mime,
        'Content-Disposition': 'attachment; filename="' + TYPES[type].name + '"',
        'Content-Length': String(bytes.length),
      });
      res.end(bytes);
      return;
    }

    if (req.method === 'DELETE' && url.pathname === '/api/pair') {
      if (!authed(req)) {
        sendJson(res, 401, { error: 'pair_required' });
        return;
      }
      state.token = null;
      res.writeHead(204);
      res.end();
      return;
    }

    sendJson(res, 404, { error: 'not_found' });
  }

  const server = http.createServer((req, res) => {
    const chunks = [];
    let size = 0;
    let over = false;
    req.on('data', (chunk) => {
      if (over) return;
      size += chunk.length;
      if (size > BODY_CAP) {
        over = true;
        sendJson(res, 413, { error: 'body_too_large' });
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });
    req.on('end', () => {
      if (!over) handle(req, res, Buffer.concat(chunks));
    });
  });

  const api = {
    state,
    code: state.code,
    url: '',
    port: 0,
    ready: null,
    close: null,
    failNext(status, retryAfter, times = 1, key = 'mock_busy') {
      state.failNext = { status, retryAfter, times, key };
    },
  };
  api.ready = new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(0, '127.0.0.1', () => {
      api.port = server.address().port;
      api.url = 'http://127.0.0.1:' + api.port + '/';
      resolve(api);
    });
  });
  api.close = () =>
    new Promise((resolve) => {
      try {
        if (server.closeAllConnections) server.closeAllConnections();
      } catch {
        /* 忽略 */
      }
      server.close(() => resolve());
    });
  return api;
}

module.exports = { createMockGlan, TYPES };
