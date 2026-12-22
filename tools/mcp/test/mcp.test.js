'use strict';

/*
 * MCP stdio 端到端定向测试：真实拉起 server.js，经 JSON-RPC 行协议调用全部 8 个工具；
 * 互传部分用 mock-glan 按 PROTOCOL.md v1 起真实 HTTP 服务。
 */
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { test, finish } = require('./harness');
const { startMcp, payloadOf } = require('./mcp-client');
const { createMockGlan } = require('./mock-glan');

const SAMPLES = path.resolve(__dirname, '..', '..', '..', 'ai', 'src', 'main', 'assets', 'starry', 'samples');
const tmpRoot = fs.mkdtempSync(path.join(os.tmpdir(), 'sgline-mcp-mcp-'));

const materialDir = path.join(tmpRoot, 'material');
fs.mkdirSync(materialDir, { recursive: true });
fs.copyFileSync(path.join(SAMPLES, 'calc.raw.json'), path.join(materialDir, 'raw.json'));
fs.writeFileSync(
  path.join(materialDir, 'ops.json'),
  JSON.stringify({ events: JSON.parse(fs.readFileSync(path.join(SAMPLES, 'calc.ops.json'), 'utf8')) })
);

const PNG_BYTES = Buffer.concat([
  Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]),
  Buffer.from('mcp-png-body'),
]);

