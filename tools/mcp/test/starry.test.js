'use strict';

/*
 * 本地 Starry 资料（只读目录）→ starry_rebuild / starry_ways / starry_remember 定向测试。
 * 基线来自 ai/src/main/assets/starry/samples/calc.*（C-starry 的可复用样本）。
 */
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { test, finish } = require('./harness');
const starry = require('../lib/starry');
const { ToolError } = require('../lib/errors');

const SAMPLES = path.resolve(__dirname, '..', '..', '..', 'ai', 'src', 'main', 'assets', 'starry', 'samples');
const readSample = (name) => JSON.parse(fs.readFileSync(path.join(SAMPLES, name), 'utf8'));
const rawSample = readSample('calc.raw.json');
const opsSample = readSample('calc.ops.json');
const expect = readSample('calc.expect.json');

const tmpRoot = fs.mkdtempSync(path.join(os.tmpdir(), 'sgline-mcp-starry-'));

function materialJsonl(name) {
  const dir = path.join(tmpRoot, name);
  fs.mkdirSync(dir, { recursive: true });
  const rawPad = rawSample.filter((r) => !String(r.id).startsWith('talk-'));
  const rawPc = rawSample.filter((r) => String(r.id).startsWith('talk-'));
  fs.writeFileSync(path.join(dir, 'raw-pad.jsonl'), rawPad.map((r) => JSON.stringify(r)).join('\n') + '\n');
  fs.writeFileSync(path.join(dir, 'raw-pc.jsonl'), rawPc.map((r) => JSON.stringify(r)).join('\n') + '\n');
  for (const device of ['pad', 'pc']) {
    const list = opsSample.filter((o) => o.d === device);
    fs.writeFileSync(path.join(dir, 'ops-' + device + '.jsonl'), list.map((o) => JSON.stringify(o)).join('\n') + '\n');
  }
  return dir;
}

function materialJson(name) {
  const dir = path.join(tmpRoot, name);
  fs.mkdirSync(dir, { recursive: true });
  fs.writeFileSync(path.join(dir, 'raw.json'), JSON.stringify(rawSample));
  fs.writeFileSync(path.join(dir, 'ops.json'), JSON.stringify({ events: opsSample }));
  return dir;
}

function snapshotDir(dir) {
  const out = {};
  for (const name of fs.readdirSync(dir).sort()) {
    out[name] = crypto.createHash('sha256').update(fs.readFileSync(path.join(dir, name))).digest('hex');
  }
  return out;
}

function expectToolError(fn, code) {
  let err = null;
  try {
    fn();
  } catch (e) {
    err = e;
  }
  assert.ok(err instanceof ToolError, '应抛 ToolError（期待 ' + code + '）');
  assert.equal(err.code, code, err.message);
  return err;
}

