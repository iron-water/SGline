'use strict';

// vault 落盘：只写 <vault>/SGline/ 之下（PROTOCOL.md §7）。
// 所有写入先写同目录临时文件再原子替换；笔记按 note.json 的 id 查找，不依赖文件夹名。

const fs = require('node:fs');
const path = require('node:path');
const proto = require('./protocol');

const GENERATED_MARK = 'sgline: generated';

function atomicWrite(file, data) {
  const dir = path.dirname(file);
  fs.mkdirSync(dir, { recursive: true });
  const tmp = path.join(
    dir,
    '.' + path.basename(file) + '.tmp-' + process.pid + '-' + Math.random().toString(16).slice(2)
  );
  fs.writeFileSync(tmp, data);
  fs.renameSync(tmp, file);
}

function readJson(file, fallback) {
  try {
    return JSON.parse(fs.readFileSync(file, 'utf8'));
  } catch (_) {
    return fallback;
  }
}

class VaultStore {
  constructor(vaultRoot) {
    this.vaultRoot = path.resolve(vaultRoot);
    this.root = path.join(this.vaultRoot, 'SGline');
    this.notesDir = path.join(this.root, 'notes');
    this.topicsDir = path.join(this.root, 'topics');
    this.starryDir = path.join(this.root, 'starry');
    this.stateDir = path.join(this.root, '.state');
    this.trashDir = path.join(this.root, '.trash');
  }

  ensure() {
    for (const dir of [this.root, this.notesDir, this.topicsDir, this.starryDir, this.stateDir, this.trashDir]) {
      fs.mkdirSync(dir, { recursive: true });
    }
    return this;
  }

  // ---- 笔记 ----

  noteDirs() {
    let entries;
    try {
      entries = fs.readdirSync(this.notesDir, { withFileTypes: true });
    } catch (_) {
      return [];
    }
    return entries.filter((e) => e.isDirectory()).map((e) => path.join(this.notesDir, e.name));
  }

  findNoteDir(id) {
    if (!proto.isNoteId(id)) return null;
    for (const dir of this.noteDirs()) {
      const meta = readJson(path.join(dir, 'note.json'), null);
      if (meta && meta.id === id) return dir;
    }
    for (const dir of this.noteDirs()) {
      if (path.basename(dir).endsWith('(' + id + ')')) return dir;
    }
    return null;
  }

  readNote(id) {
    const dir = this.findNoteDir(id);
    if (!dir) return null;
    const meta = readJson(path.join(dir, 'note.json'), null) || { v: 1, id, title: id, pages: 1, updated: 0 };
    return Object.assign({ dir, dirName: path.basename(dir) }, meta, { manifest: this.readManifest(dir) });
  }

  listNotes() {
    return this.noteDirs()
      .map((dir) => {
        const meta = readJson(path.join(dir, 'note.json'), null);
        return meta && proto.isNoteId(meta.id)
          ? Object.assign({ dir, dirName: path.basename(dir) }, meta)
          : null;
      })
      .filter(Boolean);
  }

  upsertNote(id, meta) {
    if (!proto.isNoteId(id)) throw new Error('invalid note id');
    let dir = this.findNoteDir(id);
    const title = typeof meta.title === 'string' ? meta.title : id;
    const pages = proto.isPageNumber(meta.pages) ? meta.pages : 1;
    const updated = Number.isFinite(meta.updated) ? meta.updated : 0;
    if (!dir) {
      let name = proto.noteFolderName(title, id);
      let candidate = path.join(this.notesDir, name);
      let n = 2;
      while (fs.existsSync(candidate)) candidate = path.join(this.notesDir, name + ' ' + n++);
      dir = candidate;
      fs.mkdirSync(dir, { recursive: true });
    } else {
      const old = readJson(path.join(dir, 'note.json'), null);
      const oldTitle = old && typeof old.title === 'string' ? old.title : '';
      const target = path.join(this.notesDir, proto.noteFolderName(title, id));
      if (oldTitle !== title && path.resolve(target) !== path.resolve(dir) && !fs.existsSync(target)) {
        try {
          fs.renameSync(dir, target);
          dir = target;
        } catch (_) {
          // 文件夹改名失败不影响按 id 查找。
        }
      }
    }
    atomicWrite(path.join(dir, 'note.json'), JSON.stringify({ v: 1, id, title, pages, updated }));
    return dir;
  }

  hasNoteMd(id) {
    const dir = this.findNoteDir(id);
    return !!dir && fs.existsSync(path.join(dir, 'note.md'));
  }

  writeNoteMd(id, text) {
    const dir = this.findNoteDir(id);
    if (!dir) throw new Error('note not found');
    const buf = Buffer.from(text, 'utf8');
    const sha = proto.sha256Hex(buf);
    const manifest = this.readManifest(dir);
    const file = path.join(dir, 'note.md');
    if (manifest.noteMdSha !== sha || !fs.existsSync(file)) {
      atomicWrite(file, buf);
      manifest.noteMdSha = sha;
      this.writeManifest(dir, manifest);
      return true;
    }
    return false;
  }

  readManifest(dir) {
    const m = readJson(path.join(dir, 'manifest.json'), null);
    if (!m || typeof m !== 'object') return { v: 1, files: {}, noteMdSha: null };
    if (!m.files || typeof m.files !== 'object') m.files = {};
    if (typeof m.noteMdSha !== 'string') m.noteMdSha = null;
    m.v = 1;
    return m;
  }

  writeManifest(dir, manifest) {
    atomicWrite(path.join(dir, 'manifest.json'), JSON.stringify(manifest));
  }

