/*
 * Формулы ZX-SMS: линейная запись -> вёрстка как в учебнике (порт ZxMath.java).
 * Приложение создал GeX, г. Севастополь, 2026.
 */
(function (root) {
  'use strict';
  var GREEK = {}, FUNCS = {}, REL = {};
  (function () {
    var g = ['alpha', 'α', 'beta', 'β', 'gamma', 'γ', 'delta', 'δ', 'epsilon', 'ε', 'zeta', 'ζ', 'eta', 'η', 'theta', 'θ',
      'iota', 'ι', 'kappa', 'κ', 'lambda', 'λ', 'mu', 'μ', 'nu', 'ν', 'xi', 'ξ', 'pi', 'π', 'rho', 'ρ', 'sigma', 'σ',
      'tau', 'τ', 'phi', 'φ', 'chi', 'χ', 'psi', 'ψ', 'omega', 'ω', 'Gamma', 'Γ', 'Delta', 'Δ', 'Theta', 'Θ', 'Lambda', 'Λ',
      'Pi', 'Π', 'Sigma', 'Σ', 'Phi', 'Φ', 'Psi', 'Ψ', 'Omega', 'Ω', 'inf', '∞'];
    for (var i = 0; i < g.length; i += 2) GREEK[g[i]] = g[i + 1];
    ['sin', 'cos', 'tg', 'ctg', 'tan', 'cot', 'arcsin', 'arccos', 'arctg', 'arcctg', 'arctan', 'sh', 'ch', 'th', 'log', 'ln', 'lg', 'exp',
      'max', 'min', 'sgn', 'det', 'mod', 'gcd', 'lcm', 'НОД', 'НОК'].forEach(function (f) { FUNCS[f] = 1; });
    var r = ['=', '=', '<', '<', '>', '>', '<=', '≤', '>=', '≥', '!=', '≠', '~=', '≈', '->', '→'];
    for (i = 0; i < r.length; i += 2) REL[r[i]] = r[i + 1];
  })();
  var has = function (o, k) { return Object.prototype.hasOwnProperty.call(o, k); };
  function isDigit(c) { return c >= '0' && c <= '9'; }
  function isLetter(c) { return /\p{L}/u.test(c); }

  function lex(s) {
    var out = [], i = 0, sp = false;
    while (i < s.length) {
      var c = s.charAt(i);
      if (c === ' ' || c === '\t' || c === '\n') { sp = true; i++; continue; }
      var j;
      if (isDigit(c) || (c === '.' && i + 1 < s.length && isDigit(s.charAt(i + 1)))) {
        j = i;
        while (j < s.length && (isDigit(s.charAt(j)) || (s.charAt(j) === '.' && j + 1 < s.length && isDigit(s.charAt(j + 1))))) j++;
        out.push({ t: s.slice(i, j), kind: 0, sp: sp }); i = j;
      } else if (isLetter(c)) {
        j = i;
        while (j < s.length && isLetter(s.charAt(j))) j++;
        out.push({ t: s.slice(i, j), kind: 1, sp: sp }); i = j;
      } else {
        var two = s.substr(i, 2), three = s.substr(i, 3), op;
        if (three === '...') op = three;
        else if (['<=', '>=', '!=', '~=', '->', '+-', '-+'].indexOf(two) >= 0) op = two;
        else op = c;
        out.push({ t: op, kind: 2, sp: sp }); i += op.length;
      }
      sp = false;
    }
    return out;
  }

  function N(kind, text) { return { kind: kind, text: text, kids: [] }; }
  function add(n, k) { n.kids.push(k); return n; }
  function row() {
    var r = N('row', null);
    for (var i = 0; i < arguments.length; i++) { var n = arguments[i]; if (n.kind === 'row' && n.text === null) r.kids = r.kids.concat(n.kids); else r.kids.push(n); }
    return r;
  }
  function strip(n) { return (n.kind === 'paren' && n.text === '()') ? n.kids[0] : n; }
  function endsWithNum(n) { if (n.kind === 'num') return true; if (n.kind === 'row' && n.kids.length) return endsWithNum(n.kids[n.kids.length - 1]); return false; }
  function startsWithLetter(n) {
    if (['id', 'id0', 'fn', 'fnapp', 'sqrt', 'paren'].indexOf(n.kind) >= 0) return true;
    if (n.kind === 'sup' || n.kind === 'sub') return startsWithLetter(n.kids[0]);
    if (n.kind === 'row' && n.kids.length) return startsWithLetter(n.kids[0]);
    return false;
  }
  function simple(n) {
    if (n.kind === 'num' || n.kind === 'id' || n.kind === 'id0') return true;
    if (n.kind === 'sup' || n.kind === 'sub') return simple(n.kids[0]);
    if (n.kind === 'row' && n.text === null) {
      for (var i = 0; i < n.kids.length; i++) if (['num', 'id', 'id0', 'gap', 'sup', 'sub'].indexOf(n.kids[i].kind) < 0) return false;
      return n.kids.length <= 3;
    }
    return false;
  }

  function Parser(t) { this.t = t; this.p = 0; }
  var P = Parser.prototype;
  P.peek = function () { return this.p < this.t.length ? this.t[this.p] : null; };
  P.is = function (s) { var k = this.peek(); return !!k && k.kind === 2 && k.t === s; };
  P.relation = function () {
    var r = N('row', null); add(r, this.additive());
    for (;;) {
      var k = this.peek();
      if (!k || k.kind !== 2 || !has(REL, k.t)) break;
      this.p++; add(r, N('op', REL[k.t])); add(r, this.additive());
    }
    return r.kids.length === 1 ? r.kids[0] : r;
  };
  P.additive = function () {
    var r = N('row', null), o;
    if (this.is('-') || this.is('+') || this.is('+-') || this.is('-+')) {
      o = this.peek().t; this.p++;
      add(r, N('pre', o === '+-' ? '±' : o === '-+' ? '∓' : o === '-' ? '−' : '+'));
    }
    add(r, this.term());
    while (this.is('+') || this.is('-') || this.is('+-') || this.is('-+')) {
      o = this.peek().t; this.p++;
      add(r, N('op', o === '+' ? '+' : o === '-' ? '−' : o === '+-' ? '±' : '∓'));
      add(r, this.term());
    }
    return r.kids.length === 1 ? r.kids[0] : r;
  };
  P.startsPrimary = function () {
    var k = this.peek();
    if (!k) return false;
    if (k.kind !== 2) return true;
    return k.t === '(' || k.t === '[' || k.t === '|' || k.t === '...';
  };
  P.mul = function (a, b, explicit) {
    var dot = explicit && !(endsWithNum(a) && startsWithLetter(b));
    return dot ? row(a, N('op', '·'), b) : row(a, N('gap', null), b);
  };
  P.term = function () {
    var acc = this.postfix(), r;
    for (;;) {
      if (this.is('*')) { this.p++; r = this.postfix(); acc = this.mul(acc, r, true); }
      else if (this.is('/')) { this.p++; r = this.postfix(); acc = add(add(N('frac', null), strip(acc)), strip(r)); }
      else if (this.is(':')) { this.p++; r = this.postfix(); acc = row(acc, N('op', ':'), r); }
      else if (this.startsPrimary() && !this.is('|')) { r = this.postfix(); acc = this.mul(acc, r, false); }
      else break;
    }
    return acc;
  };
  P.neg = function () { this.p++; return row(N('pre', '−'), this.primary()); };
  P.unary = function () { return this.is('-') ? this.neg() : this.primary(); };
  P.postfix = function () {
    var base = this.unary(), e;
    for (;;) {
      if (this.is('^')) {
        this.p++; e = this.is('-') ? this.neg() : this.primary();
        if (base.kind === 'fnapp') base.kids[0] = add(add(N('sup', null), base.kids[0]), strip(e));
        else base = add(add(N('sup', null), base), strip(e));
      } else if (this.is('_')) { this.p++; e = this.primary(); base = add(add(N('sub', null), base), strip(e)); }
      else if (this.is('!')) { this.p++; base = row(base, N('id0', '!')); }
      else if (this.is("'")) { this.p++; base = row(base, N('id0', '′')); }
      else if (this.is('%')) { this.p++; base = row(base, N('id0', '%')); }
      else break;
    }
    return base;
  };
  P.args = function () {
    var a = [];
    this.p++;
    if (this.is(')')) { this.p++; return a; }
    for (;;) {
      a.push(this.relation());
      if (this.is(',')) { this.p++; continue; }
      if (this.is(')')) this.p++;
      break;
    }
    return a;
  };
  P.primary = function () {
    var k = this.peek();
    if (!k) return N('id0', '');
    if (k.kind === 0) {
      this.p++;
      var nx = this.peek();
      if (nx && nx.kind === 1 && nx.t === 'deg' && !nx.sp) { this.p++; return N('num', k.t + '°'); }
      return N('num', k.t);
    }
    if (k.kind === 1) {
      this.p++;
      var name = k.t;
      if (this.is('(') && !this.peek().sp) return this.call(name, this.args());
      if (name === 'in') return N('op', '∈');
      if (has(GREEK, name)) return N('id0', GREEK[name]);
      if (has(FUNCS, name)) return N('fn', name);
      if (name === 'deg') return N('id0', '°');
      return N('id', name);
    }
    var s = k.t;
    if (s === '(' || s === '[') {
      this.p++;
      var inner = this.relation(), more = [];
      while (this.is(',')) { this.p++; more.push(this.relation()); }
      var close = s === '(' ? ')' : ']';
      if (this.is(')') || this.is(']')) { close = this.peek().t; this.p++; }
      var par = N('paren', s + close);
      if (!more.length) add(par, inner);
      else {
        var rr = add(N('row', null), inner);
        more.forEach(function (m) { add(rr, N('op', ',')); add(rr, m); });
        add(par, rr);
      }
      return par;
    }
    if (s === '|') { this.p++; var in2 = this.relation(); if (this.is('|')) this.p++; return add(N('abs', null), in2); }
    if (s === '...') { this.p++; return N('id0', '…'); }
    this.p++;
    return N('op', s);
  };
  P.wrapArg = function (a) { return simple(a) ? a : add(N('paren', '()'), a); };
  P.generic = function (name, a) {
    var base = has(GREEK, name) ? N('id0', GREEK[name]) : has(FUNCS, name) ? N('fn', name) : N('id', name), inner = N('row', null);
    for (var i = 0; i < a.length; i++) { if (i > 0) add(inner, N('op', ',')); add(inner, a[i]); }
    return row(base, add(N('paren', '()'), inner));
  };
  P.call = function (name, a) {
    if (name === 'sqrt' && a.length >= 1) return add(N('sqrt', null), a[0]);
    if (name === 'root' && a.length >= 2) return add(add(N('root', null), a[0]), a[1]);
    if (name === 'abs' && a.length >= 1) return add(N('abs', null), a[0]);
    if (name === 'frac' && a.length >= 2) return add(add(N('frac', null), a[0]), a[1]);
    if (name === 'sum' || name === 'prod' || name === 'int') {
      var b = N('big', name === 'sum' ? 'Σ' : name === 'prod' ? 'Π' : '∫');
      if (a.length >= 3) { add(b, a[0]); add(b, a[1]); add(b, a[2]); }
      else if (a.length === 1) { add(b, N('id0', '')); add(b, N('id0', '')); add(b, a[0]); }
      else return this.generic(name, a);
      return b;
    }
    if (name === 'lim' && a.length >= 2) return add(add(N('lim', null), a[0]), a[1]);
    if (name === 'log' && a.length === 2) return add(add(N('fnapp', null), add(add(N('sub', null), N('fn', 'log')), a[0])), this.wrapArg(a[1]));
    if (has(FUNCS, name) && a.length === 1) return add(add(N('fnapp', null), N('fn', name)), this.wrapArg(a[0]));
    return this.generic(name, a);
  };

  function parse(s) {
    var p = new Parser(lex(s)), all = add(N('row', null), p.relation());
    while (p.peek()) {
      var k = p.peek(), before = p.p;
      if (k.kind === 2 && (k.t === ',' || k.t === ';')) { p.p++; add(all, N('op', k.t)); }
      else if (k.kind === 2 && has(REL, k.t)) { p.p++; add(all, N('op', REL[k.t])); }
      if (!p.peek()) break;
      add(all, p.relation());
      if (p.p === before) { var t = p.peek(); p.p++; add(all, N(t.kind === 0 ? 'num' : t.kind === 1 ? 'id' : 'op', t.t)); }
    }
    return all;
  }

  // ---------------- вёрстка ----------------
  function Box() { this.w = 0; this.asc = 0; this.desc = 0; this.ops = []; this.kids = []; }
  Box.prototype.place = function (b, dx, dy) { this.kids.push([b, dx, dy]); };
  Box.prototype.height = function () { return this.asc + this.desc; };
  Box.prototype.draw = function (pt, x, y) {
    for (var i = 0; i < this.ops.length; i++) {
      var o = this.ops[i];
      if (o[0] === 't') pt.text(o[1], x + o[2], y + o[3], o[4], o[5]);
      else if (o[0] === 'l') pt.line(x + o[1], y + o[2], x + o[3], y + o[4], o[5]);
      else { var xy = o[1].slice(); for (var j = 0; j < xy.length; j += 2) { xy[j] += x; xy[j + 1] += y; } pt.poly(xy, o[2]); }
    }
    for (i = 0; i < this.kids.length; i++) { var k = this.kids[i]; k[0].draw(pt, x + k[1], y + k[2]); }
  };
  function text(pt, s, size, style) { var b = new Box(); b.w = pt.width(s, size, style); b.asc = size * 0.75; b.desc = size * 0.25; b.ops.push(['t', s, 0, 0, size, style]); return b; }
  function hrow(parts) {
    var r = new Box(), x = 0;
    parts.forEach(function (b) { r.place(b, x, 0); x += b.w; r.asc = Math.max(r.asc, b.asc); r.desc = Math.max(r.desc, b.desc); });
    r.w = x;
    return r;
  }
  function fence(pt, inner, open, close, S) {
    var r = new Box(), lw = Math.max(1, S * 0.065);
    var top = -Math.max(inner.asc, S * 0.72) - S * 0.04, bot = Math.max(inner.desc, S * 0.22) + S * 0.04, fw = S * 0.32;
    drawFence(r, open, 0, fw, top, bot, lw, true);
    r.place(inner, fw, 0);
    drawFence(r, close, fw + inner.w, fw, top, bot, lw, false);
    r.w = fw * 2 + inner.w; r.asc = -top; r.desc = bot;
    return r;
  }
  function drawFence(r, c, x, fw, top, bot, lw, left) {
    var mid = (top + bot) / 2, a = fw * 0.25, b = fw * 0.75, xy;
    if (c === '|') xy = [x + fw / 2, top, x + fw / 2, bot];
    else if (c === '[' || c === ']') {
      var inn = left ? b : a, out = left ? a + fw * 0.15 : b - fw * 0.15;
      xy = [x + inn, top, x + out, top, x + out, bot, x + inn, bot];
    } else {
      var np = 17, tm = 0.96; xy = [];
      for (var i = 0; i < np; i++) {
        var th = -tm + 2 * tm * i / (np - 1);
        var y = mid + (bot - top) / 2 * Math.sin(th) / Math.sin(tm);
        var bulge = (Math.cos(th) - Math.cos(tm)) / (1 - Math.cos(tm));
        xy.push(left ? x + b - (b - a) * bulge : x + a + (b - a) * bulge, y);
      }
    }
    r.ops.push(['p', xy, lw]);
  }
  function layout(n, pt, S) {
    var k = n.kind, r, a, b, t, parts, i;
    switch (k) {
      case 'num': return text(pt, n.text, S, 0);
      case 'id': return text(pt, n.text, S, (n.text.length === 1 || n.text.length === 2) ? 1 : 0);
      case 'id0': return text(pt, n.text, S, /^[α-ωΑ-Ω]$/.test(n.text) ? 1 : 0);
      case 'fn': return text(pt, n.text, S, 0);
      case 'gap': r = new Box(); r.w = S * 0.12; return r;
      case 'op':
        t = text(pt, n.text, S, 0); r = new Box();
        var comma = n.text === ',', pad = comma ? S * 0.05 : S * 0.22;
        r.w = t.w + pad * (comma ? 1 : 2) + (comma ? S * 0.2 : 0); r.asc = t.asc; r.desc = t.desc;
        r.place(t, comma ? 0 : pad, 0);
        return r;
      case 'pre': t = text(pt, n.text, S, 0); t.w += S * 0.05; return t;
      case 'fnapp': { var g = new Box(); g.w = S * 0.12; return hrow([layout(n.kids[0], pt, S), g, layout(n.kids[1], pt, S)]); }
      case 'row': parts = []; for (i = 0; i < n.kids.length; i++) parts.push(layout(n.kids[i], pt, S)); return hrow(parts);
      case 'frac': {
        var s2 = Math.max(S * 0.6, S * 0.88);
        a = layout(n.kids[0], pt, s2); b = layout(n.kids[1], pt, s2); r = new Box();
        var pad2 = S * 0.15, w = Math.max(a.w, b.w) + pad2 * 2, axis = -S * 0.28, gap = S * 0.12;
        r.place(a, (w - a.w) / 2, axis - gap - a.desc);
        r.place(b, (w - b.w) / 2, axis + gap + b.asc);
        r.ops.push(['l', S * 0.05, axis, w - S * 0.05, axis, Math.max(1, S * 0.06)]);
        r.w = w + S * 0.1; r.asc = -axis + gap + a.desc + a.asc; r.desc = axis + gap + b.asc + b.desc;
        return r;
      }
      case 'sup': {
        var base = layout(n.kids[0], pt, S), e = layout(n.kids[1], pt, Math.max(S * 0.5, S * 0.68)); r = new Box();
        r.place(base, 0, 0);
        var dy = -Math.max(base.asc - e.asc * 0.45, S * 0.42) - e.desc * 0.3;
        r.place(e, base.w + S * 0.03, dy);
        r.w = base.w + e.w + S * 0.06; r.asc = Math.max(base.asc, -dy + e.asc); r.desc = Math.max(base.desc, dy + e.desc);
        return r;
      }
      case 'sub': {
        var base2 = layout(n.kids[0], pt, S), e2 = layout(n.kids[1], pt, Math.max(S * 0.5, S * 0.68)); r = new Box();
        r.place(base2, 0, 0);
        var dy2 = base2.desc + e2.asc * 0.35;
        r.place(e2, base2.w + S * 0.02, dy2);
        r.w = base2.w + e2.w + S * 0.06; r.asc = base2.asc; r.desc = Math.max(base2.desc, dy2 + e2.desc);
        return r;
      }
      case 'sqrt': case 'root': {
        var inner = layout(n.kids[k === 'sqrt' ? 0 : 1], pt, S), idx = k === 'root' ? layout(n.kids[0], pt, S * 0.55) : null; r = new Box();
        var lw = Math.max(1, S * 0.06), top = -inner.asc - S * 0.12, bot = inner.desc, x0 = idx ? Math.max(0, idx.w - S * 0.25) : 0, hook = S * 0.55;
        r.ops.push(['p', [x0, (top + bot) * 0.55 + S * 0.1, x0 + hook * 0.25, (top + bot) * 0.5, x0 + hook * 0.5, bot, x0 + hook, top, x0 + hook + inner.w + S * 0.15, top], lw]);
        r.place(inner, x0 + hook + S * 0.08, 0);
        if (idx) r.place(idx, 0, (top + bot) * 0.5 - S * 0.12);
        r.w = x0 + hook + inner.w + S * 0.25; r.asc = -top + lw; r.desc = inner.desc;
        return r;
      }
      case 'paren': return fence(pt, layout(n.kids[0], pt, S), n.text.charAt(0), n.text.length > 1 ? n.text.charAt(1) : ')', S);
      case 'abs': return fence(pt, layout(n.kids[0], pt, S), '|', '|', S);
      case 'big': {
        var lo = layout(n.kids[0], pt, S * 0.6), hi = layout(n.kids[1], pt, S * 0.6), body = layout(n.kids[2], pt, S);
        var integ = n.text === '∫', bs = integ ? S * 1.9 : S * 1.5, sym = text(pt, n.text, bs, 0); r = new Box();
        var symAsc = bs * 0.72, symDesc = bs * 0.22, cw;
        if (integ) {
          r.place(sym, 0, bs * 0.12);
          var lx = sym.w * 0.85;
          r.place(hi, lx, -symAsc + hi.asc * 0.6);
          r.place(lo, lx * 0.6, symDesc + lo.asc * 0.9);
          cw = Math.max(sym.w, lx + Math.max(hi.w, lo.w)) + S * 0.1;
        } else {
          cw = Math.max(sym.w, Math.max(lo.w, hi.w));
          r.place(sym, (cw - sym.w) / 2, bs * 0.08);
          r.place(hi, (cw - hi.w) / 2, -symAsc - hi.desc - S * 0.05);
          r.place(lo, (cw - lo.w) / 2, symDesc + lo.asc + S * 0.05);
        }
        r.place(body, cw + S * 0.12, 0);
        r.w = cw + S * 0.12 + body.w;
        r.asc = Math.max(body.asc, symAsc + (integ ? 0 : hi.height() + S * 0.05));
        r.desc = Math.max(body.desc, symDesc + lo.height() + S * 0.05);
        return r;
      }
      case 'lim': {
        var sub = layout(n.kids[0], pt, S * 0.6), bd = layout(n.kids[1], pt, S), l = text(pt, 'lim', S, 0); r = new Box();
        var cw2 = Math.max(l.w, sub.w);
        r.place(l, (cw2 - l.w) / 2, 0);
        r.place(sub, (cw2 - sub.w) / 2, l.desc + sub.asc);
        r.place(bd, cw2 + S * 0.2, 0);
        r.w = cw2 + S * 0.2 + bd.w; r.asc = Math.max(l.asc, bd.asc); r.desc = Math.max(l.desc + sub.height(), bd.desc);
        return r;
      }
      default: return text(pt, n.text || '', S, 0);
    }
  }

  /** Художник для canvas 2D. */
  function canvasPainter(g, color) {
    var font = function (size, style) { return (style === 1 ? 'italic ' : '') + size.toFixed(1) + 'px "Times New Roman", Times, Georgia, serif'; };
    return {
      width: function (s, size, style) { g.font = font(size, style); return g.measureText(s).width; },
      text: function (s, x, y, size, style) { g.font = font(size, style); g.fillStyle = color; g.fillText(s, x, y); },
      line: function (x1, y1, x2, y2, w) { g.strokeStyle = color; g.lineWidth = w; g.beginPath(); g.moveTo(x1, y1); g.lineTo(x2, y2); g.stroke(); },
      poly: function (xy, w) { g.strokeStyle = color; g.lineWidth = w; g.lineJoin = 'round'; g.lineCap = 'round'; g.beginPath(); g.moveTo(xy[0], xy[1]); for (var i = 2; i < xy.length; i += 2) g.lineTo(xy[i], xy[i + 1]); g.stroke(); }
    };
  }
  /** Нарисовать формулу в новый canvas (с учётом плотности экрана). */
  function toCanvas(formula, size, color, bg) {
    var probe = document.createElement('canvas').getContext('2d');
    var box = layout(parse(formula), canvasPainter(probe, color), size);
    var pad = size * 0.4, dpr = window.devicePixelRatio || 1;
    var cv = document.createElement('canvas'), w = Math.ceil(box.w + pad * 2), h = Math.ceil(box.height() + pad * 2);
    cv.width = w * dpr; cv.height = h * dpr; cv.style.width = w + 'px'; cv.style.height = h + 'px';
    var g = cv.getContext('2d'); g.scale(dpr, dpr);
    if (bg) { g.fillStyle = bg; g.fillRect(0, 0, w, h); }
    g.textBaseline = 'alphabetic';
    box.draw(canvasPainter(g, color), pad, pad + box.asc);
    return cv;
  }
  var api = { parse: parse, layout: layout, canvasPainter: canvasPainter, toCanvas: toCanvas };
  if (typeof module !== 'undefined' && module.exports) module.exports = api; else root.ZXMath = api;
})(typeof window !== 'undefined' ? window : this);
