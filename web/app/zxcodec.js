/*
 * ZX-SMS протокол v3 (читает и v2) — JavaScript-версия, бит-в-бит совместима с
 * ZxCodec.java / ZxModel.java / ZxImage.java / ZxWave.java / ZxVoice.java.
 * Работает в браузере (window.ZX) и в Node (module.exports).
 * Приложение создал GeX, г. Севастополь, 2026.
 */
(function (root) {
  'use strict';

  var VERSION = 3, PREFIX = 'ZX';
  var DIGITS = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789!#%()*+,-./:;=?';
  var RADIX = 77, FRAME_CHARS = 158, FRAME_BITS = 990, HDR_BITS = 25, CRC_BITS = 8;
  var PAYLOAD_BITS = FRAME_BITS - HDR_BITS - CRC_BITS; // 957
  var V2_HDR = 23, V2_PAYLOAD = FRAME_BITS - V2_HDR - CRC_BITS; // 959
  var MAX_PARTS = 32, TYPE_BITS = 3;
  var TYPE_TEXT = 0, TYPE_IMAGE = 1, TYPE_FORMULA = 2, TYPE_VOICE = 3, TYPE_BEACON = 4;
  var PLATFORM_ANDROID = 0, PLATFORM_IPHONE = 1, PLATFORM_WEB = 2;

  var GSM_BASIC = '@£$¥èéùìòÇ\nØø\rÅåΔ_ΦΓΛΩΠΨΣΘΞÆæßÉ !"#¤%&\'()*+,-./0123456789:;<=>?' +
    '¡ABCDEFGHIJKLMNOPQRSTUVWXYZÄÖÑÜ§¿abcdefghijklmnopqrstuvwxyzäöñüà';
  var GSM_EXT = '^{}\\[~]|€\f';

  var EOF = 0, ESC = 1;
  var CHARS = ' \nабвгдеёжзийклмнопрстуфхцчшщъыьэюя' +
    'АБВГДЕЁЖЗИЙКЛМНОПРСТУФХЦЧШЩЪЫЬЭЮЯ' +
    'abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ' +
    '0123456789' +
    '.,!?-:;()"\'«»—–/+=%@#*&_…№<>[]{}~^$€₽|\\';

  var TOP = 0xFFFFFFFF, HALF = 0x80000000, Q1 = 0x40000000, Q3 = 0xC0000000;
  var TOT = 1 << 20;
  var P31 = 2147483648; // 2^31

  /** Точное целочисленное деление неотрицательных чисел < 2^53. */
  function idiv(a, b) {
    var q = Math.floor(a / b);
    if (q * b > a) q--;
    else if ((q + 1) * b <= a) q++;
    return q;
  }

  // ---------------- биты и арифметический кодер ----------------
  function BitOut() { this.b = new Uint8Array(1024); this.n = 0; }
  BitOut.prototype.put = function (v) {
    if (this.n === this.b.length) { var nb = new Uint8Array(this.n * 2); nb.set(this.b); this.b = nb; }
    this.b[this.n++] = v ? 1 : 0;
  };
  BitOut.prototype.bits = function () { return this.b.subarray(0, this.n); };

  function Enc() { this.low = 0; this.high = TOP; this.pending = 0; this.out = new BitOut(); }
  Enc.prototype.emit = function (bit) {
    this.out.put(bit);
    for (; this.pending > 0; this.pending--) this.out.put(!bit);
  };
  Enc.prototype.encode = function (lo, hi, tot) {
    var range = this.high - this.low + 1;
    this.high = this.low + idiv(range * hi, tot) - 1;
    this.low = this.low + idiv(range * lo, tot);
    for (;;) {
      if (this.high < HALF) this.emit(false);
      else if (this.low >= HALF) { this.emit(true); this.low -= HALF; this.high -= HALF; }
      else if (this.low >= Q1 && this.high < Q3) { this.pending++; this.low -= Q1; this.high -= Q1; }
      else break;
      this.low = this.low * 2;
      this.high = this.high * 2 + 1;
    }
  };
  Enc.prototype.bits = function (v, n) {
    for (var i = n - 1; i >= 0; i--) { var b = Math.floor(v / Math.pow(2, i)) & 1; this.encode(b, b + 1, 2); }
  };
  Enc.prototype.finish = function () { this.pending++; this.emit(this.low >= Q1); };
  Enc.prototype.size = function () { return this.out.n + this.pending + 2; };

  function Dec(bits, n) {
    this.low = 0; this.high = TOP; this.value = 0; this.inb = bits; this.n = n; this.pos = 0;
    for (var i = 0; i < 32; i++) this.value = this.value * 2 + this.next();
  }
  Dec.prototype.next = function () { var v = (this.pos < this.n && this.inb[this.pos]) ? 1 : 0; this.pos++; return v; };
  Dec.prototype.target = function (tot) {
    var range = this.high - this.low + 1;
    return idiv((this.value - this.low + 1) * tot - 1, range);
  };
  Dec.prototype.consume = function (lo, hi, tot) {
    var range = this.high - this.low + 1;
    this.high = this.low + idiv(range * hi, tot) - 1;
    this.low = this.low + idiv(range * lo, tot);
    for (;;) {
      if (this.high < HALF) { /* ничего */ }
      else if (this.low >= HALF) { this.low -= HALF; this.high -= HALF; this.value -= HALF; }
      else if (this.low >= Q1 && this.high < Q3) { this.low -= Q1; this.high -= Q1; this.value -= Q1; }
      else break;
      this.low = this.low * 2;
      this.high = this.high * 2 + 1;
      this.value = this.value * 2 + this.next();
    }
  };
  Dec.prototype.bits = function (nb) {
    var v = 0;
    for (var i = 0; i < nb; i++) { var b = this.target(2); this.consume(b, b + 1, 2); v = v * 2 + b; }
    return v;
  };
  Dec.prototype.overrun = function () { return this.pos > this.n + 64; };

  // ---------------- модель текста (order-3 PPM) ----------------
  function TextModel(corpus, maxOrder, adaptWeight) {
    this.maxOrder = maxOrder === undefined ? 3 : maxOrder;
    this.adaptWeight = adaptWeight === undefined ? 2 : adaptWeight;
    this.A = 2 + CHARS.length;
    this.sym = {};
    this.chr = [];
    for (var i = 0; i < CHARS.length; i++) { this.sym[CHARS.charCodeAt(i)] = i + 2; this.chr[i + 2] = CHARS.charAt(i); }
    this.NL = this.sym[10];
    this.ctx = []; this.stat = [];
    for (var k = 0; k <= this.maxOrder; k++) { this.ctx.push(new Map()); this.stat.push(new Map()); }
    this.train(corpus);
  }
  TextModel.prototype.symOf = function (code) { var v = this.sym[code]; return v === undefined ? ESC : v; };
  TextModel.prototype.key = function (h, k) { var key = k; for (var i = 0; i < k; i++) key = key * 1000 + h[i]; return key; };
  TextModel.prototype.push = function (h, s) { for (var i = h.length - 1; i > 0; i--) h[i] = h[i - 1]; if (h.length > 0) h[0] = s; };
  TextModel.prototype.isBlank = function (line) {
    for (var i = 0; i < line.length; i++) if (line.charCodeAt(i) > 32) return false;
    return true;
  };
  TextModel.prototype.train = function (corpus) {
    var lines = corpus.split('\r').join('').split('\n');
    var h = new Array(this.maxOrder);
    for (var li = 0; li < lines.length; li++) {
      var line = lines[li];
      if (this.isBlank(line) || line.indexOf('##') === 0) continue;
      var text = line.split('\\n').join('\n');
      for (var j = 0; j < h.length; j++) h[j] = this.NL;
      for (var i = 0; i <= text.length; i++) {
        var s = i === text.length ? EOF : this.symOf(text.charCodeAt(i));
        this.count(h, s, 1);
        this.push(h, s);
      }
    }
  };
  TextModel.prototype.count = function (h, s, w) {
    for (var k = 0; k <= this.maxOrder; k++) {
      var kk = this.key(h, k);
      var a = this.ctx[k].get(kk), st = this.stat[k].get(kk);
      if (a === undefined) {
        if (w < 0) continue;
        a = new Int32Array(this.A); st = new Int32Array(2);
        this.ctx[k].set(kk, a); this.stat[k].set(kk, st);
      }
      var before = a[s];
      a[s] += w; st[0] += w;
      if (before === 0 && a[s] > 0) st[1]++;
      if (before > 0 && a[s] === 0) st[1]--;
    }
  };
  TextModel.prototype.freqs = function (h) {
    var A = this.A, f = new Float64Array(A), i;
    var a0 = this.ctx[0].get(this.key(h, 0)), t = 0;
    for (i = 0; i < A; i++) { f[i] = (a0 === undefined ? 0 : a0[i]) + 1; t += f[i]; }
    for (var k = 1; k <= this.maxOrder; k++) {
      var kk = this.key(h, k), a = this.ctx[k].get(kk);
      if (a === undefined) continue;
      var st = this.stat[k].get(kk);
      if (st[0] <= 0) continue;
      var d = st[1];
      for (i = 0; i < A; i++) f[i] = a[i] * t + d * f[i];
      t = (st[0] + d) * t;
      while (t > P31) {
        t = 0;
        for (i = 0; i < A; i++) { f[i] = Math.floor(f[i] / 2); t += f[i]; }
      }
    }
    var q = new Int32Array(A + 1), span = TOT - A;
    for (i = 0; i < A; i++) q[i + 1] = q[i] + 1 + idiv(f[i] * span, t);
    return q;
  };
  TextModel.prototype.compress = function (e, text) {
    var h = [], undo = [], i;
    for (i = 0; i < this.maxOrder; i++) h.push(this.NL);
    try {
      for (i = 0; i <= text.length; i++) {
        var code = i === text.length ? 0 : text.charCodeAt(i);
        var s = i === text.length ? EOF : this.symOf(code);
        var q = this.freqs(h);
        e.encode(q[s], q[s + 1], q[this.A]);
        if (s === ESC) e.bits(code, 16);
        this.adapt(h, s, undo);
        this.push(h, s);
      }
    } finally { this.revert(undo); }
  };
  TextModel.prototype.decompress = function (d) {
    var out = [], h = [], undo = [], i;
    for (i = 0; i < this.maxOrder; i++) h.push(this.NL);
    try {
      for (var guard = 0; guard < 20000; guard++) {
        var q = this.freqs(h), t = d.target(q[this.A]);
        var lo = 0, hi = this.A - 1;
        while (lo < hi) { var mid = (lo + hi + 1) >>> 1; if (q[mid] <= t) lo = mid; else hi = mid - 1; }
        var s = lo;
        d.consume(q[s], q[s + 1], q[this.A]);
        if (s === EOF) return out.join('');
        if (s === ESC) out.push(String.fromCharCode(d.bits(16)));
        else out.push(this.chr[s]);
        this.adapt(h, s, undo);
        this.push(h, s);
        if (d.overrun()) break;
      }
    } finally { this.revert(undo); }
    throw new Error('нет конца сообщения');
  };
  TextModel.prototype.adapt = function (h, s, undo) {
    if (this.adaptWeight <= 0) return;
    this.count(h, s, this.adaptWeight);
    undo.push([h.slice(), s]);
  };
  TextModel.prototype.revert = function (undo) {
    for (var i = undo.length - 1; i >= 0; i--) this.count(undo[i][0], undo[i][1], -this.adaptWeight);
  };

  // ---------------- кадры ----------------
  function crc8(f, n) {
    var crc = 0;
    for (var i = 0; i < n; i++) {
      var top = (crc >> 7) & 1;
      crc = (crc << 1) & 0xFF;
      if ((top ^ (f[i] ? 1 : 0)) === 1) crc ^= 0x07;
    }
    return crc;
  }
  function putBits(f, k, v, n) { for (var i = n - 1; i >= 0; i--) f[k++] = (v >> i) & 1; return k; }
  function getBits(f, k, n) { var v = 0; for (var i = 0; i < n; i++) v = (v << 1) | (f[k + i] ? 1 : 0); return v; }

  function toDigits(f) {
    var v = 0n;
    for (var i = 0; i < f.length; i++) v = (v << 1n) | (f[i] ? 1n : 0n);
    var out = new Array(FRAME_CHARS), R = BigInt(RADIX);
    for (var j = FRAME_CHARS - 1; j >= 0; j--) { out[j] = DIGITS.charAt(Number(v % R)); v = v / R; }
    return out.join('');
  }

  function randomId() {
    var c = (typeof crypto !== 'undefined' && crypto.getRandomValues) ? crypto : (typeof require === 'function' ? require('crypto').webcrypto : null);
    if (c) { var a = new Uint16Array(1); c.getRandomValues(a); return a[0] & 4095; }
    return Math.floor(Math.random() * 4096);
  }

  function partsFor(bits) { return Math.max(1, Math.ceil(bits / PAYLOAD_BITS)); }

  /** Нарезать битовый поток на SMS-кадры. */
  function pack(bits, n) {
    var parts = partsFor(n);
    if (parts > MAX_PARTS) throw new Error('Слишком длинно: больше ' + MAX_PARTS + ' SMS');
    var mid = randomId(), frames = [];
    for (var p = 0; p < parts; p++) {
      var f = new Uint8Array(FRAME_BITS), k = 0;
      k = putBits(f, k, VERSION, 3); k = putBits(f, k, mid, 12); k = putBits(f, k, p, 5); k = putBits(f, k, parts - 1, 5);
      for (var i = 0; i < PAYLOAD_BITS; i++) { var src = p * PAYLOAD_BITS + i; f[k++] = src < n ? bits[src] : 0; }
      putBits(f, k, crc8(f, k), 8);
      frames.push(PREFIX + toDigits(f));
    }
    return { frames: frames, bits: n, stream: bits.slice(0, n) };
  }

  function looksLikeFrame(s) {
    if (!s || s.length !== PREFIX.length + FRAME_CHARS || s.indexOf(PREFIX) !== 0) return false;
    for (var i = PREFIX.length; i < s.length; i++) if (DIGITS.indexOf(s.charAt(i)) < 0) return false;
    return true;
  }

  function parseFrame(s) {
    if (!looksLikeFrame(s)) return null;
    var v = 0n, R = BigInt(RADIX);
    for (var i = PREFIX.length; i < s.length; i++) v = v * R + BigInt(DIGITS.indexOf(s.charAt(i)));
    if ((v >> BigInt(FRAME_BITS)) > 0n) return null;
    var f = new Uint8Array(FRAME_BITS);
    for (var j = FRAME_BITS - 1; j >= 0; j--) { f[j] = Number(v & 1n); v >>= 1n; }
    var k = FRAME_BITS - CRC_BITS;
    if (crc8(f, k) !== getBits(f, k, 8)) return null;
    var ver = getBits(f, 0, 3), mid = getBits(f, 3, 12), fr;
    if (ver === 2) {
      fr = { version: 2, msgId: mid, index: getBits(f, 15, 4), total: getBits(f, 19, 4) + 1 };
      if (fr.index >= fr.total) return null;
      fr.payload = f.slice(V2_HDR, V2_HDR + V2_PAYLOAD);
      return fr;
    }
    if (ver === 3) {
      fr = { version: 3, msgId: mid, index: getBits(f, 15, 5), total: getBits(f, 20, 5) + 1 };
      if (fr.index >= fr.total) return null;
      fr.payload = f.slice(HDR_BITS, HDR_BITS + PAYLOAD_BITS);
      return fr;
    }
    return { version: ver, msgId: mid, index: 0, total: 1, payload: null };
  }

  /** Найти все кадры ZX в произвольном тексте (склеенные SMS, вставка из буфера, пробелы/переносы). */
  function findFrames(text) {
    var s = String(text || '').replace(/\s+/g, ''), out = [], i = 0;
    while (i + 160 <= s.length) {
      var j = s.indexOf(PREFIX, i);
      if (j < 0 || j + 160 > s.length) break;
      var fr = parseFrame(s.substr(j, 160));
      if (fr) { out.push(fr); i = j + 160; } else i = j + 1;
    }
    return out;
  }

  function joinPayloads(payloads) {
    var n = 0, i, k = 0;
    for (i = 0; i < payloads.length; i++) n += payloads[i].length;
    var all = new Uint8Array(n);
    for (i = 0; i < payloads.length; i++) { all.set(payloads[i], k); k += payloads[i].length; }
    return all;
  }

  function normalize(t) { return String(t).split('\r\n').join('\n').split('\r').join('\n'); }

  function plainSmsCount(text) {
    text = normalize(text);
    if (!text.length) return 0;
    var gsm = true, sept = 0;
    for (var i = 0; i < text.length; i++) {
      var c = text.charAt(i);
      if (GSM_BASIC.indexOf(c) >= 0) sept++;
      else if (GSM_EXT.indexOf(c) >= 0) sept += 2;
      else { gsm = false; break; }
    }
    if (gsm) return sept <= 160 ? 1 : Math.floor((sept + 152) / 153);
    return text.length <= 70 ? 1 : Math.floor((text.length + 66) / 67);
  }

  // ---------------- картинки (порт ZxImage.java) ----------------
  var QY = [16, 11, 10, 16, 24, 40, 51, 61, 12, 12, 14, 19, 26, 58, 60, 55, 14, 13, 16, 24, 40, 57, 69, 56, 14, 17, 22, 29, 51, 87, 80, 62,
    18, 22, 37, 56, 68, 109, 103, 77, 24, 35, 55, 64, 81, 104, 113, 92, 49, 64, 78, 87, 103, 121, 120, 101, 72, 92, 95, 98, 112, 100, 103, 99];
  var QC = [17, 18, 24, 47, 99, 99, 99, 99, 18, 21, 26, 66, 99, 99, 99, 99, 24, 26, 56, 99, 99, 99, 99, 99, 47, 66, 99, 99, 99, 99, 99, 99];
  while (QC.length < 64) QC.push(99);
  var ZZ = [0, 1, 8, 16, 9, 2, 3, 10, 17, 24, 32, 25, 18, 11, 4, 5, 12, 19, 26, 33, 40, 48, 41, 34, 27, 20, 13, 6, 7, 14, 21, 28,
    35, 42, 49, 56, 57, 50, 43, 36, 29, 22, 15, 23, 30, 37, 44, 51, 58, 59, 52, 45, 38, 31, 39, 46, 53, 60, 61, 54, 47, 55, 62, 63];
  var COS = [];
  for (var cx = 0; cx < 8; cx++) { COS.push([]); for (var cu = 0; cu < 8; cu++) COS[cx].push((cu === 0 ? Math.sqrt(0.125) : 0.5) * Math.cos((2 * cx + 1) * cu * Math.PI / 16)); }

  function scaleOf(q) { return Math.pow(2, (q - 8) / 3); }
  function quantTable(chroma, q) {
    var t = chroma ? QC : QY, s = scaleOf(q), r = new Int32Array(64);
    for (var i = 0; i < 64; i++) r[i] = Math.max(1, Math.round(t[i] * s));
    return r;
  }
  function ceil8(v) { return Math.max(8, Math.floor((v + 7) / 8) * 8); }

  function Bin() { this.c0 = 1; this.c1 = 1; }
  Bin.prototype.p0 = function () { var p = Math.floor(4096 * this.c0 / (this.c0 + this.c1)); return Math.max(16, Math.min(4080, p)); };
  Bin.prototype.update = function (bit) {
    if (bit === 0) this.c0 += 2; else this.c1 += 2;
    if (this.c0 + this.c1 > 120) { this.c0 = (this.c0 + 1) >> 1; this.c1 = (this.c1 + 1) >> 1; }
  };
  Bin.prototype.enc = function (e, bit) { var p = this.p0(); if (bit === 0) e.encode(0, p, 4096); else e.encode(p, 4096, 4096); this.update(bit); };
  Bin.prototype.dec = function (d) {
    var p = this.p0(), bit = d.target(4096) < p ? 0 : 1;
    if (bit === 0) d.consume(0, p, 4096); else d.consume(p, 4096, 4096);
    this.update(bit);
    return bit;
  };
  function bins(n) { var b = []; for (var i = 0; i < n; i++) b.push(new Bin()); return b; }
  function Ctx() { this.dcZero = bins(1); this.dcPre = bins(16); this.coded = bins(3); this.sig = bins(16); this.last = bins(16); this.g1 = bins(16); this.aPre = bins(16); }

  function bucket(k) {
    if (k <= 5) return k;
    if (k <= 9) return 6;
    if (k <= 14) return 7;
    if (k <= 20) return 8;
    if (k <= 27) return 9;
    if (k <= 35) return 10;
    if (k <= 44) return 11;
    return 12;
  }
  function encEG(e, pre, v) {
    var m = 0;
    while (((v + 1) >> (m + 1)) !== 0) m++;
    for (var i = 0; i < m; i++) pre[Math.min(i, 15)].enc(e, 1);
    pre[Math.min(m, 15)].enc(e, 0);
    if (m > 0) e.bits((v + 1) - (1 << m), m);
  }
  function decEG(d, pre) {
    var m = 0;
    while (m < 20 && pre[Math.min(m, 15)].dec(d) === 1) m++;
    return m === 0 ? 0 : (1 << m) + d.bits(m) - 1;
  }

  function Plane(w, h) { this.w = w; this.h = h; this.v = new Float64Array(w * h); }

  function resize(src, sw, sh, tw, th) {
    var R = new Float32Array(tw * th), G = new Float32Array(tw * th), B = new Float32Array(tw * th);
    for (var ty = 0; ty < th; ty++) {
      var y0 = Math.floor(ty * sh / th), y1 = Math.max(y0 + 1, Math.floor((ty + 1) * sh / th));
      for (var tx = 0; tx < tw; tx++) {
        var x0 = Math.floor(tx * sw / tw), x1 = Math.max(x0 + 1, Math.floor((tx + 1) * sw / tw));
        var r = 0, g = 0, b = 0, n = 0;
        for (var y = y0; y < y1 && y < sh; y++) for (var x = x0; x < x1 && x < sw; x++) {
          var c = src[y * sw + x]; r += (c >> 16) & 255; g += (c >> 8) & 255; b += c & 255; n++;
        }
        if (!n) n = 1;
        var i = ty * tw + tx; R[i] = r / n; G[i] = g / n; B[i] = b / n;
      }
    }
    return [R, G, B];
  }

  function fdct(b) {
    var tmp = new Float64Array(64), out = new Float64Array(64), x, y, u, v, s;
    for (y = 0; y < 8; y++) for (u = 0; u < 8; u++) { s = 0; for (x = 0; x < 8; x++) s += b[y * 8 + x] * COS[x][u]; tmp[y * 8 + u] = s; }
    for (u = 0; u < 8; u++) for (v = 0; v < 8; v++) { s = 0; for (y = 0; y < 8; y++) s += tmp[y * 8 + u] * COS[y][v]; out[v * 8 + u] = s; }
    return out;
  }
  function idct(c, out) {
    var tmp = new Float64Array(64), x, y, u, v, s;
    for (v = 0; v < 8; v++) for (x = 0; x < 8; x++) { s = 0; for (u = 0; u < 8; u++) s += c[v * 8 + u] * COS[x][u]; tmp[v * 8 + x] = s; }
    for (x = 0; x < 8; x++) for (y = 0; y < 8; y++) { s = 0; for (v = 0; v < 8; v++) s += tmp[v * 8 + x] * COS[y][v]; out[y * 8 + x] = s; }
  }

  function prepare(src, sw, sh, w, h, color) {
    var rgb = resize(src, sw, sh, w, h), i;
    var Y = new Plane(w, h);
    for (i = 0; i < w * h; i++) Y.v[i] = 0.299 * rgb[0][i] + 0.587 * rgb[1][i] + 0.114 * rgb[2][i];
    var planes = [Y];
    if (color) {
      var cw = Math.floor((w + 1) / 2), ch = Math.floor((h + 1) / 2);
      var cb = new Plane(ceil8(cw), ceil8(ch)), cr = new Plane(ceil8(cw), ceil8(ch));
      for (var yy = 0; yy < cb.h; yy++) for (var xx = 0; xx < cb.w; xx++) {
        var sb = 0, sr = 0, n = 0;
        for (var dy = 0; dy < 2; dy++) for (var dx = 0; dx < 2; dx++) {
          var sx = Math.min(w - 1, Math.min(cw - 1, xx) * 2 + dx), sy = Math.min(h - 1, Math.min(ch - 1, yy) * 2 + dy);
          var j = sy * w + sx, R = rgb[0][j], G = rgb[1][j], B = rgb[2][j];
          sb += 128 - 0.168736 * R - 0.331264 * G + 0.5 * B;
          sr += 128 + 0.5 * R - 0.418688 * G - 0.081312 * B;
          n++;
        }
        cb.v[yy * cb.w + xx] = sb / n; cr.v[yy * cr.w + xx] = sr / n;
      }
      planes.push(cb, cr);
    }
    var coef = [];
    for (var pi = 0; pi < planes.length; pi++) {
      var pl = planes[pi], bw = pl.w / 8, bh = pl.h / 8, list = [], blk = new Float64Array(64);
      for (var by = 0; by < bh; by++) for (var bx = 0; bx < bw; bx++) {
        for (var y2 = 0; y2 < 8; y2++) for (var x2 = 0; x2 < 8; x2++) blk[y2 * 8 + x2] = pl.v[(by * 8 + y2) * pl.w + bx * 8 + x2] - 128;
        list.push(fdct(blk));
      }
      coef.push(list);
    }
    return { w: w, h: h, color: color, planes: planes, coef: coef };
  }

  function encodePrepared(p, q) {
    var e = new Enc();
    e.bits(TYPE_IMAGE, TYPE_BITS); e.bits(0, 1); e.bits(p.w / 8 - 1, 5); e.bits(p.h / 8 - 1, 5); e.bits(q, 5); e.bits(p.color ? 1 : 0, 1);
    var cx = [new Ctx(), new Ctx()];
    for (var pi = 0; pi < p.planes.length; pi++) {
      var chroma = pi > 0, qt = quantTable(chroma, q), c = cx[chroma ? 1 : 0];
      var prevDc = 0, prevCoded = 0, lv = new Int32Array(64);
      for (var bi = 0; bi < p.coef[pi].length; bi++) {
        var co = p.coef[pi][bi], i;
        for (i = 0; i < 64; i++) lv[i] = Math.round(co[ZZ[i]] / qt[ZZ[i]]);
        var diff = lv[0] - prevDc; prevDc = lv[0];
        c.dcZero[0].enc(e, diff === 0 ? 0 : 1);
        if (diff !== 0) { e.bits(diff < 0 ? 1 : 0, 1); encEG(e, c.dcPre, Math.abs(diff) - 1); }
        var lastNz = 0;
        for (i = 63; i >= 1; i--) if (lv[i] !== 0) { lastNz = i; break; }
        var coded = lastNz > 0 ? 1 : 0;
        c.coded[prevCoded].enc(e, coded); prevCoded = coded;
        if (!coded) continue;
        for (var k = 1; k <= lastNz; k++) {
          var bk = bucket(k), s = lv[k] !== 0 ? 1 : 0;
          c.sig[bk].enc(e, s);
          if (!s) continue;
          var a = Math.abs(lv[k]);
          c.g1[bk].enc(e, a > 1 ? 1 : 0);
          if (a > 1) encEG(e, c.aPre, a - 2);
          e.bits(lv[k] < 0 ? 1 : 0, 1);
          if (k < 63) c.last[bk].enc(e, k === lastNz ? 1 : 0);
        }
      }
    }
    e.finish();
    return e.out;
  }

  function clamp(v) { var i = Math.round(v); return i < 0 ? 0 : (i > 255 ? 255 : i); }

  function bilinearPlane(p, fx, fy) {
    fx = Math.max(0, fx); fy = Math.max(0, fy);
    var x0 = Math.floor(fx), y0 = Math.floor(fy), x1 = Math.min(p.w - 1, x0 + 1), y1 = Math.min(p.h - 1, y0 + 1);
    var ax = fx - x0, ay = fy - y0;
    var a = p.v[y0 * p.w + x0] * (1 - ax) + p.v[y0 * p.w + x1] * ax;
    var b = p.v[y1 * p.w + x0] * (1 - ax) + p.v[y1 * p.w + x1] * ax;
    return a * (1 - ay) + b * ay;
  }

  function smooth(v, i, step, th) {
    var a = v[i - step], b = v[i], d = b - a;
    if (Math.abs(d) >= th) return;
    v[i - step] += d / 3; v[i] -= d / 3;
    if (i - 2 * step >= 0) v[i - 2 * step] += d / 8;
    if (i + step < v.length) v[i + step] -= d / 8;
  }
  function deblock(p, th) {
    var x, y;
    for (y = 0; y < p.h; y++) for (x = 8; x < p.w; x += 8) smooth(p.v, y * p.w + x, 1, th);
    for (y = 8; y < p.h; y += 8) for (x = 0; x < p.w; x++) smooth(p.v, y * p.w + x, p.w, th);
  }

  /** Читает картинку (бит типа уже прочитан). Возвращает {w,h,q,color,argb:Int32Array}. */
  function decodeImage(d) {
    var w = (d.bits(5) + 1) * 8, h = (d.bits(5) + 1) * 8, q = d.bits(5), color = d.bits(1) === 1;
    var cw = ceil8(Math.floor((w + 1) / 2)), ch = ceil8(Math.floor((h + 1) / 2));
    var planes = color ? [new Plane(w, h), new Plane(cw, ch), new Plane(cw, ch)] : [new Plane(w, h)];
    var cx = [new Ctx(), new Ctx()], deq = new Float64Array(64), px = new Float64Array(64);
    for (var pi = 0; pi < planes.length; pi++) {
      var chroma = pi > 0, qt = quantTable(chroma, q), c = cx[chroma ? 1 : 0], pl = planes[pi];
      var bw = pl.w / 8, bh = pl.h / 8, prevDc = 0, prevCoded = 0, lv = new Int32Array(64);
      for (var b = 0; b < bw * bh; b++) {
        lv.fill(0);
        var diff = 0;
        if (c.dcZero[0].dec(d) === 1) { var neg = d.bits(1); diff = decEG(d, c.dcPre) + 1; if (neg === 1) diff = -diff; }
        lv[0] = prevDc + diff; prevDc = lv[0];
        var coded = c.coded[prevCoded].dec(d); prevCoded = coded;
        if (coded === 1) {
          for (var k = 1; k <= 63; k++) {
            var bk = bucket(k);
            if (c.sig[bk].dec(d) === 0) continue;
            var a = 1;
            if (c.g1[bk].dec(d) === 1) a = decEG(d, c.aPre) + 2;
            lv[k] = d.bits(1) === 1 ? -a : a;
            if (k < 63 && c.last[bk].dec(d) === 1) break;
          }
        }
        if (d.overrun()) throw new Error('картинка повреждена');
        for (var i = 0; i < 64; i++) deq[ZZ[i]] = lv[i] * qt[ZZ[i]];
        idct(deq, px);
        var bx = b % bw, by = Math.floor(b / bw);
        for (var yy = 0; yy < 8; yy++) for (var xx = 0; xx < 8; xx++) pl.v[(by * 8 + yy) * pl.w + bx * 8 + xx] = px[yy * 8 + xx] + 128;
      }
      deblock(pl, scaleOf(q) * (chroma ? 14 : 10));
    }
    var argb = new Int32Array(w * h), Y = planes[0];
    for (var y = 0; y < h; y++) for (var x = 0; x < w; x++) {
      var yv = Y.v[y * w + x], cbv = 128, crv = 128;
      if (color) {
        var fx = Math.min((x + 0.5) / 2 - 0.5, Math.floor((w + 1) / 2) - 1), fy = Math.min((y + 0.5) / 2 - 0.5, Math.floor((h + 1) / 2) - 1);
        cbv = bilinearPlane(planes[1], fx, fy); crv = bilinearPlane(planes[2], fx, fy);
      }
      var r = clamp(yv + 1.402 * (crv - 128)), g = clamp(yv - 0.344136 * (cbv - 128) - 0.714136 * (crv - 128)), bl = clamp(yv + 1.772 * (cbv - 128));
      argb[y * w + x] = (0xFF000000 | (r << 16) | (g << 8) | bl);
    }
    return { w: w, h: h, q: q, color: color, argb: argb };
  }

  function sample(p, fx, fy) {
    fx = Math.max(0, Math.min(p.w - 1, fx)); fy = Math.max(0, Math.min(p.h - 1, fy));
    var x0 = Math.floor(fx), y0 = Math.floor(fy), x1 = Math.min(p.w - 1, x0 + 1), y1 = Math.min(p.h - 1, y0 + 1);
    var ax = fx - x0, ay = fy - y0;
    var c00 = p.argb[y0 * p.w + x0], c10 = p.argb[y0 * p.w + x1], c01 = p.argb[y1 * p.w + x0], c11 = p.argb[y1 * p.w + x1];
    var out = 0xFF000000;
    for (var sh = 16; sh >= 0; sh -= 8) {
      var a = ((c00 >> sh) & 255) * (1 - ax) + ((c10 >> sh) & 255) * ax;
      var b = ((c01 >> sh) & 255) * (1 - ax) + ((c11 >> sh) & 255) * ax;
      out |= clamp(a * (1 - ay) + b * ay) << sh;
    }
    return out;
  }
  function upscale(p, tw, th) {
    var out = new Int32Array(tw * th);
    for (var y = 0; y < th; y++) for (var x = 0; x < tw; x++) out[y * tw + x] = sample(p, (x + 0.5) * p.w / tw - 0.5, (y + 0.5) * p.h / th - 0.5);
    return out;
  }

  function psnr(ref, rw, rh, p) {
    var se = 0;
    for (var y = 0; y < rh; y++) for (var x = 0; x < rw; x++) {
      var c = sample(p, (x + 0.5) * p.w / rw - 0.5, (y + 0.5) * p.h / rh - 0.5), i = y * rw + x;
      var dr = ((c >> 16) & 255) - ref[0][i], dg = ((c >> 8) & 255) - ref[1][i], db = (c & 255) - ref[2][i];
      se += dr * dr + dg * dg + db * db;
    }
    var mse = se / (3 * rw * rh) + 1e-9;
    return 10 * Math.log10(255 * 255 / mse);
  }

  var SIDES = [256, 232, 208, 192, 176, 160, 144, 128, 112, 104, 96, 88, 80, 72, 64, 56, 48, 40, 32, 24, 16];

  /** Автоуменьшатор: подобрать размер и качество под parts SMS. src — Int32Array ARGB. */
  function fitDct(src, sw, sh, parts, color) {
    var budget = parts * PAYLOAD_BITS, rw, rh;
    if (sw >= sh) { rw = Math.min(sw, 192); rh = Math.max(1, Math.floor(rw * sh / sw)); }
    else { rh = Math.min(sh, 192); rw = Math.max(1, Math.floor(rh * sw / sh)); }
    var ref = resize(src, sw, sh, rw, rh), best = null, worse = 0, seen = {};
    for (var si = 0; si < SIDES.length; si++) {
      var side = SIDES[si], w, h;
      if (sw >= sh) { w = side; h = Math.round(side * sh / sw / 8) * 8; }
      else { h = side; w = Math.round(side * sw / sh / 8) * 8; }
      w = Math.max(8, Math.min(256, w)); h = Math.max(8, Math.min(256, h));
      if (seen[w + 'x' + h]) continue;
      seen[w + 'x' + h] = 1;
      var p = prepare(src, sw, sh, w, h, color);
      var coarsest = encodePrepared(p, 31);
      if (coarsest.n > budget) continue;
      var lo = 0, hi = 31, got = coarsest;
      while (lo < hi) {
        var mid = (lo + hi) >>> 1, o = encodePrepared(p, mid);
        if (o.n <= budget) { hi = mid; got = o; } else lo = mid + 1;
      }
      var d = new Dec(got.bits(), got.n); d.bits(TYPE_BITS + 1);
      var pic = decodeImage(d), ps = psnr(ref, rw, rh, pic);
      if (!best || ps > best.psnr) { best = { stream: got.bits().slice(), bits: got.n, w: w, h: h, q: lo, color: color, preview: pic, psnr: ps }; worse = 0; }
      else if (++worse >= 3) break;
    }
    return best;
  }

  var BAYER = [[0, 8, 2, 10], [12, 4, 14, 6], [3, 11, 1, 9], [15, 7, 13, 5]];
  function dist(c1, c2) {
    var dr = ((c1 >> 16) & 255) - ((c2 >> 16) & 255), dg = ((c1 >> 8) & 255) - ((c2 >> 8) & 255), db = (c1 & 255) - (c2 & 255);
    return dr * dr * 3 + dg * dg * 4 + db * db * 2;
  }
  function project(c, a, b) {
    var num = 0, den = 0;
    for (var sh = 16; sh >= 0; sh -= 8) {
      var vc = (c >> sh) & 255, va = (a >> sh) & 255, vb = (b >> sh) & 255;
      num += (vc - va) * (vb - va); den += (vb - va) * (vb - va);
    }
    return den === 0 ? 0 : Math.max(0, Math.min(1, num / den));
  }
  /** Экран ZX Spectrum: 2 цвета палитры на клетку 8x8 + упорядоченный дизеринг. */
  function zxify(p, tw, th) {
    var img = upscale(p, tw, th), out = new Int32Array(tw * th), pal = [[], []];
    for (var br = 0; br < 2; br++) for (var c = 0; c < 8; c++) {
      var v = br ? 255 : 215;
      pal[br][c] = (((c & 2) ? v : 0) << 16) | (((c & 4) ? v : 0) << 8) | ((c & 1) ? v : 0);
    }
    for (var cy = 0; cy < th; cy += 8) for (var cx2 = 0; cx2 < tw; cx2 += 8) {
      var bestErr = Infinity, bi = 0, bp = 0, bb = 0;
      for (var b2 = 0; b2 < 2; b2++) for (var ink = 0; ink < 8; ink++) for (var paper = ink; paper < 8; paper++) {
        var err = 0;
        for (var y = cy; y < Math.min(th, cy + 8) && err < bestErr; y++) for (var x = cx2; x < Math.min(tw, cx2 + 8); x++) {
          var col = img[y * tw + x];
          err += Math.min(dist(col, pal[b2][ink]), dist(col, pal[b2][paper]));
        }
        if (err < bestErr) { bestErr = err; bi = ink; bp = paper; bb = b2; }
      }
      var A = pal[bb][bi], B = pal[bb][bp];
      for (var y3 = cy; y3 < Math.min(th, cy + 8); y3++) for (var x3 = cx2; x3 < Math.min(tw, cx2 + 8); x3++) {
        var t = project(img[y3 * tw + x3], A, B), thr = (BAYER[y3 & 3][x3 & 3] + 0.5) / 16;
        out[y3 * tw + x3] = 0xFF000000 | (t > thr ? B : A);
      }
    }
    return out;
  }

  // ---------------- вейвлет-кодек (порт ZxWave.java) ----------------
  var W = (function () {
    var CW = 1.2, REC = 0.45, D_BITS = 23, G = 4, PT = 65536;
    var A1 = -1.586134342059924, A2 = -0.052980118572961, A3 = 0.882911075530934, A4 = 0.443506852043971, K = 1.230174104914001;

    function lift(t, n, a, odd) {
      var i, l, r;
      if (odd) { for (i = 1; i < n; i += 2) { l = t[i - 1]; r = i + 1 < n ? t[i + 1] : t[i - 1]; t[i] += a * (l + r); } }
      else { for (i = 0; i < n; i += 2) { l = i > 0 ? t[i - 1] : t[i + 1]; r = i + 1 < n ? t[i + 1] : t[i - 1]; t[i] += a * (l + r); } }
    }
    function fwd1(x, off, n, step, tmp) {
      if (n < 2) return;
      var i, h = n / 2;
      for (i = 0; i < n; i++) tmp[i] = x[off + i * step];
      lift(tmp, n, A1, true); lift(tmp, n, A2, false); lift(tmp, n, A3, true); lift(tmp, n, A4, false);
      for (i = 0; i < h; i++) { x[off + i * step] = tmp[2 * i] / K; x[off + (h + i) * step] = tmp[2 * i + 1] * K / 2; }
    }
    function inv1(x, off, n, step, tmp) {
      if (n < 2) return;
      var i, h = n / 2;
      for (i = 0; i < h; i++) { tmp[2 * i] = x[off + i * step] * K; tmp[2 * i + 1] = x[off + (h + i) * step] * 2 / K; }
      lift(tmp, n, -A4, false); lift(tmp, n, -A3, true); lift(tmp, n, -A2, false); lift(tmp, n, -A1, true);
      for (i = 0; i < n; i++) x[off + i * step] = tmp[i];
    }
    function fwd2(p, w, h, levels) {
      var tmp = new Float64Array(Math.max(w, h)), cw = w, ch = h, x, y;
      for (var l = 0; l < levels; l++) {
        for (y = 0; y < ch; y++) fwd1(p, y * w, cw, 1, tmp);
        for (x = 0; x < cw; x++) fwd1(p, x, ch, w, tmp);
        cw /= 2; ch /= 2;
      }
    }
    function inv2(p, w, h, levels) {
      var tmp = new Float64Array(Math.max(w, h)), x, y;
      for (var l = levels - 1; l >= 0; l--) {
        var cw = w >> l, ch = h >> l;
        for (x = 0; x < cw; x++) inv1(p, x, ch, w, tmp);
        for (y = 0; y < ch; y++) inv1(p, y * w, cw, 1, tmp);
      }
    }
    function levelsFor(w, h) {
      var l = 0;
      while (l < 5 && w % (2 << l) === 0 && h % (2 << l) === 0 && (Math.min(w, h) >> (l + 1)) >= 2) l++;
      return l;
    }
    var NORM = [];
    (function () {
      var n = 512, tmp = new Float64Array(n);
      for (var lev = 0; lev <= 6; lev++) NORM.push([0, 0]);
      for (lev = 1; lev <= 6; lev++) for (var t = 0; t < 2; t++) {
        var x = new Float64Array(n), len = n >> lev, pos = (t === 0 ? 0 : len) + len / 2;
        x[pos] = 1;
        for (var l = lev - 1; l >= 0; l--) inv1(x, 0, n >> l, 1, tmp);
        var s = 0; for (var i = 0; i < n; i++) s += x[i] * x[i];
        NORM[lev][t] = Math.sqrt(s);
      }
    })();
    function bands(w, h, levels) {
      var out = [], ll = { x0: 0, y0: 0, w: w >> levels, h: h >> levels, level: levels, orient: 0, parent: null };
      ll.norm = levels === 0 ? 1 : NORM[levels][0] * NORM[levels][0];
      out.push(ll);
      var prev = null;
      for (var l = levels; l >= 1; l--) {
        var bw = w >> l, bh = h >> l, cur = [];
        for (var o = 1; o <= 3; o++) {
          var b = { level: l, orient: o, w: bw, h: bh, x0: (o === 1 || o === 3) ? bw : 0, y0: (o === 2 || o === 3) ? bh : 0 };
          b.norm = NORM[l][(o === 1 || o === 3) ? 1 : 0] * NORM[l][(o === 2 || o === 3) ? 1 : 0];
          b.parent = prev === null ? null : prev[o - 1];
          cur.push(b); out.push(b);
        }
        prev = cur;
      }
      return out;
    }
    function Bin() { this.c0 = 1; this.c1 = 1; }
    Bin.prototype.p0 = function () { var p = Math.floor(PT * this.c0 / (this.c0 + this.c1)); return Math.max(24, Math.min(PT - 24, p)); };
    Bin.prototype.update = function (bit) {
      if (bit === 0) this.c0 += 2; else this.c1 += 2;
      if (this.c0 + this.c1 > 1500) { this.c0 = (this.c0 + 1) >> 1; this.c1 = (this.c1 + 1) >> 1; }
    };
    function mkBins(n) { var a = []; for (var i = 0; i < n; i++) a.push(new Bin()); return a; }
    function EncC(e, budget) { this.e = e; this.budget = budget; }
    EncC.prototype.bit = function (b, bit) { var p = b.p0(); if (bit === 0) this.e.encode(0, p, PT); else this.e.encode(p, PT, PT); b.update(bit); return bit; };
    EncC.prototype.raw = function (bit) { this.e.encode(bit, bit + 1, 2); return bit; };
    EncC.prototype.full = function () { return this.e.size() >= this.budget; };
    function DecC(d) { this.d = d; }
    DecC.prototype.bit = function (b) {
      var p = b.p0(), bit = this.d.target(PT) < p ? 0 : 1;
      if (bit === 0) this.d.consume(0, p, PT); else this.d.consume(p, PT, PT);
      b.update(bit); return bit;
    };
    DecC.prototype.raw = function () { var bit = this.d.target(2); this.d.consume(bit, bit + 1, 2); return bit; };
    DecC.prototype.full = function () { return false; };

    function newPl(w, h, chroma) {
      var p = { w: w, h: h, chroma: chroma, levels: levelsFor(w, h) };
      p.bands = bands(w, h, p.levels);
      var n = w * h;
      p.sig = new Uint8Array(n); p.rec = new Int32Array(n); p.low = new Uint8Array(n); p.sgn = new Uint8Array(n); p.firstRef = new Uint8Array(n);
      p.bandOn = new Uint8Array(p.bands.length); p.grpSig = [];
      for (var i = 0; i < p.bands.length; i++) { var b = p.bands[i]; p.grpSig.push(new Int32Array(Math.ceil(b.w / G) * Math.ceil(b.h / G))); }
      p.mag = null; p.neg = null;
      return p;
    }
    function Ctxs() { this.sig = mkBins(108); this.ref = mkBins(4); this.band = mkBins(16); this.grp = mkBins(36); }

    function hasSigNb(pl, b, x, y, i) {
      var s = pl.sig, w = pl.w;
      if (x > 0 && s[i - 1]) return true;
      if (x + 1 < b.w && s[i + 1]) return true;
      if (y > 0) { if (s[i - w]) return true; if (x > 0 && s[i - w - 1]) return true; if (x + 1 < b.w && s[i - w + 1]) return true; }
      if (y + 1 < b.h) { if (s[i + w]) return true; if (x > 0 && s[i + w - 1]) return true; if (x + 1 < b.w && s[i + w + 1]) return true; }
      return false;
    }
    function codeSig(pl, b, bi, x, y, i, p, c, cx, gi) {
      var ci = pl.chroma ? 1 : 0, og = b.orient === 0 ? 0 : (b.orient === 3 ? 2 : 1), s = pl.sig, w = pl.w;
      var nhv = 0, nd = 0;
      if (x > 0) nhv += s[i - 1];
      if (x + 1 < b.w) nhv += s[i + 1];
      if (y > 0) nhv += s[i - w];
      if (y + 1 < b.h) nhv += s[i + w];
      if (x > 0 && y > 0) nd += s[i - w - 1];
      if (x + 1 < b.w && y > 0) nd += s[i - w + 1];
      if (x > 0 && y + 1 < b.h) nd += s[i + w - 1];
      if (x + 1 < b.w && y + 1 < b.h) nd += s[i + w + 1];
      var par = 0;
      if (b.parent) { var pb = b.parent, px = Math.min(pb.w - 1, x >> 1), py = Math.min(pb.h - 1, y >> 1); par = s[(pb.y0 + py) * w + pb.x0 + px]; }
      var ctx = ((((ci * 3 + og) * 3 + Math.min(nhv, 2)) * 3 + Math.min(nd, 2)) * 2) + par;
      var want = pl.mag ? (pl.mag[i] >> p) & 1 : 0;
      var r = c.bit(cx.sig[ctx], want);
      pl.low[i] = p + 1;
      if (r === 1) {
        s[i] = 1; pl.grpSig[bi][gi]++; pl.rec[i] = 1 << p;
        pl.sgn[i] = c.raw(pl.neg && pl.neg[i] ? 1 : 0) === 1 ? 1 : 0;
        pl.firstRef[i] = 1;
      }
    }
    function bandMax(pl, b) { var m = 0; for (var y = 0; y < b.h; y++) for (var x = 0; x < b.w; x++) m = Math.max(m, pl.mag[(b.y0 + y) * pl.w + b.x0 + x]); return m; }
    function groupMaxUncoded(pl, b, gx, gy, p) {
      var m = 0, x1 = Math.min(b.w, gx * G + G), y1 = Math.min(b.h, gy * G + G);
      for (var y = gy * G; y < y1; y++) for (var x = gx * G; x < x1; x++) { var i = (b.y0 + y) * pl.w + b.x0 + x; if (pl.sig[i] === 0 && pl.low[i] !== p + 1) m = Math.max(m, pl.mag[i]); }
      return m;
    }
    function run(planes, pmax, c, maxSteps) {
      var cx = new Ctxs(), steps = 0;
      function stop() { if (maxSteps >= 0 ? steps >= maxSteps : c.full()) return true; steps++; return false; }
      for (var p = pmax; p >= 0; p--) {
        var k, pl, bi, b, x, y, i, gw, gh, gx, gy, gi, gs, want, ci;
        for (k = 0; k < planes.length; k++) {
          pl = planes[k];
          for (bi = 0; bi < pl.bands.length; bi++) {
            if (!pl.bandOn[bi]) continue;
            b = pl.bands[bi]; gw = Math.ceil(b.w / G);
            for (y = 0; y < b.h; y++) for (x = 0; x < b.w; x++) {
              i = (b.y0 + y) * pl.w + b.x0 + x;
              if (pl.sig[i] !== 0 || !hasSigNb(pl, b, x, y, i)) continue;
              if (stop()) return steps;
              codeSig(pl, b, bi, x, y, i, p, c, cx, Math.floor(y / G) * gw + Math.floor(x / G));
            }
          }
        }
        for (k = 0; k < planes.length; k++) {
          pl = planes[k]; ci = pl.chroma ? 1 : 0;
          for (bi = 0; bi < pl.bands.length; bi++) {
            if (!pl.bandOn[bi]) continue;
            b = pl.bands[bi];
            for (y = 0; y < b.h; y++) for (x = 0; x < b.w; x++) {
              i = (b.y0 + y) * pl.w + b.x0 + x;
              if (pl.sig[i] === 0 || pl.low[i] <= p + 1) continue;
              if (stop()) return steps;
              want = pl.mag ? (pl.mag[i] >> p) & 1 : 0;
              var r = c.bit(cx.ref[ci * 2 + pl.firstRef[i]], want);
              pl.firstRef[i] = 0;
              if (r === 1) pl.rec[i] |= 1 << p;
              pl.low[i] = p + 1;
            }
          }
        }
        for (k = 0; k < planes.length; k++) {
          pl = planes[k]; ci = pl.chroma ? 1 : 0;
          for (bi = 0; bi < pl.bands.length; bi++) {
            b = pl.bands[bi];
            if (!pl.bandOn[bi]) {
              if (stop()) return steps;
              want = pl.mag ? ((bandMax(pl, b) >> p) > 0 ? 1 : 0) : 0;
              var on = c.bit(cx.band[ci * 8 + Math.min(7, b.level * 2 - (b.orient === 3 ? 1 : 0) + (b.orient === 0 ? 1 : 0))], want);
              if (on === 0) continue;
              pl.bandOn[bi] = 1;
            }
            var og = b.orient === 0 ? 0 : (b.orient === 3 ? 2 : 1);
            gw = Math.ceil(b.w / G); gh = Math.ceil(b.h / G); gs = pl.grpSig[bi];
            for (gy = 0; gy < gh; gy++) for (gx = 0; gx < gw; gx++) {
              gi = gy * gw + gx;
              if (gs[gi] === 0) {
                if (stop()) return steps;
                var nb = (gx > 0 && gs[gi - 1] > 0 ? 1 : 0) + (gy > 0 && gs[gi - gw] > 0 ? 1 : 0), par = 0;
                if (b.parent) { var pb = b.parent, ppx = Math.min(pb.w - 1, Math.floor(gx * G / 2)), ppy = Math.min(pb.h - 1, Math.floor(gy * G / 2)); par = pl.sig[(pb.y0 + ppy) * pl.w + pb.x0 + ppx]; }
                want = pl.mag ? ((groupMaxUncoded(pl, b, gx, gy, p) >> p) > 0 ? 1 : 0) : 0;
                var any = c.bit(cx.grp[((ci * 3 + og) * 3 + nb) * 2 + par], want);
                if (any === 0) continue;
              }
              var x1 = Math.min(b.w, gx * G + G), y1 = Math.min(b.h, gy * G + G);
              for (y = gy * G; y < y1; y++) for (x = gx * G; x < x1; x++) {
                i = (b.y0 + y) * pl.w + b.x0 + x;
                if (pl.sig[i] !== 0 || pl.low[i] === p + 1) continue;
                if (stop()) return steps;
                codeSig(pl, b, bi, x, y, i, p, c, cx, gi);
              }
            }
          }
        }
      }
      return steps;
    }
    function prepare(src, sw, sh, w, h, color) {
      var rgb = resize(src, sw, sh, w, h), i, np = color ? 3 : 1;
      var pr = { w: w, h: h, color: color, coef: [], dims: [] };
      var Y = new Float64Array(w * h);
      for (i = 0; i < w * h; i++) Y[i] = 0.299 * rgb[0][i] + 0.587 * rgb[1][i] + 0.114 * rgb[2][i] - 128;
      pr.coef.push(Y); pr.dims.push(w, h);
      if (color) {
        var cw = w / 2, ch = h / 2, cb = new Float64Array(cw * ch), cr = new Float64Array(cw * ch);
        for (var y = 0; y < ch; y++) for (var x = 0; x < cw; x++) {
          var sb = 0, sr = 0;
          for (var dy = 0; dy < 2; dy++) for (var dx = 0; dx < 2; dx++) {
            var j = (y * 2 + dy) * w + x * 2 + dx, R = rgb[0][j], Gg = rgb[1][j], B = rgb[2][j];
            sb += -0.168736 * R - 0.331264 * Gg + 0.5 * B;
            sr += 0.5 * R - 0.418688 * Gg - 0.081312 * B;
          }
          cb[y * cw + x] = sb / 4; cr[y * cw + x] = sr / 4;
        }
        pr.coef.push(cb, cr); pr.dims.push(cw, ch, cw, ch);
      }
      var maxMag = 1;
      for (var k = 0; k < np; k++) {
        var pw = pr.dims[k * 2], ph = pr.dims[k * 2 + 1], lev = levelsFor(pw, ph);
        fwd2(pr.coef[k], pw, ph, lev);
        var bs = bands(pw, ph, lev), wgt = k === 0 ? 1 : CW;
        for (var q = 0; q < bs.length; q++) {
          var b = bs[q];
          for (var yy = 0; yy < b.h; yy++) for (var xx = 0; xx < b.w; xx++) {
            var ii = (b.y0 + yy) * pw + b.x0 + xx;
            pr.coef[k][ii] *= b.norm * wgt * 2;
            maxMag = Math.max(maxMag, Math.floor(Math.abs(pr.coef[k][ii])));
          }
        }
      }
      var pm = 0;
      while ((2 << pm) <= maxMag && pm < 15) pm++;
      pr.pmax = pm;
      return pr;
    }
    function planesFor(w, h, color) { return color ? [newPl(w, h, false), newPl(w / 2, h / 2, true), newPl(w / 2, h / 2, true)] : [newPl(w, h, false)]; }
    function attach(pls, pr) {
      for (var k = 0; k < pls.length; k++) {
        var pl = pls[k], n = pl.w * pl.h, c = pr.coef[k];
        pl.mag = new Int32Array(n); pl.neg = new Uint8Array(n);
        for (var i = 0; i < n; i++) { pl.mag[i] = Math.floor(Math.abs(c[i])); pl.neg[i] = c[i] < 0 ? 1 : 0; }
      }
    }
    function reconstruct(planes, w, h, color) {
      var v = [], k;
      for (k = 0; k < planes.length; k++) {
        var pl = planes[k], a = new Float64Array(pl.w * pl.h), wgt = k === 0 ? 1 : CW;
        for (var q = 0; q < pl.bands.length; q++) {
          var b = pl.bands[q];
          for (var y = 0; y < b.h; y++) for (var x = 0; x < b.w; x++) {
            var i = (b.y0 + y) * pl.w + b.x0 + x;
            if (!pl.sig[i]) continue;
            var lowPlane = pl.low[i] - 1, m = pl.rec[i] + (lowPlane > 0 ? REC * (1 << lowPlane) : REC);
            a[i] = (pl.sgn[i] ? -m : m) / (b.norm * wgt * 2);
          }
        }
        inv2(a, pl.w, pl.h, pl.levels);
        v.push(a);
      }
      var argb = new Int32Array(w * h), cw = w / 2, ch = h / 2;
      for (var yy = 0; yy < h; yy++) for (var xx = 0; xx < w; xx++) {
        var Yv = v[0][yy * w + xx] + 128, cb = 0, cr = 0;
        if (color) {
          var fx = Math.max(0, Math.min(cw - 1, (xx + 0.5) / 2 - 0.5)), fy = Math.max(0, Math.min(ch - 1, (yy + 0.5) / 2 - 0.5));
          var x0 = Math.floor(fx), y0 = Math.floor(fy), x1 = Math.min(cw - 1, x0 + 1), y1 = Math.min(ch - 1, y0 + 1), ax = fx - x0, ay = fy - y0;
          cb = (v[1][y0 * cw + x0] * (1 - ax) + v[1][y0 * cw + x1] * ax) * (1 - ay) + (v[1][y1 * cw + x0] * (1 - ax) + v[1][y1 * cw + x1] * ax) * ay;
          cr = (v[2][y0 * cw + x0] * (1 - ax) + v[2][y0 * cw + x1] * ax) * (1 - ay) + (v[2][y1 * cw + x0] * (1 - ax) + v[2][y1 * cw + x1] * ax) * ay;
        }
        var r = clamp(Yv + 1.402 * cr), g = clamp(Yv - 0.344136 * cb - 0.714136 * cr), bl = clamp(Yv + 1.772 * cb);
        argb[yy * w + xx] = (0xFF000000 | (r << 16) | (g << 8) | bl);
      }
      return { w: w, h: h, color: color, argb: argb };
    }
    function startEnc() { var e = new Enc(); e.bits(TYPE_IMAGE, TYPE_BITS); e.bits(1, 1); return e; }
    function encodeTo(pr, steps) {
      var e = startEnc();
      e.bits(pr.w / 8 - 1, 5); e.bits(pr.h / 8 - 1, 5); e.bits(pr.color ? 1 : 0, 1); e.bits(pr.pmax, 4); e.bits(steps, D_BITS);
      var pls = planesFor(pr.w, pr.h, pr.color); attach(pls, pr);
      run(pls, pr.pmax, new EncC(e, Infinity), steps);
      e.finish();
      return e.out;
    }
    function encodeBudget(pr, budget) {
      var probe = startEnc();
      probe.bits(0, 5 + 5 + 1 + 4 + D_BITS);
      var pls = planesFor(pr.w, pr.h, pr.color); attach(pls, pr);
      var steps = run(pls, pr.pmax, new EncC(probe, budget - 2), -1);
      steps = Math.min(steps, (1 << D_BITS) - 1);
      for (;;) {
        var o = encodeTo(pr, steps);
        if (o.n <= budget || steps === 0) return o;
        steps = Math.max(0, steps - Math.max(8, Math.floor(steps / 200)));
      }
    }
    function decode(d) {
      var w = (d.bits(5) + 1) * 8, h = (d.bits(5) + 1) * 8, color = d.bits(1) === 1, pmax = d.bits(4), steps = d.bits(D_BITS);
      var pls = planesFor(w, h, color);
      run(pls, pmax, new DecC(d), steps);
      return reconstruct(pls, w, h, color);
    }
    var SIDES = [256, 224, 192, 176, 160, 144, 128, 112, 96, 80, 64, 48, 32];
    function fit(src, sw, sh, parts, color) {
      var budget = parts * PAYLOAD_BITS, rw, rh;
      if (sw >= sh) { rw = Math.min(sw, 192); rh = Math.max(1, Math.floor(rw * sh / sw)); }
      else { rh = Math.min(sh, 192); rw = Math.max(1, Math.floor(rh * sw / sh)); }
      var ref = resize(src, sw, sh, rw, rh), best = null, seen = {};
      for (var si = 0; si < SIDES.length; si++) {
        var side = SIDES[si], w, h;
        if (sw >= sh) { w = side; h = Math.round(side * sh / sw / 16) * 16; } else { h = side; w = Math.round(side * sw / sh / 16) * 16; }
        w = Math.max(16, Math.min(256, w)); h = Math.max(16, Math.min(256, h));
        if (seen[w + 'x' + h]) continue;
        seen[w + 'x' + h] = 1;
        var pr = prepare(src, sw, sh, w, h, color), o = encodeBudget(pr, budget);
        var d = new Dec(o.bits(), o.n); d.bits(TYPE_BITS + 1);
        var pic = decode(d), ps = psnr(ref, rw, rh, pic);
        if (!best || ps > best.psnr) best = { stream: o.bits().slice(), bits: o.n, w: w, h: h, color: color, preview: pic, psnr: ps };
      }
      return best;
    }
    return { decode: decode, fit: fit };
  })();

  /** Автоуменьшатор: вейвлет и DCT, берём лучший (при близком результате — вейвлет). */
  function fitImage(src, sw, sh, parts, color) {
    var w = W.fit(src, sw, sh, parts, color), d = fitDct(src, sw, sh, parts, color);
    if (!w) return d;
    if (!d) return w;
    return d.psnr > w.psnr + 0.3 ? d : w;
  }

  // ---------------- голос (порт ZxVoice.java) ----------------
  var VOICE = { MODE_700C: 0, MODE_1300: 1, CODEC2_MODE: [8, 4], BITS: [28, 52], BYTES: [4, 7], SAMPLES: 320, RATE: 8000, MAX_FRAMES: 2047 };
  function VBin() { this.c0 = 1; this.c1 = 1; }
  VBin.prototype.p0 = function () { var p = Math.floor(4096 * this.c0 / (this.c0 + this.c1)); return Math.max(16, Math.min(4080, p)); };
  VBin.prototype.update = function (bit) {
    if (bit === 0) this.c0 += 2; else this.c1 += 2;
    if (this.c0 + this.c1 > 120) { this.c0 = (this.c0 + 1) >> 1; this.c1 = (this.c1 + 1) >> 1; }
  };
  function vbit(f, i) { return (f[i >> 3] >> (7 - (i & 7))) & 1; }
  function voiceEncode(e, v) {
    var nb = VOICE.BITS[v.mode], n = Math.min(v.frames.length, VOICE.MAX_FRAMES), bins = [], i, k;
    e.bits(v.mode, 1); e.bits(n, 11);
    for (i = 0; i < nb; i++) bins.push([new VBin(), new VBin()]);
    var prev = new Uint8Array(VOICE.BYTES[v.mode]);
    for (k = 0; k < n; k++) {
      var f = v.frames[k];
      for (i = 0; i < nb; i++) {
        var bit = vbit(f, i), b = bins[i][vbit(prev, i)], p = b.p0();
        if (bit === 0) e.encode(0, p, 4096); else e.encode(p, 4096, 4096);
        b.update(bit);
      }
      prev = f;
    }
  }
  function voiceDecode(d) {
    var v = { mode: d.bits(1) }, n = d.bits(11), nb = VOICE.BITS[v.mode], bins = [], i, k;
    for (i = 0; i < nb; i++) bins.push([new VBin(), new VBin()]);
    v.frames = [];
    var prev = new Uint8Array(VOICE.BYTES[v.mode]);
    for (k = 0; k < n; k++) {
      var f = new Uint8Array(VOICE.BYTES[v.mode]);
      for (i = 0; i < nb; i++) {
        var b = bins[i][vbit(prev, i)], p = b.p0(), bit = d.target(4096) < p ? 0 : 1;
        if (bit === 0) d.consume(0, p, 4096); else d.consume(p, 4096, 4096);
        b.update(bit);
        if (bit) f[i >> 3] |= 0x80 >> (i & 7);
      }
      v.frames.push(f); prev = f;
      if (d.overrun()) throw new Error('голос повреждён');
    }
    return v;
  }
  /** Убрать тишину (порт ZxVoice.trimSilence). pcm — Int16Array 8000 Гц. */
  function trimSilence(pcm) {
    var fl = 160, nf = Math.floor(pcm.length / fl), k, i;
    if (nf < 3) return pcm;
    var en = new Float64Array(nf), max = 1;
    for (k = 0; k < nf; k++) { var s = 0; for (i = 0; i < fl; i++) { var v = pcm[k * fl + i]; s += v * v; } en[k] = Math.sqrt(s / fl); max = Math.max(max, en[k]); }
    var sorted = Array.prototype.slice.call(en).sort(function (a, b) { return a - b; });
    var th = Math.max(sorted[Math.floor(nf / 10)] * 3, max * 0.04), keep = new Uint8Array(nf);
    for (k = 0; k < nf; k++) if (en[k] > th) for (var j = Math.max(0, k - 5); j <= Math.min(nf - 1, k + 5); j++) keep[j] = 1;
    var out = new Int16Array(pcm.length), o = 0, run = 0, started = false;
    for (k = 0; k < nf; k++) {
      if (keep[k]) { started = true; run = 0; }
      else { if (!started) continue; run++; if (run > 10) continue; }
      out.set(pcm.subarray(k * fl, (k + 1) * fl), o); o += fl;
    }
    var tail = Math.min(run, 10);
    while (o >= fl && tail > 5) { o -= fl; tail--; }
    return out.slice(0, Math.max(o, fl));
  }

  // ---------------- общий API ----------------
  function Codec(corpus, formulaCorpus) {
    this.model = new TextModel(corpus, 3, 2);
    this.formula = new TextModel(formulaCorpus || '', 3, 2);
  }
  function start(type) { var e = new Enc(); e.bits(type, TYPE_BITS); return e; }
  Codec.prototype.encodeText = function (text) { var e = start(TYPE_TEXT); this.model.compress(e, normalize(text)); e.finish(); return pack(e.out.bits(), e.out.n); };
  Codec.prototype.bitLength = function (text) { var e = start(TYPE_TEXT); this.model.compress(e, normalize(text)); e.finish(); return e.out.n; };
  Codec.prototype.encodeFormula = function (f) { var e = start(TYPE_FORMULA); this.formula.compress(e, f); e.finish(); return pack(e.out.bits(), e.out.n); };
  Codec.prototype.formulaBitLength = function (f) { var e = start(TYPE_FORMULA); this.formula.compress(e, f); e.finish(); return e.out.n; };
  Codec.prototype.encodeBeacon = function (name, platform) { var e = start(TYPE_BEACON); e.bits(platform, 2); this.model.compress(e, normalize(name)); e.finish(); return pack(e.out.bits(), e.out.n); };
  Codec.prototype.voiceStream = function (v) { var e = start(TYPE_VOICE); voiceEncode(e, v); e.finish(); return { bits: e.out.bits().slice(), n: e.out.n }; };
  Codec.prototype.encodeVoice = function (v) { var s = this.voiceStream(v); return pack(s.bits, s.n); };
  Codec.prototype.encodePicture = function (fit) { return pack(fit.stream, fit.bits); };
  /** Расшифровать поток: {type, text|picture|voice, platform}. version: 2 или 3. */
  Codec.prototype.decodeStream = function (bits, n, version) {
    var d = new Dec(bits, n), r = {};
    if (version === 2) {
      r.type = d.bits(1);
      if (r.type === TYPE_TEXT) r.text = this.model.decompress(d); else r.picture = decodeImage(d);
      return r;
    }
    r.type = d.bits(TYPE_BITS);
    if (r.type === TYPE_TEXT) r.text = this.model.decompress(d);
    else if (r.type === TYPE_IMAGE) r.picture = d.bits(1) === 1 ? W.decode(d) : decodeImage(d);
    else if (r.type === TYPE_FORMULA) r.text = this.formula.decompress(d);
    else if (r.type === TYPE_VOICE) r.voice = voiceDecode(d);
    else if (r.type === TYPE_BEACON) { r.platform = d.bits(2); r.text = this.model.decompress(d); }
    else throw new Error('неизвестный тип ' + r.type);
    return r;
  };
  Codec.prototype.decodeFrames = function (list) {
    var frs = [], got, i;
    for (i = 0; i < list.length; i++) {
      var fr = typeof list[i] === 'string' ? parseFrame(list[i]) : list[i];
      if (!fr || !fr.payload) throw new Error('битый кадр');
      frs.push(fr);
    }
    got = new Array(frs[0].total);
    for (i = 0; i < frs.length; i++) got[frs[i].index] = frs[i].payload;
    for (i = 0; i < got.length; i++) if (!got[i]) throw new Error('не все части');
    var all = joinPayloads(got);
    return this.decodeStream(all, all.length, frs[0].version);
  };

  var ZX = {
    VERSION: VERSION, PAYLOAD_BITS: PAYLOAD_BITS, MAX_PARTS: MAX_PARTS, TYPE_BITS: TYPE_BITS,
    TYPE_TEXT: TYPE_TEXT, TYPE_IMAGE: TYPE_IMAGE, TYPE_FORMULA: TYPE_FORMULA, TYPE_VOICE: TYPE_VOICE, TYPE_BEACON: TYPE_BEACON,
    PLATFORM_ANDROID: PLATFORM_ANDROID, PLATFORM_IPHONE: PLATFORM_IPHONE, PLATFORM_WEB: PLATFORM_WEB, VOICE: VOICE,
    Codec: Codec, parseFrame: parseFrame, findFrames: findFrames, looksLikeFrame: looksLikeFrame, joinPayloads: joinPayloads, pack: pack,
    partsFor: partsFor, plainSmsCount: plainSmsCount, fitImage: fitImage, upscale: upscale, zxify: zxify, normalize: normalize, trimSilence: trimSilence
  };
  if (typeof module !== 'undefined' && module.exports) module.exports = ZX;
  else root.ZX = ZX;
})(typeof window !== 'undefined' ? window : this);
