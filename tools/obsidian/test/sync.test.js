'use strict';

// 同步协议测试：配对鉴权、10 页离线同步、增量、回收筒、续写、Starry 日志、上限与路径安全。

const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { test, assert } = require('./runner');
const { SyncServer } = require('../src/server');
const proto = require('../src/protocol');
const fixtures = require('./fixtures');
const { FakeTablet } = require('./fake-tablet');

async function withServer(fn, options = {}) {
  const vaultRoot = fs.mkdtempSync(path.join(os.tmpdir(), 'sgline-obsidian-'));
  const server = new SyncServer(
    Object.assign({ vaultRoot, port: 0, host: '127.0.0.1', name: 'test-vault' }, options)
  );
  const info = await server.start();
  const tablet = new FakeTablet('http://127.0.0.1:' + info.port);
  try {
    return await fn({ vaultRoot, server, info, tablet, store: server.store });
  } finally {
    await server.stop();
    fs.rmSync(vaultRoot, { recursive: true, force: true });
  }
}

function pagePath(vaultRoot, id, number, kind) {
  const dir = path.join(vaultRoot, 'SGline', 'notes');
  const folder = fs.readdirSync(dir).find((name) => name.endsWith('(' + id + ')'));
  return path.join(dir, folder, 'pages', proto.pageFileName(number, kind));
}

test('ping 免认证；sync 无令牌 401；配对码正确拿 token；错误码 403', async () => {
  await withServer(async ({ tablet, server }) => {
    const ping = await tablet.ping();
    assert.equal(ping.status, 200);
    assert.equal(ping.json.app, 'sgline-obsidian');
    assert.equal(ping.json.v, 1);
    assert.equal(ping.json.pair, true);
    assert.equal(ping.json.name, 'test-vault');

    const noToken = await tablet.sync([]);
    assert.equal(noToken.status, 401);
    assert.equal(noToken.json.error, 'token');

    const wrong = await tablet.pair('000000');
    assert.equal(wrong.status, 403);
    assert.equal(wrong.json.error, 'code');
    assert.equal(tablet.token, null);

    const ok = await tablet.pair(server.code);
    assert.equal(ok.status, 200);
    assert.equal(ok.json.v, 1);
    assert.match(ok.json.token, /^[0-9a-f]{64}$/);
    assert.equal(ok.json.vault, 'test-vault');

    const synced = await tablet.sync([]);
    assert.equal(synced.status, 200);
    assert.deepEqual(synced.json.want, []);
    assert.equal(synced.json.continue, null);
  });
});

test('配对失败限流：5 次 403 后 429；重新配对使旧令牌失效', async () => {
  await withServer(async ({ tablet, server }) => {
    for (let i = 0; i < 5; i++) {
      const res = await tablet.pair('999999');
      assert.equal(res.status, 403);
    }
    const blocked = await tablet.pair(server.code);
    assert.equal(blocked.status, 429);
    assert.equal(blocked.json.error, 'rate');
  });
  await withServer(async ({ tablet, server }) => {
    const ok = await tablet.pair(server.code);
    assert.equal(ok.status, 200);
    const oldToken = ok.json.token;
    const oldCode = server.code;
    const nextCode = server.rePair();
    assert.match(nextCode, /^\d{6}$/);
    tablet.token = oldToken;
    const stale = await tablet.sync([]);
    assert.equal(stale.status, 401);
    tablet.token = null;
    const staleCode = await tablet.pair(oldCode === nextCode ? '000000' : oldCode);
    assert.equal(staleCode.status, 403);
    const again = await tablet.pair(nextCode);
    assert.equal(again.status, 200);
  });
});

