// 零依赖打包：把 main.js 与 src/*.js 内联成单个 dist/sgline/main.js（Obsidian 插件入口），
// 并复制 manifest.json、styles.css 与 JS 资产（harness、starry，来自 ai/src/main/assets）。
// 运行：node tools/obsidian/scripts/build.mjs

import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const pluginRoot = path.resolve(here, '..');
const repoRoot = path.resolve(pluginRoot, '..', '..');
const assetsSrc = path.join(repoRoot, 'ai', 'src', 'main', 'assets');
const outDir = path.join(pluginRoot, 'dist', 'sgline');

function collect(relDir) {
  const dir = path.join(pluginRoot, relDir);
  const out = [];
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const rel = relDir ? relDir + '/' + entry.name : entry.name;
    if (entry.isDirectory()) out.push(...collect(rel));
    else if (entry.name.endsWith('.js')) out.push(rel);
  }
  return out;
}

function bundle() {
  const files = ['main.js', ...collect('src')].sort((a, b) => (a === 'main.js' ? -1 : b === 'main.js' ? 1 : a.localeCompare(b)));
  const parts = [];
  parts.push("'use strict';");
  parts.push('// 由 tools/obsidian/scripts/build.mjs 生成，勿手改。');
  parts.push('const __modules = {};');
  parts.push('const __cache = {};');
  for (const rel of files) {
    const source = fs.readFileSync(path.join(pluginRoot, rel), 'utf8');
    parts.push(
      '__modules[' +
        JSON.stringify(rel) +
        '] = function (module, exports, require, __filename, __dirname) {\n' +
        source +
        '\n};'
    );
  }
  parts.push(`function __resolve(from, id) {
  if (!id.startsWith('.')) return id;
  const base = from.includes('/') ? from.slice(0, from.lastIndexOf('/')) : '';
  const parts = (base ? base + '/' : '').split('/').concat(id.split('/'));
  const out = [];
  for (const part of parts) {
    if (!part || part === '.') continue;
    if (part === '..') out.pop();
    else out.push(part);
  }
  let key = out.join('/');
  if (!key.endsWith('.js')) key += '.js';
  return key;
}
function __require(id, from) {
  const key = from === undefined ? id : __resolve(from, id);
  if (!__modules[key]) return require(id);
  if (__cache[key]) return __cache[key].exports;
  const module = { exports: {} };
  __cache[key] = module;
  const dir = key.includes('/') ? key.slice(0, key.lastIndexOf('/')) : '.';
  __modules[key](module, module.exports, (next) => __require(next, key), key, dir);
  return module.exports;
}
module.exports = __require('main.js');
`);
  return parts.join('\n');
}

function copyDir(from, to) {
  fs.mkdirSync(to, { recursive: true });
  for (const entry of fs.readdirSync(from, { withFileTypes: true })) {
    const src = path.join(from, entry.name);
    const dst = path.join(to, entry.name);
    if (entry.isDirectory()) copyDir(src, dst);
    else if (entry.isFile()) fs.copyFileSync(src, dst);
  }
}

function main() {
  fs.rmSync(outDir, { recursive: true, force: true });
  fs.mkdirSync(outDir, { recursive: true });
  fs.writeFileSync(path.join(outDir, 'main.js'), bundle());
  for (const name of ['manifest.json', 'styles.css', 'PROTOCOL.md']) {
    fs.copyFileSync(path.join(pluginRoot, name), path.join(outDir, name));
  }
  copyDir(path.join(assetsSrc, 'harness'), path.join(outDir, 'assets', 'harness'));
  copyDir(path.join(assetsSrc, 'starry'), path.join(outDir, 'assets', 'starry'));
  const size = fs.statSync(path.join(outDir, 'main.js')).size;
  console.log('built ' + path.relative(repoRoot, outDir) + ' (main.js ' + size + ' bytes)');
}

main();
