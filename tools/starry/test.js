'use strict';
/*
 * Starry 核心 Node 回归（无第三方依赖）：node tools/starry/test.js
 * 逐条核对 ai/src/main/assets/starry/starry.js 与同目录 samples/ 的协议与样例。
 */
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const ASSET_DIR = path.resolve(__dirname, '..', '..', 'ai', 'src', 'main', 'assets', 'starry');
const ASSET_JS = path.join(ASSET_DIR, 'starry.js');
const Starry = require(ASSET_JS);

const DAY = 24 * 3600 * 1000;
const readSample = (name) => JSON.parse(fs.readFileSync(path.join(ASSET_DIR, 'samples', name), 'utf8'));

let pass = 0;
const failures = [];
function test(name, fn) {
  const t0 = Date.now();
  try {
    fn();
    pass++;
    console.log('ok   ' + name + '  (' + (Date.now() - t0) + ' ms)');
  } catch (e) {
    failures.push({ name, e });
    console.log('FAIL ' + name + '\n     ' + (e && e.stack ? e.stack.split('\n').slice(0, 4).join('\n     ') : e));
  }
}

function rng(seed) {
  let a = seed >>> 0;
  return function () {
    a |= 0; a = a + 0x6D2B79F5 | 0;
    let t = Math.imul(a ^ a >>> 15, 1 | a);
    t = t + Math.imul(t ^ t >>> 7, 61 | t) ^ t;
    return ((t ^ t >>> 14) >>> 0) / 4294967296;
  };
}
function shuffled(arr, r) {
  const a = arr.slice();
  for (let i = a.length - 1; i > 0; i--) {
    const j = Math.floor(r() * (i + 1));
    const tmp = a[i]; a[i] = a[j]; a[j] = tmp;
  }
  return a;
}
const J = (x) => JSON.stringify(x);

// 通用原始记录（正面文章 / 使用者手写 / 背面草稿 / AI 对话）
const RAW = [
  { id: 'a1', kind: 'article', by: 'article', side: 'front' },
  { id: 'm1', kind: 'page', by: 'me', side: 'front' },
  { id: 'pb', kind: 'page', by: 'me', side: 'back' },
  { id: 't1', kind: 'talk', by: 'ai', side: 'front' }
];

function baseOps() {
  return [
    { id: 'o1', t: 1, d: 'dev', by: 'article', do: 'node', node: 'n1', kind: 'concept', name: '一致收敛', def: '逐点收敛且 N 与 x 无关', src: ['a1'] },
    { id: 'o2', t: 2, d: 'dev', by: 'article', do: 'node', node: 'n2', kind: 'concept', name: '逐点收敛', def: '每个 x 处的数列极限', src: ['a1'] },
    { id: 'o3', t: 3, d: 'dev', by: 'article', do: 'claim', node: 'n1', text: '一致收敛推出逐点收敛', src: ['a1'] }
  ];
}

// ---------------------------------------------------------------------------
// A. 样例回放（samples/calc.*）
// ---------------------------------------------------------------------------

const sampleRaw = readSample('calc.raw.json');
const sampleOps = readSample('calc.ops.json');
const sampleExpect = readSample('calc.expect.json');
const sampleState = Starry.rebuild(sampleOps, { raw: sampleRaw });

test('sample: brief counts (nodes/edges/claims/bad)', () => {
  assert.deepEqual(Starry.rebuild(sampleOps, { raw: sampleRaw, brief: true }), sampleExpect.brief);
});

test('sample: rejected ops carry exact codes', () => {
  const got = {};
  for (const p of sampleState.problems) got[p.id] = p.code;
  assert.deepEqual(got, sampleExpect.problems);
  assert.equal(sampleState.bad, Object.keys(sampleExpect.problems).length);
  for (const p of sampleState.problems) assert.ok(p.hint && p.hint.length > 0, 'hint for ' + p.code);
});

test('sample: alias + splits keep old numbers resolvable', () => {
  assert.deepEqual(sampleState.alias, sampleExpect.alias);
  assert.deepEqual(sampleState.splits, sampleExpect.splits);
  assert.deepEqual(Starry.resolve(sampleState, 'c-bundle'), { id: 'c-pt', parts: ['c-pt', 'c-uni2'] });
  assert.deepEqual(Starry.resolve(sampleState, 'c-uni2'), { id: 'c-uni', parts: ['c-uni'] });
  assert.equal(Starry.resolve(sampleState, 'nope'), null);
});

test('sample: node facts match expectation', () => {
  for (const id of Object.keys(sampleExpect.nodes)) {
    const n = sampleState.graph[id];
    const e = sampleExpect.nodes[id];
    assert.ok(n, 'node ' + id + ' exists');
    if (e.kind) assert.equal(n.kind, e.kind);
    if (e.name) assert.equal(n.name, e.name);
    if (e.names) assert.deepEqual(n.names, e.names);
    if (e.needs) assert.deepEqual(n.needs, e.needs);
    if (e.level !== undefined) assert.equal(n.level, e.level, id + ' level');
    if (e.wrong !== undefined) assert.equal(n.wrong, e.wrong, id + ' wrong');
    if (e.conds) {
      assert.deepEqual(n.conds.map((c) => [c.text, c.level, c.wrong]), e.conds, id + ' conds');
    }
    if (e.claims) {
      const byId = {};
      for (const c of n.claims) byId[c.id] = c.status === 'void' ? ('void->' + c.replacedBy) : 'live';
      assert.deepEqual(byId, e.claims, id + ' claims');
    }
    if (e.facts) {
      const facts = {};
      for (const c of n.claims) facts[c.id] = c.fact;
      assert.deepEqual(facts, e.facts, id + ' facts');
    }
  }
});

