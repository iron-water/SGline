#!/usr/bin/env node
'use strict';

/*
 * SGline MCP 服务入口（stdio）。
 * 启动：node tools/mcp/server.js
 * 说明：tools/mcp/README.md
 */
const { serve } = require('./lib/rpc');

serve().then(() => {
  // stdin 关闭且排队消息处理完后自然退出
  process.exitCode = 0;
});
