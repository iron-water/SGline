'use strict';

// SGline 桌面同步服务端（PROTOCOL.md v1）。不依赖 Obsidian，可在 Node 里直接启动与测试。
// 平板主动连入；服务端只接受区网来源、只写 <vault>/SGline/，删除只移 .trash/。

const http = require('node:http');
const path = require('node:path');
const proto = require('./protocol');
const { VaultStore } = require('./store');

const PAIR_WINDOW_MS = 60_000;
const PAIR_MAX_FAILURES = 5;

function sendJson(res, status, obj, headers = {}) {
  const body = Buffer.from(JSON.stringify(obj), 'utf8');
  res.writeHead(
    status,
    Object.assign(
      {
        'Content-Type': 'application/json; charset=utf-8',
        'Content-Length': body.length,
        'Cache-Control': 'no-store',
      },
      headers
    )
  );
  res.end(body);
}

function readBody(req, limit) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let size = 0;
    let done = false;
    req.on('data', (chunk) => {
      if (done) return;
      size += chunk.length;
      if (size > limit) {
        done = true;
        reject(Object.assign(new Error('body too large'), { code: 'size' }));
        req.resume();
        return;
      }
      chunks.push(chunk);
    });
    req.on('end', () => {
      if (done) return;
      done = true;
      resolve(Buffer.concat(chunks));
    });
    req.on('error', (err) => {
      if (done) return;
      done = true;
      reject(err);
    });
  });
}

class SyncServer {
  constructor(options = {}) {
    if (!options.vaultRoot) throw new Error('vaultRoot is required');
    this.vaultRoot = path.resolve(options.vaultRoot);
    this.store = new VaultStore(this.vaultRoot).ensure();
    this.port = Number.isInteger(options.port) ? options.port : proto.DEFAULT_PORT;
    this.host = typeof options.host === 'string' ? options.host : '0.0.0.0';
    this.name = typeof options.name === 'string' && options.name ? options.name : path.basename(this.vaultRoot);
    this.allowNonLan = options.allowNonLan === true;
    this.onEvent = typeof options.onEvent === 'function' ? options.onEvent : null;
    this.code = null;
    this.tokens = new Set();
    this.failures = new Map();
    this.server = null;
  }

  get running() {
    return !!this.server;
  }

  get pairActive() {
    return !!this.server && typeof this.code === 'string' && this.code.length === 6;
  }

  async start() {
    if (this.server) return this.info();
    this.store.ensure();
    this.code = proto.newPairCode();
    this.tokens.clear();
    const server = http.createServer((req, res) => {
      this._handle(req, res).catch((err) => {
        if (!res.headersSent) sendJson(res, 500, { error: 'internal' });
        try {
          res.end();
        } catch (_) {
          /* ignore */
        }
      });
    });
    await new Promise((resolve, reject) => {
      const onError = (err) => reject(err);
      server.once('error', onError);
      server.listen(this.port, this.host, () => {
        server.removeListener('error', onError);
        resolve();
      });
    });
    this.server = server;
    this.port = server.address().port;
    return this.info();
  }

  async stop() {
    const server = this.server;
    this.server = null;
    this.code = null;
    this.tokens.clear();
    if (!server) return;
    await new Promise((resolve) => server.close(() => resolve()));
  }

  // 重新生成配对码，已发令牌全部失效。
  rePair() {
    this.code = proto.newPairCode();
    this.tokens.clear();
    return this.code;
  }

  info() {
    return { port: this.port, host: this.host, code: this.code, name: this.name };
  }

  _emit(event) {
    if (this.onEvent) {
      try {
        this.onEvent(event);
      } catch (_) {
        /* 回调异常不影响服务 */
      }
    }
  }

  _authenticated(req) {
    const token = req.headers['x-sgline-token'];
    return typeof token === 'string' && this.tokens.has(token);
  }

  _pairBlocked(remote) {
    const now = Date.now();
    const list = (this.failures.get(remote) || []).filter((t) => now - t < PAIR_WINDOW_MS);
    this.failures.set(remote, list);
    return list.length >= PAIR_MAX_FAILURES;
  }

  _pairFailed(remote) {
    const now = Date.now();
    const list = (this.failures.get(remote) || []).filter((t) => now - t < PAIR_WINDOW_MS);
    list.push(now);
    this.failures.set(remote, list);
  }

