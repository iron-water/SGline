'use strict';

// 面板侧测试：文章指纹、harness 复用、Starry 复用与主题回写、续写文字、外挂骨架完整性。

const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const vm = require('node:vm');
const { test, assert } = require('./runner');
const fp = require('../src/fingerprint');
const panel = require('../src/panel');
const harnessBridge = require('../src/harness-bridge');
const starryBridge = require('../src/starry-bridge');
const { VaultStore } = require('../src/store');

const ASSETS = path.resolve(__dirname, '..', '..', '..', 'ai', 'src', 'main', 'assets');
const harnessSource = fs.readFileSync(path.join(ASSETS, 'harness', 'harness.js'), 'utf8');
const harnessTools = JSON.parse(fs.readFileSync(path.join(ASSETS, 'harness', 'tools.json'), 'utf8'));
const harnessPrompt = fs.readFileSync(path.join(ASSETS, 'harness', 'prompt.txt'), 'utf8');
const starrySource = fs.readFileSync(path.join(ASSETS, 'starry', 'starry.js'), 'utf8');
const samplesRaw = JSON.parse(fs.readFileSync(path.join(ASSETS, 'starry', 'samples', 'calc.raw.json'), 'utf8'));
const samplesOps = JSON.parse(fs.readFileSync(path.join(ASSETS, 'starry', 'samples', 'calc.ops.json'), 'utf8'));

function tempVault() {
  return fs.mkdtempSync(path.join(os.tmpdir(), 'sgline-obsidian-panel-'));
}

function newHarness() {
  return new harnessBridge.PanelHarness({
    harness: harnessBridge.loadHarness(harnessSource),
    tools: harnessTools,
    prompt: harnessPrompt,
  });
}

test('文章指纹：移动/改名、改别处仍找到；原文被改判 changed；跳过 SGline 目录', async () => {
  const vault = tempVault();
  try {
    const article = [
      '# 逐項積分的條件',
      '',
      '把積分和無窮求和交換順序，寫起來很自然，卻不是永遠成立。',
      '',
      '要注意這只是充分條件。不一致收斂時，兩邊仍然可能相等，只是不能引用這個定理，得用別的辦法說明。',
      '',
      '一個好用的檢查方法是找一串常數，控制住每一項的絕對值。',
    ].join('\n');
    fs.mkdirSync(path.join(vault, '文章'), { recursive: true });
    const file = path.join(vault, '文章', '逐項積分的條件.md');
    fs.writeFileSync(file, article);
    // 同文放进 SGline/：定位必须跳过（不把同步副本当原文）。
    fs.mkdirSync(path.join(vault, 'SGline', 'notes', 'x'), { recursive: true });
    fs.writeFileSync(path.join(vault, 'SGline', 'notes', 'x', 'note.md'), article);

    const excerpt =
      '要注意這只是充分條件。不一致收斂時，兩邊仍然可能相等，只是不能引用這個定理，得用別的辦法說明。';
    const record = fp.makeRecord({
      path: '文章/逐項積分的條件.md',
      title: '逐項積分的條件',
      excerpt,
      question: '那要用什麼辦法說明？',
      fileText: article,
      at: 1734825600000,
    });
    assert.equal(record.fingerprint, fp.fingerprint(excerpt));
    assert.ok(record.before.length > 0);
    assert.ok(record.after.length > 0);

    const first = fp.locate(vault, record);
    assert.equal(first.status, 'found');
    assert.deepEqual(first.found.map((h) => h.path), ['文章/逐項積分的條件.md']);

    fs.renameSync(file, path.join(vault, '文章', '移動後.md'));
    const moved = fp.locate(vault, record);
    assert.equal(moved.status, 'found');
    assert.equal(moved.found[0].path, '文章/移動後.md');

    fs.writeFileSync(
      path.join(vault, '文章', '移動後.md'),
      article.replace('把積分和無窮求和交換順序', '把求和與積分交換順序（改寫）')
    );
    assert.equal(fp.locate(vault, record).status, 'found');

    fs.writeFileSync(
      path.join(vault, '文章', '移動後.md'),
      article.replace('得用別的辦法說明', '得換個方法來說明')
    );
    const changed = fp.locate(vault, record);
    assert.equal(changed.status, 'changed');
    assert.equal(changed.best.path, '文章/移動後.md');
    assert.ok(changed.best.similarity >= 0.6);

    fs.writeFileSync(path.join(vault, '文章', '移動後.md'), '# 無關\n\n完全不同的內容，沒有任何交集。');
    assert.equal(fp.locate(vault, record).status, 'missing');

    assert.equal(fp.fingerprint('a  b\n c'), fp.fingerprint(' a b c '));
    assert.equal(fp.fingerprint('ＡＢＣ'), fp.fingerprint('ABC')); // NFKC
  } finally {
    fs.rmSync(vault, { recursive: true, force: true });
  }
});

