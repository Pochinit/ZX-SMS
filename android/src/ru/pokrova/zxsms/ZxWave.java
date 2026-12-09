package ru.pokrova.zxsms;

/**
 * Вейвлет-кодек картинок ZX-SMS v3 (идея JPEG 2000, упрощённо):
 *  - YCbCr 4:2:0, вейвлет CDF 9/7 (лифтинг), до 5 уровней;
 *  - коэффициенты нормируются по энергии базисных функций (честный вклад в ошибку);
 *  - кодирование по битовым плоскостям от старшей к младшей: значимость (контекст = соседи
 *    и "родитель" на грубом уровне), знак, уточнение — адаптивный двоичный арифметический кодер;
 *  - поток вложенный: обрывается ровно там, где кончился бюджет SMS (число шагов D в заголовке).
 *
 * Заголовок (после типа и бита кодека): [W/8-1:5][H/8-1:5][цвет:1][старшая плоскость:4][D:23]
 * Решения декодера зависят только от целочисленных данных — совместимо на любом устройстве и в JS.
 * Не зависит от Android.
 */
public final class ZxWave {
    private ZxWave() {}

    private static final double CW = 1.2;   // вес цветности
    private static final double REC = 0.45; // точка восстановления внутри интервала
    private static final int D_BITS = 23;

    // ---------------- вейвлет CDF 9/7 ----------------
    private static final double A1 = -1.586134342059924, A2 = -0.052980118572961, A3 = 0.882911075530934,
            A4 = 0.443506852043971, K = 1.230174104914001;

    /** Прямое 1D-преобразование отрезка длиной n (чётной) с шагом step, на месте; результат: [низ | верх]. */
    private static void fwd1(double[] x, int off, int n, int step, double[] tmp) {
        if (n < 2) return;
        for (int i = 0; i < n; i++) tmp[i] = x[off + i * step];
        lift(tmp, n, A1, true);
        lift(tmp, n, A2, false);
        lift(tmp, n, A3, true);
        lift(tmp, n, A4, false);
        int h = n / 2;
        for (int i = 0; i < h; i++) {
            x[off + i * step] = tmp[2 * i] / K;
            x[off + (h + i) * step] = tmp[2 * i + 1] * K / 2;
        }
    }

    private static void inv1(double[] x, int off, int n, int step, double[] tmp) {
        if (n < 2) return;
        int h = n / 2;
        for (int i = 0; i < h; i++) {
            tmp[2 * i] = x[off + i * step] * K;
            tmp[2 * i + 1] = x[off + (h + i) * step] * 2 / K;
        }
        lift(tmp, n, -A4, false);
        lift(tmp, n, -A3, true);
        lift(tmp, n, -A2, false);
        lift(tmp, n, -A1, true);
        for (int i = 0; i < n; i++) x[off + i * step] = tmp[i];
    }

    /** odd=true: нечётные += a*(соседи чётные); иначе чётные += a*(соседи нечётные). Симметричное продолжение. */
    private static void lift(double[] t, int n, double a, boolean odd) {
        if (odd) {
            for (int i = 1; i < n; i += 2) {
                double l = t[i - 1], r = i + 1 < n ? t[i + 1] : t[i - 1];
                t[i] += a * (l + r);
            }
        } else {
            for (int i = 0; i < n; i += 2) {
                double l = i > 0 ? t[i - 1] : t[i + 1], r = i + 1 < n ? t[i + 1] : t[i - 1];
                t[i] += a * (l + r);
            }
        }
    }

    private static void fwd2(double[] p, int w, int h, int levels) {
        double[] tmp = new double[Math.max(w, h)];
        int cw = w, ch = h;
        for (int l = 0; l < levels; l++) {
            for (int y = 0; y < ch; y++) fwd1(p, y * w, cw, 1, tmp);
            for (int x = 0; x < cw; x++) fwd1(p, x, ch, w, tmp);
            cw /= 2;
            ch /= 2;
        }
    }

    private static void inv2(double[] p, int w, int h, int levels) {
        double[] tmp = new double[Math.max(w, h)];
        for (int l = levels - 1; l >= 0; l--) {
            int cw = w >> l, ch = h >> l;
            for (int x = 0; x < cw; x++) inv1(p, x, ch, w, tmp);
            for (int y = 0; y < ch; y++) inv1(p, y * w, cw, 1, tmp);
        }
    }

