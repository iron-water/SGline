'use strict';

/*
 * 真机 / 模拟器端到端（可选；未设置环境变量时跳过，退出码 0）。
 *
 *   $env:SGLINE_TRANSFER_URL='http://127.0.0.1:8080/'
 *   $env:SGLINE_TRANSFER_CODE='123456'
 *   node tools/mcp/test/e2e-live.js
 *
 * 模拟器：先在平板 app 打开「传到电脑」，再 adb forward tcp:8080 tcp:<平板端口>，
 * 网址填 http://127.0.0.1:8080/，配对码照抄平板画面（保留前导零）。
 * 流程经 MCP stdio 全链路：initialize → pair → status → 写文字 → 取 md/tex/png → unpair。
 * 只连给定的区网地址，不外发。
 */
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { startMcp, payloadOf } = require('./mcp-client');

const url = process.env.SGLINE_TRANSFER_URL;
const code = process.env.SGLINE_TRANSFER_CODE;

(async () => {
  if (!url || !code) {
    console.log('skip: 未设置 SGLINE_TRANSFER_URL / SGLINE_TRANSFER_CODE（真机或模拟器 adb forward 后再跑）');
    return;
  }
  const outDir = fs.mkdtempSync(path.join(os.tmpdir(), 'sgline-mcp-live-'));
  const c = startMcp();
  let failed = 0;
  const step = async (name, fn) => {
    try {
      await fn();
      console.log('ok   ' + name);
    } catch (e) {
      failed++;
      console.log('FAIL ' + name + ': ' + (e && e.message ? e.message : e));
    }
  };
  try {
    await step('initialize', async () => {
      const r = await c.init();
      assert.equal(r.result.serverInfo.name, 'sgline-mcp');
    });
    await step('sgline_pair', async () => {
      const p = payloadOf(await c.call('sgline_pair', { url, code }));
      assert.equal(p.ok, true, JSON.stringify(p.error || p));
      console.log('     已配对，令牌有效 ' + p.facts.expiresIn + ' 秒（只在内存）');
    });
    await step('sgline_status', async () => {
      const s = payloadOf(await c.call('sgline_status', {}));
      assert.equal(s.facts.paired, true);
    });
    await step('sgline_write 文字', async () => {
      const w = payloadOf(await c.call('sgline_write', { text: 'SGline MCP 端到端测试：这是一行写到正面的文字。' }));
      assert.equal(w.ok, true, JSON.stringify(w.error || w));
      console.log('     已送 ' + w.facts.bytes + ' 字节（' + w.facts.mime + '）');
    });
    await step('sgline_fetch md', async () => {
      const f = payloadOf(await c.call('sgline_fetch', { type: 'md', out: outDir }));
      assert.equal(f.ok, true, JSON.stringify(f.error || f));
      console.log('     md → ' + f.facts.file + '（' + f.facts.bytes + ' 字节）');
    });
    await step('sgline_fetch tex', async () => {
      const f = payloadOf(await c.call('sgline_fetch', { type: 'tex', out: outDir }));
      assert.equal(f.ok, true, JSON.stringify(f.error || f));
      console.log('     tex → ' + f.facts.file + '（' + f.facts.bytes + ' 字节）');
    });
    await step('sgline_fetch png', async () => {
      const f = payloadOf(await c.call('sgline_fetch', { type: 'png', out: outDir }));
      assert.equal(f.ok, true, JSON.stringify(f.error || f));
      console.log('     png → ' + f.facts.file + '（' + f.facts.bytes + ' 字节）');
    });
    await step('sgline_unpair', async () => {
      const u = payloadOf(await c.call('sgline_unpair', {}));
      assert.equal(u.ok, true);
      assert.equal(u.facts.revoked, true);
    });
  } finally {
    const exitCode = await c.close();
    if (exitCode !== 0) {
      failed++;
      console.log('FAIL server exit code ' + exitCode + '（stderr: ' + c.stderr.slice(0, 300) + '）');
    }
  }
  console.log(failed ? '\n' + failed + ' step(s) failed' : '\nlive e2e passed');
  process.exit(failed ? 1 : 0);
})().catch((e) => {
  console.error(e);
  process.exit(1);
});
