'use strict';

/*
 * G-lan 客户端定向测试：对照 app/src/main/kotlin/sgline/app/transfer/PROTOCOL.md v1，
 * 用 mock-glan 起真实 HTTP 服务，逐条验证配对 / 写 / 取 / 撤销 / 限流 / 未配对 / 过期 / 无外发。
 */
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { test, finish } = require('./harness');
const { createMockGlan } = require('./mock-glan');
const glan = require('../lib/glan');
const { ToolError } = require('../lib/errors');

const tmpRoot = fs.mkdtempSync(path.join(os.tmpdir(), 'sgline-mcp-glan-'));

const PNG = Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]), Buffer.from('fake-png-body')]);
const JPEG = Buffer.concat([Buffer.from([0xff, 0xd8, 0xff]), Buffer.from('fake-jpeg-body')]);
const PDF = Buffer.from('%PDF-1.4\n% mock\n', 'latin1');

function writeTmp(name, bytes) {
  const file = path.join(tmpRoot, name);
  fs.writeFileSync(file, bytes);
  return file;
}

async function withMock(fn, options) {
  const mock = createMockGlan(options);
  await mock.ready;
  try {
    await fn(mock);
  } finally {
    await mock.close();
  }
}

async function rejects(fn, code) {
  let err = null;
  try {
    await fn();
  } catch (e) {
    err = e;
  }
  assert.ok(err instanceof ToolError, '应抛 ToolError（期待 ' + code + '），实际：' + err);
  assert.equal(err.code, code, err.message);
  return err;
}

async function paired(mock) {
  const t = new glan.Transfer();
  await glan.pair(t, { url: mock.url, code: mock.code });
  return t;
}