    static int levelsFor(int w, int h) {
        int l = 0;
        while (l < 5 && w % (2 << l) == 0 && h % (2 << l) == 0 && Math.min(w, h) >> (l + 1) >= 2) l++;
        return l;
    }

    /** 1D-нормы базисных функций: [уровень][0=низ,1=верх], уровень 1..5. */
    private static final double[][] NORM = new double[7][2];

    static {
        int n = 512;
        double[] tmp = new double[n];
        for (int lev = 1; lev <= 6; lev++) {
            for (int t = 0; t < 2; t++) {
                double[] x = new double[n];
                int len = n >> lev;
                int pos = (t == 0 ? 0 : len) + len / 2; // в середине нужной полосы уровня lev
                x[pos] = 1;
                for (int l = lev - 1; l >= 0; l--) inv1(x, 0, n >> l, 1, tmp);
                double s = 0;
                for (double v : x) s += v * v;
                NORM[lev][t] = Math.sqrt(s);
            }
        }
    }

    /** Описание полосы. */
    private static final class Band {
        int x0, y0, w, h, orient, level; // orient: 0 LL, 1 HL, 2 LH, 3 HH
        double norm;
        Band parent;
    }

    private static Band[] bands(int w, int h, int levels) {
        Band[] out = new Band[1 + 3 * levels];
        int k = 0;
        Band ll = new Band();
        ll.w = w >> levels;
        ll.h = h >> levels;
        ll.level = levels;
        ll.orient = 0;
        ll.norm = levels == 0 ? 1 : NORM[levels][0] * NORM[levels][0];
        out[k++] = ll;
        Band[] prev = null;
        for (int l = levels; l >= 1; l--) {
            int bw = w >> l, bh = h >> l;
            Band[] cur = new Band[3];
            for (int o = 1; o <= 3; o++) {
                Band b = new Band();
                b.level = l;
                b.orient = o;
                b.w = bw;
                b.h = bh;
                b.x0 = (o == 1 || o == 3) ? bw : 0;
                b.y0 = (o == 2 || o == 3) ? bh : 0;
                double nx = NORM[l][(o == 1 || o == 3) ? 1 : 0], ny = NORM[l][(o == 2 || o == 3) ? 1 : 0];
                b.norm = nx * ny;
                b.parent = prev == null ? null : prev[o - 1];
                cur[o - 1] = b;
                out[k++] = b;
            }
            prev = cur;
        }
        return out;
    }

    // ---------------- контексты ----------------
    private static final int PT = 1 << 16;

    private static final class Bin {
        int c0 = 1, c1 = 1;

        int p0() {
            int p = (int) ((long) PT * c0 / (c0 + c1));
            return Math.max(24, Math.min(PT - 24, p));
        }

        void update(int bit) {
            if (bit == 0) c0 += 2;
            else c1 += 2;
            if (c0 + c1 > 1500) {
                c0 = (c0 + 1) >> 1;
                c1 = (c1 + 1) >> 1;
            }
        }
    }

    /** Общий интерфейс кодера/декодера битов, чтобы один и тот же обход работал в обе стороны. */
    private interface Coder {
        int bit(Bin b, int bit);

        int raw(int bit);

        boolean full();
    }

    private static final class EncC implements Coder {
        final ZxCodec.Enc e;
        final int budget;

        EncC(ZxCodec.Enc e, int budget) {
            this.e = e;
            this.budget = budget;
        }

        public int bit(Bin b, int bit) {
            int p = b.p0();
            if (bit == 0) e.encode(0, p, PT);
            else e.encode(p, PT, PT);
            b.update(bit);
            return bit;
        }

        public int raw(int bit) {
            e.encode(bit, bit + 1, 2);
            return bit;
        }

        public boolean full() {
            return e.size() >= budget;
        }
    }

    private static final class DecC implements Coder {
        final ZxCodec.Dec d;

        DecC(ZxCodec.Dec d) {
            this.d = d;
        }

        public int bit(Bin b, int ignored) {
            int p = b.p0();
            int bit = d.target(PT) < p ? 0 : 1;
            if (bit == 0) d.consume(0, p, PT);
            else d.consume(p, PT, PT);
            b.update(bit);
            return bit;
        }

        public int raw(int ignored) {
            int bit = d.target(2);
            d.consume(bit, bit + 1, 2);
            return bit;
        }

        public boolean full() {
            return false;
        }
    }

