'use strict';

// SGline Obsidian 外挂入口（桌面）。真实可加载的 Obsidian Plugin：
// - 面板：配对码、接收平板同步、选段提问（文章指纹）、在平板上接着写
// - 同步服务端复用 src/server.js（不依赖 Obsidian，可独立测试）
// - harness / Starry 复用 ai/src/main/assets 下的同一份 JS

const path = require('node:path');
const fs = require('node:fs');
const obsidian = require('obsidian');
const { Plugin, ItemView, PluginSettingTab, Setting, Notice, MarkdownView } = obsidian;

const { SyncServer } = require('./src/server');
const { VaultStore } = require('./src/store');
const fp = require('./src/fingerprint');
const panel = require('./src/panel');
const harnessBridge = require('./src/harness-bridge');
const starryBridge = require('./src/starry-bridge');

const VIEW_TYPE = 'sgline-panel';
const DEVICE = 'pc';

const DEFAULT_SETTINGS = {
  port: 47823,
  assetsDir: '',
  gatewayUrl: '',
  gatewayModel: '',
  gatewayKey: '',
};

function readTextIf(file) {
  try {
    return fs.readFileSync(file, 'utf8');
  } catch (_) {
    return null;
  }
}

function el(tag, className, text) {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text !== undefined && text !== null) node.textContent = String(text);
  return node;
}

class SglineView extends ItemView {
  constructor(leaf, plugin) {
    super(leaf);
    this.plugin = plugin;
  }

  getViewType() {
    return VIEW_TYPE;
  }

  getDisplayText() {
    return 'SGline';
  }

  getIcon() {
    return 'file-text';
  }

  async onOpen() {
    this.render();
  }

  render() {
    const plugin = this.plugin;
    const root = this.contentEl;
    root.replaceChildren();

    const header = el('div', 'sgline-header');
    header.appendChild(el('div', 'sgline-title', 'SGline'));
    const status = el('div', 'sgline-status', plugin.statusText());
    header.appendChild(status);
    root.appendChild(header);

    const controls = el('div', 'sgline-controls');
    const toggle = el('button', 'sgline-button', plugin.server ? '停止接收平板' : '開始接收平板');
    toggle.addEventListener('click', () => {
      plugin.toggleServer().then(() => this.render());
    });
    controls.appendChild(toggle);
    if (plugin.server && plugin.server.pairActive) {
      controls.appendChild(el('span', 'sgline-code', '配對碼 ' + plugin.server.code));
      controls.appendChild(el('span', 'sgline-port', '埠 ' + plugin.server.port));
      const rePair = el('button', 'sgline-button sgline-secondary', '重新配對');
      rePair.addEventListener('click', () => {
        plugin.server.rePair();
        this.render();
      });
      controls.appendChild(rePair);
    }
    root.appendChild(controls);

    const list = el('div', 'sgline-conversation');
    if (!plugin.entries.length) {
      list.appendChild(el('div', 'sgline-hint', '在文章裡選一段文字，或在下面直接提問。'));
    }
    for (const entry of plugin.entries) {
      const card = el('div', 'sgline-card');
      if (entry.record && entry.record.excerpt) {
        card.appendChild(el('blockquote', 'sgline-quote', entry.record.excerpt));
      }
      if (entry.question) card.appendChild(el('div', 'sgline-question', entry.question));
      if (entry.answer) card.appendChild(el('div', 'sgline-answer', entry.answer));
      if (entry.error) card.appendChild(el('div', 'sgline-error', entry.error));
      if (entry.record && entry.record.path) {
        card.appendChild(el('div', 'sgline-source', entry.record.path));
      }
      list.appendChild(card);
    }
    root.appendChild(list);

    const composer = el('div', 'sgline-composer');
    const input = document.createElement('input');
    input.type = 'text';
    input.className = 'sgline-input';
    input.placeholder = '選一段文字，或直接問';
    input.value = plugin.draft;
    input.addEventListener('input', () => {
      plugin.draft = input.value;
    });
    composer.appendChild(input);
    const ask = el('button', 'sgline-button sgline-primary', '提問');
    ask.addEventListener('click', () => {
      plugin.ask(input.value).then(() => this.render());
    });
    composer.appendChild(ask);
    const send = el('button', 'sgline-button sgline-primary', '在平板上接著寫');
    send.addEventListener('click', () => {
      plugin.sendContinue(input.value);
      this.render();
    });
    composer.appendChild(send);
    root.appendChild(composer);
  }
}

