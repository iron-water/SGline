'use strict';

// 面板的纯逻辑：把「刚读的文章 + 问到哪里」拼成给平板的续写文字，生成续写记录。
// 不碰 DOM、不碰 Obsidian，便于测试与 main.js 复用。

const fp = require('./fingerprint');

function quoteLines(excerpt, maxLines = 6) {
  const lines = String(excerpt == null ? '' : excerpt)
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter(Boolean)
    .slice(0, maxLines);
  return lines.map((line) => '> ' + line).join('\n');
}

function continueText(input = {}) {
  const title = String(input.title || input.articleTitle || '').trim() || '未命名文章';
  const excerpt = String(input.excerpt || '').trim();
  const question = String(input.question || '').trim();
  const parts = ['【接著寫】' + title];
  if (excerpt) parts.push(quoteLines(excerpt));
  if (question) parts.push('問題：' + question);
  return parts.join('\n');
}

function makeContinueItem(input = {}) {
  const title = String(input.title || '').trim();
  const excerpt = String(input.excerpt || '').trim();
  const question = String(input.question || '').trim();
  const path = typeof input.path === 'string' ? input.path.replace(/\\/g, '/') : '';
  return {
    id: input.id || 'c-' + Date.now().toString(36) + '-' + Math.random().toString(16).slice(2, 6),
    text: continueText({ title, excerpt, question }),
    title: title || '未命名文章',
    article: {
      path,
      title: title || '未命名文章',
      fingerprint: fp.fingerprint(excerpt),
    },
    question,
    at: Number.isFinite(input.at) ? input.at : Date.now(),
  };
}

// 面板问题记录同时是 Starry 原始记录：文章里划过或问过的段落，side 恒为 front。
function makeRawRecord(record) {
  return {
    id: record.id,
    kind: 'article',
    by: 'article',
    side: 'front',
    text: record.excerpt,
    file: record.path,
    fingerprint: record.fingerprint,
    question: record.question,
    at: record.at,
  };
}

module.exports = { quoteLines, continueText, makeContinueItem, makeRawRecord };