    /** Плоскость коэффициентов с состоянием кодирования. */
    private static final class Pl {
        int w, h, levels;
        boolean chroma;
        Band[] bands;
        int[] mag;       // целая величина |v| (энкодер)
        boolean[] neg;
        // состояние (общее у энкодера и декодера)
        byte[] sig;      // 0 нет, 1 значим
        int[] rec;       // известные старшие биты величины
        byte[] low;      // номер младшей известной плоскости + 1 (0 — ничего не известно)
        boolean[] sgn;
        byte[] firstRef;
        boolean[] bandOn;   // полоса уже "проснулась"
        int[][] grpSig;     // [полоса][группа] — число значимых коэффициентов в группе
    }

    private static Pl newPl(int w, int h, boolean chroma) {
        Pl p = new Pl();
        p.w = w;
        p.h = h;
        p.chroma = chroma;
        p.levels = levelsFor(w, h);
        p.bands = bands(w, h, p.levels);
        int n = w * h;
        p.sig = new byte[n];
        p.rec = new int[n];
        p.low = new byte[n];
        p.sgn = new boolean[n];
        p.firstRef = new byte[n];
        p.bandOn = new boolean[p.bands.length];
        p.grpSig = new int[p.bands.length][];
        for (int i = 0; i < p.bands.length; i++) {
            Band b = p.bands[i];
            p.grpSig[i] = new int[((b.w + G - 1) / G) * ((b.h + G - 1) / G)];
        }
        return p;
    }

    private static final class Ctxs {
        final Bin[] sig = new Bin[2 * 3 * 3 * 3 * 2];
        final Bin[] ref = new Bin[4];
        final Bin[] band = new Bin[2 * 8];
        final Bin[] grp = new Bin[2 * 3 * 3 * 2];

        Ctxs() {
            for (int i = 0; i < sig.length; i++) sig[i] = new Bin();
            for (int i = 0; i < ref.length; i++) ref[i] = new Bin();
            for (int i = 0; i < band.length; i++) band[i] = new Bin();
            for (int i = 0; i < grp.length; i++) grp[i] = new Bin();
        }
    }

    private static final int G = 4; // группы 4x4