test('harness 复用：mark + write 成为面板回答；不改文章；transcript 有 user/assistant', async () => {
  const h = newHarness();
  const model = async ({ round }) =>
    round === 1
      ? {
          calls: [
            { id: 'c1', name: 'mark', arguments: { target: 'A1', style: 'underline' } },
            { id: 'c2', name: 'write', arguments: { near: 'A1', text: '把兩邊分別算出來。' } },
          ],
          tokens: 12,
        }
      : { calls: [] };
  const out = await harnessBridge.askQuestion(h, {
    excerpt: '要注意這只是充分條件。',
    question: '那要用什麼辦法說明？',
    article: { path: '文章/a.md', title: 'a', fingerprint: 'f'.repeat(64) },
    model,
  });
  assert.deepEqual(out.applies.map((a) => a.name), ['mark', 'write']);
  assert.equal(harnessBridge.answerText(out.applies), '把兩邊分別算出來。');
  const blocks = harnessBridge.answerBlocks(out.applies);
  assert.equal(blocks[0].type, 'mark');
  assert.equal(blocks[1].type, 'write');
  assert.ok(out.transcript.some((t) => t.role === 'user' && t.body && t.body.trigger === 'ask'));
  assert.ok(out.transcript.some((t) => t.role === 'assistant' && Array.isArray(t.calls)));
  assert.equal(h.state.round, null);
  assert.equal(out.rounds, 1);
});

test('harness 复用：未知工具与失败 query 都得到失败回执并再问一轮', async () => {
  const h = newHarness();
  let rounds = 0;
  const model = async ({ round }) => {
    rounds++;
    return round === 1
      ? { calls: [{ id: 'c1', name: 'mystery', arguments: {} }] }
      : { calls: [{ id: 'c2', name: 'write', arguments: { near: 'A1', text: '好' } }] };
  };
  const out = await harnessBridge.askQuestion(h, { excerpt: 'x'.repeat(20), question: '問', model });
  assert.equal(rounds, 2);
  assert.equal(harnessBridge.answerText(out.applies), '好');
  assert.equal(out.rounds, 2);

  const h2 = newHarness();
  let rounds2 = 0;
  const model2 = async ({ round }) => {
    rounds2++;
    return round === 1
      ? { calls: [{ id: 'c1', name: 'look', arguments: { target: 'A1' } }] }
      : { calls: [{ id: 'c2', name: 'write', arguments: { near: 'A1', text: '第二輪' } }] };
  };
  const out2 = await harnessBridge.askQuestion(h2, {
    excerpt: 'x'.repeat(20),
    question: '問',
    model: model2,
    query: async () => ({ ok: false, error: 'no look' }),
  });
  assert.equal(rounds2, 2);
  assert.equal(harnessBridge.answerText(out2.applies), '第二輪');

  // script（run）在桌面面板不可用：失败回执，不假装执行。
  const h3 = newHarness();
  let rounds3 = 0;
  const model3 = async ({ round }) => {
    rounds3++;
    return round === 1
      ? { calls: [{ id: 'c1', name: 'run', arguments: { code: 'return 1' } }] }
      : { calls: [{ id: 'c2', name: 'write', arguments: { near: 'A1', text: '完成' } }] };
  };
  const out3 = await harnessBridge.askQuestion(h3, { excerpt: 'x'.repeat(20), question: '問', model: model3 });
  assert.equal(rounds3, 2);
  assert.equal(harnessBridge.answerText(out3.applies), '完成');
});

test('harness 复用：ways 查询走 Starry，倒着查定理给出还缺的条件', async () => {
  const api = starryBridge.loadStarry(starrySource);
  const state = starryBridge.rebuild(api, { raw: samplesRaw, ops: samplesOps, now: 1734825600000 });
  const h = newHarness();
  let waysValue = null;
  const model = async ({ round }) =>
    round === 1
      ? { calls: [{ id: 'c1', name: 'ways', arguments: { goal: '可逐项积分', known: ['每项连续'] } }] }
      : { calls: [{ id: 'c2', name: 'write', arguments: { near: 'A1', text: '還缺一致收斂' } }] };
  const out = await harnessBridge.askQuestion(h, {
    excerpt: '逐項積分定理：每項連續且一致收斂，則可逐項積分。',
    question: '還缺什麼？',
    model,
    query: async ({ name, args }) => {
      assert.equal(name, 'ways');
      waysValue = api.ways(state, args.goal, args.known);
      return { ok: true, value: waysValue };
    },
  });
  assert.ok(Array.isArray(waysValue) && waysValue.length > 0);
  assert.ok(waysValue.some((route) => Array.isArray(route.need) && route.need.includes('一致收敛')));
  assert.equal(harnessBridge.answerText(out.applies), '還缺一致收斂');
  assert.equal(out.rounds, 2);
});