  // 平板清单里「声称有」但电脑上没有或摘要不同的页文件。
  want(id, clientManifest) {
    const dir = this.findNoteDir(id);
    const stored = dir ? this.readManifest(dir) : { files: {} };
    const pages = [];
    for (const entry of Array.isArray(clientManifest) ? clientManifest : []) {
      if (!entry || !proto.isPageNumber(entry.number)) continue;
      const need = [];
      for (const kind of ['sgp', 'png']) {
        const sha = typeof entry[kind] === 'string' ? entry[kind].toLowerCase() : null;
        if (!proto.isSha256(sha)) continue;
        const have = stored.files[String(entry.number)];
        if (!have || have[kind] !== sha) need.push(kind);
      }
      if (need.length) pages.push({ number: entry.number, need });
    }
    pages.sort((a, b) => a.number - b.number);
    return pages;
  }

  saveArtifact(id, number, kind, bytes) {
    if (!proto.isNoteId(id) || !proto.isPageNumber(number) || !proto.isKind(kind)) throw new Error('invalid artifact');
    const dir = this.findNoteDir(id);
    if (!dir) throw new Error('note not found');
    const sha = proto.sha256Hex(bytes);
    const file = path.join(dir, 'pages', proto.pageFileName(number, kind));
    atomicWrite(file, bytes);
    const manifest = this.readManifest(dir);
    const key = String(number);
    manifest.files[key] = Object.assign({}, manifest.files[key], { [kind]: sha });
    this.writeManifest(dir, manifest);
    return sha;
  }

  artifactSha(id, number, kind) {
    const note = this.readNote(id);
    if (!note) return null;
    const entry = note.manifest.files[String(number)];
    return entry && typeof entry[kind] === 'string' ? entry[kind] : null;
  }

  trash(id) {
    const dir = this.findNoteDir(id);
    if (!dir) return false;
    fs.mkdirSync(this.trashDir, { recursive: true });
    let target = path.join(this.trashDir, path.basename(dir) + '-' + Date.now());
    let n = 2;
    while (fs.existsSync(target)) target = path.join(this.trashDir, path.basename(dir) + '-' + Date.now() + '-' + n++);
    fs.renameSync(dir, target);
    return true;
  }

  // ---- Starry 只追加日志 ----

  starryFile(name) {
    if (!proto.isStarryName(name)) throw new Error('invalid starry name');
    return path.join(this.starryDir, name);
  }

  starryLength(name) {
    try {
      return fs.statSync(this.starryFile(name)).size;
    } catch (_) {
      return 0;
    }
  }

  getStarry(name) {
    const file = this.starryFile(name);
    if (!fs.existsSync(file)) return { exists: false, data: Buffer.alloc(0), length: 0 };
    const data = fs.readFileSync(file);
    return { exists: true, data, length: data.length };
  }

  putStarry(name, offset, bytes) {
    const file = this.starryFile(name);
    fs.mkdirSync(this.starryDir, { recursive: true });
    const current = this.starryLength(name);
    if (offset !== current) return { ok: false, length: current };
    if (bytes.length) fs.appendFileSync(file, bytes);
    else if (!fs.existsSync(file)) fs.writeFileSync(file, Buffer.alloc(0));
    return { ok: true, length: current + bytes.length };
  }

  listStarry() {
    try {
      return fs.readdirSync(this.starryDir).filter((n) => proto.isStarryName(n)).sort();
    } catch (_) {
      return [];
    }
  }

  // ---- 续写队列 ----

  _continueFile() {
    return path.join(this.stateDir, 'continue.json');
  }

  continueQueue() {
    const q = readJson(this._continueFile(), []);
    return Array.isArray(q) ? q : [];
  }

  pushContinue(item) {
    const q = this.continueQueue();
    q.push(item);
    const capped = q.slice(-16);
    atomicWrite(this._continueFile(), JSON.stringify(capped));
    return item;
  }

  popContinue() {
    const q = this.continueQueue();
    if (!q.length) return null;
    const item = q.shift();
    atomicWrite(this._continueFile(), JSON.stringify(q));
    return item;
  }

  // ---- 面板问题记录（指纹） ----

  appendQuestion(record) {
    fs.mkdirSync(this.stateDir, { recursive: true });
    fs.appendFileSync(path.join(this.stateDir, 'questions.jsonl'), JSON.stringify(record) + '\n');
    return record;
  }

  readQuestions() {
    try {
      return fs
        .readFileSync(path.join(this.stateDir, 'questions.jsonl'), 'utf8')
        .split(/\r?\n/)
        .filter((l) => l.trim())
        .map((l) => JSON.parse(l));
    } catch (_) {
      return [];
    }
  }

  // ---- 主题回写 ----

  // 返回 written / unchanged / skipped / conflict；用户手写（无 sgline: generated 标记）永不覆盖。
  writeTopic(fileBase, topicId, content) {
    const file = path.join(this.topicsDir, fileBase + '.md');
    if (fs.existsSync(file)) {
      const old = fs.readFileSync(file, 'utf8');
      if (!old.startsWith('---\n' + GENERATED_MARK + '\n')) return { status: 'skipped', file };
      const owner = /^topic:\s*(.+)$/m.exec(old);
      if (owner && owner[1].trim() !== String(topicId)) return { status: 'conflict', file };
      if (old === content) return { status: 'unchanged', file };
      atomicWrite(file, content);
      return { status: 'written', file };
    }
    fs.mkdirSync(this.topicsDir, { recursive: true });
    atomicWrite(file, content);
    return { status: 'written', file };
  }
}

module.exports = { VaultStore, atomicWrite, GENERATED_MARK };
