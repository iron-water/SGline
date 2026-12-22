'use strict';

/*
 * MCP 工具面（动词，8 个）：
 *   sgline_pair / sgline_status / sgline_write / sgline_fetch / sgline_unpair
 *       —— 经配对调用 G-lan（app/src/main/kotlin/sgline/app/transfer/PROTOCOL.md v1）读写平板正面；
 *   starry_rebuild / starry_ways / starry_remember
 *       —— 对用户明确指定的本地 Starry 资料目录重算 / 倒查 / 取背景（只读）。
 *
 * 每个结果都是证据信封：{ ok, source?, facts?, limitations?, hint? }；
 * 失败是 { ok:false, error:{ code, message, hint } }，绝不假装成功。
 */
const { ToolError } = require('./errors');
const starry = require('./starry');
const glan = require('./glan');

const transfer = new glan.Transfer();

const TOOLS = [
  {
    name: 'sgline_pair',
    title: '配对平板互传',
    description:
      '与平板 SGline 的区网互传配对（互传协议 v1：POST /api/pair）。平板先打开「传到电脑」，把它显示的网址和六位数字配对码传进来；' +
      '成功后令牌只保存在本进程内存（最长 10 分钟），供 sgline_write / sgline_fetch / sgline_unpair 使用。' +
      '只接受本机或局域网 HTTP 地址（无外发）。',
    inputSchema: {
      type: 'object',
      properties: {
        url: {
          type: 'string',
          description: '平板显示的 http:// 地址，例如 http://192.168.1.20:8080/（模拟器 adb forward 时为 http://127.0.0.1:<port>/）',
        },
        code: {
          type: 'string',
          description: '六位数字配对码，保留前导零，例如 "012345"',
        },
      },
      required: ['url', 'code'],
      additionalProperties: false,
    },
    annotations: { openWorldHint: true },
  },
  {
    name: 'sgline_status',
    title: '互传配对状态',
    description: '查看本进程的互传配对状态（不发网络请求）：是否已配对、剩余有效秒数、最近一次上传与下载。',
    inputSchema: { type: 'object', properties: {}, additionalProperties: false },
    annotations: { readOnlyHint: true },
  },
  {
    name: 'sgline_write',
    title: '写到平板正面',
    description:
      '把内容送到平板目前正面：一段文字（text/plain UTF-8，≤256 KiB）或一个本地图片/PDF 文件（PNG/JPEG/WebP/GIF/PDF，≤16 MiB），text 与 file 二选一。' +
      'pin=true 时钉成题目，否则落到目前正面。单次一笔；需要先 sgline_pair。',
    inputSchema: {
      type: 'object',
      properties: {
        text: { type: 'string', description: '要写到平板目前正面的文字（UTF-8，≤256 KiB）；与 file 二选一' },
        file: { type: 'string', description: '本地图片或 PDF 的路径（PNG/JPEG/WebP/GIF/PDF，≤16 MiB）；与 text 二选一' },
        pin: { type: 'boolean', description: 'true=钉成题目；省略或 false=传到目前正面' },
      },
      additionalProperties: false,
    },
    annotations: { openWorldHint: true },
  },
  {
    name: 'sgline_fetch',
    title: '取走平板正面',
    description:
      '取走平板目前正面的导出内容（GET /api/download，只含可公开的正面保留项目）。' +
      'type=md 或 tex 时把文字直接带回（超过 64 KiB 截断并标 truncated，完整内容在 file）；png/pdf 只落盘并回报路径、大小与 sha256。' +
      '需要先 sgline_pair。',
    inputSchema: {
      type: 'object',
      properties: {
        type: { type: 'string', enum: ['png', 'pdf', 'md', 'tex'], description: '导出格式：png 图片 / pdf / md Markdown / tex LaTeX' },
        out: { type: 'string', description: '可选：保存到哪个文件或目录；省略时存到系统临时目录 sgline-mcp/（或环境变量 SGLINE_MCP_OUT 指定的目录）' },
      },
      required: ['type'],
      additionalProperties: false,
    },
    annotations: { openWorldHint: true },
  },
  {
    name: 'sgline_unpair',
    title: '撤销互传配对',
    description: '撤销配对（DELETE /api/pair）并清掉本进程的令牌。平板端配对码同时失效；要继续使用需在平板重新开启互传并 sgline_pair。',
    inputSchema: { type: 'object', properties: {}, additionalProperties: false },
    annotations: { openWorldHint: true },
  },
  {
    name: 'starry_rebuild',
    title: '重算本地 Starry 知识图',
    description:
      '对用户明确指定的本地 Starry 资料目录（raw-<device>.jsonl / ops-<device>.jsonl，或 raw.json / ops.json）重算知识图（Starry.rebuild）。' +
      '只读，不写任何文件；返回计数、被拒操作（problems）、别名/拆开，以及节点表（id/kind/name/level/wrong/stale）。',
    inputSchema: {
      type: 'object',
      properties: {
        dir: { type: 'string', description: '本地 Starry 资料目录（用户明确指定的那一个）；只从该目录读，不扫描别处' },
        now: { type: 'number', description: '可选：当前毫秒时间戳；传了才计算 stale（很久没碰）' },
        limit: { type: 'number', description: '节点表最多返回多少行，默认 100，上限 500' },
      },
      required: ['dir'],
      additionalProperties: false,
    },
    annotations: { readOnlyHint: true },
  },
  {
    name: 'starry_ways',
    title: '倒着查定理',
    description:
      '倒着查定理（Starry.ways）：给目标结论与纸上已有的条件，列出能走的定理和还缺的条件。只读本地 Starry 资料目录。',
    inputSchema: {
      type: 'object',
      properties: {
        dir: { type: 'string', description: '本地 Starry 资料目录（用户明确指定的那一个）' },
        goal: { type: 'string', description: '想要的结论文字、节点 id 或定理名，例如 "可逐项积分"' },
        known: {
          type: 'array',
          items: { type: 'string' },
          description: '纸上已有的条件（条件文字、概念名或节点 id）；也接受用逗号/顿号分隔的字符串',
        },
        limit: { type: 'number', description: '最多返回几条路，默认 8' },
      },
      required: ['dir', 'goal'],
      additionalProperties: false,
    },
    annotations: { readOnlyHint: true },
  },
  {
    name: 'starry_remember',
    title: '取 AI 背景',
    description:
      '取某个概念/命题给 AI 的背景（Starry.remember）：live 的说法、使用者证据与前置，按节点 id 或名称查。只读本地 Starry 资料目录。',
    inputSchema: {
      type: 'object',
      properties: {
        dir: { type: 'string', description: '本地 Starry 资料目录（用户明确指定的那一个）' },
        node: { type: 'string', description: '节点 id 或名称，例如 "p-int" 或 "逐项积分定理"' },
      },
      required: ['dir', 'node'],
      additionalProperties: false,
    },
    annotations: { readOnlyHint: true },
  },
];