(async () => {
  await test('URL 守卫：只接受本机/区网 HTTP，拒绝公网与 https', () => {
    const good = [
      'http://192.168.1.20:8080/',
      'http://10.0.0.5:8080/',
      'http://172.20.3.4:8080/',
      'http://172.16.0.1:8080/',
      'http://172.31.255.1:8080/',
      'http://127.0.0.1:8080/',
      'http://localhost:8080/',
      'http://[::1]:8080/',
      'http://[fe80::1]:8080/',
      'http://[fd00::2]:8080/',
      'http://tablet.local:8080/',
    ];
    for (const u of good) {
      const base = glan.normalizeBase(u);
      assert.ok(base.origin && base.href, '应接受 ' + u);
    }
    const bad = [
      ['https://192.168.1.20:8080/', 'transfer-url'],
      ['ftp://192.168.1.2:21/', 'transfer-url'],
      ['not a url', 'transfer-url'],
      ['', 'transfer-url'],
      ['http://8.8.8.8:8080/', 'transfer-not-lan'],
      ['http://example.com:8080/', 'transfer-not-lan'],
      ['http://172.15.0.1:8080/', 'transfer-not-lan'],
      ['http://172.32.0.1:8080/', 'transfer-not-lan'],
      ['http://192.169.1.1:8080/', 'transfer-not-lan'],
      ['http://user:password@192.168.1.2:8080/', 'transfer-url'],
    ];
    for (const [u, code] of bad) {
      let err = null;
      try {
        glan.normalizeBase(u);
      } catch (e) {
        err = e;
      }
      assert.ok(err instanceof ToolError, '应拒绝 ' + u);
      assert.equal(err.code, code, u + ' → ' + err.message);
    }
  });

  await test('配对：未配对拒绝、错码 401、格式校验、成功不回显 token', async () => {
    await withMock(async (mock) => {
      const t = new glan.Transfer();
      await rejects(() => glan.upload(t, { text: 'x' }), 'not-paired');
      await rejects(() => glan.pair(t, { url: mock.url, code: '999999' }), 'unauthorized');
      await rejects(() => glan.pair(t, { url: mock.url, code: '12345' }), 'pair-code');
      await rejects(() => glan.pair(t, { url: mock.url, code: 'abcdef' }), 'pair-code');
      assert.equal(t.paired, false);

      const res = await glan.pair(t, { url: mock.url, code: '012345' });
      assert.equal(res.ok, true);
      assert.equal(res.facts.expiresIn, 600);
      assert.equal(t.paired, true);
      assert.equal(JSON.stringify(res).includes(mock.state.token), false, '结果不应回显 token');
      const req = mock.state.requests.find((r) => r.path === '/api/pair');
      assert.match(req.headers['content-type'], /^application\/json/);
      assert.equal(req.headers['content-length'], String(Buffer.byteLength('{"code":"012345"}')));

      // 每次开启只配对一次
      await rejects(() => glan.pair(t, { url: mock.url, code: '012345' }), 'conflict');
    });
  });

  await test('写文字：Bearer + text/plain + Content-Length，无 pin 头', async () => {
    await withMock(async (mock) => {
      const t = await paired(mock);
      const res = await glan.upload(t, { text: '你好，SGline', pin: false });
      assert.equal(res.ok, true);
      assert.equal(res.facts.sent, 'text');
      assert.equal(res.facts.bytes, Buffer.byteLength('你好，SGline', 'utf8'));
      assert.equal(res.facts.pin, false);
      assert.equal(mock.state.uploads.length, 1);
      const up = mock.state.uploads[0];
      assert.equal(up.text, '你好，SGline');
      assert.equal(up.pin, false);
      assert.equal(up.mime, 'text/plain');
      assert.match(up.contentType, /^text\/plain/);
      const req = mock.state.requests.filter((r) => r.path === '/api/upload').pop();
      assert.equal(req.headers['authorization'], 'Bearer ' + mock.state.token);
      assert.equal(req.headers['content-length'], String(up.bytes));
      assert.equal(req.headers['x-sgline-pin'], undefined);
      assert.equal(req.headers['expect'], '100-continue');
    });
  });

  await test('写文件：PNG/PDF 与 pin 头；JPEG 识别', async () => {
    await withMock(async (mock) => {
      const t = await paired(mock);
      const png = writeTmp('pic.png', PNG);
      const pdf = writeTmp('doc.pdf', PDF);
      const jpg = writeTmp('photo.jpeg', JPEG);

      const r1 = await glan.upload(t, { file: png, pin: true });
      assert.equal(r1.facts.sent, 'file');
      assert.equal(r1.facts.mime, 'image/png');
      assert.equal(r1.facts.pin, true);
      assert.equal(r1.facts.name, 'pic.png');
      assert.equal(mock.state.uploads[0].mime, 'image/png');
      assert.equal(mock.state.uploads[0].pin, true);
      const req = mock.state.requests.filter((r) => r.path === '/api/upload').pop();
      assert.equal(req.headers['x-sgline-pin'], 'true');
      assert.equal(req.headers['content-length'], String(PNG.length));

      await glan.upload(t, { file: pdf });
      assert.equal(mock.state.uploads[1].mime, 'application/pdf');
      assert.equal(mock.state.uploads[1].pin, false);
      assert.equal(mock.state.uploads[1].bytes, PDF.length);

      await glan.upload(t, { file: jpg });
      assert.equal(mock.state.uploads[2].mime, 'image/jpeg');
    });
  });

  await test('写校验：二选一、空、超限、类型不符、文件不存在', async () => {
    await withMock(async (mock) => {
      const t = await paired(mock);
      await rejects(() => glan.upload(t, {}), 'upload-input');
      await rejects(() => glan.upload(t, { text: 'a', file: writeTmp('x.png', PNG) }), 'upload-input');
      await rejects(() => glan.upload(t, { text: '' }), 'upload-empty');
      await rejects(() => glan.upload(t, { text: 'x'.repeat(256 * 1024 + 1) }), 'upload-too-large');
      await rejects(() => glan.upload(t, { file: path.join(tmpRoot, 'missing.png') }), 'upload-file');
      const fakePng = writeTmp('fake.png', PDF);
      await rejects(() => glan.upload(t, { file: fakePng }), 'upload-type');
      const txt = writeTmp('note.txt', Buffer.from('hello', 'utf8'));
      await rejects(() => glan.upload(t, { file: txt }), 'upload-type');
      const empty = writeTmp('empty.png', Buffer.alloc(0));
      await rejects(() => glan.upload(t, { file: empty }), 'upload-empty');
      assert.equal(mock.state.uploads.length, 0);
    });
  });

  await test('取走：md/tex 带文字与 sha256；png 只落盘；out 支持目录或文件', async () => {
    await withMock(async (mock) => {
      const t = await paired(mock);
      const outDir = path.join(tmpRoot, 'fetch-out');
      fs.mkdirSync(outDir, { recursive: true });

      const md = await glan.fetchContent(t, { type: 'md', out: outDir });
      assert.equal(md.ok, true);
      assert.match(md.facts.text, /逐项积分定理/);
      assert.equal(md.facts.contentType, 'text/markdown');
      assert.equal(md.facts.truncated, undefined);
      assert.equal(md.facts.file, path.join(outDir, 'sgline.md'));
      assert.equal(fs.readFileSync(md.facts.file, 'utf8'), mock.state.content.md.toString('utf8'));
      assert.equal(md.facts.sha256, crypto.createHash('sha256').update(mock.state.content.md).digest('hex'));
      assert.equal(md.facts.bytes, mock.state.content.md.length);

      const exact = path.join(outDir, 'nested', 'answer.tex');
      const tex = await glan.fetchContent(t, { type: 'tex', out: exact });
      assert.equal(tex.facts.file, exact);
      assert.match(tex.facts.text, /\\sum/);
      assert.equal(tex.facts.contentType, 'application/x-tex');

      // 默认目录：SGLINE_MCP_OUT（独立目录，避免旧文件干扰）；png 只落盘不带文字
      const envDir = path.join(tmpRoot, 'env-out');
      process.env.SGLINE_MCP_OUT = envDir;
      try {
        const png = await glan.fetchContent(t, { type: 'png' });
        assert.equal(png.facts.text, undefined);
        assert.deepEqual(fs.readFileSync(png.facts.file), mock.state.content.png);
        assert.equal(png.facts.contentType, 'image/png');
        assert.equal(path.dirname(png.facts.file), envDir);
        assert.match(png.facts.file, /sgline\.png$/);

        const pdf = await glan.fetchContent(t, { type: 'pdf' });
        assert.equal(path.dirname(pdf.facts.file), envDir);
        assert.equal(fs.readFileSync(pdf.facts.file, 'latin1'), mock.state.content.pdf.toString('latin1'));
      } finally {
        delete process.env.SGLINE_MCP_OUT;
      }

      // 同名再取不覆盖：目录里出现 -2 后缀
      const pngA = await glan.fetchContent(t, { type: 'png', out: outDir });
      const pngB = await glan.fetchContent(t, { type: 'png', out: outDir });
      assert.match(pngA.facts.file, /sgline\.png$/);
      assert.match(pngB.facts.file, /sgline-2\.png$/);
      assert.notEqual(pngA.facts.file, pngB.facts.file);

      const req = mock.state.requests.filter((r) => r.path === '/api/download').pop();
      assert.equal(req.headers['authorization'], 'Bearer ' + mock.state.token);
    });
  });

  await test('取走：404 没有可导出内容、非法 type、未配对', async () => {
    await withMock(async (mock) => {
      const t = await paired(mock);
      await rejects(() => glan.fetchContent(t, { type: 'exe' }), 'download-type');
      await rejects(() => glan.fetchContent(t, {}), 'download-type');
      mock.state.empty = true;
      const err = await rejects(() => glan.fetchContent(t, { type: 'md' }), 'not-found');
      assert.ok(err.hint.includes('正面'), '404 提示应指向正面内容：' + err.hint);
      const fresh = new glan.Transfer();
      await rejects(() => glan.fetchContent(fresh, { type: 'md' }), 'not-paired');
    });
  });

  await test('令牌过期：本地到期即拒绝并清空，提示重新配对', async () => {
    await withMock(async (mock) => {
      const t = await paired(mock);
      t.expiresAt = Date.now() - 1000;
      await rejects(() => glan.upload(t, { text: 'x' }), 'token-expired');
      assert.equal(t.token, '');
      assert.equal(t.paired, false);
      const st = glan.status(t);
      assert.equal(st.facts.paired, false);
      assert.ok(st.hint && st.hint.includes('sgline_pair'));
    });
    await withMock(async (mock) => {
      // 平板端先失效（令牌被轮换）：401，提示重新配对
      const t2 = await paired(mock);
      mock.state.token = 'rotated';
      const err = await rejects(() => glan.upload(t2, { text: 'x' }), 'unauthorized');
      assert.ok(err.hint.includes('sgline_pair'));
    });
  });

  await test('限流：429 + Retry-After 0 自动重试一次；Retry-After 30 不等待直接报错', async () => {
    await withMock(async (mock) => {
      const t = await paired(mock);
      mock.failNext(429, 0, 1);
      const res = await glan.upload(t, { text: '限流后重试' });
      assert.equal(res.ok, true);
      const uploadReqs = mock.state.requests.filter((r) => r.path === '/api/upload');
      assert.equal(uploadReqs.length, 2, '应重试一次');
      assert.equal(mock.state.uploads.length, 1);

      mock.failNext(429, 30, 1);
      const before = mock.state.requests.length;
      const err = await rejects(() => glan.upload(t, { text: '不等待' }), 'rate-limited');
      assert.equal(err.retryAfter, 30);
      assert.equal(mock.state.requests.length - before, 1, 'Retry-After 太大时不自动重试');
      assert.equal(mock.state.uploads.length, 1);
    });
  });

  await test('撤销：DELETE 204 清令牌；之后未配对；同次开启再配对 409', async () => {
    await withMock(async (mock) => {
      const t = await paired(mock);
      const res = await glan.unpair(t);
      assert.equal(res.ok, true);
      assert.equal(res.facts.revoked, true);
      assert.equal(t.paired, false);
      assert.equal(mock.state.token, null);
      const del = mock.state.requests.filter((r) => r.method === 'DELETE').pop();
      assert.equal(del.path, '/api/pair');
      await rejects(() => glan.upload(t, { text: 'x' }), 'not-paired');
      // 与平板实现一致：同次开启只配对一次，撤销后再配对 → 409 pair_used
      const again = await rejects(() => glan.pair(t, { url: mock.url, code: mock.code }), 'conflict');
      assert.ok(again.message.includes('pair_used'));
      // 本来就没配对
      const noop = await glan.unpair(t);
      assert.equal(noop.facts.revoked, false);
    });
  });

  await test('错误映射：503 忙自动重试、403 Host 不符、422 内容不符', async () => {
    await withMock(async (mock) => {
      const t = await paired(mock);
      mock.failNext(503, 0, 1, 'busy');
      const ok = await glan.upload(t, { text: '忙后重试' });
      assert.equal(ok.ok, true);
      assert.equal(mock.state.uploads.length, 1);
      assert.equal(mock.state.requests.filter((r) => r.path === '/api/upload').length, 2, '503 + Retry-After 0 应重试一次');

      mock.failNext(503, 30, 1, 'busy');
      const busy = await rejects(() => glan.upload(t, { text: '不等待' }), 'busy');
      assert.equal(busy.retryAfter, 30);

      mock.failNext(403, undefined, 1, 'host_forbidden');
      const forb = await rejects(() => glan.upload(t, { text: 'x' }), 'forbidden');
      assert.ok(forb.hint.includes('IP'), '403 提示应说明用平板显示的 IP 原样访问：' + forb.hint);

      mock.failNext(422, undefined, 1, 'invalid_content');
      const inv = await rejects(() => glan.upload(t, { text: 'x' }), 'invalid-content');
      assert.ok(inv.message.includes('invalid_content'));
    });
  });

  await test('上传带 Expect: 100-continue：平板先拒（401）时不写正文也能拿到错误', async () => {
    const http = require('node:http');
    const seen = [];
    const refusal = Buffer.from('{"error":"pair_required"}', 'utf8');
    const server = http.createServer((req, res) => {
      res.writeHead(500);
      res.end();
    });
    // 模拟平板在 beginTransfer 先拒：不读正文、不发 100 Continue，直接回 401
    server.on('checkContinue', (req, res) => {
      seen.push({ expect: req.headers['expect'], length: req.headers['content-length'], auth: req.headers['authorization'] });
      res.writeHead(401, {
        'Content-Type': 'application/json; charset=utf-8',
        'Content-Length': String(refusal.length),
        Connection: 'close',
      });
      res.end(refusal);
    });
    await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
    const url = 'http://127.0.0.1:' + server.address().port + '/';
    try {
      const t = new glan.Transfer();
      t.base = glan.normalizeBase(url);
      t.url = t.base.href;
      t.token = 'x'.repeat(43);
      t.expiresAt = Date.now() + 60000;
      const big = '大正文'.repeat(20000);
      const err = await rejects(() => glan.upload(t, { text: big }), 'unauthorized');
      assert.ok(err.message.includes('pair_required'));
      assert.equal(seen.length, 1);
      assert.equal(seen[0].expect, '100-continue');
      assert.equal(seen[0].auth, 'Bearer ' + t.token);
      assert.equal(Number(seen[0].length), Buffer.byteLength(big, 'utf8'));
    } finally {
      await new Promise((resolve) => server.close(resolve));
    }
  });

  await test('撤销：平板连不上时只清本地令牌并如实说明', async () => {
    const mock = createMockGlan();
    await mock.ready;
    const t = await paired(mock);
    await mock.close();
    const res = await glan.unpair(t);
    assert.equal(res.ok, true);
    assert.equal(res.facts.revoked, false);
    assert.equal(res.facts.remote, 'unreachable');
    assert.equal(t.paired, false);
    assert.ok(res.limitations.some((s) => s.includes('连不上平板')));
  });

  await test('status：未配对给 hint；配对后给剩余秒数', async () => {
    const t = new glan.Transfer();
    const st = glan.status(t);
    assert.equal(st.facts.paired, false);
    assert.ok(st.hint.includes('sgline_pair'));
    await withMock(async (mock) => {
      const p = await paired(mock);
      const s = glan.status(p);
      assert.equal(s.facts.paired, true);
      assert.ok(s.facts.expiresIn > 590 && s.facts.expiresIn <= 600, 'expiresIn=' + s.facts.expiresIn);
      assert.equal(s.facts.url, mock.url);
    });
  });

  fs.rmSync(tmpRoot, { recursive: true, force: true });
  finish();
})().catch((e) => {
  console.error(e);
  process.exit(1);
});
