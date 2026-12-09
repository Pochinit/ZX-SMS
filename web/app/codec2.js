/* Codec2 (LGPL 2.1, David Rowe и др.) в WebAssembly для ZX-SMS. Приложение создал GeX, г. Севастополь, 2026. */
(function (root) {
  'use strict';
  var inst = null, loading = null;
  function stubs() {
    var mem = function () { return inst.exports.memory; };
    return {
      wasi_snapshot_preview1: {
        fd_write: function (fd, iovs, iovsLen, nwritten) {
          var v = new DataView(mem().buffer), n = 0;
          for (var i = 0; i < iovsLen; i++) n += v.getUint32(iovs + i * 8 + 4, true);
          v.setUint32(nwritten, n, true);
          return 0;
        },
        fd_close: function () { return 0; },
        fd_seek: function () { return 0; },
        fd_prestat_get: function () { return 8; },          // EBADF: нет файловой системы
        fd_prestat_dir_name: function () { return 8; },
        proc_exit: function (c) { throw new Error('codec2 exit ' + c); }
      }
    };
  }
  /** Загрузить codec2.wasm (из того же каталога) или из переданных байтов. */
  function load(bytesOrUrl) {
    if (inst) return Promise.resolve();
    if (loading) return loading;
    var p = (typeof bytesOrUrl === 'string' || !bytesOrUrl)
      ? fetch(bytesOrUrl || 'codec2.wasm').then(function (r) { return r.arrayBuffer(); })
      : Promise.resolve(bytesOrUrl);
    loading = p.then(function (buf) { return WebAssembly.instantiate(buf, stubs()); }).then(function (r) {
      inst = r.instance || r;
      if (inst.exports._initialize) inst.exports._initialize();
    });
    return loading;
  }
  /** PCM Int16Array (8000 Гц) -> массив кадров Uint8Array. mode: 8 = 700C, 4 = 1300. */
  function encode(mode, pcm) {
    var e = inst.exports, spf = e.zx_samples_per_frame(mode), bpf = e.zx_bytes_per_frame(mode);
    var maxF = Math.ceil(pcm.length / spf);
    var pIn = e.zx_malloc(pcm.length * 2 + 2), pOut = e.zx_malloc(maxF * bpf + 1);
    new Int16Array(e.memory.buffer, pIn, pcm.length).set(pcm);
    var f = e.zx_encode(mode, pIn, pcm.length, pOut, maxF);
    var all = new Uint8Array(e.memory.buffer, pOut, f * bpf), frames = [];
    for (var k = 0; k < f; k++) frames.push(all.slice(k * bpf, (k + 1) * bpf));
    e.zx_free(pIn); e.zx_free(pOut);
    return frames;
  }
  /** Массив кадров -> PCM Int16Array (8000 Гц). */
  function decode(mode, frames) {
    var e = inst.exports, spf = e.zx_samples_per_frame(mode), bpf = e.zx_bytes_per_frame(mode);
    var n = frames.length, pIn = e.zx_malloc(n * bpf + 1), pOut = e.zx_malloc(n * spf * 2 + 2);
    var inb = new Uint8Array(e.memory.buffer, pIn, n * bpf);
    for (var k = 0; k < n; k++) inb.set(frames[k], k * bpf);
    var s = e.zx_decode(mode, pIn, n, pOut);
    var pcm = new Int16Array(e.memory.buffer, pOut, s).slice();
    e.zx_free(pIn); e.zx_free(pOut);
    return pcm;
  }
  var api = { load: load, encode: encode, decode: decode, ready: function () { return !!inst; } };
  if (typeof module !== 'undefined' && module.exports) module.exports = api; else root.Codec2 = api;
})(typeof window !== 'undefined' ? window : this);