test('sample: ways(可逐项积分) matches expectation', () => {
  const w = sampleExpect.ways;
  assert.deepEqual(Starry.ways(sampleState, w.goal, w.known), w.expect);
});

test('sample: remember() gives live claims only and user evidence only', () => {
  const rp = Starry.remember(sampleState, sampleExpect.remember.node);
  const text = rp.text;
  for (const s of sampleExpect.remember.include) assert.ok(text.indexOf(s) >= 0, 'include: ' + s);
  for (const s of sampleExpect.remember.exclude) assert.ok(text.indexOf(s) < 0, 'exclude: ' + s);
  assert.equal(rp.evidence.some((e) => e.ev === 'ai'), false);
  const rpp = Starry.remember(sampleState, 'p-pp');
  assert.ok(rpp.text.indexOf('和函数连续定理') >= 0);
  assert.equal(rpp.evidence.some((e) => e.raw === 'talk-ai1'), false);
});

// ---------------------------------------------------------------------------
// B. 确定性：与到达顺序无关、重复送达不改变结果
// ---------------------------------------------------------------------------

test('rebuild is identical across 20 shuffled deliveries', () => {
  const base = J(sampleState);
  for (let seed = 1; seed <= 20; seed++) {
    const got = Starry.rebuild(shuffled(sampleOps, rng(seed)), { raw: sampleRaw });
    assert.equal(J(got), base, 'seed ' + seed);
  }
});

test('duplicated delivery changes nothing', () => {
  const r = rng(99);
  const dup = sampleOps.slice();
  for (let i = 0; i < 30; i++) {
    dup.splice(Math.floor(r() * dup.length), 0, sampleOps[Math.floor(r() * sampleOps.length)]);
  }
  assert.equal(J(Starry.rebuild(dup, { raw: sampleRaw })), J(sampleState));
});

test('sorted (t,d,id) puts every reference after what it refers to', () => {
  const sorted = sampleOps.slice().sort((a, b) => a.t - b.t || (a.d < b.d ? -1 : a.d > b.d ? 1 : 0) || (a.id < b.id ? -1 : 1));
  const pos = {};
  for (let i = 0; i < sorted.length; i++) pos[sorted[i].id] = i;
  const nodePos = {};
  for (const o of sorted) if (o.do === 'node') nodePos[o.node] = pos[o.id];
  let violations = 0;
  for (const o of sorted) {
    const refs = [o.node, o.from, o.into, o.a, o.b];
    if (o.do === 'split') for (const p of o.parts || []) refs.push(p && p.of);
    for (const ref of refs) {
      if (ref && nodePos[ref] !== undefined && nodePos[ref] > pos[o.id]) violations++;
    }
    if (o.do === 'claim' && o.fixes && pos[o.fixes] !== undefined && pos[o.fixes] > pos[o.id]) violations++;
  }
  assert.equal(violations, 0);
});

// ---------------------------------------------------------------------------
// C. 撤回（每条都能撤回；撤回一条撤回＝恢復）
// ---------------------------------------------------------------------------

test('undo removes an op; graph equals the log without it', () => {
  const withRename = baseOps().concat([
    { id: 'o4', t: 4, d: 'dev', by: 'ai', do: 'rename', node: 'n1', name: 'AI 名' },
    { id: 'o5', t: 5, d: 'dev', by: 'me', do: 'undo', undo: 'o4' }
  ]);
  const a = Starry.rebuild(baseOps(), { raw: RAW });
  const b = Starry.rebuild(withRename, { raw: RAW });
  assert.deepEqual(b.graph, a.graph);
  assert.equal(b.bad, 0);
});

test('undo of an undo re-instates the op', () => {
  const ops = baseOps().concat([
    { id: 'o4', t: 4, d: 'dev', by: 'ai', do: 'rename', node: 'n1', name: 'AI 名' },
    { id: 'o5', t: 5, d: 'dev', by: 'me', do: 'undo', undo: 'o4' },
    { id: 'o6', t: 6, d: 'dev', by: 'me', do: 'undo', undo: 'o5' }
  ]);
  const r = Starry.rebuild(ops, { raw: RAW });
  assert.equal(r.graph.n1.name, 'AI 名');
  assert.equal(r.bad, 0);
});

test('undoing a missing op is reported, not crashed on', () => {
  const r = Starry.rebuild(baseOps().concat([
    { id: 'o4', t: 4, d: 'dev', by: 'me', do: 'undo', undo: 'ghost' }
  ]), { raw: RAW });
  assert.equal(r.bad, 1);
  assert.equal(r.problems[0].code, 'undo-target');
});

test('undo cycles terminate and are reported', () => {
  const ops = [
    { id: 'u1', t: 2, d: 'dev', by: 'me', do: 'undo', undo: 'u2' },
    { id: 'u2', t: 1, d: 'dev', by: 'me', do: 'undo', undo: 'u1' }
  ];
  const r = Starry.rebuild(ops, {});
  assert.ok(r.problems.some((p) => p.code === 'undo-cycle'));
});

// ---------------------------------------------------------------------------
// D. 使用者优先：改名、合并、拆开、分开标记
// ---------------------------------------------------------------------------

test('me-pinned name cannot be renamed by AI', () => {
  const r = Starry.rebuild(baseOps().concat([
    { id: 'o4', t: 4, d: 'dev', by: 'me', do: 'rename', node: 'n1', name: '我的名字' },
    { id: 'o5', t: 5, d: 'dev', by: 'ai', do: 'rename', node: 'n1', name: 'AI 名字' }
  ]), { raw: RAW });
  assert.equal(r.graph.n1.name, '我的名字');
  assert.deepEqual(r.graph.n1.names, ['一致收敛', '我的名字']);
  assert.equal(r.problems.length, 1);
  assert.equal(r.problems[0].code, 'rename-pinned');
});