test('模拟 10 页离线同步：want 列全 10 页，上传后 vault 一页不少；再次同步增量为空', async () => {
  await withServer(async ({ vaultRoot, tablet, server, store }) => {
    await tablet.pair(server.code);
    const note = fixtures.makeNote('n1', '微積分筆記', 10);

    const first = await tablet.syncLibrary([note]);
    assert.equal(first.status, 200);
    assert.equal(first.want.length, 1);
    assert.equal(first.want[0].id, 'n1');
    assert.equal(first.want[0].pages.length, 10);
    for (let n = 1; n <= 10; n++) {
      assert.deepEqual(first.want[0].pages[n - 1], { number: n, need: ['sgp', 'png'] });
    }
    assert.equal(first.uploaded, 20);
    assert.equal(first.continueText, '');

    // 顶层只有 SGline/（不碰用户的文章与 .obsidian）。
    assert.deepEqual(fs.readdirSync(vaultRoot), ['SGline']);

    const saved = store.readNote('n1');
    assert.equal(saved.title, '微積分筆記');
    assert.equal(saved.pages, 10);
    assert.match(saved.dirName, /微積分筆記 \(n1\)$/);
    const folder = path.join(vaultRoot, 'SGline', 'notes', saved.dirName);
    assert.equal(fs.readFileSync(path.join(folder, 'note.md'), 'utf8'), note.noteMd);
    assert.deepEqual(
      Object.keys(store.readManifest(folder).files).sort((a, b) => Number(a) - Number(b)),
      ['1', '2', '3', '4', '5', '6', '7', '8', '9', '10']
    );
    for (let n = 1; n <= 10; n++) {
      const sgp = fs.readFileSync(pagePath(vaultRoot, 'n1', n, 'sgp'));
      const png = fs.readFileSync(pagePath(vaultRoot, 'n1', n, 'png'));
      assert.ok(sgp.equals(note.files[n].sgp), 'sgp 第 ' + n + ' 页字节一致');
      assert.ok(png.equals(note.files[n].png), 'png 第 ' + n + ' 页字节一致');
      assert.equal(sgp.subarray(0, 8).toString('latin1'), 'SGP1\r\n\x1a\n');
      assert.equal(png.subarray(0, 8).toString('hex'), '89504e470d0a1a0a');
    }

    const second = await tablet.syncLibrary([note]);
    assert.equal(second.status, 200);
    assert.deepEqual(second.want, []);
    assert.equal(second.uploaded, 0);
  });
});

test('增量补齐：只重传改过的页与类型；noteMd 改过才重写', async () => {
  await withServer(async ({ vaultRoot, tablet, server, store }) => {
    await tablet.pair(server.code);
    const note = fixtures.makeNote('n2', '草稿', 4);
    const first = await tablet.syncLibrary([note]);
    assert.equal(first.uploaded, 8);

    const before2 = fs.readFileSync(pagePath(vaultRoot, 'n2', 2, 'sgp'));

    note.files[3].sgp = fixtures.makeSgpPage(33);
    note.files[3].png = fixtures.makePng(1, 2, 3);
    const second = await tablet.syncLibrary([note]);
    assert.deepEqual(second.want, [{ id: 'n2', pages: [{ number: 3, need: ['sgp', 'png'] }] }]);
    assert.equal(second.uploaded, 2);
    assert.ok(fs.readFileSync(pagePath(vaultRoot, 'n2', 3, 'sgp')).equals(note.files[3].sgp));
    assert.ok(fs.readFileSync(pagePath(vaultRoot, 'n2', 2, 'sgp')).equals(before2));

    note.files[1].png = fixtures.makePng(9, 9, 9);
    const third = await tablet.syncLibrary([note]);
    assert.deepEqual(third.want, [{ id: 'n2', pages: [{ number: 1, need: ['png'] }] }]);
    assert.equal(third.uploaded, 1);

    note.noteMd = note.noteMd + '\n新增一行\n';
    const fourth = await tablet.syncLibrary([note]);
    assert.deepEqual(fourth.want, []);
    const saved = store.readNote('n2');
    const folder = path.join(vaultRoot, 'SGline', 'notes', saved.dirName);
    assert.equal(fs.readFileSync(path.join(folder, 'note.md'), 'utf8'), note.noteMd);
  });
});

test('缺少 noteMd 时响应标记 noteMd:true；PUT meta 可补写', async () => {
  await withServer(async ({ vaultRoot, tablet, server, store }) => {
    await tablet.pair(server.code);
    const note = fixtures.makeNote('n3', '标题', 2);
    const noMd = Object.assign({}, note);
    delete noMd.noteMd;
    const res = await tablet.sync([tablet.manifestOf(noMd)]);
    assert.equal(res.status, 200);
    assert.equal(res.json.want.length, 1);
    assert.equal(res.json.want[0].noteMd, true);
    assert.equal(res.json.want[0].pages.length, 2);

    const meta = await tablet.putMeta('n3', { title: '标题', pages: 2, updated: 1, noteMd: note.noteMd });
    assert.equal(meta.status, 200);
    const saved = store.readNote('n3');
    const folder = path.join(vaultRoot, 'SGline', 'notes', saved.dirName);
    assert.equal(fs.readFileSync(path.join(folder, 'note.md'), 'utf8'), note.noteMd);

    const res2 = await tablet.sync([tablet.manifestOf(note)]);
    assert.deepEqual(res2.json.want.map((w) => w.noteMd), [undefined]);
  });
});