  async _handle(req, res) {
    const remote = req.socket.remoteAddress || '';
    if (!this.allowNonLan && !proto.isLanAddress(remote)) {
      return sendJson(res, 403, { error: 'lan' });
    }
    const url = new URL(req.url || '/', 'http://localhost');
    const pathname = url.pathname;
    if (!pathname.startsWith(proto.PREFIX)) return sendJson(res, 404, { error: 'route' });
    const rest = pathname.slice(proto.PREFIX.length) || '/';
    const method = (req.method || 'GET').toUpperCase();

    if (rest === '/ping') {
      if (method !== 'GET') return sendJson(res, 405, { error: 'method' });
      return sendJson(res, 200, {
        app: 'sgline-obsidian',
        v: proto.VERSION,
        pair: this.pairActive,
        name: this.name,
      });
    }

    if (rest === '/pair') {
      if (method !== 'POST') return sendJson(res, 405, { error: 'method' });
      return this._pair(req, res, remote);
    }

    if (!this._authenticated(req)) return sendJson(res, 401, { error: 'token' });

    if (rest === '/sync') {
      if (method !== 'POST') return sendJson(res, 405, { error: 'method' });
      return this._sync(req, res);
    }

    let m = /^\/note\/([^/]+)\/page\/([^/]+)\/([^/]+)$/.exec(rest);
    if (m) {
      if (method !== 'PUT') return sendJson(res, 405, { error: 'method' });
      return this._putPage(req, res, m[1], m[2], m[3]);
    }

    m = /^\/note\/([^/]+)\/meta$/.exec(rest);
    if (m) {
      if (method !== 'PUT') return sendJson(res, 405, { error: 'method' });
      return this._putMeta(req, res, m[1]);
    }

    m = /^\/starry\/([^/]+)$/.exec(rest);
    if (m) {
      if (method === 'GET') return this._getStarry(req, res, m[1]);
      if (method === 'PUT') return this._putStarry(req, res, m[1]);
      return sendJson(res, 405, { error: 'method' });
    }

    return sendJson(res, 404, { error: 'route' });
  }

  async _pair(req, res, remote) {
    if (this._pairBlocked(remote)) return sendJson(res, 429, { error: 'rate' });
    let body;
    try {
      const raw = await readBody(req, 4096);
      body = JSON.parse(raw.toString('utf8'));
    } catch (_) {
      return sendJson(res, 400, { error: 'body' });
    }
    if (!this.pairActive || !body || String(body.code) !== this.code) {
      this._pairFailed(remote);
      return sendJson(res, 403, { error: 'code' });
    }
    if (body.device !== undefined && !proto.isDevice(body.device)) return sendJson(res, 400, { error: 'body' });
    const token = proto.newToken();
    this.tokens.add(token);
    this.failures.delete(remote);
    this._emit({ type: 'pair', device: typeof body.device === 'string' ? body.device : 'pad' });
    return sendJson(res, 200, { v: proto.VERSION, token, vault: this.name });
  }

  async _sync(req, res) {
    let body;
    try {
      const raw = await readBody(req, proto.LIMITS.json);
      body = JSON.parse(raw.toString('utf8'));
    } catch (err) {
      return sendJson(res, err && err.code === 'size' ? 413 : 400, { error: err && err.code === 'size' ? 'size' : 'body' });
    }
    if (!body || body.v !== proto.VERSION) return sendJson(res, 400, { error: 'body' });
    const notes = Array.isArray(body.notes) ? body.notes : [];
    if (notes.length > 200) return sendJson(res, 400, { error: 'body' });
    const want = [];
    for (const note of notes) {
      if (!note || !proto.isNoteId(note.id)) return sendJson(res, 400, { error: 'id' });
      if (note.trash === true) {
        const moved = this.store.trash(note.id);
        this._emit({ type: 'trash', id: note.id, moved });
        continue;
      }
      const title = typeof note.title === 'string' ? note.title.slice(0, 200) : note.id;
      const pages = proto.isPageNumber(note.pages) ? note.pages : 1;
      const updated = Number.isFinite(note.updated) ? note.updated : 0;
      this.store.upsertNote(note.id, { title, pages, updated });
      let needNoteMd = false;
      if (typeof note.noteMd === 'string') {
        if (Buffer.byteLength(note.noteMd, 'utf8') > proto.LIMITS.noteMd) return sendJson(res, 413, { error: 'size' });
        this.store.writeNoteMd(note.id, note.noteMd);
      } else if (!this.store.hasNoteMd(note.id)) {
        needNoteMd = true;
      }
      const pagesWant = this.store.want(note.id, note.manifest);
      if (pagesWant.length || needNoteMd) {
        const entry = { id: note.id, pages: pagesWant };
        if (needNoteMd) entry.noteMd = true;
        want.push(entry);
      }
    }
    const next = this.store.popContinue();
    this._emit({
      type: 'sync',
      device: typeof body.device === 'string' ? body.device : 'pad',
      notes: notes.length,
      want: want.reduce((n, w) => n + w.pages.length, 0),
      continue: !!next,
    });
    return sendJson(res, 200, { v: proto.VERSION, want, continue: next || null });
  }

