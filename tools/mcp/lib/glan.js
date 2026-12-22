'use strict';

/*
 * SGline 区网互传 v1 客户端。
 * 协议事实源：app/src/main/kotlin/sgline/app/transfer/PROTOCOL.md
 *
 *   POST   /api/pair                  {"code":"012345"}            → 200 {"token":"…","expiresIn":600}
 *   POST   /api/upload                Bearer，原始文件或 UTF-8 文字  → 204（X-SGline-Pin: true 钉成题目）
 *   GET    /api/download?type=…       Bearer，png|pdf|md|tex       → 200 原始导出内容
 *   DELETE /api/pair                  Bearer                      → 204（撤销配对及同次开启的配对码）
 *
 * 约束（照协议与任务书）：
 *   - 只用 node:http，无第三方依赖；
 *   - 只接受本机/局域网 HTTP 地址（无外发，拒绝公网主机与 https）；
 *   - 令牌只保存在本进程内存（协议要求），不落盘、不回显；
 *   - POST 显式带 Content-Length；单次一笔；遇 429 依 Retry-After 等候（≤5 秒自动重试一次）。
 */
const http = require('node:http');
const net = require('node:net');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const crypto = require('node:crypto');
const { ToolError } = require('./errors');

const PROTOCOL = {
  pair: '/api/pair',
  upload: '/api/upload',
  download: '/api/download',
  unpair: '/api/pair',
};

const LIMITS = {
  text: 256 * 1024,
  file: 16 * 1024 * 1024,
  download: 32 * 1024 * 1024,
  json: 64 * 1024,
};

const DOWNLOAD_TYPES = ['png', 'pdf', 'md', 'tex'];
const DOWNLOAD_MIME = {
  png: 'image/png',
  pdf: 'application/pdf',
  md: 'text/markdown',
  tex: 'application/x-tex',
};
const TEXT_CAP = 64 * 1024;
const DEFAULT_TIMEOUT_MS = 15000;
const RETRY_MAX_WAIT_S = 5;

// ---------- URL 守卫（无外发） ----------

function isLocalHostname(hostname) {
  let host = String(hostname || '').toLowerCase();
  if (host.startsWith('[') && host.endsWith(']')) host = host.slice(1, -1);
  if (!host) return false;
  if (host === 'localhost' || host.endsWith('.localhost')) return true;
  if (host.endsWith('.local')) return true; // mDNS：区网内
  const v = net.isIP(host);
  if (v === 4) {
    const p = host.split('.').map(Number);
    if (p[0] === 127) return true; // loopback
    if (p[0] === 10) return true; // 10/8
    if (p[0] === 172 && p[1] >= 16 && p[1] <= 31) return true; // 172.16/12
    if (p[0] === 192 && p[1] === 168) return true; // 192.168/16
    if (p[0] === 169 && p[1] === 254) return true; // link-local
    return false;
  }
  if (v === 6) {
    if (host === '::1') return true;
    if (/^fe[89ab][0-9a-f]:/i.test(host)) return true; // fe80::/10
    if (/^f[cd][0-9a-f]{2}:/i.test(host)) return true; // fc00::/7
    return false;
  }
  return false;
}

function normalizeBase(input) {
  const raw = typeof input === 'string' ? input.trim() : '';
  if (!raw) {
    throw new ToolError(
      'transfer-url',
      '需要平板显示的网址',
      '在平板打开「传到电脑」，把画面上的 http://… 地址传给 sgline_pair'
    );
  }
  let u;
  try {
    u = new URL(raw);
  } catch {
    throw new ToolError(
      'transfer-url',
      '网址无法解析：' + raw,
      '照抄平板画面上的完整地址，例如 http://192.168.1.20:8080/'
    );
  }
  if (u.protocol !== 'http:') {
    throw new ToolError(
      'transfer-url',
      '互传协议 v1 只用区网明文 HTTP，不接受 ' + u.protocol,
      '使用平板显示的 http:// 地址'
    );
  }
  if (u.username || u.password) {
    throw new ToolError('transfer-url', '网址不要带账号密码', '只传平板显示的地址');
  }
  if (!isLocalHostname(u.hostname)) {
    throw new ToolError(
      'transfer-not-lan',
      '拒绝外发：只允许本机/局域网地址，' + u.hostname + ' 不在区网范围',
      '用平板显示的 192.168.x.x、10.x.x.x、172.16–31.x.x、localhost 或 *.local 地址'
    );
  }
  const basePath = u.pathname.replace(/\/+$/, '');
  return { origin: u.origin, basePath, host: u.host, href: u.origin + basePath + '/' };
}