test('Starry 复用：rebuild 样本并主题回写（命题、双链、AI 标明、推翻留痕、增量、不覆盖用户文件）', async () => {
  const vault = tempVault();
  const store = new VaultStore(vault).ensure();
  try {
    const api = starryBridge.loadStarry(starrySource);
    const state = starryBridge.rebuild(api, { raw: samplesRaw, ops: samplesOps, now: 1734825600000 });
    assert.ok(Object.keys(state.graph).length >= 8);
    assert.equal(state.graph['p-int'].kind, 'proposition');

    const out1 = starryBridge.writeTopics(store, state, { raw: samplesRaw });
    assert.ok(out1.written.length >= 5);
    assert.equal(out1.skipped.length, 0);

    const file = path.join(vault, 'SGline', 'topics', '逐项积分定理.md');
    const md = fs.readFileSync(file, 'utf8');
    assert.ok(md.startsWith('---\nsgline: generated\ntopic: p-int\nkind: proposition\n'));
    assert.ok(md.includes('# 逐项积分定理'));
    assert.ok(md.includes('> 命題：'));
    assert.ok(md.includes('做錯過還沒做對'));
    assert.ok(md.includes('AI 說的（不算事實）'));
    assert.ok(md.includes('还需要一致收敛')); // 修正后的 live 说法
    assert.ok(!md.includes('每项连续即可逐项积分')); // 被推翻的 pad8 不出现
    assert.ok(md.includes('[[calculus/ch12]]'));

    const out2 = starryBridge.writeTopics(store, state, { raw: samplesRaw });
    assert.equal(out2.written.length, 0);
    assert.equal(out2.unchanged.length, out1.written.length);

    // 用户手写的同名文件永不覆盖。
    const userFile = path.join(vault, 'SGline', 'topics', '一致收敛.md');
    const before = fs.readFileSync(userFile, 'utf8');
    assert.ok(before.startsWith('---\nsgline: generated\n'));
    fs.writeFileSync(userFile, '# 我自己寫的\n');
    const out3 = starryBridge.writeTopics(store, state, { raw: samplesRaw });
    assert.equal(fs.readFileSync(userFile, 'utf8'), '# 我自己寫的\n');
    assert.ok(out3.skipped.some((e) => e.file === '一致收敛.md'));
  } finally {
    fs.rmSync(vault, { recursive: true, force: true });
  }
});

test('主题回写：笔记双链、原始纪录与文章链接；remember 复用', async () => {
  const vault = tempVault();
  const store = new VaultStore(vault).ensure();
  try {
    store.upsertNote('n1', { title: '微積分筆記', pages: 2, updated: 1 });
    const raw = [
      { id: 'art-1', kind: 'article', by: 'article', side: 'front', text: '文章段落', file: '文章/逐項積分的條件.md' },
      { id: 'pad-w3', kind: 'page', by: 'me', side: 'front', text: '手寫頁', note: 'n1', page: 2 },
    ];
    const ops = [
      { id: 'pc1', t: 1, d: 'pc', by: 'article', do: 'node', node: 'c-uni', kind: 'concept', name: '一致收敛', def: 'N 与 x 无关', src: ['art-1'] },
      { id: 'pc2', t: 2, d: 'pc', by: 'article', do: 'node', node: 'p-int', kind: 'proposition', name: '逐项积分定理', conds: [{ text: '一致收敛', of: 'c-uni' }], concl: '可逐项积分', src: ['art-1'] },
      { id: 'pc3', t: 3, d: 'pc', by: 'me', do: 'claim', node: 'p-int', text: '一致收敛时可逐项积分', src: ['art-1'] },
      { id: 'pc4', t: 4, d: 'pc', by: 'ai', do: 'claim', node: 'p-int', text: '还需要一致收敛', src: ['art-1'] },
      { id: 'pc5', t: 5, d: 'pc', by: 'me', do: 'spot', node: 'p-int', raw: 'pad-w3', nature: 'wrong' },
      { id: 'pc6', t: 6, d: 'pc', by: 'ai', do: 'rel', from: 'p-int', to: 'c-uni', rel: 'cond', why: '一致收敛是条件之一', src: ['art-1'] },
    ];
    const api = starryBridge.loadStarry(starrySource);
    const state = starryBridge.rebuild(api, { raw, ops, now: 1734825600000 });
    starryBridge.writeTopics(store, state, { raw });

    const md = fs.readFileSync(path.join(vault, 'SGline', 'topics', '逐项积分定理.md'), 'utf8');
    assert.ok(md.includes('[[SGline/notes/微積分筆記 (n1)/note|微積分筆記]] · 第 2 頁'));
    assert.ok(md.includes('原始紀錄 `pad-w3`'));
    assert.ok(md.includes('[[文章/逐項積分的條件]]'));
    assert.ok(md.includes('AI 說的（不算事實）'));
    assert.ok(md.includes('还需要一致收敛（AI 說的（不算事實）'));

    const mem = api.remember(state, 'p-int');
    assert.ok(mem.text.includes('AI 说的（不算事实）'));
    assert.ok(mem.text.includes('前置'));
    assert.equal(starryBridge.rawIndex(raw)['pad-w3'].note, 'n1');
  } finally {
    fs.rmSync(vault, { recursive: true, force: true });
  }
});

