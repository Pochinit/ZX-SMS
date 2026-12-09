# Codec2 для ZX-SMS
Codec2 — речевой кодек David Rowe и др., лицензия LGPL 2.1 (codec2-src.tar.gz, файл COPYING).
zxc2.c — мост ZX-SMS: JNI для Android (libzxc2.so) и экспорт для WebAssembly (codec2.wasm).

Сборка (Linux):
1. Хост: cd codec2 && mkdir build_host && cd build_host && cmake .. && make codec2   (генерирует codebook*.c)
2. Android NDK r27: clang --target=aarch64-linux-android23 -O2 -fPIC -shared -Icodec2/src -Icodec2/build_host/src -Icodec2/build_host zxc2.c <файлы из srcs.txt> -lm -o ../android/lib/arm64-v8a/libzxc2.so
   (так же armv7a-linux-androideabi23 и x86_64-linux-android23)
3. WebAssembly (wasi-sdk 24): clang --target=wasm32-wasi -O2 -nostartfiles -Wl,--no-entry -mexec-model=reactor
   -Wl,--export=zx_encode -Wl,--export=zx_decode -Wl,--export=zx_bytes_per_frame -Wl,--export=zx_samples_per_frame
   -Wl,--export=zx_malloc -Wl,--export=zx_free ... -o codec2.wasm