class SglineSettingTab extends PluginSettingTab {
  constructor(app, plugin) {
    super(app, plugin);
    this.plugin = plugin;
  }

  display() {
    const { containerEl } = this;
    containerEl.replaceChildren();
    const settings = this.plugin.settings;

    new Setting(containerEl)
      .setName('監聽埠')
      .setDesc('平板（G-sync）連入的區網埠，預設 47823')
      .addText((text) =>
        text.setValue(String(settings.port)).onChange(async (value) => {
          const port = Number(value);
          if (Number.isInteger(port) && port >= 1024 && port <= 65535) {
            settings.port = port;
            await this.plugin.saveSettings();
          }
        })
      );

    new Setting(containerEl)
      .setName('JS 資產目錄')
      .setDesc('留空時依次找外掛目錄的 assets/ 與倉庫的 ai/src/main/assets/')
      .addText((text) =>
        text.setValue(settings.assetsDir).onChange(async (value) => {
          settings.assetsDir = value.trim();
          await this.plugin.saveSettings();
        })
      );

    new Setting(containerEl)
      .setName('模型閘道位址')
      .setDesc('選填，OpenAI 相容的本地閘道（例如 Magpie）；留空時面板只記錄問題與指紋')
      .addText((text) =>
        text.setValue(settings.gatewayUrl).onChange(async (value) => {
          settings.gatewayUrl = value.trim();
          await this.plugin.saveSettings();
        })
      );

    new Setting(containerEl)
      .setName('模型名稱')
      .setDesc('閘道上的模型代號')
      .addText((text) =>
        text.setValue(settings.gatewayModel).onChange(async (value) => {
          settings.gatewayModel = value.trim();
          await this.plugin.saveSettings();
        })
      );

    new Setting(containerEl)
      .setName('閘道金鑰')
      .setDesc('選填，只存在本機外掛資料')
      .addText((text) =>
        text
          .setValue(settings.gatewayKey)
          .onChange(async (value) => {
            settings.gatewayKey = value.trim();
            await this.plugin.saveSettings();
          })
          .inputEl.setAttribute('type', 'password')
      );
  }
}

class SglinePlugin extends Plugin {
  async onload() {
    await this.loadSettings();
    this.entries = [];
    this.draft = '';
    this.server = null;
    this.store = null;
    this.lastSync = null;

    this.registerView(VIEW_TYPE, (leaf) => new SglineView(leaf, this));
    this.addRibbonIcon('file-text', 'SGline 面板', () => this.activateView());
    this.addCommand({ id: 'open-panel', name: '打開 SGline 面板', callback: () => this.activateView() });
    this.addCommand({ id: 'write-topics', name: '回寫 Starry 主題到 vault', callback: () => this.writeTopics() });
    this.addSettingTab(new SglineSettingTab(this.app, this));
  }

  onunload() {
    this.stopServer().catch(() => {});
  }

  async loadSettings() {
    this.settings = Object.assign({}, DEFAULT_SETTINGS, await this.loadData());
  }

  async saveSettings() {
    await this.saveData(this.settings);
    if (this.server) {
      await this.stopServer();
      await this.startServer();
    }
  }

  vaultRoot() {
    const adapter = this.app.vault.adapter;
    const base = typeof adapter.getBasePath === 'function' ? adapter.getBasePath() : adapter.basePath;
    if (!base) throw new Error('SGline 外掛只支援桌面版 vault');
    return base;
  }

  pluginDir() {
    if (this.manifest && typeof this.manifest.dir === 'string' && this.manifest.dir) return this.manifest.dir;
    const configDir = this.app.vault.configDir || '.obsidian';
    return path.join(this.vaultRoot(), configDir, 'plugins', this.manifest.id);
  }

  // 资产解析顺序：设置里的目录 → 外掛目錄/assets → 倉庫 ai/src/main/assets（dev 佈局）。不含任何絕對私有路徑。
  assetsDir() {
    const candidates = [];
    if (this.settings.assetsDir) candidates.push(path.resolve(this.settings.assetsDir));
    const dir = this.pluginDir();
    candidates.push(path.join(dir, 'assets'));
    candidates.push(path.join(dir, '..', '..', 'ai', 'src', 'main', 'assets'));
    for (const candidate of candidates) {
      if (fs.existsSync(path.join(candidate, 'harness', 'harness.js'))) return candidate;
    }
    return null;
  }

  ensureStore() {
    if (!this.store) this.store = new VaultStore(this.vaultRoot()).ensure();
    return this.store;
  }

