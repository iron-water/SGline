'use strict';

/* 跑 tools/mcp/test/*.test.js 全部定向套件（每个文件独立子进程）。 */
const { spawnSync } = require('node:child_process');
const fs = require('node:fs');
const path = require('node:path');

const dir = __dirname;
const files = fs.readdirSync(dir).filter((n) => n.endsWith('.test.js')).sort();
let failed = 0;
for (const file of files) {
  console.log('\n== ' + file + ' ==');
  const r = spawnSync(process.execPath, [path.join(dir, file)], { stdio: 'inherit' });
  if (r.status !== 0) failed++;
}
console.log('\n' + (failed ? failed + ' suite(s) failed' : 'all ' + files.length + ' suites passed'));
process.exit(failed ? 1 : 0);
