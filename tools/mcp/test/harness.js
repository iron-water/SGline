'use strict';

/* 极简测试运行器（无第三方依赖），与 tools/starry/test.js 的风格一致。 */
let passed = 0;
const failed = [];

async function test(name, fn) {
  const t0 = Date.now();
  try {
    await fn();
    passed++;
    console.log('ok   ' + name + '  (' + (Date.now() - t0) + ' ms)');
  } catch (e) {
    failed.push({ name, e });
    console.log('FAIL ' + name + '\n     ' + (e && e.stack ? e.stack.split('\n').slice(0, 6).join('\n     ') : String(e)));
  }
}

function finish() {
  console.log('\n' + passed + ' passed, ' + failed.length + ' failed');
  process.exit(failed.length ? 1 : 0);
}

module.exports = { test, finish };