  statusText() {
    if (!this.server) return this.lastSync ? '已停止（上次同步 ' + new Date(this.lastSync.at).toLocaleTimeString() + '）' : '未開啟';
    if (!this.server.pairActive) return '等待配對';
    if (this.lastSync) return '平板已連上 · 上次同步 ' + new Date(this.lastSync.at).toLocaleTimeString();
    return '正在等待平板（' + this.server.port + '）';
  }

  async activateView() {
    const { workspace } = this.app;
    let leaf = workspace.getLeavesOfType(VIEW_TYPE)[0];
    if (!leaf) {
      leaf = workspace.getRightLeaf(false);
      if (leaf) await leaf.setViewState({ type: VIEW_TYPE, active: true });
    }
    if (leaf) workspace.revealLeaf(leaf);
  }

  refreshView() {
    for (const leaf of this.app.workspace.getLeavesOfType(VIEW_TYPE)) {
      if (leaf.view && typeof leaf.view.render === 'function') leaf.view.render();
    }
  }

  async toggleServer() {
    if (this.server) await this.stopServer();
    else await this.startServer();
    this.refreshView();
  }

  async startServer() {
    if (this.server) return;
    try {
      const vaultRoot = this.vaultRoot();
      this.ensureStore();
      const server = new SyncServer({
        vaultRoot,
        port: this.settings.port,
        name: path.basename(vaultRoot),
        onEvent: (event) => this.onServerEvent(event),
      });
      await server.start();
      this.server = server;
      new Notice('SGline 已開始接收平板，配對碼 ' + server.code);
    } catch (err) {
      this.server = null;
      new Notice('SGline 無法開啟同步：' + ((err && err.message) || err));
    }
  }

  async stopServer() {
    const server = this.server;
    this.server = null;
    if (server) await server.stop();
  }

  onServerEvent(event) {
    if (event.type === 'sync' || event.type === 'pair' || event.type === 'trash') {
      this.lastSync = { at: Date.now(), device: event.device || DEVICE };
      if (event.type === 'sync') {
        // 同步後若有 Starry 日誌就回寫主題（沒裝資產時靜默跳過）。
        try {
          this.writeTopics(true);
        } catch (_) {
          /* 不影響同步 */
        }
      }
      this.refreshView();
    }
  }

  selectionContext() {
    const view = this.app.workspace.getActiveViewOfType(MarkdownView);
    if (!view || !view.file) return { excerpt: '', path: '', title: '', fileText: '' };
    const excerpt = view.editor.getSelection() || '';
    return { excerpt, path: view.file.path, title: view.file.basename, fileText: '' };
  }

  async ask(questionText) {
    const question = String(questionText || '').trim();
    const picked = this.selectionContext();
    if (!question && !picked.excerpt) {
      new Notice('先選一段文字或輸入問題');
      return;
    }
    const store = this.ensureStore();
    let fileText = '';
    if (picked.path) {
      try {
        fileText = await this.app.vault.read(this.app.vault.getAbstractFileByPath(picked.path));
      } catch (_) {
        fileText = '';
      }
    }
    const record = fp.makeRecord({
      path: picked.path,
      title: picked.title,
      excerpt: picked.excerpt || question,
      question,
      fileText,
    });
    store.appendQuestion(record);
    try {
      starryBridge.appendRaw(store, DEVICE, panel.makeRawRecord(record));
    } catch (_) {
      /* 原始記錄寫入失敗不擋提問 */
    }
    const entry = { record, question, answer: '', error: '' };
    this.entries.push(entry);
    this.draft = '';
    this.refreshView();
    try {
      entry.answer = await this.runQuestion({ record, question });
    } catch (err) {
      entry.error = String((err && err.message) || err);
    }
    this.refreshView();
  }

