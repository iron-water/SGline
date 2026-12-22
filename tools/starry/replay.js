'use strict';
/*
 * Starry 回放 CLI（F 阶段排查用，无第三方依赖）：
 *   node tools/starry/replay.js                       回放内置 calc 样本
 *   node tools/starry/replay.js --ops x.json --raw y.json
 *   node tools/starry/replay.js --ways 可逐项积分 --known 每项连续,闭区间
 *   node tools/starry/replay.js --remember p-int
 *   node tools/starry/replay.js --check           只用 check（整批检查）而不是 rebuild
 */
const fs = require('node:fs');
const path = require('node:path');

const ASSET_DIR = path.resolve(__dirname, '..', '..', 'ai', 'src', 'main', 'assets', 'starry');
const Starry = require(path.join(ASSET_DIR, 'starry.js'));

function arg(name, fallback) {
  const i = process.argv.indexOf('--' + name);
  if (i < 0) return fallback;
  const v = process.argv[i + 1];
  return (v && !v.startsWith('--')) ? v : true;
}
const readJSON = (p) => JSON.parse(fs.readFileSync(p, 'utf8'));

const opsPath = arg('ops', null);
const rawPath = arg('raw', null);
const ops = opsPath ? readJSON(path.resolve(process.cwd(), opsPath)) : readJSON(path.join(ASSET_DIR, 'samples', 'calc.ops.json'));
const raw = rawPath ? readJSON(path.resolve(process.cwd(), rawPath)) : readJSON(path.join(ASSET_DIR, 'samples', 'calc.raw.json'));

const opts = { raw };

if (arg('check', false)) {
  const res = Starry.check(ops, opts);
  console.log(JSON.stringify(res, null, 2));
  process.exit(res.ok ? 0 : 1);
}

const state = Starry.rebuild(ops, opts);
console.log('brief   ', JSON.stringify(Starry.rebuild(ops, Object.assign({ brief: true }, opts))));
if (state.problems.length) {
  console.log('problems');
  for (const p of state.problems) console.log('  ' + p.id + '  ' + p.code + '  ' + p.hint);
}
console.log('nodes');
for (const id of Object.keys(state.graph)) {
  const n = state.graph[id];
  const bits = ['level=' + n.level, n.wrong ? 'wrong' : '', n.stale ? 'stale' : ''].filter(Boolean).join(' ');
  console.log('  ' + id.padEnd(10) + n.kind.padEnd(12) + (n.name || '').padEnd(18) + bits);
}
if (Object.keys(state.alias).length) console.log('alias  ', JSON.stringify(state.alias));
if (Object.keys(state.splits).length) console.log('splits ', JSON.stringify(state.splits));

const goal = arg('ways', null);
if (goal && typeof goal === 'string') {
  const known = String(arg('known', '') || '').split(',').map((s) => s.trim()).filter(Boolean);
  console.log('ways(' + goal + '; known=' + known.join('、') + ')');
  for (const w of Starry.ways(state, goal, known)) {
    console.log('  need [' + w.need.join('、') + ']  via ' + w.via.join(' ← '));
  }
}
const rem = arg('remember', null);
if (rem && typeof rem === 'string') {
  const r = Starry.remember(state, rem);
  console.log('remember(' + rem + ')');
  console.log(r ? r.text : '  (not found)');
}