test('回收筒：平板删除只移到 .trash，文件完整；复原后重新补齐', async () => {
  await withServer(async ({ vaultRoot, tablet, server, store }) => {
    await tablet.pair(server.code);
    const note = fixtures.makeNote('n4', '要删的笔记', 2);
    await tablet.syncLibrary([note]);
    const folderName = store.readNote('n4').dirName;

    const trashed = await tablet.syncLibrary([{ id: 'n4', trash: true }]);
    assert.equal(trashed.status, 200);
    assert.equal(store.readNote('n4'), null);
    const trashDir = path.join(vaultRoot, 'SGline', '.trash');
    const moved = fs.readdirSync(trashDir);
    assert.equal(moved.length, 1);
    assert.ok(moved[0].startsWith(folderName));
    assert.equal(
      fs.readFileSync(path.join(trashDir, moved[0], 'note.md'), 'utf8'),
      note.noteMd
    );
    assert.ok(fs.existsSync(path.join(trashDir, moved[0], 'pages', '001.sgp')));

    const restored = await tablet.syncLibrary([note]);
    assert.equal(restored.uploaded, 4);
    assert.ok(store.readNote('n4'));
    assert.ok(fs.readFileSync(pagePath(vaultRoot, 'n4', 1, 'sgp')).equals(note.files[1].sgp));
  });
});

test('摘要不符 409 不落盘；非法 kind/页码/笔记 id 400；超大页文件 413', async () => {
  await withServer(async ({ vaultRoot, tablet, server, store }) => {
    await tablet.pair(server.code);
    const note = fixtures.makeNote('n5', '校验', 1);
    await tablet.syncLibrary([note]);

    const badSha = await tablet.putPage('n5', 1, 'sgp', fixtures.makeSgpPage(99), '0'.repeat(64));
    assert.equal(badSha.status, 409);
    assert.equal(badSha.json.error, 'sha');
    assert.ok(fs.readFileSync(pagePath(vaultRoot, 'n5', 1, 'sgp')).equals(note.files[1].sgp));
    assert.equal(store.artifactSha('n5', 1, 'sgp'), proto.sha256Hex(note.files[1].sgp));

    const badKind = await tablet.putPage('n5', 1, 'raw', Buffer.from('x'));
    assert.equal(badKind.status, 400);
    assert.equal(badKind.json.error, 'kind');

    const badPage = await tablet.putPage('n5', 0, 'sgp', Buffer.from('x'));
    assert.equal(badPage.status, 400);
    assert.equal(badPage.json.error, 'page');

    const badId = await tablet.putPage('..%2Fevil', 1, 'sgp', Buffer.from('x'));
    assert.equal(badId.status, 400);
    assert.equal(badId.json.error, 'id');

    const badSync = await tablet.sync([{ id: '../evil', title: 'x', pages: 1 }]);
    assert.equal(badSync.status, 400);
    assert.equal(badSync.json.error, 'id');

    const noSha = await tablet.request('PUT', '/sgline/v1/note/n5/page/1/sgp', {
      headers: tablet.authHeaders({ 'Content-Type': 'application/octet-stream' }),
      body: Buffer.from('x'),
    });
    assert.equal(noSha.status, 400);
    assert.equal(noSha.json.error, 'sha-missing');

    const big = Buffer.alloc(proto.LIMITS.artifact + 16, 7);
    let oversize;
    try {
      oversize = await tablet.putPage('n5', 1, 'sgp', big);
      assert.equal(oversize.status, 413);
      assert.equal(oversize.json.error, 'size');
    } catch (err) {
      // 大体积被拒绝时服务端可能提前断连；连接错误同样表示没有接收。
      assert.ok(/ECONNRESET|socket hang up|EPIPE/.test(String(err && err.code) || String(err)));
    }
    assert.ok(fs.readFileSync(pagePath(vaultRoot, 'n5', 1, 'sgp')).equals(note.files[1].sgp));
  });
});