  async _putPage(req, res, id, numberText, kind) {
    if (!proto.isNoteId(id)) return sendJson(res, 400, { error: 'id' });
    const number = /^\d{1,3}$/.test(numberText) ? Number(numberText) : NaN;
    if (!proto.isPageNumber(number)) return sendJson(res, 400, { error: 'page' });
    if (!proto.isKind(kind)) return sendJson(res, 400, { error: 'kind' });
    const headerSha = req.headers['x-sgline-sha256'];
    if (!proto.isSha256(headerSha)) return sendJson(res, 400, { error: 'sha-missing' });
    let bytes;
    try {
      bytes = await readBody(req, proto.LIMITS.artifact);
    } catch (err) {
      return sendJson(res, err && err.code === 'size' ? 413 : 400, { error: err && err.code === 'size' ? 'size' : 'body' });
    }
    const sha = proto.sha256Hex(bytes);
    if (sha !== String(headerSha).toLowerCase()) return sendJson(res, 409, { error: 'sha' });
    if (!this.store.findNoteDir(id)) this.store.upsertNote(id, { title: id, pages: number, updated: 0 });
    const stored = this.store.saveArtifact(id, number, kind, bytes);
    this._emit({ type: 'page', id, number, kind, bytes: bytes.length });
    return sendJson(res, 200, { ok: true, id, number, kind, sha256: stored });
  }

  async _putMeta(req, res, id) {
    if (!proto.isNoteId(id)) return sendJson(res, 400, { error: 'id' });
    let body;
    try {
      const raw = await readBody(req, proto.LIMITS.json);
      body = JSON.parse(raw.toString('utf8'));
    } catch (err) {
      return sendJson(res, err && err.code === 'size' ? 413 : 400, { error: err && err.code === 'size' ? 'size' : 'body' });
    }
    if (!body || typeof body !== 'object') return sendJson(res, 400, { error: 'body' });
    const title = typeof body.title === 'string' ? body.title.slice(0, 200) : id;
    const pages = proto.isPageNumber(body.pages) ? body.pages : 1;
    const updated = Number.isFinite(body.updated) ? body.updated : 0;
    this.store.upsertNote(id, { title, pages, updated });
    if (typeof body.noteMd === 'string') {
      if (Buffer.byteLength(body.noteMd, 'utf8') > proto.LIMITS.noteMd) return sendJson(res, 413, { error: 'size' });
      this.store.writeNoteMd(id, body.noteMd);
    }
    return sendJson(res, 200, { ok: true, id });
  }

  _getStarry(req, res, name) {
    if (!proto.isStarryName(name)) return sendJson(res, 400, { error: 'id' });
    const got = this.store.getStarry(name);
    if (!got.exists) {
      return sendJson(res, 404, { error: 'missing' }, { 'X-SGline-Offset': '0' });
    }
    res.writeHead(200, {
      'Content-Type': 'text/plain; charset=utf-8',
      'Content-Length': got.length,
      'Cache-Control': 'no-store',
      'X-SGline-Offset': String(got.length),
    });
    res.end(got.data);
  }

  async _putStarry(req, res, name) {
    if (!proto.isStarryName(name)) return sendJson(res, 400, { error: 'id' });
    const offsetHeader = req.headers['x-sgline-offset'];
    const offset = typeof offsetHeader === 'string' && /^\d{1,10}$/.test(offsetHeader) ? Number(offsetHeader) : NaN;
    if (!Number.isInteger(offset) || offset < 0) return sendJson(res, 400, { error: 'body' });
    let bytes;
    try {
      bytes = await readBody(req, proto.LIMITS.starry);
    } catch (err) {
      return sendJson(res, err && err.code === 'size' ? 413 : 400, { error: err && err.code === 'size' ? 'size' : 'body' });
    }
    const out = this.store.putStarry(name, offset, bytes);
    if (!out.ok) return sendJson(res, 409, { error: 'offset', length: out.length });
    return sendJson(res, 200, { ok: true, length: out.length });
  }
}

module.exports = { SyncServer };
