'use strict';

// SGline 桌面同步协议 v1 的常量与校验（tools/obsidian/PROTOCOL.md）。
// 纯函数、无 IO，供 server/store/fingerprint 与测试共用。

const crypto = require('node:crypto');

const VERSION = 1;
const PREFIX = '/sgline/v1';
const DEFAULT_PORT = 47823;
const LIMITS = { json: 1 << 20, artifact: 8 << 20, noteMd: 1 << 20, starry: 1 << 20 };
const MAX_PAGES = 999;

const NOTE_ID = /^[A-Za-z0-9][A-Za-z0-9_-]{0,127}$/;
const DEVICE = /^[a-z0-9_-]{1,16}$/;
const STARRY_NAME = /^(raw|ops)-[a-z0-9_-]{1,16}\.jsonl$/;
const SHA256 = /^[0-9a-f]{64}$/;

function sha256Hex(data) {
  return crypto.createHash('sha256').update(data).digest('hex');
}

function isNoteId(value) {
  return typeof value === 'string' && NOTE_ID.test(value);
}

function isDevice(value) {
  return typeof value === 'string' && DEVICE.test(value);
}

function isPageNumber(value) {
  return Number.isInteger(value) && value >= 1 && value <= MAX_PAGES;
}

function isKind(value) {
  return value === 'sgp' || value === 'png';
}

function isStarryName(value) {
  return typeof value === 'string' && STARRY_NAME.test(value);
}

function isSha256(value) {
  return typeof value === 'string' && SHA256.test(value.toLowerCase());
}

function pageFileName(number, kind) {
  return String(number).padStart(3, '0') + '.' + kind;
}

// 只允许私有网段、链路本地与环回（见 PROTOCOL.md §1「区网限制」）。
function isLanAddress(address) {
  if (typeof address !== 'string' || !address) return false;
  let addr = address;
  if (addr.startsWith('::ffff:')) addr = addr.slice(7);
  if (addr === '::1' || addr === '127.0.0.1') return true;
  const v4 = /^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/.exec(addr);
  if (v4) {
    const a = Number(v4[1]);
    const b = Number(v4[2]);
    if (a === 127) return true;
    if (a === 10) return true;
    if (a === 192 && b === 168) return true;
    if (a === 172 && b >= 16 && b <= 31) return true;
    return false;
  }
  const low = addr.toLowerCase();
  if (/^f[cd][0-9a-f]{2}:/.test(low)) return true; // fc00::/7
  if (/^fe[89ab][0-9a-f]:/.test(low)) return true; // fe80::/10
  return false;
}

function newPairCode() {
  return String(crypto.randomInt(0, 1000000)).padStart(6, '0');
}

function newToken() {
  return crypto.randomBytes(32).toString('hex');
}

// 文件名安全化：去掉路径分隔符、Windows 保留字符与控制符，按字符截断。
function sanitizeName(name, max = 48) {
  const cleaned = String(name == null ? '' : name)
    .normalize('NFKC')
    .replace(/[\\/:*?"<>|\u0000-\u001f\u007f]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
  const cut = Array.from(cleaned).slice(0, max).join('').trim();
  return cut;
}

function noteFolderName(title, id) {
  const safe = sanitizeName(title, 40);
  return (safe ? safe + ' ' : '') + '(' + id + ')';
}

function topicFileName(name, id) {
  const safe = sanitizeName(name, 48);
  return safe || String(id);
}

module.exports = {
  VERSION,
  PREFIX,
  DEFAULT_PORT,
  LIMITS,
  MAX_PAGES,
  sha256Hex,
  isNoteId,
  isDevice,
  isPageNumber,
  isKind,
  isStarryName,
  isSha256,
  pageFileName,
  isLanAddress,
  newPairCode,
  newToken,
  sanitizeName,
  noteFolderName,
  topicFileName,
};