  // 用和平板同一份 harness 跑一轮；模型走用户自配的本地閘道（未設定時不呼叫任何網路）。
  async runQuestion({ record, question }) {
    const assets = this.assetsDir();
    if (!assets) throw new Error('找不到 harness 資產（設定 JS 資產目錄）');
    const harnessSource = readTextIf(path.join(assets, 'harness', 'harness.js'));
    const toolsText = readTextIf(path.join(assets, 'harness', 'tools.json'));
    const prompt = readTextIf(path.join(assets, 'harness', 'prompt.txt')) || '';
    if (!harnessSource || !toolsText) throw new Error('harness 資產不完整');
    const harness = new harnessBridge.PanelHarness({
      harness: harnessBridge.loadHarness(harnessSource),
      tools: JSON.parse(toolsText),
      prompt,
    });
    const gateway = this.settings.gatewayUrl
      ? this.gatewayModel()
      : async () => ({ calls: [], tokens: 0 });
    const starry = this.loadStarryState(assets);
    const query = async ({ name, args }) => {
      if (name === 'ways' && starry) {
        try {
          const value = starry.api.ways(starry.state, args.goal, Array.isArray(args.known) ? args.known : []);
          return { ok: true, value };
        } catch (err) {
          return { ok: false, error: String((err && err.message) || err) };
        }
      }
      return { ok: false, error: '桌面面板不支援 ' + name };
    };
    const result = await harnessBridge.askQuestion(harness, {
      excerpt: record.excerpt,
      question,
      article: { path: record.path, title: record.title, fingerprint: record.fingerprint },
      model: gateway,
      query,
    });
    if (!this.settings.gatewayUrl) {
      return '（未設定模型閘道，只記錄了問題與指紋）';
    }
    return harnessBridge.answerText(result.applies);
  }

  gatewayModel() {
    const base = String(this.settings.gatewayUrl || '').replace(/\/+$/, '');
    return async ({ messages, prompt, question, excerpt, article, tools }) => {
      const system = prompt || '';
      const context = [];
      if (article && article.title) {
        context.push('文章：' + article.title + (article.path ? '（' + article.path + '）' : ''));
      }
      if (excerpt) context.push('選文：\n' + excerpt);
      if (question) context.push('問題：' + question);
      const tail = (messages || []).filter((m) => m.role !== 'system');
      const bodyMessages = context.length
        ? [{ role: 'system', content: system }].concat([{ role: 'user', content: context.join('\n\n') }], tail)
        : messages || [{ role: 'system', content: system }];
      const response = await fetch(base + '/chat/completions', {
        method: 'POST',
        headers: Object.assign(
          { 'Content-Type': 'application/json' },
          this.settings.gatewayKey ? { Authorization: 'Bearer ' + this.settings.gatewayKey } : {}
        ),
        body: JSON.stringify({ model: this.settings.gatewayModel || 'default', messages: bodyMessages, tools }),
      });
      if (!response.ok) throw new Error('閘道回應 ' + response.status);
      const data = await response.json();
      const message = (((data.choices || [])[0] || {}).message || {});
      const calls = (message.tool_calls || []).map((call, index) => ({
        id: call.id || 'call_' + index,
        name: (call.function || {}).name || '',
        arguments: (call.function || {}).arguments || '{}',
      }));
      return { calls, tokens: (data.usage && data.usage.total_tokens) || 0 };
    };
  }

  loadStarryState(assets) {
    const source = readTextIf(path.join(assets, 'starry', 'starry.js'));
    if (!source) return null;
    try {
      const api = starryBridge.loadStarry(source);
      const store = this.ensureStore();
      const logs = starryBridge.loadLogs(store);
      const state = starryBridge.rebuild(api, { raw: logs.raw, ops: logs.ops, now: Date.now() });
      return { api, state };
    } catch (_) {
      return null;
    }
  }

  sendContinue(questionText) {
    const picked = this.selectionContext();
    const question = String(questionText || '').trim();
    if (!picked.excerpt && !question) {
      new Notice('先選一段文字或輸入問題，再送到平板');
      return;
    }
    const item = panel.makeContinueItem({
      path: picked.path,
      title: picked.title,
      excerpt: picked.excerpt,
      question,
    });
    this.ensureStore().pushContinue(item);
    this.draft = '';
    new Notice('已排入續寫，平板下次同步會收到');
  }

  writeTopics(quiet = false) {
    const assets = this.assetsDir();
    if (!assets) {
      if (!quiet) new Notice('找不到 Starry 資產');
      return;
    }
    const source = readTextIf(path.join(assets, 'starry', 'starry.js'));
    if (!source) {
      if (!quiet) new Notice('找不到 starry.js');
      return;
    }
    const store = this.ensureStore();
    const logs = starryBridge.loadLogs(store);
    const api = starryBridge.loadStarry(source);
    const state = starryBridge.rebuild(api, { raw: logs.raw, ops: logs.ops, now: Date.now() });
    const out = starryBridge.writeTopics(store, state, { raw: logs.raw });
    if (!quiet) {
      new Notice(
        '主題回寫：新增 ' + out.written.length + '，不變 ' + out.unchanged.length + '，跳過 ' + out.skipped.length
      );
    }
    return out;
  }
}

module.exports = SglinePlugin;
module.exports.default = SglinePlugin;