    /**
     * Общий обход битовых плоскостей. Энкодер (maxSteps<0) идёт до заполнения бюджета и возвращает число шагов;
     * декодер (и второй проход энкодера) идёт ровно maxSteps шагов.
     */
    private static int run(Pl[] planes, int pmax, Coder c, int maxSteps) {
        Ctxs cx = new Ctxs();
        int[] steps = {0};
        for (int p = pmax; p >= 0; p--) {
            // проход 1: незначимые рядом со значимыми — скорее всего "загорятся" первыми
            for (Pl pl : planes)
                for (int bi = 0; bi < pl.bands.length; bi++) {
                    if (!pl.bandOn[bi]) continue;
                    Band b = pl.bands[bi];
                    int gw = (b.w + G - 1) / G;
                    for (int y = 0; y < b.h; y++)
                        for (int x = 0; x < b.w; x++) {
                            int i = (b.y0 + y) * pl.w + b.x0 + x;
                            if (pl.sig[i] != 0 || !hasSigNb(pl, b, x, y, i)) continue;
                            if (stop(c, steps, maxSteps)) return steps[0];
                            codeSig(pl, b, bi, x, y, i, p, c, cx, (y / G) * gw + x / G);
                        }
                }
            // проход 2: уточнение ранее значимых
            for (Pl pl : planes) {
                int ci = pl.chroma ? 1 : 0;
                for (int bi = 0; bi < pl.bands.length; bi++) {
                    if (!pl.bandOn[bi]) continue;
                    Band b = pl.bands[bi];
                    for (int y = 0; y < b.h; y++)
                        for (int x = 0; x < b.w; x++) {
                            int i = (b.y0 + y) * pl.w + b.x0 + x;
                            if (pl.sig[i] == 0 || pl.low[i] <= p + 1) continue;
                            if (stop(c, steps, maxSteps)) return steps[0];
                            int want = pl.mag != null ? (pl.mag[i] >> p) & 1 : 0;
                            int r = c.bit(cx.ref[ci * 2 + pl.firstRef[i]], want);
                            pl.firstRef[i] = 0;
                            if (r == 1) pl.rec[i] |= 1 << p;
                            pl.low[i] = (byte) (p + 1);
                        }
                }
            }
            // проход 3: остальные, с пропуском "спящих" полос и пустых групп 4x4
            for (Pl pl : planes) {
                int ci = pl.chroma ? 1 : 0;
                for (int bi = 0; bi < pl.bands.length; bi++) {
                    Band b = pl.bands[bi];
                    if (!pl.bandOn[bi]) {
                        if (stop(c, steps, maxSteps)) return steps[0];
                        int want = pl.mag != null ? (bandMax(pl, b) >> p) > 0 ? 1 : 0 : 0;
                        int on = c.bit(cx.band[ci * 8 + Math.min(7, b.level * 2 - (b.orient == 3 ? 1 : 0) + (b.orient == 0 ? 1 : 0))], want);
                        if (on == 0) continue;
                        pl.bandOn[bi] = true;
                    }
                    int og = b.orient == 0 ? 0 : (b.orient == 3 ? 2 : 1);
                    int gw = (b.w + G - 1) / G, gh = (b.h + G - 1) / G;
                    int[] gs = pl.grpSig[bi];
                    for (int gy = 0; gy < gh; gy++)
                        for (int gx = 0; gx < gw; gx++) {
                            int gi = gy * gw + gx;
                            if (gs[gi] == 0) {
                                if (stop(c, steps, maxSteps)) return steps[0];
                                int nb = (gx > 0 && gs[gi - 1] > 0 ? 1 : 0) + (gy > 0 && gs[gi - gw] > 0 ? 1 : 0);
                                int par = 0;
                                if (b.parent != null) {
                                    Band pb = b.parent;
                                    int px = Math.min(pb.w - 1, gx * G / 2), py = Math.min(pb.h - 1, gy * G / 2);
                                    par = pl.sig[(pb.y0 + py) * pl.w + pb.x0 + px];
                                }
                                int want = pl.mag != null ? (groupMaxUncoded(pl, b, gx, gy, p) >> p) > 0 ? 1 : 0 : 0;
                                int any = c.bit(cx.grp[((ci * 3 + og) * 3 + nb) * 2 + par], want);
                                if (any == 0) continue;
                            }
                            int x1 = Math.min(b.w, gx * G + G), y1 = Math.min(b.h, gy * G + G);
                            for (int y = gy * G; y < y1; y++)
                                for (int x = gx * G; x < x1; x++) {
                                    int i = (b.y0 + y) * pl.w + b.x0 + x;
                                    if (pl.sig[i] != 0 || pl.low[i] == p + 1) continue;
                                    if (stop(c, steps, maxSteps)) return steps[0];
                                    codeSig(pl, b, bi, x, y, i, p, c, cx, gi);
                                }
                        }
                }
            }
        }
        return steps[0];
    }

    private static boolean hasSigNb(Pl pl, Band b, int x, int y, int i) {
        if (x > 0 && pl.sig[i - 1] != 0) return true;
        if (x + 1 < b.w && pl.sig[i + 1] != 0) return true;
        if (y > 0) {
            if (pl.sig[i - pl.w] != 0) return true;
            if (x > 0 && pl.sig[i - pl.w - 1] != 0) return true;
            if (x + 1 < b.w && pl.sig[i - pl.w + 1] != 0) return true;
        }
        if (y + 1 < b.h) {
            if (pl.sig[i + pl.w] != 0) return true;
            if (x > 0 && pl.sig[i + pl.w - 1] != 0) return true;
            if (x + 1 < b.w && pl.sig[i + pl.w + 1] != 0) return true;
        }
        return false;
    }

