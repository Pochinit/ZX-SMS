package ru.pokrova.zxsms;

/** Нативный Codec2 (libzxc2.so, LGPL 2.1). Режимы: 8 = 700C, 4 = 1300. */
public final class Codec2 {
    private Codec2() {}

    public static final boolean OK;

    static {
        boolean ok;
        try {
            System.loadLibrary("zxc2");
            ok = true;
        } catch (Throwable t) {
            ok = false;
        }
        OK = ok;
    }

    /** PCM 8000 Гц, 16 бит -> кадры подряд. */
    public static native byte[] encode(int mode, short[] pcm);

    /** Кадры подряд -> PCM 8000 Гц. */
    public static native short[] decode(int mode, byte[] frames);
}