test('apart pin blocks AI merge; undoing apart lets it through', () => {
  const blocked = Starry.rebuild(baseOps().concat([
    { id: 'o4', t: 4, d: 'dev', by: 'me', do: 'apart', a: 'n1', b: 'n2' },
    { id: 'o5', t: 5, d: 'dev', by: 'ai', do: 'merge', from: 'n2', into: 'n1' }
  ]), { raw: RAW });
  assert.equal(blocked.problems[0].code, 'merge-apart');
  assert.ok(blocked.graph.n1 && blocked.graph.n2);

  const allowed = Starry.rebuild(baseOps().concat([
    { id: 'o4', t: 4, d: 'dev', by: 'me', do: 'apart', a: 'n1', b: 'n2' },
    { id: 'o5', t: 5, d: 'dev', by: 'ai', do: 'merge', from: 'n2', into: 'n1' },
    { id: 'o6', t: 6, d: 'dev', by: 'me', do: 'undo', undo: 'o4' }
  ]), { raw: RAW });
  assert.equal(allowed.bad, 0);
  assert.equal(allowed.graph.n2, undefined);
  assert.equal(allowed.alias.n2, 'n1');
  // 合并后不改名歷史与出处：n1 的 claim 还在
  assert.equal(allowed.graph.n1.claims.length, 1);
});

test('same-name different-rule propositions cannot be merged by AI', () => {
  const ops = [
    { id: 'p1', t: 1, d: 'dev', by: 'article', do: 'node', node: 'p1', kind: 'proposition', name: 'Abel 引理', conds: [{ text: '用 Abel 变换估计有限和' }], concl: '有限和估计', src: ['a1'] },
    { id: 'p2', t: 2, d: 'dev', by: 'article', do: 'node', node: 'p2', kind: 'proposition', name: 'Abel 引理', conds: [{ text: '幂级数在端点收敛' }], concl: '在该侧一致收敛', src: ['a1'] },
    { id: 'm1', t: 3, d: 'dev', by: 'ai', do: 'merge', from: 'p2', into: 'p1' }
  ];
  const ai = Starry.rebuild(ops, { raw: RAW });
  assert.equal(ai.problems[0].code, 'merge-rule');
  assert.ok(ai.graph.p1 && ai.graph.p2);

  const me = Starry.rebuild(ops.concat([
    { id: 'm2', t: 4, d: 'dev', by: 'me', do: 'merge', from: 'p2', into: 'p1' }
  ]), { raw: RAW });
  assert.equal(me.bad, 1); // 只有 AI 那条被拒
  assert.equal(me.graph.p2, undefined);
  assert.equal(me.alias.p2, 'p1');
});

test('identical-rule propositions from two devices merge by AI', () => {
  const ops = [
    { id: 'p1', t: 1, d: 'pad', by: 'ai', do: 'node', node: 'p1', kind: 'proposition', name: '逐项积分定理', conds: [{ text: '每项连续' }, { text: '一致收敛' }], concl: '可逐项积分', src: ['a1'] },
    { id: 'p2', t: 2, d: 'pc', by: 'ai', do: 'node', node: 'p2', kind: 'proposition', name: '逐项积分定理', conds: [{ text: '一致收敛' }, { text: '每项连续' }], concl: '可逐项积分', src: ['a1'] },
    { id: 'c1', t: 3, d: 'pad', by: 'ai', do: 'claim', node: 'p1', text: '积分与求和可交换', src: ['a1'] },
    { id: 'c2', t: 4, d: 'pc', by: 'ai', do: 'claim', node: 'p2', text: '条件缺一不可', src: ['a1'] },
    { id: 'm1', t: 5, d: 'pc', by: 'ai', do: 'merge', from: 'p2', into: 'p1' }
  ];
  const r = Starry.rebuild(ops, { raw: RAW });
  assert.equal(r.bad, 0);
  assert.deepEqual(r.graph.p1.claims.map((c) => c.id).sort(), ['c1', 'c2']);
});

test('AI cannot merge different kinds, nor swallow a user-pinned name', () => {
  const ops = baseOps().concat([
    { id: 'o4', t: 4, d: 'dev', by: 'me', do: 'rename', node: 'n1', name: '我的名字' },
    { id: 'o5', t: 5, d: 'dev', by: 'article', do: 'node', node: 'p1', kind: 'proposition', name: '某定理', conds: [], concl: 'C', src: ['a1'] },
    { id: 'o6', t: 6, d: 'dev', by: 'ai', do: 'merge', from: 'n1', into: 'p1' },
    { id: 'o7', t: 7, d: 'dev', by: 'ai', do: 'merge', from: 'n1', into: 'n2' }
  ]);
  const r = Starry.rebuild(ops, { raw: RAW });
  assert.deepEqual(r.problems.map((p) => p.code), ['merge-kind', 'merge-pinned']);
  const me = Starry.rebuild(ops.concat([
    { id: 'o8', t: 8, d: 'dev', by: 'me', do: 'merge', from: 'n1', into: 'n2' },
    { id: 'o9', t: 9, d: 'dev', by: 'ai', do: 'rename', node: 'n2', name: 'AI 改名' }
  ]), { raw: RAW });
  assert.equal(me.graph.n2.name, '我的名字'); // 使用者的名字跟著合并走
  assert.equal(me.problems[me.problems.length - 1].code, 'rename-pinned');
});