// ---------- HTTP ----------

function retryAfterOf(headers) {
  const raw = headers && headers['retry-after'];
  if (raw === undefined || raw === null) return undefined;
  const text = String(raw).trim();
  if (/^\d+$/.test(text)) return parseInt(text, 10);
  const at = Date.parse(text);
  if (Number.isFinite(at)) return Math.max(0, Math.ceil((at - Date.now()) / 1000));
  return undefined;
}

function httpError(status, bodyText, retryAfter) {
  // 平板的错误体是 {"error":"<key>"}，key 见 app/src/main/kotlin/sgline/app/transfer/TransferServer.kt
  let key = '';
  try {
    const j = JSON.parse(bodyText);
    if (j && typeof j.error === 'string') key = j.error;
  } catch {
    /* 非 JSON 错误体 */
  }
  const suffix = key ? '（平板：' + key + '）' : '';
  let code;
  let message;
  let hint;
  if (status === 401) {
    code = 'unauthorized';
    if (key === 'bad_code') {
      message = '配对码不对' + suffix;
      hint = '照抄平板「传到电脑」页面上的六位数字配对码，保留前导零，再 sgline_pair';
    } else if (key === 'pair_required') {
      message = '尚未配对或令牌无效' + suffix;
      hint = '先 sgline_pair；若已配对过，平板可能已关闭互传，请在平板重新开启后再配对';
    } else if (key === 'session_expired') {
      message = '本次互传已到期（最长 10 分钟）' + suffix;
      hint = '在平板重新打开「传到电脑」，用新网址与配对码再 sgline_pair';
    } else {
      message = '配对码或令牌无效/已过期' + suffix;
      hint = '在平板重新打开「传到电脑」，用新网址与配对码再调用 sgline_pair';
    }
  } else if (status === 409) {
    code = 'conflict';
    message = (key === 'pair_used' ? '本次开启已经配对过' : '本次已配对或已断开') + suffix;
    hint = '每次开启只配对一次；要重新配对请在平板关闭再重新开启互传，用新网址与配对码 sgline_pair';
  } else if (status === 429) {
    code = 'rate-limited';
    message = '请求被限流' + suffix;
    hint = '按 retryAfter 秒后再试；逐项传输，不要并发';
  } else if (status === 503) {
    code = 'busy';
    message = '平板正忙（另一笔传输进行中）' + suffix;
    hint = '稍后重试；单次只传一笔，不要并发';
  } else if (status === 403) {
    code = 'forbidden';
    message = '平板拒绝了请求来源' + suffix;
    hint = '用平板画面显示的 IP 地址与端口原样访问（Host 必须与地址一致）；不要用主机名或 localhost 访问局域网地址';
  } else if (status === 404) {
    code = 'not-found';
    message = (key || '目前没有可导出的内容') + suffix;
    hint = '确认平板上目前正面有可公开的保留内容（背面与临时回答不导出）';
  } else if (status === 413) {
    code = 'too-large';
    message = '内容超过平板接受的上限' + suffix;
    hint = '文字 ≤ 256 KiB；图片/PDF ≤ 16 MiB；导出 ≤ 32 MiB';
  } else if (status === 422) {
    code = 'invalid-content';
    message = '平板判定内容与类型不符或不是合法 UTF-8' + suffix;
    hint = '文字用 UTF-8；图片/PDF 用真正的 PNG/JPEG/WebP/GIF/PDF 文件';
  } else if (status === 400 || status === 415) {
    code = 'bad-request';
    message = (key || '请求被平板拒绝') + suffix;
    hint = '检查内容类型；文字用 text/plain，图片/PDF 用对应 Content-Type';
  } else {
    code = 'http-' + status;
    message = '平板返回 ' + status + suffix;
    hint = '确认平板互传仍开启、网址可达';
  }
  const extra = { status };
  if (retryAfter !== undefined) extra.retryAfter = retryAfter;
  return new ToolError(code, message, hint, extra);
}