    private static void codeSig(Pl pl, Band b, int bi, int x, int y, int i, int p, Coder c, Ctxs cx, int gi) {
        int ci = pl.chroma ? 1 : 0;
        int og = b.orient == 0 ? 0 : (b.orient == 3 ? 2 : 1);
        int nhv = 0, nd = 0;
        if (x > 0) nhv += pl.sig[i - 1];
        if (x + 1 < b.w) nhv += pl.sig[i + 1];
        if (y > 0) nhv += pl.sig[i - pl.w];
        if (y + 1 < b.h) nhv += pl.sig[i + pl.w];
        if (x > 0 && y > 0) nd += pl.sig[i - pl.w - 1];
        if (x + 1 < b.w && y > 0) nd += pl.sig[i - pl.w + 1];
        if (x > 0 && y + 1 < b.h) nd += pl.sig[i + pl.w - 1];
        if (x + 1 < b.w && y + 1 < b.h) nd += pl.sig[i + pl.w + 1];
        int par = 0;
        if (b.parent != null) {
            Band pb = b.parent;
            int px = Math.min(pb.w - 1, x >> 1), py = Math.min(pb.h - 1, y >> 1);
            par = pl.sig[(pb.y0 + py) * pl.w + pb.x0 + px];
        }
        int ctx = ((((ci * 3 + og) * 3 + Math.min(nhv, 2)) * 3 + Math.min(nd, 2)) * 2) + par;
        int want = pl.mag != null ? (pl.mag[i] >> p) & 1 : 0;
        int s = c.bit(cx.sig[ctx], want);
        pl.low[i] = (byte) (p + 1);
        if (s == 1) {
            pl.sig[i] = 1;
            pl.grpSig[bi][gi]++;
            pl.rec[i] = 1 << p;
            pl.sgn[i] = c.raw(pl.neg != null && pl.neg[i] ? 1 : 0) == 1;
            pl.firstRef[i] = 1;
        }
    }

    /** Наибольшая величина среди коэффициентов группы, ещё не закодированных на этой плоскости. */
    private static int groupMaxUncoded(Pl pl, Band b, int gx, int gy, int p) {
        int m = 0;
        int x1 = Math.min(b.w, gx * G + G), y1 = Math.min(b.h, gy * G + G);
        for (int y = gy * G; y < y1; y++)
            for (int x = gx * G; x < x1; x++) {
                int i = (b.y0 + y) * pl.w + b.x0 + x;
                if (pl.sig[i] == 0 && pl.low[i] != p + 1) m = Math.max(m, pl.mag[i]);
            }
        return m;
    }

    private static boolean stop(Coder c, int[] steps, int maxSteps) {
        if (maxSteps >= 0 ? steps[0] >= maxSteps : c.full()) return true;
        steps[0]++;
        return false;
    }

    private static int bandMax(Pl pl, Band b) {
        int m = 0;
        for (int y = 0; y < b.h; y++)
            for (int x = 0; x < b.w; x++) m = Math.max(m, pl.mag[(b.y0 + y) * pl.w + b.x0 + x]);
        return m;
    }


    // ---------------- подготовка и восстановление ----------------
    private static final class Prep {
        int w, h;
        boolean color;
        double[][] coef;  // нормированные коэффициенты плоскостей (x2 для дробного бита)
        int[] dims;       // w,h каждой плоскости
        int pmax;
    }

    private static Prep prepare(int[] src, int sw, int sh, int w, int h, boolean color) {
        float[][] rgb = ZxImage.resize(src, sw, sh, w, h);
        Prep pr = new Prep();
        pr.w = w;
        pr.h = h;
        pr.color = color;
        int np = color ? 3 : 1;
        pr.coef = new double[np][];
        pr.dims = new int[np * 2];
        double[] Y = new double[w * h];
        for (int i = 0; i < w * h; i++) Y[i] = 0.299 * rgb[0][i] + 0.587 * rgb[1][i] + 0.114 * rgb[2][i] - 128;
        pr.coef[0] = Y;
        pr.dims[0] = w;
        pr.dims[1] = h;
        if (color) {
            int cw = w / 2, ch = h / 2;
            double[] cb = new double[cw * ch], cr = new double[cw * ch];
            for (int y = 0; y < ch; y++)
                for (int x = 0; x < cw; x++) {
                    double sb = 0, sr = 0;
                    for (int dy = 0; dy < 2; dy++)
                        for (int dx = 0; dx < 2; dx++) {
                            int i = (y * 2 + dy) * w + x * 2 + dx;
                            double R = rgb[0][i], G = rgb[1][i], B = rgb[2][i];
                            sb += -0.168736 * R - 0.331264 * G + 0.5 * B;
                            sr += 0.5 * R - 0.418688 * G - 0.081312 * B;
                        }
                    cb[y * cw + x] = sb / 4;
                    cr[y * cw + x] = sr / 4;
                }
            pr.coef[1] = cb;
            pr.coef[2] = cr;
            pr.dims[2] = pr.dims[4] = cw;
            pr.dims[3] = pr.dims[5] = ch;
        }
        int maxMag = 1;
        for (int k = 0; k < np; k++) {
            int pw = pr.dims[k * 2], ph = pr.dims[k * 2 + 1];
            int lev = levelsFor(pw, ph);
            fwd2(pr.coef[k], pw, ph, lev);
            Band[] bs = bands(pw, ph, lev);
            double wgt = k == 0 ? 1 : CW;
            for (Band b : bs)
                for (int y = 0; y < b.h; y++)
                    for (int x = 0; x < b.w; x++) {
                        int i = (b.y0 + y) * pw + b.x0 + x;
                        pr.coef[k][i] *= b.norm * wgt * 2;
                        maxMag = Math.max(maxMag, (int) Math.abs(pr.coef[k][i]));
                    }
        }
        int pm = 0;
        while ((2 << pm) <= maxMag && pm < 15) pm++;
        pr.pmax = pm;
        return pr;
    }

