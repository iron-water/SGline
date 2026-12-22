'use strict';

// 模拟 G-sync 的平板客户端（按 PROTOCOL.md §10 的步骤），只用于离线测试与 10 页模拟。

const http = require('node:http');
const proto = require('../src/protocol');

function sha256(bytes) {
  return proto.sha256Hex(bytes);
}

class FakeTablet {
  constructor(baseUrl) {
    const url = new URL(baseUrl);
    this.host = url.hostname;
    this.port = Number(url.port);
    this.baseUrl = baseUrl;
    this.token = null;
    this.device = 'pad';
  }

  request(method, pathname, options = {}) {
    const { headers = {}, body = null } = options;
    return new Promise((resolve, reject) => {
      const req = http.request(
        { host: this.host, port: this.port, method, path: pathname, headers },
        (res) => {
          const chunks = [];
          res.on('data', (c) => chunks.push(c));
          res.on('end', () => {
            const buffer = Buffer.concat(chunks);
            let json = null;
            try {
              json = JSON.parse(buffer.toString('utf8'));
            } catch (_) {
              json = null;
            }
            resolve({ status: res.statusCode, headers: res.headers, buffer, json });
          });
        }
      );
      req.on('error', reject);
      if (body) req.write(body);
      req.end();
    });
  }

  async ping() {
    return this.request('GET', '/sgline/v1/ping');
  }

  async pair(code) {
    const res = await this.request('POST', '/sgline/v1/pair', {
      headers: { 'Content-Type': 'application/json' },
      body: Buffer.from(JSON.stringify({ code, device: this.device, name: 'SM-X620' }), 'utf8'),
    });
    if (res.status === 200 && res.json && res.json.token) this.token = res.json.token;
    return res;
  }

  authHeaders(extra = {}) {
    return Object.assign({ 'X-SGline-Token': this.token || '' }, extra);
  }

  async sync(notes) {
    const res = await this.request('POST', '/sgline/v1/sync', {
      headers: this.authHeaders({ 'Content-Type': 'application/json' }),
      body: Buffer.from(JSON.stringify({ v: 1, device: this.device, notes }), 'utf8'),
    });
    return res;
  }

  async putPage(id, number, kind, bytes, shaOverride) {
    return this.request('PUT', '/sgline/v1/note/' + id + '/page/' + number + '/' + kind, {
      headers: this.authHeaders({
        'Content-Type': 'application/octet-stream',
        'X-SGline-Sha256': shaOverride || sha256(bytes),
      }),
      body: bytes,
    });
  }

  async putMeta(id, meta) {
    return this.request('PUT', '/sgline/v1/note/' + id + '/meta', {
      headers: this.authHeaders({ 'Content-Type': 'application/json' }),
      body: Buffer.from(JSON.stringify(meta), 'utf8'),
    });
  }

  async getStarry(name) {
    return this.request('GET', '/sgline/v1/starry/' + name, { headers: this.authHeaders() });
  }

  async putStarry(name, offset, text) {
    return this.request('PUT', '/sgline/v1/starry/' + name, {
      headers: this.authHeaders({
        'Content-Type': 'text/plain; charset=utf-8',
        'X-SGline-Offset': String(offset),
      }),
      body: Buffer.from(text, 'utf8'),
    });
  }

  // 一本公开笔记 -> /sync 清单（只列平板本地已有的页文件摘要）。
  manifestOf(note) {
    if (note.trash) return { id: note.id, trash: true };
    const manifest = Object.keys(note.files)
      .map((k) => Number(k))
      .sort((a, b) => a - b)
      .map((number) => {
        const entry = { number };
        if (note.files[number].sgp) entry.sgp = sha256(note.files[number].sgp);
        if (note.files[number].png) entry.png = sha256(note.files[number].png);
        return entry;
      });
    const out = {
      id: note.id,
      title: note.title,
      pages: note.pages,
      updated: note.updated,
      trash: false,
      manifest,
    };
    if (typeof note.noteMd === 'string') out.noteMd = note.noteMd;
    return out;
  }

  // 一次完整的 G-sync 同步：POST /sync -> 按 want 逐页 PUT -> 返回 continue.text 与统计。
  async syncLibrary(notes) {
    const res = await this.sync(notes.map((n) => this.manifestOf(n)));
    if (res.status !== 200) {
      return { status: res.status, error: res.json && res.json.error, uploaded: 0, continueText: '' };
    }
    let uploaded = 0;
    for (const want of res.json.want || []) {
      const note = notes.find((n) => n.id === want.id);
      if (!note) continue;
      for (const page of want.pages || []) {
        for (const kind of page.need || []) {
          const bytes = note.files[page.number] && note.files[page.number][kind];
          if (!bytes) continue;
          const put = await this.putPage(want.id, page.number, kind, bytes);
          if (put.status !== 200) {
            return { status: put.status, error: put.json && put.json.error, uploaded, continueText: '' };
          }
          uploaded++;
        }
      }
    }
    return {
      status: 200,
      want: res.json.want || [],
      uploaded,
      continueText: res.json.continue ? res.json.continue.text : '',
      continueItem: res.json.continue || null,
    };
  }
}

module.exports = { FakeTablet, sha256 };