test('split keeps old numbers resolvable and claims follow the primary part', () => {
  const ops = baseOps().concat([
    { id: 'o4', t: 4, d: 'dev', by: 'ai', do: 'node', node: 'b1', kind: 'concept', name: '收敛', def: '总称', src: ['a1'] },
    { id: 'o5', t: 5, d: 'dev', by: 'ai', do: 'claim', node: 'b1', text: '收敛分逐点与一致', src: ['a1'] },
    { id: 'o6', t: 6, d: 'dev', by: 'ai', do: 'split', node: 'b1', parts: [
      { node: 'sp1', kind: 'concept', name: '逐点收敛', def: '每个 x', by: 'ai', src: ['a1'] },
      { node: 'sp2', kind: 'concept', name: '一致收敛', def: 'N 与 x 无关', by: 'ai', src: ['a1'] }
    ] }
  ]);
  const r = Starry.rebuild(ops, { raw: RAW });
  assert.equal(r.bad, 0);
  assert.equal(r.graph.b1, undefined);
  assert.deepEqual(r.alias.b1, 'sp1');
  assert.deepEqual(r.splits.b1, ['sp1', 'sp2']);
  assert.deepEqual(Starry.resolve(r, 'b1'), { id: 'sp1', parts: ['sp1', 'sp2'] });
  assert.ok(r.graph.sp1.names.indexOf('收敛') >= 0);
  assert.equal(r.graph.sp1.claims.length, 1);
});

test('split rejects reused/duplicate part ids', () => {
  const ops = baseOps().concat([
    { id: 'o4', t: 4, d: 'dev', by: 'ai', do: 'split', node: 'n1', parts: [
      { node: 'n2', kind: 'concept', name: 'A', def: 'a', by: 'ai', src: ['a1'] },
      { node: 'sp9', kind: 'concept', name: 'B', def: 'b', by: 'ai', src: ['a1'] }
    ] }
  ]);
  const r = Starry.rebuild(ops, { raw: RAW });
  assert.equal(r.problems[0].code, 'split-used');
  assert.ok(r.graph.n1);
});

// ---------------------------------------------------------------------------
// E. 可撤回的来源约束：没有出处就不收、背面不沉淀、AI 说的不算事实
// ---------------------------------------------------------------------------

test('no source, unknown source, back-side source are all rejected', () => {
  const ops = baseOps().concat([
    { id: 'o4', t: 4, d: 'dev', by: 'ai', do: 'claim', node: 'n1', text: '没有出处', src: [] },
    { id: 'o5', t: 5, d: 'dev', by: 'ai', do: 'claim', node: 'n1', text: '出处不存在', src: ['ghost'] },
    { id: 'o6', t: 6, d: 'dev', by: 'ai', do: 'claim', node: 'n1', text: '背面草稿', src: ['pb'] },
    { id: 'o7', t: 7, d: 'dev', by: 'ai', do: 'rel', from: 'n1', to: 'n2', rel: 'proof', why: '理由', src: [] },
    { id: 'o8', t: 8, d: 'dev', by: 'ai', do: 'node', node: 'n9', kind: 'concept', name: '无出处节点', def: 'd', src: [] }
  ]);
  const r = Starry.rebuild(ops, { raw: RAW });
  assert.deepEqual(r.problems.map((p) => p.code), ['src-empty', 'src-unknown', 'src-back', 'src-empty', 'src-empty']);
  assert.deepEqual(r.graph.n1.claims.map((c) => c.id), ['o3']);
  assert.equal(r.graph.n9, undefined);
});

test('without a raw index only non-empty sources are enforced (documented limit)', () => {
  const r = Starry.rebuild(baseOps().concat([
    { id: 'o4', t: 4, d: 'dev', by: 'ai', do: 'claim', node: 'n1', text: '有出处但没索引可查', src: ['whatever'] }
  ]), {});
  assert.equal(r.bad, 0);
  assert.equal(r.graph.n1.claims.length, 2);
});

test('AI claims are marked not-fact; article/me claims are fact', () => {
  const r = Starry.rebuild(baseOps().concat([
    { id: 'o4', t: 4, d: 'dev', by: 'ai', do: 'claim', node: 'n1', text: 'AI 的说法', src: ['t1'] },
    { id: 'o5', t: 5, d: 'dev', by: 'me', do: 'claim', node: 'n1', text: '我写的', src: ['m1'] }
  ]), { raw: RAW });
  const facts = {};
  for (const c of r.graph.n1.claims) facts[c.id] = c.fact;
  assert.deepEqual(facts, { o3: true, o4: false, o5: true });
});

test('fixes (推翻留痕): old claim is void and linked to the new one', () => {
  const r = Starry.rebuild(baseOps().concat([
    { id: 'o4', t: 4, d: 'dev', by: 'ai', do: 'claim', node: 'n1', text: '旧说法（错）', src: ['t1'] },
    { id: 'o5', t: 5, d: 'dev', by: 'ai', do: 'claim', node: 'n1', text: '新说法（对）', src: ['a1'], fixes: 'o4' },
    { id: 'o6', t: 6, d: 'dev', by: 'ai', do: 'claim', node: 'n1', text: '乱推翻', src: ['a1'], fixes: 'ghost' }
  ]), { raw: RAW });
  const byId = {};
  for (const c of r.graph.n1.claims) byId[c.id] = c;
  assert.equal(byId.o4.status, 'void');
  assert.equal(byId.o4.replacedBy, 'o5');
  assert.equal(byId.o5.status, 'live');
  assert.equal(r.problems[0].code, 'fixes-missing');
  assert.equal(r.problems[0].id, 'o6');
  const mem = Starry.remember(r, 'n1');
  assert.ok(mem.text.indexOf('旧说法（错）') < 0);
  assert.ok(mem.text.indexOf('新说法（对）') >= 0);
});

