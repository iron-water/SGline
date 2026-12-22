// 打包产物冒烟：用最小 obsidian 桩加载 dist/sgline/main.js，确认单文件包能解析全部内部模块并导出插件类。
// 运行：node tools/obsidian/scripts/smoke.mjs（先跑 build.mjs）

import { createRequire } from 'node:module';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const require = createRequire(import.meta.url);
const here = path.dirname(fileURLToPath(import.meta.url));
const pluginRoot = path.resolve(here, '..');
const bundlePath = path.join(pluginRoot, 'dist', 'sgline', 'main.js');
if (!fs.existsSync(bundlePath)) {
  console.error('missing ' + bundlePath + ' (run scripts/build.mjs first)');
  process.exit(1);
}

const Module = require('node:module');
class StubPlugin {}
class StubItemView {}
class StubPluginSettingTab {}
class StubSetting {}
class StubNotice {}
class StubMarkdownView {}
const stub = {
  Plugin: StubPlugin,
  ItemView: StubItemView,
  PluginSettingTab: StubPluginSettingTab,
  Setting: StubSetting,
  Notice: StubNotice,
  MarkdownView: StubMarkdownView,
};
const originalLoad = Module._load;
Module._load = function (request, parent, isMain) {
  if (request === 'obsidian') return stub;
  return originalLoad.apply(this, arguments);
};

const PluginClass = require(bundlePath);
const ok = typeof PluginClass === 'function' && PluginClass.default === PluginClass;
console.log('bundle exports plugin class:', ok);

// 用原型方法验证资产解析（dist 内自带 assets/）。
const vault = fs.mkdtempSync(path.join(os.tmpdir(), 'sgline-smoke-'));
try {
  const instance = Object.create(PluginClass.prototype);
  instance.settings = { assetsDir: '' };
  instance.manifest = { id: 'sgline', dir: path.join(pluginRoot, 'dist', 'sgline') };
  instance.app = {
    vault: {
      configDir: '.obsidian',
      adapter: { getBasePath: () => vault },
    },
  };
  const assets = instance.assetsDir();
  const hasHarness = !!assets && fs.existsSync(path.join(assets, 'harness', 'harness.js'));
  const hasStarry = !!assets && fs.existsSync(path.join(assets, 'starry', 'starry.js'));
  console.log('dist assets resolved:', path.relative(pluginRoot, assets || ''), 'harness', hasHarness, 'starry', hasStarry);

  const store = instance.ensureStore();
  console.log('store root:', path.relative(vault, store.root).replace(/\\/g, '/'));
  process.exitCode = ok && hasHarness && hasStarry && store.root === path.join(vault, 'SGline') ? 0 : 1;
} finally {
  Module._load = originalLoad;
  fs.rmSync(vault, { recursive: true, force: true });
}