function httpRequest(base, opts) {
  const { method, pathName, headers = {}, body = null, timeoutMs = DEFAULT_TIMEOUT_MS, maxBytes = LIMITS.download, expectContinue = false } = opts;
  return new Promise((resolve, reject) => {
    const url = base.origin + base.basePath + pathName;
    const reqHeaders = Object.assign({}, headers);
    if (body) reqHeaders['Content-Length'] = String(body.length);
    // 平板在读取正文之前先校验授权 / 忙碌 / 限流（TransferServer.beginTransfer）；
    // 用 Expect: 100-continue 时若平板直接回最终状态，就不必把 16 MiB 正文写完。
    const wantContinue = !!body && expectContinue;
    if (wantContinue) reqHeaders.Expect = '100-continue';
    let settled = false;
    const fail = (err) => {
      if (settled) return;
      settled = true;
      reject(err);
    };
    let req;
    try {
      req = http.request(
        url,
        { method, headers: reqHeaders, agent: false },
        (res) => {
          const chunks = [];
          let size = 0;
          res.on('data', (chunk) => {
            size += chunk.length;
            if (size > maxBytes) {
              res.destroy();
              fail(new ToolError('response-too-large', '平板回应超过 ' + maxBytes + ' 字节上限', '缩小内容或分次导出'));
              return;
            }
            chunks.push(chunk);
          });
          res.on('end', () => {
            if (wantContinue) {
              // 平板没等到 100 就直接回了最终状态：请求正文未发完，收掉即可
              try {
                req.destroy();
              } catch {
                /* 忽略 */
              }
            }
            if (settled) return;
            settled = true;
            resolve({ status: res.statusCode, headers: res.headers, body: Buffer.concat(chunks) });
          });
          res.on('error', (e) => {
            fail(new ToolError('network', '读取平板回应失败：' + (e && e.message ? e.message : e), '确认平板互传仍开启'));
          });
        }
      );
    } catch (e) {
      fail(new ToolError('network', '无法发起请求：' + (e && e.message ? e.message : e), '确认网址格式正确'));
      return;
    }
    req.setTimeout(timeoutMs, () => req.destroy(new Error('timeout')));
    req.on('error', (e) => {
      if (e instanceof ToolError) {
        fail(e);
        return;
      }
      const code = e && e.code ? e.code : '';
      let hint = '确认平板互传仍开启、网址与端口正确、在同一区网（模拟器用 adb forward）';
      if (code === 'ECONNREFUSED') hint = '连接被拒：平板互传可能已关闭，或 adb forward 未建立';
      else if (code === 'ETIMEDOUT' || /timeout/i.test((e && e.message) || '')) hint = '超时：确认平板与电脑在同一区网，且互传仍开启';
      fail(new ToolError('network', '连不上平板：' + ((e && e.message) || code), hint));
    });
    if (wantContinue) {
      req.on('continue', () => req.end(body));
      req.flushHeaders();
    } else {
      if (body) req.write(body);
      req.end();
    }
  });
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

// ---------- 会话（只在内存） ----------

class Transfer {
  constructor() {
    this.url = '';
    this.base = null;
    this.token = '';
    this.pairedAt = 0;
    this.expiresAt = 0;
    this.lastUpload = null;
    this.lastDownload = null;
  }

  get paired() {
    return !!(this.token && this.base && Date.now() < this.expiresAt);
  }

  get expiresIn() {
    return this.paired ? Math.max(0, Math.ceil((this.expiresAt - Date.now()) / 1000)) : 0;
  }

  require() {
    if (!this.base || !this.token) {
      throw new ToolError(
        'not-paired',
        '尚未配对平板互传',
        '先调用 sgline_pair(url, code)：平板打开「传到电脑」，传它显示的网址与六位数字配对码'
      );
    }
    if (Date.now() >= this.expiresAt) {
      this.clear();
      throw new ToolError(
        'token-expired',
        '配对令牌已过期（协议上限 10 分钟）',
        '在平板重新打开「传到电脑」，用新网址与配对码再 sgline_pair'
      );
    }
    return this;
  }

  clear() {
    this.url = '';
    this.base = null;
    this.token = '';
    this.pairedAt = 0;
    this.expiresAt = 0;
  }
}

// ---------- 工具动作 ----------

async function pair(transfer, args) {
  const base = normalizeBase(args.url);
  const codeStr = args.code === undefined || args.code === null ? '' : String(args.code).trim();
  if (!/^\d{6}$/.test(codeStr)) {
    throw new ToolError(
      'pair-code',
      '配对码必须是六位数字（保留前导零）',
      '照抄平板「传到电脑」页面上的六位数字配对码，例如 "012345"'
    );
  }
  const body = Buffer.from(JSON.stringify({ code: codeStr }), 'utf8');
  const res = await httpRequest(base, {
    method: 'POST',
    pathName: PROTOCOL.pair,
    headers: { 'Content-Type': 'application/json; charset=utf-8', Accept: 'application/json' },
    body,
    maxBytes: LIMITS.json,
  });
  if (res.status !== 200) {
    throw httpError(res.status, res.body.toString('utf8'), retryAfterOf(res.headers));
  }
  let data;
  try {
    data = JSON.parse(res.body.toString('utf8'));
  } catch {
    throw new ToolError('pair-response', '平板配对回应不是 JSON', '确认连到的是 SGline 互传服务（GET / 是配对网页）');
  }
  if (!data || typeof data.token !== 'string' || !data.token) {
    throw new ToolError('pair-response', '平板配对回应缺少 token', '确认平板与电脑版本一致（互传协议 v1）');
  }
  const expiresIn = Number(data.expiresIn);
  if (!Number.isFinite(expiresIn) || expiresIn <= 0) {
    throw new ToolError('pair-response', '平板配对回应缺少有效的 expiresIn', '确认平板与电脑版本一致（互传协议 v1）');
  }
  transfer.url = base.href;
  transfer.base = base;
  transfer.token = data.token;
  transfer.pairedAt = Date.now();
  transfer.expiresAt = transfer.pairedAt + Math.floor(expiresIn) * 1000;
  return {
    ok: true,
    facts: {
      url: base.href,
      expiresIn: Math.floor(expiresIn),
      expiresAt: new Date(transfer.expiresAt).toISOString(),
    },
    limitations: [
      '令牌只保存在本进程内存（协议要求），不落盘、不回显；进程退出或到期即失效',
      '每次开启只配对一次；平板关闭互传或断开后需在平板重新开启并配对',
    ],
  };
}

const MAGIC = [
  {
    mime: 'image/png',
    ext: 'png',
    test: (b) => b.length >= 8 && b[0] === 0x89 && b[1] === 0x50 && b[2] === 0x4e && b[3] === 0x47 &&
      b[4] === 0x0d && b[5] === 0x0a && b[6] === 0x1a && b[7] === 0x0a,
  },
  {
    mime: 'image/jpeg',
    ext: 'jpg',
    test: (b) => b.length >= 3 && b[0] === 0xff && b[1] === 0xd8 && b[2] === 0xff,
  },
  {
    mime: 'image/gif',
    ext: 'gif',
    test: (b) => b.length >= 6 && (b.subarray(0, 6).toString('latin1') === 'GIF87a' || b.subarray(0, 6).toString('latin1') === 'GIF89a'),
  },
  {
    mime: 'image/webp',
    ext: 'webp',
    test: (b) => b.length >= 12 && b.subarray(0, 4).toString('latin1') === 'RIFF' && b.subarray(8, 12).toString('latin1') === 'WEBP',
  },
  {
    mime: 'application/pdf',
    ext: 'pdf',
    test: (b) => b.length >= 5 && b.subarray(0, 5).toString('latin1') === '%PDF-',
  },
];

const EXT_MIME = {
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.jpeg': 'image/jpeg',
  '.webp': 'image/webp',
  '.gif': 'image/gif',
  '.pdf': 'application/pdf',
};

function detectMime(bytes, filename) {
  const byMagic = MAGIC.find((m) => m.test(bytes)) || null;
  const byExt = EXT_MIME[path.extname(filename).toLowerCase()] || null;
  if (!byMagic) {
    throw new ToolError(
      'upload-type',
      '不支持或无法识别的文件内容：' + path.basename(filename),
      '只支持 PNG / JPEG / WebP / GIF / PDF；纯文字请用 text 参数'
    );
  }
  if (byExt && byExt !== byMagic.mime) {
    throw new ToolError(
      'upload-type',
      '文件内容（' + byMagic.mime + '）与扩展名（' + byExt + '）不符：' + path.basename(filename),
      '改对扩展名或换成真正的那类文件'
    );
  }
  return byMagic.mime;
}

function prepareUpload(args) {
  const hasText = args.text !== undefined && args.text !== null;
  const hasFile = args.file !== undefined && args.file !== null && String(args.file).trim() !== '';
  if (hasText === hasFile) {
    throw new ToolError('upload-input', 'text 与 file 必须二选一', '发送文字用 text；发送图片/PDF 用 file（本地路径）');
  }
  if (hasText) {
    if (typeof args.text !== 'string') {
      throw new ToolError('upload-input', 'text 必须是字符串', '传 UTF-8 文字');
    }
    const bytes = Buffer.from(args.text, 'utf8');
    if (bytes.length === 0) {
      throw new ToolError('upload-empty', '文字不能为空', '传非空文字，或改用 file');
    }
    if (bytes.length > LIMITS.text) {
      throw new ToolError('upload-too-large', '文字 ' + bytes.length + ' 字节，超过 256 KiB 上限', '拆成多次发送');
    }
    return { bytes, mime: 'text/plain; charset=utf-8', kind: 'text', name: null };
  }
  const filePath = path.resolve(String(args.file).trim());
  let st;
  try {
    st = fs.statSync(filePath);
  } catch {
    throw new ToolError('upload-file', '读不到文件：' + args.file, '确认路径存在且可读');
  }
  if (!st.isFile()) {
    throw new ToolError('upload-file', '不是文件：' + args.file, '传 PNG/JPEG/WebP/GIF/PDF 文件路径');
  }
  if (st.size === 0) {
    throw new ToolError('upload-empty', '文件是空的：' + path.basename(filePath), '换一个有内容的文件');
  }
  if (st.size > LIMITS.file) {
    throw new ToolError('upload-too-large', '文件 ' + st.size + ' 字节，超过 16 MiB 上限', '压缩或拆分后再传');
  }
  const bytes = fs.readFileSync(filePath);
  const mime = detectMime(bytes, filePath);
  return { bytes, mime, kind: 'file', name: path.basename(filePath) };
}

async function upload(transfer, args) {
  const prepared = prepareUpload(args);
  transfer.require();
  const pin = args.pin === true;
  const headers = {
    Authorization: 'Bearer ' + transfer.token,
    'Content-Type': prepared.mime,
  };
  if (pin) headers['X-SGline-Pin'] = 'true';

  for (let attempt = 0; attempt < 2; attempt++) {
    const res = await httpRequest(transfer.base, {
      method: 'POST',
      pathName: PROTOCOL.upload,
      headers,
      body: prepared.bytes,
      maxBytes: LIMITS.json,
      expectContinue: true,
    });
    if (res.status === 204) {
      transfer.lastUpload = {
        at: new Date().toISOString(),
        kind: prepared.kind,
        mime: prepared.mime,
        bytes: prepared.bytes.length,
        pin,
        name: prepared.name,
      };
      return {
        ok: true,
        facts: {
          sent: prepared.kind,
          bytes: prepared.bytes.length,
          mime: prepared.mime,
          pin,
          name: prepared.name,
          url: transfer.url,
        },
        limitations: [
          '平板把内容落到「目前正面」或钉成题目（pin）；背面永不涉及',
          '单次只传一笔；遇 429 / 503 依 Retry-After 等候（≤5 秒自动重试一次）',
        ],
      };
    }
    const err = httpError(res.status, res.body.toString('utf8'), retryAfterOf(res.headers));
    if ((res.status === 429 || res.status === 503) && attempt === 0 && err.retryAfter !== undefined && err.retryAfter <= RETRY_MAX_WAIT_S) {
      await sleep(err.retryAfter * 1000);
      continue;
    }
    throw err;
  }
  throw new ToolError('rate-limited', '请求被限流', '稍后再试');
}

function filenameOf(disposition, type) {
  const ext = type;
  let name = '';
  if (disposition) {
    const h = String(disposition);
    const star = /filename\*\s*=\s*(?:UTF-8|utf-8)''([^;]+)/.exec(h);
    if (star) {
      try {
        name = decodeURIComponent(star[1].trim());
      } catch {
        name = '';
      }
    }
    if (!name) {
      const quoted = /filename\s*=\s*"([^"]*)"/.exec(h);
      const bare = /filename\s*=\s*([^;]+)/.exec(h);
      name = quoted ? quoted[1] : bare ? bare[1] : '';
    }
  }
  name = String(name || '').split(/[\\/]/).pop();
  name = name.replace(/[\u0000-\u001f<>:"|?*]/g, '_').trim();
  if (!name) name = 'sgline-' + type + '.' + ext;
  if (!/\.[a-z0-9]+$/i.test(name)) name = name + '.' + ext;
  return name;
}

async function download(transfer, args) {
  transfer.require();
  const type = String(args.type === undefined || args.type === null ? '' : args.type).trim().toLowerCase();
  if (!DOWNLOAD_TYPES.includes(type)) {
    throw new ToolError(
      'download-type',
      'type 必须是 png / pdf / md / tex 之一',
      '例如 type:"md" 取 Markdown，type:"png" 取正面图片'
    );
  }
  const res = await httpRequest(transfer.base, {
    method: 'GET',
    pathName: PROTOCOL.download + '?type=' + encodeURIComponent(type),
    headers: { Authorization: 'Bearer ' + transfer.token },
    maxBytes: LIMITS.download,
  });
  if (res.status !== 200) {
    throw httpError(res.status, res.body.toString('utf8'), retryAfterOf(res.headers));
  }
  const contentType = String(res.headers['content-type'] || '').split(';')[0].trim().toLowerCase();
  const expected = DOWNLOAD_MIME[type];
  if (contentType && contentType !== expected) {
    throw new ToolError(
      'download-mismatch',
      '回应类型 ' + contentType + ' 与请求的 ' + type + '（' + expected + '）不符',
      '确认平板互传版本与协议 v1 一致'
    );
  }
  const filename = filenameOf(res.headers['content-disposition'], type);
  return { type, bytes: res.body, contentType: contentType || expected, filename };
}

function uniquePath(file) {
  if (!fs.existsSync(file)) return file;
  const ext = path.extname(file);
  const stem = file.slice(0, file.length - ext.length);
  for (let i = 2; i < 1000; i++) {
    const candidate = stem + '-' + i + ext;
    if (!fs.existsSync(candidate)) return candidate;
  }
  return stem + '-' + Date.now() + ext;
}

function resolveOut(out, filename) {
  if (out !== undefined && out !== null && String(out).trim()) {
    const p = path.resolve(String(out).trim());
    let st = null;
    try {
      st = fs.statSync(p);
    } catch {
      st = null;
    }
    if (st && st.isDirectory()) {
      return uniquePath(path.join(p, filename));
    }
    fs.mkdirSync(path.dirname(p), { recursive: true });
    return p;
  }
  const envDir = process.env.SGLINE_MCP_OUT;
  const dir = envDir && envDir.trim() ? path.resolve(envDir.trim()) : path.join(os.tmpdir(), 'sgline-mcp');
  fs.mkdirSync(dir, { recursive: true });
  return uniquePath(path.join(dir, filename));
}

async function fetchContent(transfer, args) {
  const got = await download(transfer, args);
  let file;
  try {
    file = resolveOut(args.out, got.filename);
    fs.writeFileSync(file, got.bytes);
  } catch (e) {
    throw new ToolError(
      'download-save',
      '导出内容已取回但写盘失败：' + (e && e.message ? e.message : e),
      '换一个可写的 out 路径（文件或目录），或设置环境变量 SGLINE_MCP_OUT'
    );
  }
  transfer.lastDownload = {
    at: new Date().toISOString(),
    type: got.type,
    bytes: got.bytes.length,
    name: path.basename(file),
  };
  const facts = {
    type: got.type,
    file,
    bytes: got.bytes.length,
    sha256: crypto.createHash('sha256').update(got.bytes).digest('hex'),
    contentType: got.contentType,
  };
  if (got.type === 'md' || got.type === 'tex') {
    const text = got.bytes.toString('utf8');
    facts.chars = text.length;
    if (text.length > TEXT_CAP) {
      facts.text = text.slice(0, TEXT_CAP);
      facts.truncated = true;
    } else {
      facts.text = text;
    }
  }
  const limitations = ['只含平板可公开的正面保留内容；背面与临时回答不会导出（由平板保证）'];
  if (facts.truncated) limitations.push('文字超过 ' + TEXT_CAP + ' 字符已截断；完整内容在 file');
  return { ok: true, facts, limitations };
}

function status(transfer) {
  if (transfer.token && !transfer.paired) transfer.clear();
  const paired = transfer.paired;
  const facts = {
    paired,
    url: paired ? transfer.url : null,
    expiresIn: paired ? transfer.expiresIn : 0,
    expiresAt: paired ? new Date(transfer.expiresAt).toISOString() : null,
    lastUpload: transfer.lastUpload,
    lastDownload: transfer.lastDownload,
  };
  const limitations = ['状态只来自本进程内存；平板可能已提前关闭互传（下一个请求会返回 401/409）'];
  const out = { ok: true, facts, limitations };
  if (!paired) out.hint = '尚未配对：调用 sgline_pair(url, code)';
  return out;
}

async function unpair(transfer) {
  if (!transfer.token || !transfer.base) {
    transfer.clear();
    return {
      ok: true,
      facts: { paired: false, revoked: false },
      limitations: ['本来就没有配对'],
    };
  }
  const base = transfer.base;
  const token = transfer.token;
  let res = null;
  let failure = null;
  try {
    res = await httpRequest(base, {
      method: 'DELETE',
      pathName: PROTOCOL.unpair,
      headers: { Authorization: 'Bearer ' + token },
      maxBytes: LIMITS.json,
    });
    if (res.status !== 204 && res.status !== 401 && res.status !== 409) {
      failure = httpError(res.status, res.body.toString('utf8'), retryAfterOf(res.headers));
    }
  } catch (e) {
    failure = e;
  } finally {
    transfer.clear();
  }
  if (failure) {
    if (failure instanceof ToolError && failure.code === 'network') {
      return {
        ok: true,
        facts: { paired: false, revoked: false, remote: 'unreachable' },
        limitations: ['连不上平板：只清了本进程令牌，平板端配对会自行到期（最长 10 分钟）'],
      };
    }
    throw failure;
  }
  return {
    ok: true,
    facts: { paired: false, revoked: res.status === 204, status: res.status },
    limitations: ['平板端配对码同时失效；要继续使用需在平板重新开启互传并 sgline_pair'],
  };
}

module.exports = {
  Transfer,
  pair,
  upload,
  download,
  fetchContent,
  status,
  unpair,
  // 供测试与排查
  normalizeBase,
  isLocalHostname,
  detectMime,
  filenameOf,
  PROTOCOL,
  LIMITS,
  DOWNLOAD_TYPES,
};