// ---------------------------------------------------------------------------
// F. 命题要写全条件、关系要有理由
// ---------------------------------------------------------------------------

test('proposition needs conds array + concl; cond.of must exist', () => {
  const ops = [
    { id: 'x1', t: 1, d: 'dev', by: 'article', do: 'node', node: 'x1', kind: 'proposition', name: '缺条件', concl: 'C', src: ['a1'] },
    { id: 'x2', t: 2, d: 'dev', by: 'article', do: 'node', node: 'x2', kind: 'proposition', name: '缺结论', conds: [{ text: 'A' }], src: ['a1'] },
    { id: 'x3', t: 3, d: 'dev', by: 'article', do: 'node', node: 'x3', kind: 'proposition', name: '空条件文字', conds: [{ text: '  ' }], concl: 'C', src: ['a1'] },
    { id: 'x4', t: 4, d: 'dev', by: 'article', do: 'node', node: 'x4', kind: 'proposition', name: '条件连不到概念', conds: [{ text: 'A', of: 'ghost' }], concl: 'C', src: ['a1'] },
    { id: 'x5', t: 5, d: 'dev', by: 'article', do: 'node', node: 'x5', kind: 'proposition', name: '公理（空条件）', conds: [], concl: 'C', src: ['a1'] }
  ];
  const r = Starry.rebuild(ops, { raw: RAW });
  assert.deepEqual(r.problems.map((p) => p.code), ['prop-rule', 'prop-rule', 'prop-rule', 'cond-of']);
  assert.ok(r.graph.x5);
});

test('concept needs def; method needs when+how; question needs ask; chapter needs course+order', () => {
  const ops = [
    { id: 'x1', t: 1, d: 'dev', by: 'article', do: 'node', node: 'x1', kind: 'concept', name: '无定义', src: ['a1'] },
    { id: 'x2', t: 2, d: 'dev', by: 'article', do: 'node', node: 'x2', kind: 'method', name: '缺做法', when: '什么时候', src: ['a1'] },
    { id: 'x3', t: 3, d: 'dev', by: 'article', do: 'node', node: 'x3', kind: 'question', name: '缺问题', src: ['a1'] },
    { id: 'x4', t: 4, d: 'dev', by: 'article', do: 'node', node: 'x4', kind: 'chapter', name: '缺顺序', course: '数学分析', src: ['a1'] },
    { id: 'x5', t: 5, d: 'dev', by: 'article', do: 'node', node: 'x5', kind: 'alien', name: '?', src: ['a1'] }
  ];
  const r = Starry.rebuild(ops, { raw: RAW });
  assert.deepEqual(r.problems.map((p) => p.code), ['concept-def', 'method-how', 'question-ask', 'chapter-course', 'node-kind']);
});

test('relations must be one of six kinds, carry a reason and a source', () => {
  const ops = baseOps().concat([
    { id: 'o4', t: 4, d: 'dev', by: 'ai', do: 'rel', from: 'n1', to: 'n2', rel: 'related', why: '相关', src: ['a1'] },
    { id: 'o5', t: 5, d: 'dev', by: 'ai', do: 'rel', from: 'n1', to: 'n2', rel: 'cond', why: '', src: ['a1'] },
    { id: 'o6', t: 6, d: 'dev', by: 'ai', do: 'rel', from: 'n1', to: 'n1', rel: 'def', why: '自己', src: ['a1'] },
    { id: 'o7', t: 7, d: 'dev', by: 'ai', do: 'rel', from: 'n1', to: 'ghost', rel: 'def', why: '不存在', src: ['a1'] },
    { id: 'o8', t: 8, d: 'dev', by: 'ai', do: 'rel', from: 'n1', to: 'n2', rel: 'def', why: '定义里用到逐点收敛', src: ['a1'] }
  ]);
  const r = Starry.rebuild(ops, { raw: RAW });
  assert.deepEqual(r.problems.map((p) => p.code), ['rel-kind', 'rel-why', 'rel-same', 'node-absent']);
  assert.deepEqual(r.graph.n1.needs, ['n2']);
  assert.equal(r.graph.n1.rels[0].rel, 'def');
  assert.equal(r.graph.n1.rels[0].why, '定义里用到逐点收敛');
});

// ---------------------------------------------------------------------------
// G. 掌握程度（由落点推出，不打分数；AI 不能改等級）
// ---------------------------------------------------------------------------

test('spots derive mastery; AI talk never counts as user evidence', () => {
  const ops = [
    { id: 'n', t: 1, d: 'dev', by: 'article', do: 'node', node: 'p', kind: 'proposition', name: 'T', conds: [{ text: '条件A' }, { text: '条件B' }], concl: 'C', src: ['a1'] },
    { id: 's1', t: 2, d: 'dev', by: 'ai', do: 'spot', node: 'p', raw: 'm1', nature: 'asked' },
    { id: 's2', t: 3, d: 'dev', by: 'ai', do: 'spot', node: 'p', raw: 'm1', nature: 'wrong', cond: 0 },
    { id: 's3', t: 4, d: 'dev', by: 'ai', do: 'spot', node: 'p', raw: 't1', nature: 'right' },       // ev=ai：不算
    { id: 's4', t: 5, d: 'dev', by: 'ai', do: 'spot', node: 'p', raw: 'm1', nature: 'wrote', cond: '条件B' },
    { id: 's5', t: 6, d: 'dev', by: 'ai', do: 'spot', node: 'p', raw: 't1', nature: 'right', cond: 0 }, // ev=ai：不算
    { id: 's6', t: 7, d: 'dev', by: 'ai', do: 'spot', node: 'p', raw: 'a1', nature: 'def' }
  ];
  const r = Starry.rebuild(ops, { raw: RAW });
  const p = r.graph.p;
  assert.equal(r.bad, 0);
  assert.deepEqual(p.conds.map((c) => [c.text, c.level, c.wrong]), [['条件A', 3, true], ['条件B', 3, false]]);
  assert.equal(p.level, 3);
  assert.equal(p.wrong, true);
  assert.equal(p.spots.filter((s) => s.ev === 'ai').length, 2);

  // 使用者说「这个我會了」：也是一条證据（落点 right）
  const me = Starry.rebuild(ops.concat([
    { id: 's7', t: 8, d: 'dev', by: 'me', do: 'spot', node: 'p', raw: 'm1', nature: 'right', cond: '条件A' }
  ]), { raw: RAW });
  assert.deepEqual(me.graph.p.conds.map((c) => [c.level, c.wrong]), [[4, false], [3, false]]);
  assert.equal(me.graph.p.level, 4);
  assert.equal(me.graph.p.wrong, false);
  assert.equal(me.graph.p.levelName, '独立做对过');
});