(async () => {
  const dirJsonl = materialJsonl('calc-jsonl');
  const dirJson = materialJson('calc-json');

  await test('jsonl 目录：重算计数与样本基线一致', () => {
    const res = starry.rebuild({ dir: dirJsonl });
    assert.equal(res.ok, true);
    assert.deepEqual(res.source.files, ['ops-pad.jsonl', 'ops-pc.jsonl', 'raw-pad.jsonl', 'raw-pc.jsonl']);
    assert.equal(res.source.raw, rawSample.length);
    assert.equal(res.source.ops, opsSample.length);
    assert.deepEqual(res.facts.counts, {
      nodes: expect.brief.nodes,
      edges: expect.brief.edges,
      claims: expect.brief.claims,
      bad: expect.brief.bad,
    });
    assert.equal(res.facts.version, expect.brief.version);
    assert.equal(res.facts.graphTotal, expect.brief.nodes);
    assert.equal(res.facts.truncated, false);
    assert.deepEqual(res.facts.alias, expect.alias);
    assert.deepEqual(res.facts.splits, expect.splits);
    const problems = {};
    for (const p of res.facts.problems) problems[p.id] = p.code;
    for (const id of Object.keys(expect.problems)) assert.equal(problems[id], expect.problems[id], 'problem ' + id);
    const pInt = res.facts.graph.find((n) => n.id === 'p-int');
    assert.ok(pInt, '应有 p-int 节点');
    assert.equal(pInt.kind, 'proposition');
    assert.equal(pInt.name, '逐项积分定理');
    assert.equal(pInt.level, 3);
    assert.equal(pInt.wrong, true);
    assert.equal(pInt.levelName, '自己写出来过');
  });

  await test('json 目录（raw.json / ops.json）：与 jsonl 结果一致', () => {
    const a = starry.rebuild({ dir: dirJsonl });
    const b = starry.rebuild({ dir: dirJson });
    assert.deepEqual(b.facts.counts, a.facts.counts);
    assert.deepEqual(b.facts.problems, a.facts.problems);
    assert.deepEqual(b.facts.graph, a.facts.graph);
    assert.deepEqual(b.source.files, ['ops.json', 'raw.json']);
  });

  await test('ways：样本期望的四条路逐条一致', () => {
    const res = starry.ways({ dir: dirJsonl, goal: expect.ways.goal, known: expect.ways.known });
    assert.equal(res.ok, true);
    assert.deepEqual(res.facts.routes, expect.ways.expect);
    assert.equal(res.facts.total, expect.ways.expect.length);
    assert.deepEqual(res.facts.known, expect.ways.known);
  });

  await test('ways：known 接受逗号/顿号分隔字符串；无路时给限制说明', () => {
    const res = starry.ways({ dir: dirJson, goal: '可逐项积分', known: '每项连续、闭区间' });
    assert.deepEqual(res.facts.routes, expect.ways.expect);
    const none = starry.ways({ dir: dirJsonl, goal: '资料里没有的结论 xyz', known: [] });
    assert.equal(none.ok, true);
    assert.deepEqual(none.facts.routes, []);
    assert.equal(none.facts.total, 0);
    assert.ok(none.limitations.some((s) => s.includes('没有可走的定理')));
  });

  await test('remember：含原文与 live 说法，不含被推翻的说法', () => {
    const res = starry.remember({ dir: dirJsonl, node: expect.remember.node });
    assert.equal(res.ok, true);
    for (const s of expect.remember.include) assert.ok(res.facts.text.includes(s), '应包含：' + s);
    for (const s of expect.remember.exclude) assert.ok(!res.facts.text.includes(s), '不应包含：' + s);
    assert.ok(res.facts.claims.every((c) => c.status === 'live'));
    assert.ok(res.facts.evidence.every((e) => e.ev !== 'ai'));
    // 按名称也能查到同一节点
    const byName = starry.remember({ dir: dirJsonl, node: '逐项积分定理' });
    assert.equal(byName.facts.id, expect.remember.node);
  });

  await test('只读：所有查询前后资料目录逐字节不变', () => {
    const before = snapshotDir(dirJsonl);
    starry.rebuild({ dir: dirJsonl, limit: 5 });
    starry.ways({ dir: dirJsonl, goal: '可逐项积分', known: ['每项连续'] });
    starry.remember({ dir: dirJsonl, node: 'p-int' });
    const after = snapshotDir(dirJsonl);
    assert.deepEqual(after, before);
  });

  await test('limit 与截断：limit=3 只回 3 行并标 truncated', () => {
    const res = starry.rebuild({ dir: dirJsonl, limit: 3 });
    assert.equal(res.facts.graph.length, 3);
    assert.equal(res.facts.truncated, true);
    assert.equal(res.facts.graphTotal, expect.brief.nodes);
    const big = starry.rebuild({ dir: dirJsonl, limit: 99999 });
    assert.equal(big.facts.graph.length, expect.brief.nodes);
    assert.equal(big.facts.truncated, false);
  });

  await test('stale 只在传 now 时计算；limitations 如实说明', () => {
    const without = starry.rebuild({ dir: dirJsonl });
    assert.ok(without.limitations.some((s) => s.includes('未传 now')));
    const withNow = starry.rebuild({ dir: dirJsonl, now: Date.now() });
    assert.ok(!withNow.limitations.some((s) => s.includes('未传 now')));
    assert.deepEqual(withNow.facts.counts, without.facts.counts);
    assert.ok(without.limitations.some((s) => s.includes('只读')));
  });

  await test('错误：目录不存在 / 无资料 / 坏 jsonl / goal 空 / 节点不存在', () => {
    expectToolError(() => starry.rebuild({}), 'starry-dir');
    expectToolError(() => starry.rebuild({ dir: path.join(tmpRoot, 'nope') }), 'starry-dir');
    const emptyDir = path.join(tmpRoot, 'empty');
    fs.mkdirSync(emptyDir, { recursive: true });
    fs.writeFileSync(path.join(emptyDir, 'notes.txt'), 'ignore me');
    expectToolError(() => starry.rebuild({ dir: emptyDir }), 'starry-material');
    const badDir = path.join(tmpRoot, 'bad-jsonl');
    fs.mkdirSync(badDir, { recursive: true });
    fs.writeFileSync(path.join(badDir, 'raw-pad.jsonl'), '{"id":"a","by":"article","side":"front"}\n{broken\n');
    const err = expectToolError(() => starry.rebuild({ dir: badDir }), 'starry-material');
    assert.ok(err.message.includes('raw-pad.jsonl:2'), '错误应指到 文件:行号：' + err.message);
    expectToolError(() => starry.ways({ dir: dirJsonl, goal: '  ' }), 'starry-goal');
    expectToolError(() => starry.remember({ dir: dirJsonl, node: 'no-such-node' }), 'starry-node-missing');
  });

  await test('只认用户指定的目录：旁边的目录不会被读', () => {
    const sibling = path.join(tmpRoot, 'sibling');
    fs.mkdirSync(sibling, { recursive: true });
    fs.writeFileSync(path.join(sibling, 'ops-pad.jsonl'), JSON.stringify({ id: 'x1', t: 1, d: 'pad', by: 'article', do: 'node', node: 'ghost', kind: 'concept', name: '幽灵', def: '不该出现', src: ['a'] }) + '\n');
    const res = starry.rebuild({ dir: dirJsonl });
    assert.equal(res.facts.graph.some((n) => n.id === 'ghost'), false);
  });

  fs.rmSync(tmpRoot, { recursive: true, force: true });
  finish();
})().catch((e) => {
  console.error(e);
  process.exit(1);
});
