// 语法检查：node --check 每个外挂 JS 文件（不执行、不联网）。
// 运行：node tools/obsidian/scripts/check.mjs

import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const pluginRoot = path.resolve(here, '..');

function list(dir, out = []) {
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) {
      if (['dist', 'work', 'node_modules'].includes(entry.name)) continue;
      list(full, out);
    } else if (/\.(js|mjs)$/.test(entry.name)) out.push(full);
  }
  return out;
}

let failed = 0;
const files = list(pluginRoot).sort();
for (const file of files) {
  const result = spawnSync(process.execPath, ['--check', file], { encoding: 'utf8' });
  if (result.status !== 0) {
    failed++;
    console.error('SYNTAX ' + path.relative(pluginRoot, file));
    console.error(result.stderr || result.stdout);
  }
}
console.log(files.length + ' files checked, ' + failed + ' failed');
process.exit(failed ? 1 : 0);