test('spots: invalid nature / missing raw / back-side raw / bad cond are rejected', () => {
  const ops = [
    { id: 'n', t: 1, d: 'dev', by: 'article', do: 'node', node: 'p', kind: 'proposition', name: 'T', conds: [{ text: 'A' }], concl: 'C', src: ['a1'] },
    { id: 'k1', t: 2, d: 'dev', by: 'ai', do: 'spot', node: 'p', raw: 'm1', nature: 'wat' },
    { id: 'k2', t: 3, d: 'dev', by: 'ai', do: 'spot', node: 'p', raw: '', nature: 'asked' },
    { id: 'k3', t: 4, d: 'dev', by: 'ai', do: 'spot', node: 'p', raw: 'ghost', nature: 'asked' },
    { id: 'k4', t: 5, d: 'dev', by: 'ai', do: 'spot', node: 'p', raw: 'pb', nature: 'def' },
    { id: 'k5', t: 6, d: 'dev', by: 'ai', do: 'spot', node: 'p', raw: 'm1', nature: 'asked', cond: '没这个条件' },
    { id: 'k6', t: 7, d: 'dev', by: 'ai', do: 'spot', node: 'p', raw: 'm1', nature: 'asked', cond: 5 }
  ];
  const r = Starry.rebuild(ops, { raw: RAW });
  assert.deepEqual(r.problems.map((p) => p.code),
    ['spot-nature', 'spot-raw', 'spot-raw', 'src-back', 'spot-cond', 'spot-cond']);
  assert.equal(r.graph.p.level, 0);
});

test('stale flag is computed only when now is given', () => {
  const ops = [
    { id: 'n', t: 1, d: 'dev', by: 'article', do: 'node', node: 'c', kind: 'concept', name: 'C', def: 'd', src: ['a1'] },
    { id: 's1', t: 2, d: 'dev', by: 'ai', do: 'spot', node: 'c', raw: 'm1', nature: 'asked', at: 1000 }
  ];
  assert.equal(Starry.rebuild(ops, { raw: RAW }).graph.c.stale, false);
  assert.equal(Starry.rebuild(ops, { raw: RAW, now: 1000 + DAY }).graph.c.stale, false);
  assert.equal(Starry.rebuild(ops, { raw: RAW, now: 1000 + 15 * DAY }).graph.c.stale, true);
  assert.equal(Starry.rebuild(ops, { raw: RAW, now: 1000 + 8 * DAY, staleMs: 7 * DAY }).graph.c.stale, true);
});

// ---------------------------------------------------------------------------
// H. ways：倒著查定理
// ---------------------------------------------------------------------------

function rulesOps() {
  const mk = (k, name, conds, concl) => ({
    id: k, t: rulesOps._t++, d: 'dev', by: 'article', do: 'node', node: k,
    kind: 'proposition', name: name, conds: conds.map((x) => ({ text: x })), concl: concl, src: ['a1']
  });
  const list = [
    mk('r1', '逐项积分定理', ['每项连续', '一致收敛'], '可逐项积分'),
    mk('r2', 'Weierstrass 判别法', ['|fₙ|≤Mₙ', 'ΣMₙ 收敛'], '一致收敛'),
    mk('r3', 'Dini 定理', ['闭区间', '每项连续', '每项非负', '和函数连续'], '一致收敛'),
    mk('r4', '和函数连续性定理', ['每项连续', '一致收敛'], '和函数连续'),
    mk('r5', '逐项求导定理', ['每项连续可导', '导函数级数一致收敛', '某点收敛'], '可逐项求导'),
    mk('r6', '比较判别法', ['Mₙ≤C/n^p', 'p>1'], 'ΣMₙ 收敛')
  ];
  return list;
}
rulesOps._t = 1;
const rulesState = Starry.rebuild(rulesOps(), { raw: RAW });

test('ways: goal 可逐项积分 with 每项连续 known (prototype 6-rule scenario)', () => {
  assert.deepEqual(Starry.ways(rulesState, '可逐项积分', ['每项连续']), [
    { need: ['一致收敛'], via: ['逐项积分定理'] },
    { need: ['|fₙ|≤Mₙ', 'ΣMₙ 收敛'], via: ['逐项积分定理', 'Weierstrass 判别法'] },
    { need: ['闭区间', '每项非负', '和函数连续'], via: ['逐项积分定理', 'Dini 定理'] },
    { need: ['|fₙ|≤Mₙ', 'Mₙ≤C/n^p', 'p>1'], via: ['逐项积分定理', 'Weierstrass 判别法', '比较判别法'] }
  ]);
});

