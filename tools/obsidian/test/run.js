'use strict';

// 运行全部离线测试：node tools/obsidian/test/run.js（无第三方依赖，秒级）。

require('./sync.test');
require('./panel.test');
const { run } = require('./runner');

run().then(
  (ok) => process.exit(ok ? 0 : 1),
  (err) => {
    console.error(err);
    process.exit(1);
  }
);