    private static Pl[] planesFor(int w, int h, boolean color) {
        if (!color) return new Pl[]{newPl(w, h, false)};
        return new Pl[]{newPl(w, h, false), newPl(w / 2, h / 2, true), newPl(w / 2, h / 2, true)};
    }

    private static ZxImage.Picture reconstruct(Pl[] planes, int w, int h, boolean color) {
        double[][] v = new double[planes.length][];
        for (int k = 0; k < planes.length; k++) {
            Pl pl = planes[k];
            double[] a = new double[pl.w * pl.h];
            double wgt = k == 0 ? 1 : CW;
            for (Band b : pl.bands)
                for (int y = 0; y < b.h; y++)
                    for (int x = 0; x < b.w; x++) {
                        int i = (b.y0 + y) * pl.w + b.x0 + x;
                        if (pl.sig[i] == 0) continue;
                        int lowPlane = pl.low[i] - 1;
                        double m = pl.rec[i] + (lowPlane > 0 ? REC * (1 << lowPlane) : REC);
                        double val = (pl.sgn[i] ? -m : m) / (b.norm * wgt * 2);
                        a[i] = val;
                    }
            inv2(a, pl.w, pl.h, pl.levels);
            v[k] = a;
        }
        ZxImage.Picture pic = new ZxImage.Picture();
        pic.w = w;
        pic.h = h;
        pic.color = color;
        pic.argb = new int[w * h];
        int cw = w / 2, ch = h / 2;
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                double yy = v[0][y * w + x] + 128, cb = 0, cr = 0;
                if (color) {
                    double fx = Math.max(0, Math.min(cw - 1, (x + 0.5) / 2 - 0.5)), fy = Math.max(0, Math.min(ch - 1, (y + 0.5) / 2 - 0.5));
                    int x0 = (int) fx, y0 = (int) fy, x1 = Math.min(cw - 1, x0 + 1), y1 = Math.min(ch - 1, y0 + 1);
                    double ax = fx - x0, ay = fy - y0;
                    cb = (v[1][y0 * cw + x0] * (1 - ax) + v[1][y0 * cw + x1] * ax) * (1 - ay) + (v[1][y1 * cw + x0] * (1 - ax) + v[1][y1 * cw + x1] * ax) * ay;
                    cr = (v[2][y0 * cw + x0] * (1 - ax) + v[2][y0 * cw + x1] * ax) * (1 - ay) + (v[2][y1 * cw + x0] * (1 - ax) + v[2][y1 * cw + x1] * ax) * ay;
                }
                int r = clamp(yy + 1.402 * cr), g = clamp(yy - 0.344136 * cb - 0.714136 * cr), bl = clamp(yy + 1.772 * cb);
                pic.argb[y * w + x] = 0xFF000000 | (r << 16) | (g << 8) | bl;
            }
        return pic;
    }

    private static int clamp(double v) {
        int i = (int) Math.round(v);
        return i < 0 ? 0 : (i > 255 ? 255 : i);
    }

    // ---------------- кодирование / декодирование ----------------
    /** Записать картинку в поток (после бита типа/кодека), не превысив budget бит всего потока. */
    private static ZxCodec.BitOut encodeTo(ZxCodec.Enc head, Prep pr, int budget, int steps) {
        ZxCodec.Enc e = head;
        e.bits(pr.w / 8 - 1, 5);
        e.bits(pr.h / 8 - 1, 5);
        e.bits(pr.color ? 1 : 0, 1);
        e.bits(pr.pmax, 4);
        e.bits(steps, D_BITS);
        Pl[] pls = planesFor(pr.w, pr.h, pr.color);
        attach(pls, pr);
        run(pls, pr.pmax, new EncC(e, Integer.MAX_VALUE), steps);
        e.finish();
        return e.out;
    }

    private static void attach(Pl[] pls, Prep pr) {
        for (int k = 0; k < pls.length; k++) {
            Pl pl = pls[k];
            int n = pl.w * pl.h;
            pl.mag = new int[n];
            pl.neg = new boolean[n];
            for (int i = 0; i < n; i++) {
                double c = pr.coef[k][i];
                pl.mag[i] = (int) Math.abs(c);
                pl.neg[i] = c < 0;
            }
        }
    }

    /** Поток с заголовком: type/codec бит пишет вызывающий через headWriter. */
    interface Head {
        ZxCodec.Enc start();
    }

    /** Подогнать под budget: проход 1 — сколько шагов влезает, проход 2 — запись с D в заголовке. */
    static ZxCodec.BitOut encodeBudget(Head hw, Prep pr, int budget) {
        ZxCodec.Enc probe = hw.start();
        int headBits = 5 + 5 + 1 + 4 + D_BITS;
        probe.bits(0, headBits);
        Pl[] pls = planesFor(pr.w, pr.h, pr.color);
        attach(pls, pr);
        int steps = run(pls, pr.pmax, new EncC(probe, budget - 2), -1);
        steps = Math.min(steps, (1 << D_BITS) - 1);
        while (true) {
            ZxCodec.BitOut o = encodeTo(hw.start(), pr, budget, steps);
            if (o.n <= budget || steps == 0) return o;
            steps = Math.max(0, steps - Math.max(8, steps / 200));
        }
    }

    /** Декодировать (тип и бит кодека уже прочитаны). */
    public static ZxImage.Picture decode(ZxCodec.Dec d) {
        int w = (d.bits(5) + 1) * 8, h = (d.bits(5) + 1) * 8;
        boolean color = d.bits(1) == 1;
        int pmax = d.bits(4);
        int steps = d.bits(D_BITS);
        Pl[] pls = planesFor(w, h, color);
        run(pls, pmax, new DecC(d), steps);
        return reconstruct(pls, w, h, color);
    }

    private static final int[] SIDES = {256, 224, 192, 176, 160, 144, 128, 112, 96, 80, 64, 48, 32};

    /** Автоподбор размера под parts SMS. head — пишет бит типа и бит кодека в начало потока. */
    static ZxImage.Fit fit(int[] src, int sw, int sh, int parts, boolean color, Head head) {
        int budget = parts * ZxCodec.PAYLOAD_BITS;
        int rw, rh;
        if (sw >= sh) {
            rw = Math.min(sw, 192);
            rh = Math.max(1, (int) ((long) rw * sh / sw));
        } else {
            rh = Math.min(sh, 192);
            rw = Math.max(1, (int) ((long) rh * sw / sh));
        }
        float[][] ref = ZxImage.resize(src, sw, sh, rw, rh);
        ZxImage.Fit best = null;
        java.util.HashSet<Long> seen = new java.util.HashSet<>();
        for (int side : SIDES) {
            int w, h;
            if (sw >= sh) {
                w = side;
                h = (int) Math.round((double) side * sh / sw / 16) * 16;
            } else {
                h = side;
                w = (int) Math.round((double) side * sw / sh / 16) * 16;
            }
            w = Math.max(16, Math.min(256, w));
            h = Math.max(16, Math.min(256, h));
            if (!seen.add(((long) w << 16) | h)) continue;
            Prep pr = prepare(src, sw, sh, w, h, color);
            ZxCodec.BitOut o = encodeBudget(head, pr, budget);
            ZxCodec.Dec dd = new ZxCodec.Dec(o.b, o.n);
            ZxImage.Picture pic = decodeWithHead(dd);
            double ps = ZxImage.psnr(ref, rw, rh, pic);
            if (best == null || ps > best.psnr) {
                best = new ZxImage.Fit();
                best.stream = o;
                best.bits = o.n;
                best.w = w;
                best.h = h;
                best.color = color;
                best.preview = pic;
                best.psnr = ps;
            }
        }
        return best;
    }

    /** Прочитать поток целиком: тип(3) + кодек(1) + картинка. */
    private static ZxImage.Picture decodeWithHead(ZxCodec.Dec d) {
        d.bits(ZxCodec.TYPE_BITS);
        d.bits(1);
        return decode(d);
    }
}