test('ways: adding 闭区间 prunes Dini options; goal known gives empty need', () => {
  assert.deepEqual(Starry.ways(rulesState, '可逐项积分', ['每项连续', '闭区间']), [
    { need: ['一致收敛'], via: ['逐项积分定理'] },
    { need: ['|fₙ|≤Mₙ', 'ΣMₙ 收敛'], via: ['逐项积分定理', 'Weierstrass 判别法'] },
    { need: ['每项非负', '和函数连续'], via: ['逐项积分定理', 'Dini 定理'] },
    { need: ['|fₙ|≤Mₙ', 'Mₙ≤C/n^p', 'p>1'], via: ['逐项积分定理', 'Weierstrass 判别法', '比较判别法'] }
  ]);
  assert.deepEqual(Starry.ways(rulesState, '可逐项积分', ['可逐项积分']), [{ need: [], via: [] }]);
  assert.deepEqual(Starry.ways(rulesState, '不存在的结论', ['每项连续']), []);
});

test('ways: cycles terminate, Set input works, limit applies', () => {
  const ops = [
    { id: 'c1', t: 1, d: 'dev', by: 'article', do: 'node', node: 'c1', kind: 'proposition', name: 'A 定理', conds: [{ text: 'Y' }], concl: 'X', src: ['a1'] },
    { id: 'c2', t: 2, d: 'dev', by: 'article', do: 'node', node: 'c2', kind: 'proposition', name: 'B 定理', conds: [{ text: 'X' }], concl: 'Y', src: ['a1'] }
  ];
  const st = Starry.rebuild(ops, { raw: RAW });
  assert.deepEqual(Starry.ways(st, 'X', []), [{ need: ['Y'], via: ['A 定理'] }]);
  assert.equal(Starry.ways(st, 'Y', []).length, 1);

  assert.equal(Starry.ways(rulesState, '可逐项积分', new Set(['每项连续'])).length, 4);
  assert.equal(Starry.ways(rulesState, '可逐项积分', ['每项连续'], { limit: 1 }).length, 1);
});

test('ways: undone proposition stops being a rule', () => {
  const ops = rulesOps().concat([
    { id: 'u1', t: 99, d: 'dev', by: 'me', do: 'undo', undo: 'r2' },
    { id: 'u2', t: 100, d: 'dev', by: 'me', do: 'undo', undo: 'r6' }
  ]);
  const st = Starry.rebuild(ops, { raw: RAW });
  const got = Starry.ways(st, '可逐项积分', ['每项连续', '闭区间']);
  assert.deepEqual(got.map((w) => w.via.join(' > ')), ['逐项积分定理', '逐项积分定理 > Dini 定理']);
});

// ---------------------------------------------------------------------------
// I. check：整批检查后才写入
// ---------------------------------------------------------------------------

test('check accepts a clean batch and reports bad ops with codes', () => {
  const good = [
    { id: 'b1', t: 10, d: 'pad', by: 'ai', do: 'node', node: 'n1', kind: 'concept', name: 'A', def: 'a', src: ['a1'] },
    { id: 'b2', t: 11, d: 'pad', by: 'ai', do: 'claim', node: 'n1', text: '一句话', src: ['a1'] }
  ];
  assert.deepEqual(Starry.check(good, { raw: RAW }), { ok: true, problems: [] });

  const bad = good.concat([
    { id: 'b3', t: 12, d: 'pad', by: 'ai', do: 'claim', node: 'n1', text: '没出处', src: [] }
  ]);
  const res = Starry.check(bad, { raw: RAW });
  assert.equal(res.ok, false);
  assert.equal(res.problems.length, 1);
  assert.equal(res.problems[0].id, 'b3');
  assert.equal(res.problems[0].code, 'src-empty');
});

test('check with base: batch may build on already-written ops', () => {
  const batch = [
    { id: 'b1', t: 10, d: 'pad', by: 'ai', do: 'rel', from: 'n1', to: 'n2', rel: 'def', why: '定义里用到', src: ['a1'] }
  ];
  assert.equal(Starry.check(batch, { raw: RAW }).ok, false);                     // 没有 base：节点不存在
  assert.equal(Starry.check(batch, { raw: RAW, base: baseOps() }).ok, true);
});

// ---------------------------------------------------------------------------
// J. 两台裝置離線合并（性质测试，含亂序、重复送达、撤回）
// ---------------------------------------------------------------------------

function twoDevices(seed, steps) {
  const r = rng(seed);
  const files = { pc: [], pad: [] };
  const seen = { pc: {}, pad: {} };
  const nodes = { pc: [], pad: [] };
  let k = 0;
  const clock = (dev) => 1 + Math.max(0, ...Object.keys(seen[dev]).map((id) => seen[dev][id].t || 0));
  for (let step = 0; step < steps; step++) {
    const dev = r() < 0.5 ? 'pc' : 'pad';
    if (r() < 0.08) {
      for (const pair of [['pc', 'pad'], ['pad', 'pc']]) {
        const a = pair[0], b = pair[1];
        for (const o of files[b]) seen[a][o.id] = o;
        nodes[a] = Object.keys(seen[a]).map((id) => seen[a][id]).filter((o) => o.do === 'node').map((o) => o.node);
      }
      continue;
    }
    k++;
    const id = dev + k;
    const t = clock(dev);
    const N = nodes[dev];
    const x = r();
    let o;
    if (x < 0.25 || N.length < 2) {
      o = { id, t, d: dev, by: 'article', do: 'node', node: id, kind: 'concept', name: 'n' + id, def: 'd', src: ['a1'] };
      N.push(id);
    } else if (x < 0.70) {
      o = { id, t, d: dev, by: r() < 0.5 ? 'ai' : 'article', do: 'claim', node: N[Math.floor(r() * N.length)], text: '一句话 ' + id, src: ['a1'] };
    } else if (x < 0.78) {
      o = { id, t, d: dev, by: r() < 0.5 ? 'ai' : 'me', do: 'rename', node: N[Math.floor(r() * N.length)], name: 'r' + id };
    } else if (x < 0.90) {
      const a = N[Math.floor(r() * N.length)], b = N[Math.floor(r() * N.length)];
      o = { id, t, d: dev, by: 'ai', do: 'merge', from: a, into: b };
    } else {
      const pool = Object.keys(seen[dev]).filter((oid) => seen[dev][oid].do !== 'undo');
      o = { id, t, d: dev, by: 'me', do: 'undo', undo: pool.length ? pool[Math.floor(r() * pool.length)] : id };
    }
    o.t = t;
    files[dev].push(o);
    seen[dev][id] = o;
  }
  return files;
}