const NAMES = new Set(TOOLS.map((t) => t.name));

function hasTool(name) {
  return NAMES.has(name);
}

async function callTool(name, args) {
  const a = args && typeof args === 'object' && !Array.isArray(args) ? args : {};
  try {
    switch (name) {
      case 'sgline_pair':
        return await glan.pair(transfer, { url: a.url, code: a.code });
      case 'sgline_status':
        return glan.status(transfer);
      case 'sgline_write':
        return await glan.upload(transfer, { text: a.text, file: a.file, pin: a.pin === true });
      case 'sgline_fetch':
        return await glan.fetchContent(transfer, { type: a.type, out: a.out });
      case 'sgline_unpair':
        return await glan.unpair(transfer);
      case 'starry_rebuild':
        return starry.rebuild(a);
      case 'starry_ways':
        return starry.ways(a);
      case 'starry_remember':
        return starry.remember(a);
      default:
        throw new ToolError('unknown-tool', '没有这个工具：' + String(name), '调用 tools/list 看可用工具');
    }
  } catch (e) {
    if (e instanceof ToolError) return { ok: false, error: e.toJSON() };
    return { ok: false, error: { code: 'internal', message: (e && e.message) || String(e) } };
  }
}

module.exports = { TOOLS, hasTool, callTool, transfer };
