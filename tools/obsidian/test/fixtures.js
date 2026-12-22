'use strict';

// 测试夹具：按 store/FORMAT.md 写真实的 SGP v1 页文件与 1×1 PNG，模拟平板公开副本。

const zlib = require('node:zlib');

const CRC_TABLE = (() => {
  const table = new Uint32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    table[n] = c >>> 0;
  }
  return table;
})();

function crc32(buf) {
  let c = 0xffffffff;
  for (let i = 0; i < buf.length; i++) c = CRC_TABLE[(c ^ buf[i]) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}

function varuint(value) {
  let v = value >>> 0;
  const out = [];
  do {
    let b = v & 0x7f;
    v >>>= 7;
    if (v) b |= 0x80;
    out.push(b);
  } while (v);
  return Buffer.from(out);
}

function u32(value) {
  const b = Buffer.alloc(4);
  b.writeUInt32LE(value >>> 0);
  return b;
}

function i64(value) {
  const b = Buffer.alloc(8);
  b.writeBigInt64LE(BigInt(Math.trunc(value)));
  return b;
}

function f32(value) {
  const b = Buffer.alloc(4);
  b.writeFloatLE(value);
  return b;
}

function f32bits(value) {
  const b = Buffer.alloc(4);
  b.writeFloatLE(value);
  return b.readUInt32LE(0);
}

function str(value) {
  const bytes = Buffer.from(String(value), 'utf8');
  return Buffer.concat([varuint(bytes.length), bytes]);
}

function encodePoints(points) {
  const chunks = [];
  let prev = [0, 0, 0, 0];
  let prevMs = 0;
  for (const p of points) {
    const values = [f32bits(p.x), f32bits(p.y), f32bits(p.pressure), f32bits(p.tilt)];
    for (let i = 0; i < 4; i++) {
      chunks.push(varuint((values[i] ^ prev[i]) >>> 0));
      prev[i] = values[i];
    }
    const delta = (p.ms - prevMs) | 0;
    const zigzag = (((delta << 1) ^ (delta >> 31)) >>> 0);
    chunks.push(varuint(zigzag));
    prevMs = p.ms;
  }
  return Buffer.concat(chunks);
}

function strokeItem(item) {
  const points = item.points.map((p, i) => ({
    x: p.x,
    y: p.y,
    pressure: p.pressure === undefined ? 0.5 : p.pressure,
    tilt: p.tilt === undefined ? 0 : p.tilt,
    ms: p.ms === undefined ? i * 16 : p.ms,
  }));
  return Buffer.concat([
    Buffer.from([1]), // tag: stroke
    str(item.id),
    Buffer.from([item.author === undefined ? 0 : item.author]),
    Buffer.from([item.side === undefined ? 0 : item.side]),
    str(item.qa || ''),
    Buffer.from([item.kept === false ? 0 : 1]),
    i64(item.started || 1700000000000),
    Buffer.from([item.tool === undefined ? 0 : item.tool]),
    u32(item.color === undefined ? 0xff17191c : item.color),
    f32(item.width === undefined ? 2.5 : item.width),
    str(item.line),
    varuint(points.length),
    encodePoints(points),
  ]);
}

function objectItem(item) {
  return Buffer.concat([
    Buffer.from([2]), // tag: object
    str(item.id),
    Buffer.from([item.author === undefined ? 0 : item.author]),
    Buffer.from([item.side === undefined ? 0 : item.side]),
    str(item.qa || ''),
    Buffer.from([item.kept === false ? 0 : 1]),
    str(item.kind || 'text'),
    f32(item.left),
    f32(item.top),
    f32(item.right),
    f32(item.bottom),
    str(item.body || ''),
    Buffer.from([item.seam === undefined || item.seam === null ? 0 : 1]),
    ...(item.seam === undefined || item.seam === null ? [] : [f32(item.seam)]),
    Buffer.from([item.folded ? 1 : 0]),
    str(item.source || ''),
  ]);
}

function encodeEdit(edit) {
  const put = edit.put || [];
  const remove = edit.remove || [];
  const chunks = [
    str(edit.action || 'edit'),
    i64(edit.time || 0),
    varuint(put.length),
    ...put.map((item) => (item.tag === 2 ? objectItem(item) : strokeItem(item))),
    varuint(remove.length),
    ...remove.map((id) => str(id)),
    Buffer.from([edit.answer ? 1 : 0]),
  ];
  return Buffer.concat(chunks);
}

const SGP_MAGIC = Buffer.from([0x53, 0x47, 0x50, 0x31, 0x0d, 0x0a, 0x1a, 0x0a]);

function sgpFrame(edit) {
  const payload = encodeEdit(edit);
  return Buffer.concat([u32(payload.length), u32((payload.length ^ 0xffffffff) >>> 0), payload, u32(crc32(payload))]);
}

// 每页一份合法的 SGP v1：两笔正面用户笔迹 + 一个文字对象（不同页不同坐标/内容）。
function makeSgpPage(pageNumber) {
  const baseX = 40 + pageNumber * 3;
  const baseY = 80 + pageNumber * 5;
  const edit = {
    action: 'edit',
    time: 1700000000000 + pageNumber * 1000,
    put: [
      {
        tag: 1,
        id: 's' + pageNumber + 'a',
        author: 0,
        side: 0,
        qa: '',
        kept: true,
        started: 1700000000000 + pageNumber * 1000,
        tool: 0,
        color: 0xff17191c,
        width: 2.5,
        line: 'L' + pageNumber + 'a',
        points: [
          { x: baseX, y: baseY, pressure: 0.4, tilt: 0.1, ms: 0 },
          { x: baseX + 12.5, y: baseY + 3.25, pressure: 0.55, tilt: 0.1, ms: 16 },
          { x: baseX + 25, y: baseY + 2, pressure: 0.5, tilt: 0.1, ms: 32 },
        ],
      },
      {
        tag: 1,
        id: 's' + pageNumber + 'b',
        author: 0,
        side: 0,
        qa: '',
        kept: true,
        started: 1700000001000 + pageNumber * 1000,
        tool: 0,
        color: 0xff17191c,
        width: 2.5,
        line: 'L' + pageNumber + 'b',
        points: [
          { x: baseX + 4, y: baseY + 40, pressure: 0.5, tilt: 0, ms: 0 },
          { x: baseX + 30, y: baseY + 44, pressure: 0.5, tilt: 0, ms: 20 },
        ],
      },
      {
        tag: 2,
        id: 'o' + pageNumber,
        author: 0,
        side: 0,
        qa: '',
        kept: true,
        kind: 'text',
        left: 40,
        top: 30 + pageNumber,
        right: 420,
        bottom: 60 + pageNumber,
        body: '第 ' + pageNumber + ' 页',
        seam: null,
        folded: false,
        source: '',
      },
    ],
    remove: [],
  };
  return Buffer.concat([SGP_MAGIC, sgpFrame(edit)]);
}

function makePng(r, g, b) {
  const chunk = (type, data) => {
    const len = Buffer.alloc(4);
    len.writeUInt32BE(data.length, 0);
    const typeBuf = Buffer.from(type, 'ascii');
    const crc = Buffer.alloc(4);
    crc.writeUInt32BE(crc32(Buffer.concat([typeBuf, data])), 0);
    return Buffer.concat([len, typeBuf, data, crc]);
  };
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(1, 0);
  ihdr.writeUInt32BE(1, 4);
  ihdr[8] = 8; // bit depth
  ihdr[9] = 2; // color type: RGB
  const raw = Buffer.from([0, r & 0xff, g & 0xff, b & 0xff]);
  return Buffer.concat([
    Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]),
    chunk('IHDR', ihdr),
    chunk('IDAT', zlib.deflateSync(raw)),
    chunk('IEND', Buffer.alloc(0)),
  ]);
}

// 模拟一本 10 页的公开笔记（G-sync 侧 PublicNote：note.md + 每页 sgp/png）。
function makeNote(id, title, pageCount) {
  const pages = {};
  for (let n = 1; n <= pageCount; n++) {
    pages[n] = {
      sgp: makeSgpPage(n),
      png: makePng(200 + n * 3, 200 + n * 2, 200 + n),
    };
  }
  const lines = ['# ' + title, ''];
  for (let n = 1; n <= pageCount; n++) {
    lines.push('## 第 ' + n + ' 页');
    lines.push('');
    lines.push('> 手写笔迹见本页原稿。');
    lines.push('');
    lines.push('第 ' + n + ' 页');
    lines.push('');
  }
  return {
    id,
    title,
    pages: pageCount,
    updated: 1734825600000,
    trash: false,
    noteMd: lines.join('\n'),
    files: pages,
  };
}

module.exports = { crc32, varuint, makeSgpPage, makePng, makeNote, encodeEdit, SGP_MAGIC };