test('two devices offline then merged: identical graph in every order; no sourced claim lost', () => {
  for (let seed = 0; seed < 25; seed++) {
    const files = twoDevices(seed, 150);
    const all = files.pc.concat(files.pad);
    const undone = new Set(all.filter((o) => o.do === 'undo').map((o) => o.undo));
    const a = Starry.rebuild(files.pc.concat(files.pad), { raw: RAW });
    const b = Starry.rebuild(files.pad.concat(files.pc), { raw: RAW });
    const c = Starry.rebuild(shuffled(all, rng(seed + 1000)), { raw: RAW });
    assert.equal(J(a), J(b), 'seed ' + seed + ' merge order');
    assert.equal(J(a), J(c), 'seed ' + seed + ' shuffled');
    assert.equal(J(Starry.rebuild(all, { raw: RAW })), J(a), 'seed ' + seed + ' rebuild twice');

    // 有出处的说法不因合并、改名、拆开而丟失（只有节点或说法本身被撤回才會不见）
    const got = new Set();
    for (const id of Object.keys(a.graph)) for (const cl of a.graph[id].claims) got.add(cl.id);
    for (const o of all) {
      if (o.do !== 'claim') continue;
      if (undone.has(o.id) || undone.has(o.node)) continue;
      assert.ok(got.has(o.id), 'seed ' + seed + ' claim lost: ' + o.id);
    }

    // (t,d,id) 排序后，没有任何操作排在自己引用的节点之前
    const sorted = all.slice().sort((x, y) => x.t - y.t || (x.d < y.d ? -1 : x.d > y.d ? 1 : 0) || (x.id < y.id ? -1 : 1));
    const nodePos = {};
    for (const o of sorted) if (o.do === 'node') nodePos[o.node] = o.t;
    for (const o of sorted) {
      const refs = [o.node, o.from, o.into];
      for (const ref of refs) {
        if (ref && nodePos[ref] !== undefined) assert.ok(nodePos[ref] <= o.t, 'seed ' + seed + ' ref ' + ref + ' after ' + o.id);
      }
    }
  }
});

// ---------------------------------------------------------------------------
// K. 环境隔離与效能
// ---------------------------------------------------------------------------

test('asset is host-free: no Node APIs; runs in a bare VM context (QuickJS-like)', () => {
  const src = fs.readFileSync(ASSET_JS, 'utf8');
  assert.equal(/process\.|window\.|document\.|\brequire\s*\(/.test(src), false);
  const ctx = {};
  vm.createContext(ctx);
  vm.runInContext(src, ctx);
  assert.equal(typeof ctx.Starry.rebuild, 'function');
  assert.equal(typeof ctx.Starry.ways, 'function');
  const r = ctx.Starry.rebuild([
    { id: 'n', t: 1, d: 'd', by: 'article', do: 'node', node: 'n', kind: 'proposition', name: 'T', conds: [{ text: 'A' }], concl: 'C', src: ['s'] },
    { id: 'u', t: 2, d: 'd', by: 'article', do: 'node', node: 'u', kind: 'proposition', name: 'U', conds: [{ text: 'B' }], concl: 'A', src: ['s'] }
  ]);
  assert.equal(r.bad, 0);
  assert.deepEqual(JSON.parse(JSON.stringify(ctx.Starry.ways(r, 'C', ['B']))),
    [{ need: [], via: ['T', 'U'] }, { need: ['A'], via: ['T'] }]);
  const out = vm.runInNewContext(src + '; typeof Starry.version', {});
  assert.equal(out, 'number');
});

test('rebuild 4000 ops stays fast (sanity bound)', () => {
  const ops = [];
  for (let i = 0; i < 400; i++) {
    ops.push({ id: 'n' + i, t: i + 1, d: 'dev', by: 'article', do: 'node', node: 'n' + i, kind: 'concept', name: 'c' + i, def: 'd', src: ['a1'] });
  }
  for (let i = 0; i < 3600; i++) {
    ops.push({
      id: 'c' + i, t: 401 + i, d: 'dev', by: 'ai', do: 'claim',
      node: 'n' + (i % 400), text: '说法 ' + i, src: ['a1'], needs: []
    });
  }
  const t0 = Date.now();
  const r = Starry.rebuild(ops, { raw: RAW, brief: true });
  const ms = Date.now() - t0;
  assert.equal(r.nodes, 400);
  assert.equal(r.claims, 3600);
  assert.equal(r.bad, 0);
  assert.ok(ms < 3000, 'rebuild took ' + ms + ' ms');
  console.log('     [perf] 4000 ops -> ' + ms + ' ms');
});

// ---------------------------------------------------------------------------

console.log('\n' + pass + ' passed, ' + failures.length + ' failed');
if (failures.length) {
  for (const f of failures) console.log('\n--- ' + f.name + ' ---\n' + (f.e && f.e.stack ? f.e.stack : f.e));
  process.exit(1);
}
