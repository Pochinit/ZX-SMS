#!/usr/bin/env node
/*
 * Перекрёстная проверка JavaScript ↔ Java.
 *
 *   node test/js/cross.js <кадры-от-Java.tsv> <кадры-от-JS.tsv>
 *
 * Для каждого сообщения из файла Java (CodecTest --emit):
 *   1. JS расшифровывает кадры Java — результат должен совпасть с ожидаемым;
 *   2. JS кодирует то же самое сам — поток бит должен совпасть с потоком Java бит в бит;
 *   3. кадры JS пишутся во второй файл — их расшифрует Java (CodecTest --verify).
 * Код возврата 1 при любом расхождении.
 */
'use strict';

const fs = require('fs');
const path = require('path');

const ROOT = path.resolve(__dirname, '..', '..');
const ZX = require(path.join(ROOT, 'web', 'app', 'zxcodec.js'));
const asset = (name) => fs.readFileSync(path.join(ROOT, 'android', 'assets', name), 'utf8');

const [inFile, outFile] = process.argv.slice(2);
if (!inFile || !outFile) {
  console.error('использование: node test/js/cross.js <кадры-от-Java.tsv> <кадры-от-JS.tsv>');
  process.exit(2);
}

const codec = new ZX.Codec(asset('corpus.txt'), asset('formulas.txt'), asset('corpus_en.txt'), asset('dict_ru.txt'));
const unb64 = (s) => Buffer.from(s, 'base64').toString('utf8');
let passed = 0;
let failed = 0;

function check(ok, what) {
  if (ok) passed++; else failed++;
  console.log((ok ? '  ok    ' : '  FAIL  ') + what);
}

/** Отпечаток картинки или голоса — тот же алгоритм, что CodecTest.fingerprint (FNV-1a, 64 бит). */
function fingerprint(ct) {
  const P = 0x100000001b3n;
  const M = (1n << 64n) - 1n;
  let h = 0xcbf29ce484222325n;
  if (ct.type === ZX.TYPE_IMAGE || ct.type === ZX.TYPE_VECTOR) {
    for (const px of ct.picture.argb) h = ((h ^ BigInt(px >>> 0)) * P) & M;
    return (ct.type === ZX.TYPE_VECTOR ? 'vector:' : 'image:') + ct.picture.w + 'x' + ct.picture.h + ':' + h.toString(16);
  }
  for (const fr of ct.voice.frames) for (const x of fr) h = ((h ^ BigInt(x & 0xFF)) * P) & M;
  return 'voice:' + ct.voice.mode + ':' + ct.voice.frames.length + ':' + h.toString(16);
}

function result(type, ct) {
  if (type === 'beacon') return ct.platform + ':' + ct.text;
  if (type === 'image' || type === 'vector' || type === 'voice') return fingerprint(ct);
  if (type === 'read') return ct.mids.join(',');
  if (type === 'nack') return ct.mid + ':' + ct.total + ':' + ct.missing.map((b) => (b ? '1' : '0')).join('');
  return ct.text;
}

/** Полезная нагрузка всех кадров подряд (без заголовков и CRC) — строкой из 0 и 1. */
function payloadBits(frames) {
  const frs = frames.map(ZX.parseFrame).sort((a, b) => a.index - b.index);
  return Array.from(ZX.joinPayloads(frs.map((f) => f.payload)), (b) => (b ? '1' : '0')).join('');
}

/** Та же тестовая картинка, что CodecTest.testImage. */
function testImage() {
  const w = 160, h = 120, px = new Int32Array(w * h);
  for (let y = 0; y < h; y++) {
    for (let x = 0; x < w; x++) {
      let r = Math.floor(x * 255 / w), g = Math.floor(y * 255 / h), bl = 128;
      const dx = x - 100, dy = y - 60;
      if (dx * dx + dy * dy < 900) { r = 255; g = 220; bl = 0; }
      if (y > 90 && y < 100 && Math.floor(x / 6) % 2 === 0) r = g = bl = 0;
      px[y * w + x] = (0xFF000000 | (r << 16) | (g << 8) | bl) | 0;
    }
  }
  return px;
}

function encodeSame(type, expected, ct) {
  switch (type) {
    case 'text': return codec.encodeText(expected);
    case 'formula': return codec.encodeFormula(expected);
    case 'beacon': {
      const i = expected.indexOf(':');
      return codec.encodeBeacon(expected.slice(i + 1), +expected.slice(0, i));
    }
    case 'image': return codec.encodePicture(ZX.fitImage(testImage(), 160, 120, 2, true));
    case 'voice': return codec.encodeVoice(ct.voice);
    case 'english': return codec.encodeEnglish(expected);
    case 'dict': return codec.encodeDict(expected);
    case 'read': return codec.encodeRead(expected.split(',').map(Number));
    case 'nack': { const [m, t, mask] = expected.split(':'); return codec.encodeNack(+m, +t, [...mask].map((ch) => ch === '1')); }
    case 'vector': { // тот же рисунок, закодированный в JS (растеризатор и кодер фигур — бит в бит)
      const st = ZX.Vector.stream(ct.drawing);
      return ZX.pack(st.bits(), st.n);
    }
    default: throw new Error('неизвестный тип ' + type);
  }
}

console.log('\n== JavaScript расшифровывает кадры Java и кодирует то же самое');
const out = [];
const rows = fs.readFileSync(inFile, 'utf8').split('\n').filter(Boolean).map((l) => l.split('\t'));
for (const [type, exp64, framesStr] of rows) {
  const expected = unb64(exp64);
  const javaFrames = framesStr.split('|');
  const label = type + ' «' + expected.replace(/\n/g, '⏎').slice(0, 40) + '»';
  const ct = codec.decodeFrames(javaFrames);
  check(result(type, ct) === expected, 'расшифровка ' + label);

  const enc = encodeSame(type, expected, ct);
  check(payloadBits(enc.frames) === payloadBits(javaFrames), 'кодер JS = кодер Java бит в бит: ' + label);
  out.push([type, exp64, enc.frames.join('|')].join('\t'));
}

fs.mkdirSync(path.dirname(path.resolve(outFile)), { recursive: true });
fs.writeFileSync(outFile, out.join('\n') + '\n');
console.log('\nКадры для Java: ' + outFile + ' (' + out.length + ' сообщений)');
console.log(`\nИТОГО: ${passed} прошло, ${failed} с ошибкой`);
process.exit(failed === 0 ? 0 : 1);