test('续写文字：文章标题 + 选段 + 问题；续写记录带文章指纹；原始记录 side=front', async () => {
  const text = panel.continueText({
    title: '逐項積分的條件',
    excerpt: '要注意這只是充分條件。\n不一致收斂時，兩邊仍然可能相等。',
    question: '那要用什麼辦法說明？',
  });
  assert.ok(text.startsWith('【接著寫】逐項積分的條件\n'));
  assert.ok(text.includes('> 要注意這只是充分條件。\n> 不一致收斂時，兩邊仍然可能相等。'));
  assert.ok(text.includes('問題：那要用什麼辦法說明？'));

  const item = panel.makeContinueItem({
    path: '文章/逐項積分的條件.md',
    title: '逐項積分的條件',
    excerpt: '要注意這只是充分條件。',
    question: '那要用什麼辦法說明？',
    at: 1734825600000,
  });
  assert.match(item.id, /^c-/);
  assert.equal(
    item.text,
    panel.continueText({ title: '逐項積分的條件', excerpt: '要注意這只是充分條件。', question: '那要用什麼辦法說明？' })
  );
  assert.equal(item.article.path, '文章/逐項積分的條件.md');
  assert.equal(item.article.fingerprint, fp.fingerprint('要注意這只是充分條件。'));
  assert.equal(item.question, '那要用什麼辦法說明？');

  const raw = panel.makeRawRecord({
    id: 'q-1',
    path: '文章/a.md',
    excerpt: '原文',
    fingerprint: fp.fingerprint('原文'),
    question: '為什麼？',
    at: 1734825600000,
  });
  assert.equal(raw.side, 'front');
  assert.equal(raw.by, 'article');
  assert.equal(raw.kind, 'article');
  assert.equal(raw.file, '文章/a.md');
});

test('外挂骨架：manifest 有效、main.js 与 src 语法可编译、无私有绝对路径与外网地址', async () => {
  const root = path.resolve(__dirname, '..');
  const manifest = JSON.parse(fs.readFileSync(path.join(root, 'manifest.json'), 'utf8'));
  assert.equal(manifest.id, 'sgline');
  assert.equal(manifest.isDesktopOnly, true);
  assert.ok(manifest.minAppVersion);
  assert.ok(fs.existsSync(path.join(root, 'styles.css')));

  const sources = ['main.js', ...fs.readdirSync(path.join(root, 'src')).filter((f) => f.endsWith('.js')).map((f) => path.join('src', f))];
  for (const rel of sources) {
    const code = fs.readFileSync(path.join(root, rel), 'utf8');
    new vm.Script(code, { filename: rel }); // 语法编译检查，不执行
    assert.ok(!/[A-Za-z]:\\\\/.test(code), rel + ' 不含本机盘符路径');
    assert.ok(!/\/(Users|home)\//.test(code), rel + ' 不含本机 home 路径');
    const urls = code.match(/https?:\/\/[^\s'"]+/g) || [];
    for (const url of urls) assert.equal(url, 'http://localhost', rel + ' 只允许本地 URL 解析基址');
  }
  const mainCode = fs.readFileSync(path.join(root, 'main.js'), 'utf8');
  assert.ok(mainCode.includes("require('obsidian')"));
  assert.ok(mainCode.includes('SyncServer'));
  assert.ok(mainCode.includes('writeTopics'));
});