(async () => {
  await test('initialize / tools/list：8 个工具、schema 与能力声明', async () => {
    const c = startMcp();
    try {
      const init = await c.init('2024-11-05');
      assert.equal(init.result.protocolVersion, '2024-11-05');
      assert.ok(init.result.capabilities.tools);
      assert.equal(init.result.serverInfo.name, 'sgline-mcp');
      assert.ok(init.result.instructions && init.result.instructions.length > 0);

      const list = await c.request('tools/list', {});
      const tools = list.result.tools;
      assert.deepEqual(
        tools.map((t) => t.name).sort(),
        ['sgline_fetch', 'sgline_pair', 'sgline_status', 'sgline_unpair', 'sgline_write', 'starry_rebuild', 'starry_remember', 'starry_ways']
      );
      for (const t of tools) {
        assert.ok(t.description && t.description.length > 10, t.name + ' 缺少说明');
        assert.equal(t.inputSchema.type, 'object', t.name + ' schema');
        assert.equal(typeof t.inputSchema.properties, 'object', t.name + ' properties');
      }
      const ping = await c.request('ping', {});
      assert.deepEqual(ping.result, {});
      const unsupported = await c.request('prompts/list', {});
      assert.equal(unsupported.error.code, -32601);
      const unknownTool = await c.request('tools/call', { name: 'nope', arguments: {} });
      assert.equal(unknownTool.error.code, -32602);
    } finally {
      const code = await c.close();
      assert.equal(code, 0, 'stdin 关闭后应以 0 退出（stderr: ' + c.stderr.slice(0, 300) + '）');
      assert.equal(c.stray.filter((s) => s.nonJson).length, 0, 'stdout 只能有 JSON-RPC 行');
    }
  });

  await test('initialize：支持的协议版本原样回，未知版本回退', async () => {
    const c = startMcp();
    try {
      const a = await c.request('initialize', {
        protocolVersion: '2025-06-18',
        capabilities: {},
        clientInfo: { name: 't', version: '0' },
      });
      assert.equal(a.result.protocolVersion, '2025-06-18');
      const b = await c.request('initialize', {
        protocolVersion: '1999-01-01',
        capabilities: {},
        clientInfo: { name: 't', version: '0' },
      });
      assert.equal(b.result.protocolVersion, '2024-11-05');
    } finally {
      assert.equal(await c.close(), 0);
    }
  });

  await test('starry_* 经 stdio：rebuild / ways / remember 与样本基线一致', async () => {
    const c = startMcp();
    try {
      await c.init();
      const r1 = await c.call('starry_rebuild', { dir: materialDir });
      assert.equal(r1.result.isError, false);
      const p1 = payloadOf(r1);
      assert.deepEqual(p1, r1.result.structuredContent, 'structuredContent 应与 content 文本一致');
      assert.equal(p1.ok, true);
      assert.deepEqual(p1.facts.counts, { nodes: 15, edges: 7, claims: 2, bad: 10 });
      assert.equal(p1.facts.problemsTotal, 10);
      assert.ok(p1.limitations.some((s) => s.includes('只读')));

      const r2 = await c.call('starry_ways', { dir: materialDir, goal: '可逐项积分', known: ['每项连续', '闭区间'] });
      const p2 = payloadOf(r2);
      assert.equal(p2.ok, true);
      assert.equal(p2.facts.total, 4);
      assert.deepEqual(p2.facts.routes[0], { need: ['一致收敛'], via: ['逐项积分定理'] });

      const r3 = await c.call('starry_remember', { dir: materialDir, node: 'p-int' });
      const p3 = payloadOf(r3);
      assert.equal(p3.ok, true);
      assert.ok(p3.facts.text.includes('逐项积分定理'));
      assert.ok(p3.facts.text.includes('原文'));
    } finally {
      assert.equal(await c.close(), 0);
    }
  });

  await test('starry 错误：isError=true 且带 code / message / hint', async () => {
    const c = startMcp();
    try {
      await c.init();
      const bad = await c.call('starry_rebuild', { dir: path.join(tmpRoot, 'missing') });
      assert.equal(bad.result.isError, true);
      const p = payloadOf(bad);
      assert.equal(p.ok, false);
      assert.equal(p.error.code, 'starry-dir');
      assert.ok(p.error.message.length > 0);
      assert.ok(p.error.hint.length > 0);

      const noGoal = await c.call('starry_ways', { dir: materialDir });
      assert.equal(noGoal.result.isError, true);
      assert.equal(payloadOf(noGoal).error.code, 'starry-goal');
    } finally {
      assert.equal(await c.close(), 0);
    }
  });

  await test('互传端到端：pair → status → write 文字/图片 → fetch md/png → unpair', async () => {
    const mock = createMockGlan();
    await mock.ready;
    const c = startMcp();
    try {
      await c.init();

      const before = await c.call('sgline_write', { text: 'x' });
      assert.equal(before.result.isError, true);
      assert.equal(payloadOf(before).error.code, 'not-paired');
      const st0 = payloadOf(await c.call('sgline_status', {}));
      assert.equal(st0.facts.paired, false);
      assert.ok(st0.hint.includes('sgline_pair'));

      const wrongCode = payloadOf(await c.call('sgline_pair', { url: mock.url, code: '000000' }));
      assert.equal(wrongCode.ok, false);
      assert.equal(wrongCode.error.code, 'unauthorized');
      assert.ok(wrongCode.error.message.includes('bad_code'));

      const pair = payloadOf(await c.call('sgline_pair', { url: mock.url, code: mock.code }));
      assert.equal(pair.ok, true, JSON.stringify(pair.error || pair));
      assert.equal(pair.facts.expiresIn, 600);
      assert.equal(JSON.stringify(pair).includes(mock.state.token), false, '结果不应回显 token');

      const st1 = payloadOf(await c.call('sgline_status', {}));
      assert.equal(st1.facts.paired, true);
      assert.ok(st1.facts.expiresIn > 0);
      assert.equal(st1.facts.url, mock.url);

      const w1 = payloadOf(await c.call('sgline_write', { text: 'AI 写到纸上的一句话' }));
      assert.equal(w1.ok, true);
      assert.equal(mock.state.uploads[0].text, 'AI 写到纸上的一句话');
      assert.equal(mock.state.uploads[0].pin, false);

      const pngPath = path.join(tmpRoot, 'shot.png');
      fs.writeFileSync(pngPath, PNG_BYTES);
      const w2 = payloadOf(await c.call('sgline_write', { file: pngPath, pin: true }));
      assert.equal(w2.ok, true);
      assert.equal(mock.state.uploads[1].mime, 'image/png');
      assert.equal(mock.state.uploads[1].pin, true);
      assert.equal(mock.state.uploads[1].bytes, PNG_BYTES.length);

      const outDir = path.join(tmpRoot, 'out');
      fs.mkdirSync(outDir, { recursive: true });
      const f1 = payloadOf(await c.call('sgline_fetch', { type: 'md', out: outDir }));
      assert.equal(f1.ok, true);
      assert.match(f1.facts.text, /逐项积分定理/);
      assert.ok(fs.existsSync(f1.facts.file));
      const f2 = payloadOf(await c.call('sgline_fetch', { type: 'png', out: outDir }));
      assert.equal(f2.ok, true);
      assert.equal(f2.facts.text, undefined);
      assert.equal(f2.facts.contentType, 'image/png');
      assert.deepEqual(fs.readFileSync(f2.facts.file), mock.state.content.png);

      const un = payloadOf(await c.call('sgline_unpair', {}));
      assert.equal(un.ok, true);
      assert.equal(un.facts.revoked, true);

      const after = await c.call('sgline_write', { text: 'x' });
      assert.equal(after.result.isError, true);
      assert.equal(payloadOf(after).error.code, 'not-paired');

      const reused = payloadOf(await c.call('sgline_pair', { url: mock.url, code: mock.code }));
      assert.equal(reused.ok, false);
      assert.equal(reused.error.code, 'conflict');
      assert.ok(reused.error.message.includes('pair_used'));
    } finally {
      assert.equal(await c.close(), 0, 'stderr: ' + c.stderr.slice(0, 300));
      await mock.close();
    }
  });

  await test('sgline_write 参数校验：二选一、未配对给 hint', async () => {
    const c = startMcp();
    try {
      await c.init();
      const both = payloadOf(await c.call('sgline_write', { text: 'a', file: 'b.png' }));
      assert.equal(both.ok, false);
      assert.equal(both.error.code, 'upload-input');
      const none = payloadOf(await c.call('sgline_write', {}));
      assert.equal(none.error.code, 'upload-input');
      const unpaired = payloadOf(await c.call('sgline_fetch', { type: 'md' }));
      assert.equal(unpaired.error.code, 'not-paired');
      assert.ok(unpaired.error.hint.includes('sgline_pair'));
    } finally {
      assert.equal(await c.close(), 0);
    }
  });

  await test('分帧与协议错误：Content-Length 帧、坏 JSON、缺 method、批量、非对象参数', async () => {
    const c = startMcp();
    try {
      const body = JSON.stringify({ jsonrpc: '2.0', id: 101, method: 'ping', params: {} });
      c.writeRaw('Content-Length: ' + Buffer.byteLength(body) + '\r\n\r\n' + body);
      const pong = await c.waitStray((m) => m && m.id === 101);
      assert.deepEqual(pong.result, {});

      const ping = await c.request('ping', {});
      assert.deepEqual(ping.result, {});

      c.writeRaw('not json at all\n');
      const perr = await c.waitStray((m) => m && m.error && m.error.code === -32700);
      assert.equal(perr.id, null);

      c.writeRaw('{"jsonrpc":"2.0","id":"bad-1"}\n');
      const ierr = await c.waitStray((m) => m && m.id === 'bad-1');
      assert.equal(ierr.error.code, -32600);

      c.writeRaw('[{"jsonrpc":"2.0","id":1,"method":"ping"}]\n');
      const berr = await c.waitStray((m) => m && m.id === null && m.error && m.error.code === -32600 && /batch/i.test(m.error.message));
      assert.equal(berr.id, null);

      const badArgs = await c.request('tools/call', { name: 'sgline_status', arguments: [] });
      assert.equal(badArgs.error.code, -32602);
    } finally {
      assert.equal(await c.close(), 0);
      assert.equal(c.stray.filter((s) => s.nonJson).length, 0, 'stdout 只能有 JSON-RPC 行');
    }
  });

  fs.rmSync(tmpRoot, { recursive: true, force: true });
  finish();
})().catch((e) => {
  console.error(e);
  process.exit(1);
});