test('续写：送达即清；队列只保留最近 16 条', async () => {
  await withServer(async ({ tablet, server, store }) => {
    await tablet.pair(server.code);
    const item = {
      id: 'c-1',
      text: '【接著寫】逐項積分的條件\n> 要注意這只是充分條件。\n問題：那要用什麼辦法說明？',
      title: '逐項積分的條件',
      article: { path: '文章/逐項積分的條件.md', title: '逐項積分的條件', fingerprint: 'a'.repeat(64) },
      question: '那要用什麼辦法說明？',
      at: 1734825600000,
    };
    store.pushContinue(item);
    const first = await tablet.syncLibrary([]);
    assert.equal(first.continueText, item.text);
    assert.equal(first.continueItem.id, 'c-1');
    assert.equal(first.continueItem.article.path, '文章/逐項積分的條件.md');
    const second = await tablet.syncLibrary([]);
    assert.equal(second.continueText, '');
    assert.equal(second.continueItem, null);

    for (let i = 0; i < 17; i++) store.pushContinue({ id: 'q-' + i, text: 't' + i });
    assert.equal(store.continueQueue().length, 16);
    assert.equal(store.continueQueue()[0].id, 'q-1');
  });
});

test('Starry 日志：按 X-SGline-Offset 只追加；偏移不符 409；GET 返回全文与偏移', async () => {
  await withServer(async ({ tablet, server }) => {
    await tablet.pair(server.code);
    const line1 = JSON.stringify({ id: 'pad1', kind: 'page', by: 'me', side: 'front', text: '一' }) + '\n';
    const line2 = JSON.stringify({ id: 'pad2', kind: 'page', by: 'me', side: 'front', text: '二' }) + '\n';

    const put1 = await tablet.putStarry('raw-pad.jsonl', 0, line1);
    assert.equal(put1.status, 200);
    const len1 = put1.json.length;
    assert.equal(len1, Buffer.byteLength(line1, 'utf8'));

    const stale = await tablet.putStarry('raw-pad.jsonl', 0, line1);
    assert.equal(stale.status, 409);
    assert.equal(stale.json.error, 'offset');
    assert.equal(stale.json.length, len1);

    const put2 = await tablet.putStarry('raw-pad.jsonl', len1, line2);
    assert.equal(put2.status, 200);
    assert.equal(put2.json.length, len1 + Buffer.byteLength(line2, 'utf8'));

    const got = await tablet.getStarry('raw-pad.jsonl');
    assert.equal(got.status, 200);
    assert.equal(got.buffer.toString('utf8'), line1 + line2);
    assert.equal(got.headers['x-sgline-offset'], String(put2.json.length));

    const missing = await tablet.getStarry('ops-pad.jsonl');
    assert.equal(missing.status, 404);

    const badName = await tablet.getStarry('raw-pad.txt');
    assert.equal(badName.status, 400);
  });
});

test('区网地址判定与文件名安全化', async () => {
  assert.equal(proto.isLanAddress('127.0.0.1'), true);
  assert.equal(proto.isLanAddress('192.168.1.20'), true);
  assert.equal(proto.isLanAddress('10.1.2.3'), true);
  assert.equal(proto.isLanAddress('172.16.0.9'), true);
  assert.equal(proto.isLanAddress('172.31.255.1'), true);
  assert.equal(proto.isLanAddress('172.32.0.1'), false);
  assert.equal(proto.isLanAddress('8.8.8.8'), false);
  assert.equal(proto.isLanAddress('::ffff:192.168.0.2'), true);
  assert.equal(proto.isLanAddress('::1'), true);
  assert.equal(proto.isLanAddress('fe80::1'), true);
  assert.equal(proto.isLanAddress('fd12::1'), true);
  assert.equal(proto.isLanAddress('2001:db8::1'), false);
  assert.equal(proto.isLanAddress(''), false);

  const dirty = proto.sanitizeName('../..\\evil:name*?"<>|\u0007', 48);
  assert.ok(!/[\\/:*?"<>|\u0000-\u001f]/.test(dirty));
  assert.ok(proto.noteFolderName('a/b:c', 'n1').endsWith(' (n1)'));
  assert.ok(!proto.noteFolderName('a/b:c', 'n1').includes('/'));
  assert.equal(proto.topicFileName('', 'p-int'), 'p-int');
  assert.equal(proto.topicFileName('逐項積分/定理', 'p-int'), '逐項積分 定理');
  assert.equal(proto.isNoteId('n1'), true);
  assert.equal(proto.isNoteId('n 1'), false);
  assert.equal(proto.isPageNumber(1), true);
  assert.equal(proto.isPageNumber(1000), false);
  assert.equal(proto.isStarryName('raw-pad.jsonl'), true);
  assert.equal(proto.isStarryName('raw-../x.jsonl'), false);
});
