// 离线 10 页同步模拟（不需要 Obsidian、不联网）：
// node tools/obsidian/scripts/simulate-10-pages.mjs
// 在 tools/obsidian/work/sim-vault（已忽略）建一个临时 vault，模拟 G-sync 平板推送 10 页、
// 增量改 1 页、取走续写文字，并打印 vault 结果。

import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { createRequire } from 'node:module';

const require = createRequire(import.meta.url);
const here = path.dirname(fileURLToPath(import.meta.url));
const pluginRoot = path.resolve(here, '..');
const { SyncServer } = require(path.join(pluginRoot, 'src', 'server.js'));
const fixtures = require(path.join(pluginRoot, 'test', 'fixtures.js'));
const { FakeTablet } = require(path.join(pluginRoot, 'test', 'fake-tablet.js'));

const vaultRoot = path.join(pluginRoot, 'work', 'sim-vault');
fs.rmSync(vaultRoot, { recursive: true, force: true });
fs.mkdirSync(vaultRoot, { recursive: true });

const server = new SyncServer({ vaultRoot, port: 0, host: '127.0.0.1', name: 'sim-vault' });
const info = await server.start();
const tablet = new FakeTablet('http://127.0.0.1:' + info.port);
const log = (...args) => console.log(...args);

try {
  const ping = await tablet.ping();
  log('ping        ->', ping.status, JSON.stringify(ping.json));
  const pair = await tablet.pair(server.code);
  log('pair        ->', pair.status, 'token', (pair.json.token || '').slice(0, 8) + '…');
  log('pair code   ->', server.code, '(面板上显示的 6 位数字)');

  const note = fixtures.makeNote('n1', '微積分筆記', 10);
  const first = await tablet.syncLibrary([note]);
  log(
    'sync #1     -> want',
    first.want.length,
    'notes /',
    first.want[0].pages.length,
    'pages, uploaded',
    first.uploaded,
    'files, continue=' + JSON.stringify(first.continueText)
  );

  const second = await tablet.syncLibrary([note]);
  log('sync #2     -> want', second.want.length, ', uploaded', second.uploaded, '(incremental: nothing to send)');

  note.files[7].sgp = fixtures.makeSgpPage(77);
  note.files[7].png = fixtures.makePng(10, 20, 30);
  const third = await tablet.syncLibrary([note]);
  log('sync #3     -> want', JSON.stringify(third.want), ', uploaded', third.uploaded, '(only page 7 changed)');

  server.store.pushContinue({
    id: 'c-1',
    text: '【接著寫】逐項積分的條件\n> 要注意這只是充分條件。\n問題：那要用什麼辦法說明？',
    title: '逐項積分的條件',
    article: { path: '文章/逐項積分的條件.md', title: '逐項積分的條件', fingerprint: '0'.repeat(64) },
    question: '那要用什麼辦法說明？',
    at: Date.now(),
  });
  const fourth = await tablet.syncLibrary([note]);
  log('sync #4     -> continue:', JSON.stringify(fourth.continueText));
  const fifth = await tablet.syncLibrary([note]);
  log('sync #5     -> continue:', JSON.stringify(fifth.continueText), '(delivered once)');

  const folder = path.join(vaultRoot, 'SGline', 'notes', fs.readdirSync(path.join(vaultRoot, 'SGline', 'notes'))[0]);
  const pages = fs.readdirSync(path.join(folder, 'pages')).sort();
  const manifest = JSON.parse(fs.readFileSync(path.join(folder, 'manifest.json'), 'utf8'));
  log('');
  log('vault       ->', path.relative(path.dirname(pluginRoot), folder));
  log('note.md     ->', fs.statSync(path.join(folder, 'note.md')).size, 'bytes');
  log('pages       ->', pages.length, 'files:', pages.join(' '));
  log('manifest    ->', Object.keys(manifest.files).length, 'pages recorded, noteMdSha', manifest.noteMdSha.slice(0, 12) + '…');
  log('sgp header  ->', JSON.stringify(fs.readFileSync(path.join(folder, 'pages', '001.sgp')).subarray(0, 8).toString('latin1')));
} finally {
  await server.stop();
}
