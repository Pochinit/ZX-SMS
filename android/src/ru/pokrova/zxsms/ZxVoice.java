package ru.pokrova.zxsms;

/**
 * Голосовые сообщения ZX-SMS v3: кадры Codec2 (режим 700C или 1300, 40 мс на кадр)
 * дополнительно сжимаются арифметическим кодером: у каждого бита кадра свой адаптивный контекст,
 * зависящий от того же бита в предыдущем кадре (для 1300 это -15..30%).
 *
 * Поток (после типа): [режим:1][кадров:11][биты кадров...]
 * Сам Codec2 (речь <-> кадры) — в нативной библиотеке (Android) / WebAssembly (iPhone-версия).
 * Не зависит от Android.
 */
public final class ZxVoice {
    private ZxVoice() {}

    public static final int MODE_700C = 0, MODE_1300 = 1;
    /** Номера режимов в библиотеке Codec2. */
    public static final int[] CODEC2_MODE = {8, 4};
    public static final int[] BITS = {28, 52};
    public static final int[] BYTES = {4, 7};
    public static final int SAMPLES = 320;     // 40 мс при 8000 Гц
    public static final int RATE = 8000;
    public static final int MAX_FRAMES = 2047;

    public static final class Voice {
        public int mode;
        public byte[][] frames;

        public double seconds() {
            return frames.length * 0.04;
        }
    }

    private static final class Bin {
        int c0 = 1, c1 = 1;

        int p0() {
            int p = (int) (4096L * c0 / (c0 + c1));
            return Math.max(16, Math.min(4080, p));
        }

        void update(int bit) {
            if (bit == 0) c0 += 2;
            else c1 += 2;
            if (c0 + c1 > 120) {
                c0 = (c0 + 1) >> 1;
                c1 = (c1 + 1) >> 1;
            }
        }
    }

    private static int getBit(byte[] f, int i) {
        return (f[i >> 3] >> (7 - (i & 7))) & 1;
    }

    /** Записать голос в поток (тип уже записан). */
    public static void encode(ZxCodec.Enc e, Voice v) {
        int nb = BITS[v.mode];
        int n = Math.min(v.frames.length, MAX_FRAMES);
        e.bits(v.mode, 1);
        e.bits(n, 11);
        Bin[][] bins = new Bin[nb][2];
        for (int i = 0; i < nb; i++) {
            bins[i][0] = new Bin();
            bins[i][1] = new Bin();
        }
        byte[] prev = new byte[BYTES[v.mode]];
        for (int k = 0; k < n; k++) {
            byte[] f = v.frames[k];
            for (int i = 0; i < nb; i++) {
                int bit = getBit(f, i);
                Bin b = bins[i][getBit(prev, i)];
                int p = b.p0();
                if (bit == 0) e.encode(0, p, 4096);
                else e.encode(p, 4096, 4096);
                b.update(bit);
            }
            prev = f;
        }
    }

    public static Voice decode(ZxCodec.Dec d) {
        Voice v = new Voice();
        v.mode = d.bits(1);
        int n = d.bits(11);
        int nb = BITS[v.mode];
        Bin[][] bins = new Bin[nb][2];
        for (int i = 0; i < nb; i++) {
            bins[i][0] = new Bin();
            bins[i][1] = new Bin();
        }
        v.frames = new byte[n][];
        byte[] prev = new byte[BYTES[v.mode]];
        for (int k = 0; k < n; k++) {
            byte[] f = new byte[BYTES[v.mode]];
            for (int i = 0; i < nb; i++) {
                Bin b = bins[i][getBit(prev, i)];
                int p = b.p0();
                int bit = d.target(4096) < p ? 0 : 1;
                if (bit == 0) d.consume(0, p, 4096);
                else d.consume(p, 4096, 4096);
                b.update(bit);
                if (bit == 1) f[i >> 3] |= (byte) (0x80 >> (i & 7));
            }
            v.frames[k] = f;
            prev = f;
            if (d.overrun()) throw new IllegalStateException("голос повреждён");
        }
        return v;
    }

    /**
     * Убрать тишину: обрезать края и сократить паузы длиннее 0,4 с до 0,2 с.
     * pcm — 16 бит, 8000 Гц. Порог — по энергии относительно громких участков.
     */
    public static short[] trimSilence(short[] pcm) {
        int fl = 160; // 20 мс
        int nf = pcm.length / fl;
        if (nf < 3) return pcm;
        double[] en = new double[nf];
        double max = 1;
        for (int k = 0; k < nf; k++) {
            double s = 0;
            for (int i = 0; i < fl; i++) {
                double v = pcm[k * fl + i];
                s += v * v;
            }
            en[k] = Math.sqrt(s / fl);
            max = Math.max(max, en[k]);
        }
        double[] sorted = en.clone();
        java.util.Arrays.sort(sorted);
        double floor = sorted[nf / 10];
        double th = Math.max(floor * 3, max * 0.04);
        boolean[] voiced = new boolean[nf];
        for (int k = 0; k < nf; k++) voiced[k] = en[k] > th;
        // расширить речь на 100 мс в обе стороны, чтобы не резать слоги
        boolean[] keep = new boolean[nf];
        for (int k = 0; k < nf; k++)
            if (voiced[k]) for (int j = Math.max(0, k - 5); j <= Math.min(nf - 1, k + 5); j++) keep[j] = true;
        short[] out = new short[pcm.length];
        int o = 0, run = 0;
        boolean started = false;
        for (int k = 0; k < nf; k++) {
            if (keep[k]) {
                started = true;
                run = 0;
            } else {
                if (!started) continue;
                run++;
                if (run > 10) continue; // пауза: оставляем не больше 0,2 с
            }
            System.arraycopy(pcm, k * fl, out, o, fl);
            o += fl;
        }
        // хвост: оставляем не больше 0,1 с тишины после последней речи
        int tail = Math.min(run, 10);
        while (o >= fl && tail > 5) {
            o -= fl;
            tail--;
        }
        return java.util.Arrays.copyOf(out, Math.max(o, fl));
    }
}
