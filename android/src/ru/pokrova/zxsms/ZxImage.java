package ru.pokrova.zxsms;

/**
 * Картинки через SMS (часть протокола ZX-SMS v2).
 *
 * Мини-JPEG: YCbCr, цветность в 2 раза меньше, DCT 8x8, квантование таблицами JPEG,
 * коэффициенты кодируются адаптивным двоичным арифметическим кодером (как CABAC):
 * карта значимости + флаги "последний" + уровни Exp-Golomb.
 *
 * Автоуменьшатор fit(): перебирает размеры и качество, выбирает вариант с лучшим PSNR,
 * который влезает в заданное число SMS.
 *
 * Поток (после типа и бита кодека v3 / бита типа v2): [W/8-1: 5][H/8-1: 5][качество q: 5][цвет: 1][коэффициенты...]
 * Не зависит от Android.
 */
public final class ZxImage {
    private ZxImage() {}

    public static final int MAX_SIDE = 256;

    /** Готовая картинка: пиксели ARGB. */
    public static final class Picture {
        public int w, h, q;
        public boolean color;
        /** Нарисовано из вектора (ZxVector): подписи «ВЕКТОР», а не «КАРТИНКА». */
        public boolean vector;
        public int[] argb;
    }

    /** Результат автоподбора. */
    public static final class Fit {
        public ZxCodec.BitOut stream; // весь поток, включая бит типа
        public int w, h, q, bits;
        public boolean color;
        public Picture preview;       // ровно то, что увидит получатель
        public double psnr;
    }

    private static final int[] QY = {
            16, 11, 10, 16, 24, 40, 51, 61, 12, 12, 14, 19, 26, 58, 60, 55,
            14, 13, 16, 24, 40, 57, 69, 56, 14, 17, 22, 29, 51, 87, 80, 62,
            18, 22, 37, 56, 68, 109, 103, 77, 24, 35, 55, 64, 81, 104, 113, 92,
            49, 64, 78, 87, 103, 121, 120, 101, 72, 92, 95, 98, 112, 100, 103, 99};
    private static final int[] QC = {
            17, 18, 24, 47, 99, 99, 99, 99, 18, 21, 26, 66, 99, 99, 99, 99,
            24, 26, 56, 99, 99, 99, 99, 99, 47, 66, 99, 99, 99, 99, 99, 99,
            99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99,
            99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99};
    private static final int[] ZZ = {
            0, 1, 8, 16, 9, 2, 3, 10, 17, 24, 32, 25, 18, 11, 4, 5, 12, 19, 26, 33, 40, 48, 41, 34, 27, 20, 13, 6, 7, 14, 21, 28,
            35, 42, 49, 56, 57, 50, 43, 36, 29, 22, 15, 23, 30, 37, 44, 51, 58, 59, 52, 45, 38, 31, 39, 46, 53, 60, 61, 54, 47, 55, 62, 63};

    private static final double[][] COS = new double[8][8];

    static {
        for (int x = 0; x < 8; x++)
            for (int u = 0; u < 8; u++)
                COS[x][u] = (u == 0 ? StrictMath.sqrt(0.125) : 0.5) * StrictMath.cos((2 * x + 1) * u * StrictMath.PI / 16);
    }

    private static double scaleOf(int q) {
        return StrictMath.pow(2.0, (q - 8) / 3.0);
    }

    private static int[] quantTable(boolean chroma, int q) {
        int[] t = chroma ? QC : QY;
        double s = scaleOf(q);
        int[] r = new int[64];
        for (int i = 0; i < 64; i++) r[i] = Math.max(1, (int) StrictMath.round(t[i] * s));
        return r;
    }

    private static int ceil8(int v) {
        return Math.max(8, (v + 7) / 8 * 8);
    }

    // ---------------- адаптивный двоичный контекст ----------------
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

        void enc(ZxCodec.Enc e, int bit) {
            int p = p0();
            if (bit == 0) e.encode(0, p, 4096);
            else e.encode(p, 4096, 4096);
            update(bit);
        }

        int dec(ZxCodec.Dec d) {
            int p = p0();
            int bit = d.target(4096) < p ? 0 : 1;
            if (bit == 0) d.consume(0, p, 4096);
            else d.consume(p, 4096, 4096);
            update(bit);
            return bit;
        }
    }

    private static Bin[] bins(int n) {
        Bin[] b = new Bin[n];
        for (int i = 0; i < n; i++) b[i] = new Bin();
        return b;
    }

    /** Набор контекстов для одной плоскости (яркость или цветность). */
    private static final class Ctx {
        final Bin[] dcZero = bins(1), dcPre = bins(16), coded = bins(3), sig = bins(16), last = bins(16), g1 = bins(16), aPre = bins(16);
    }

    private static int bucket(int k) {
        if (k <= 5) return k;            // 1..5
        if (k <= 9) return 6;
        if (k <= 14) return 7;
        if (k <= 20) return 8;
        if (k <= 27) return 9;
        if (k <= 35) return 10;
        if (k <= 44) return 11;
        return 12;
    }

    private static void encEG(ZxCodec.Enc e, Bin[] pre, int v) {
        int m = 0;
        while ((v + 1) >> (m + 1) != 0) m++;
        for (int i = 0; i < m; i++) pre[Math.min(i, 15)].enc(e, 1);
        pre[Math.min(m, 15)].enc(e, 0);
        if (m > 0) e.bits((v + 1) - (1 << m), m);
    }

    private static int decEG(ZxCodec.Dec d, Bin[] pre) {
        int m = 0;
        while (m < 20 && pre[Math.min(m, 15)].dec(d) == 1) m++;
        return m == 0 ? 0 : (1 << m) + d.bits(m) - 1;
    }

    // ---------------- плоскости ----------------
    /** Плоскость значений (0..255) размером pw x ph (кратно 8). */
    private static final class Plane {
        final int w, h;
        final double[] v;

        Plane(int w, int h) {
            this.w = w;
            this.h = h;
            v = new double[w * h];
        }
    }

    /** Подготовленный к кодированию размер: DCT-коэффициенты всех блоков. */
    private static final class Prepared {
        int w, h;
        boolean color;
        Plane[] planes;
        double[][][] coef; // [плоскость][блок][64]
    }

    /** Уменьшение усреднением по площади (или повтор пикселей при увеличении). */
    static float[][] resize(int[] src, int sw, int sh, int tw, int th) {
        float[][] out = new float[3][tw * th];
        for (int ty = 0; ty < th; ty++) {
            int y0 = (int) ((long) ty * sh / th), y1 = Math.max(y0 + 1, (int) ((long) (ty + 1) * sh / th));
            for (int tx = 0; tx < tw; tx++) {
                int x0 = (int) ((long) tx * sw / tw), x1 = Math.max(x0 + 1, (int) ((long) (tx + 1) * sw / tw));
                long r = 0, g = 0, b = 0;
                int n = 0;
                for (int y = y0; y < y1 && y < sh; y++)
                    for (int x = x0; x < x1 && x < sw; x++) {
                        int c = src[y * sw + x];
                        r += (c >> 16) & 255;
                        g += (c >> 8) & 255;
                        b += c & 255;
                        n++;
                    }
                if (n == 0) n = 1;
                int i = ty * tw + tx;
                out[0][i] = (float) r / n;
                out[1][i] = (float) g / n;
                out[2][i] = (float) b / n;
            }
        }
        return out;
    }

    private static Prepared prepare(int[] src, int sw, int sh, int w, int h, boolean color) {
        float[][] rgb = resize(src, sw, sh, w, h);
        Prepared p = new Prepared();
        p.w = w;
        p.h = h;
        p.color = color;
        Plane y = new Plane(w, h);
        for (int i = 0; i < w * h; i++) y.v[i] = 0.299 * rgb[0][i] + 0.587 * rgb[1][i] + 0.114 * rgb[2][i];
        if (!color) p.planes = new Plane[]{y};
        else {
            int cw = (w + 1) / 2, ch = (h + 1) / 2;
            Plane cb = new Plane(ceil8(cw), ceil8(ch)), cr = new Plane(ceil8(cw), ceil8(ch));
            for (int yy = 0; yy < cb.h; yy++)
                for (int xx = 0; xx < cb.w; xx++) {
                    double sb = 0, sr = 0;
                    int n = 0;
                    for (int dy = 0; dy < 2; dy++)
                        for (int dx = 0; dx < 2; dx++) {
                            int sx = Math.min(w - 1, Math.min(cw - 1, xx) * 2 + dx), sy = Math.min(h - 1, Math.min(ch - 1, yy) * 2 + dy);
                            int i = sy * w + sx;
                            double R = rgb[0][i], G = rgb[1][i], B = rgb[2][i];
                            sb += 128 - 0.168736 * R - 0.331264 * G + 0.5 * B;
                            sr += 128 + 0.5 * R - 0.418688 * G - 0.081312 * B;
                            n++;
                        }
                    cb.v[yy * cb.w + xx] = sb / n;
                    cr.v[yy * cr.w + xx] = sr / n;
                }
            p.planes = new Plane[]{y, cb, cr};
        }
        p.coef = new double[p.planes.length][][];
        for (int pi = 0; pi < p.planes.length; pi++) {
            Plane pl = p.planes[pi];
            int bw = pl.w / 8, bh = pl.h / 8;
            p.coef[pi] = new double[bw * bh][];
            double[] blk = new double[64];
            for (int by = 0; by < bh; by++)
                for (int bx = 0; bx < bw; bx++) {
                    for (int yy = 0; yy < 8; yy++)
                        for (int xx = 0; xx < 8; xx++)
                            blk[yy * 8 + xx] = pl.v[(by * 8 + yy) * pl.w + bx * 8 + xx] - 128;
                    p.coef[pi][by * bw + bx] = fdct(blk);
                }
        }
        return p;
    }

    private static double[] fdct(double[] b) {
        double[] tmp = new double[64], out = new double[64];
        for (int y = 0; y < 8; y++)
            for (int u = 0; u < 8; u++) {
                double s = 0;
                for (int x = 0; x < 8; x++) s += b[y * 8 + x] * COS[x][u];
                tmp[y * 8 + u] = s;
            }
        for (int u = 0; u < 8; u++)
            for (int v = 0; v < 8; v++) {
                double s = 0;
                for (int y = 0; y < 8; y++) s += tmp[y * 8 + u] * COS[y][v];
                out[v * 8 + u] = s;
            }
        return out;
    }

    private static void idct(double[] c, double[] out) {
        double[] tmp = new double[64];
        for (int v = 0; v < 8; v++)
            for (int x = 0; x < 8; x++) {
                double s = 0;
                for (int u = 0; u < 8; u++) s += c[v * 8 + u] * COS[x][u];
                tmp[v * 8 + x] = s;
            }
        for (int x = 0; x < 8; x++)
            for (int y = 0; y < 8; y++) {
                double s = 0;
                for (int v = 0; v < 8; v++) s += tmp[v * 8 + x] * COS[y][v];
                out[y * 8 + x] = s;
            }
    }

    // ---------------- кодирование ----------------
    private static ZxCodec.BitOut encodePrepared(Prepared p, int q) {
        ZxCodec.Enc e = new ZxCodec.Enc();
        e.bits(ZxCodec.TYPE_IMAGE, ZxCodec.TYPE_BITS); // протокол v3: тип
        e.bits(0, 1);                                   // кодек 0 = DCT
        e.bits(p.w / 8 - 1, 5);
        e.bits(p.h / 8 - 1, 5);
        e.bits(q, 5);
        e.bits(p.color ? 1 : 0, 1);
        Ctx[] cx = {new Ctx(), new Ctx()};
        for (int pi = 0; pi < p.planes.length; pi++) {
            boolean chroma = pi > 0;
            int[] qt = quantTable(chroma, q);
            Ctx c = cx[chroma ? 1 : 0];
            int prevDc = 0, prevCoded = 0;
            int[] lv = new int[64];
            for (double[] co : p.coef[pi]) {
                for (int i = 0; i < 64; i++) lv[i] = (int) StrictMath.round(co[ZZ[i]] / qt[ZZ[i]]);
                // DC
                int diff = lv[0] - prevDc;
                prevDc = lv[0];
                c.dcZero[0].enc(e, diff == 0 ? 0 : 1);
                if (diff != 0) {
                    e.bits(diff < 0 ? 1 : 0, 1);
                    encEG(e, c.dcPre, Math.abs(diff) - 1);
                }
                // AC
                int lastNz = 0;
                for (int i = 63; i >= 1; i--)
                    if (lv[i] != 0) {
                        lastNz = i;
                        break;
                    }
                int coded = lastNz > 0 ? 1 : 0;
                c.coded[prevCoded].enc(e, coded);
                prevCoded = coded;
                if (coded == 0) continue;
                for (int k = 1; k <= lastNz; k++) {
                    int bk = bucket(k);
                    int s = lv[k] != 0 ? 1 : 0;
                    c.sig[bk].enc(e, s);
                    if (s == 0) continue;
                    int a = Math.abs(lv[k]);
                    c.g1[bk].enc(e, a > 1 ? 1 : 0);
                    if (a > 1) encEG(e, c.aPre, a - 2);
                    e.bits(lv[k] < 0 ? 1 : 0, 1);
                    if (k < 63) c.last[bk].enc(e, k == lastNz ? 1 : 0);
                }
            }
        }
        e.finish();
        return e.out;
    }

    // ---------------- декодирование ----------------
    /** Читает картинку из потока (бит типа уже прочитан). */
    public static Picture decode(ZxCodec.Dec d) {
        int w = (d.bits(5) + 1) * 8, h = (d.bits(5) + 1) * 8, q = d.bits(5);
        boolean color = d.bits(1) == 1;
        int cw = ceil8((w + 1) / 2), ch = ceil8((h + 1) / 2);
        Plane[] planes = color ? new Plane[]{new Plane(w, h), new Plane(cw, ch), new Plane(cw, ch)} : new Plane[]{new Plane(w, h)};
        Ctx[] cx = {new Ctx(), new Ctx()};
        double[] deq = new double[64], px = new double[64];
        for (int pi = 0; pi < planes.length; pi++) {
            boolean chroma = pi > 0;
            int[] qt = quantTable(chroma, q);
            Ctx c = cx[chroma ? 1 : 0];
            Plane pl = planes[pi];
            int bw = pl.w / 8, bh = pl.h / 8;
            int prevDc = 0, prevCoded = 0;
            int[] lv = new int[64];
            for (int b = 0; b < bw * bh; b++) {
                java.util.Arrays.fill(lv, 0);
                int diff = 0;
                if (c.dcZero[0].dec(d) == 1) {
                    int neg = d.bits(1);
                    diff = decEG(d, c.dcPre) + 1;
                    if (neg == 1) diff = -diff;
                }
                lv[0] = prevDc + diff;
                prevDc = lv[0];
                int coded = c.coded[prevCoded].dec(d);
                prevCoded = coded;
                if (coded == 1) {
                    for (int k = 1; k <= 63; k++) {
                        int bk = bucket(k);
                        if (c.sig[bk].dec(d) == 0) continue;
                        int a = 1;
                        if (c.g1[bk].dec(d) == 1) a = decEG(d, c.aPre) + 2;
                        lv[k] = d.bits(1) == 1 ? -a : a;
                        if (k < 63 && c.last[bk].dec(d) == 1) break;
                    }
                }
                if (d.overrun()) throw new IllegalStateException("картинка повреждена");
                for (int i = 0; i < 64; i++) deq[ZZ[i]] = lv[i] * qt[ZZ[i]];
                idct(deq, px);
                int bx = b % bw, by = b / bw;
                for (int yy = 0; yy < 8; yy++)
                    for (int xx = 0; xx < 8; xx++)
                        pl.v[(by * 8 + yy) * pl.w + bx * 8 + xx] = px[yy * 8 + xx] + 128;
            }
            deblock(pl, scaleOf(q) * (chroma ? 14 : 10));
        }
        Picture pic = new Picture();
        pic.w = w;
        pic.h = h;
        pic.q = q;
        pic.color = color;
        pic.argb = new int[w * h];
        Plane Y = planes[0];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                double yy = Y.v[y * w + x], cb = 128, cr = 128;
                if (color) {
                    double fx = Math.min((x + 0.5) / 2 - 0.5, (w + 1) / 2 - 1.0), fy = Math.min((y + 0.5) / 2 - 0.5, (h + 1) / 2 - 1.0);
                    cb = bilinear(planes[1], fx, fy);
                    cr = bilinear(planes[2], fx, fy);
                }
                int r = clamp(yy + 1.402 * (cr - 128));
                int g = clamp(yy - 0.344136 * (cb - 128) - 0.714136 * (cr - 128));
                int bl = clamp(yy + 1.772 * (cb - 128));
                pic.argb[y * w + x] = 0xFF000000 | (r << 16) | (g << 8) | bl;
            }
        return pic;
    }

    private static double bilinear(Plane p, double fx, double fy) {
        fx = Math.max(0, fx);
        fy = Math.max(0, fy);
        int x0 = (int) fx, y0 = (int) fy;
        int x1 = Math.min(p.w - 1, x0 + 1), y1 = Math.min(p.h - 1, y0 + 1);
        double ax = fx - x0, ay = fy - y0;
        double a = p.v[y0 * p.w + x0] * (1 - ax) + p.v[y0 * p.w + x1] * ax;
        double b = p.v[y1 * p.w + x0] * (1 - ax) + p.v[y1 * p.w + x1] * ax;
        return a * (1 - ay) + b * ay;
    }

    /** Простое сглаживание швов между блоками 8x8. */
    private static void deblock(Plane p, double th) {
        for (int y = 0; y < p.h; y++)
            for (int x = 8; x < p.w; x += 8) smooth(p.v, y * p.w + x, 1, th);
        for (int y = 8; y < p.h; y += 8)
            for (int x = 0; x < p.w; x++) smooth(p.v, y * p.w + x, p.w, th);
    }

    private static void smooth(double[] v, int i, int step, double th) {
        double a = v[i - step], b = v[i], d = b - a;
        if (Math.abs(d) >= th) return;
        v[i - step] += d / 3;
        v[i] -= d / 3;
        if (i - 2 * step >= 0) v[i - 2 * step] += d / 8;
        if (i + step < v.length) v[i + step] -= d / 8;
    }

    private static int clamp(double v) {
        int i = (int) Math.round(v);
        return i < 0 ? 0 : (i > 255 ? 255 : i);
    }

    // ---------------- автоуменьшатор ----------------
    private static final int[] SIDES = {256, 232, 208, 192, 176, 160, 144, 128, 112, 104, 96, 88, 80, 72, 64, 56, 48, 40, 32, 24, 16};

    /**
     * Подобрать размер и качество так, чтобы картинка влезла в parts SMS.
     * src — пиксели ARGB исходника (лучше заранее уменьшить до ~512 пикселей по длинной стороне).
     */
    public static Fit fit(int[] src, int sw, int sh, int parts, boolean color) {
        int budget = parts * ZxCodec.PAYLOAD_BITS;
        int rw, rh; // эталон для оценки качества
        if (sw >= sh) {
            rw = Math.min(sw, 192);
            rh = Math.max(1, (int) ((long) rw * sh / sw));
        } else {
            rh = Math.min(sh, 192);
            rw = Math.max(1, (int) ((long) rh * sw / sh));
        }
        float[][] ref = resize(src, sw, sh, rw, rh);
        Fit best = null;
        int worse = 0;
        java.util.HashSet<Long> seen = new java.util.HashSet<>();
        for (int side : SIDES) {
            int w, h;
            if (sw >= sh) {
                w = side;
                h = (int) Math.round((double) side * sh / sw / 8) * 8;
            } else {
                h = side;
                w = (int) Math.round((double) side * sw / sh / 8) * 8;
            }
            w = Math.max(8, Math.min(MAX_SIDE, w));
            h = Math.max(8, Math.min(MAX_SIDE, h));
            if (!seen.add(((long) w << 16) | h)) continue;
            Prepared p = prepare(src, sw, sh, w, h, color);
            ZxCodec.BitOut coarsest = encodePrepared(p, 31);
            if (coarsest.n > budget) continue;
            int lo = 0, hi = 31;
            ZxCodec.BitOut got = coarsest;
            while (lo < hi) { // минимальный q (лучшее качество), который влезает
                int mid = (lo + hi) >>> 1;
                ZxCodec.BitOut o = encodePrepared(p, mid);
                if (o.n <= budget) {
                    hi = mid;
                    got = o;
                } else lo = mid + 1;
            }
            if (got == coarsest && lo != 31) got = encodePrepared(p, lo);
            ZxCodec.Dec d = new ZxCodec.Dec(got.b, got.n);
            d.bits(ZxCodec.TYPE_BITS + 1);
            Picture pic = decode(d);
            double ps = psnr(ref, rw, rh, pic);
            if (best == null || ps > best.psnr) {
                best = new Fit();
                best.stream = got;
                best.bits = got.n;
                best.w = w;
                best.h = h;
                best.q = lo;
                best.color = color;
                best.preview = pic;
                best.psnr = ps;
                worse = 0;
            } else if (++worse >= 3) break;
        }
        return best;
    }

    static double psnr(float[][] ref, int rw, int rh, Picture p) {
        double se = 0;
        for (int y = 0; y < rh; y++)
            for (int x = 0; x < rw; x++) {
                double fx = (x + 0.5) * p.w / rw - 0.5, fy = (y + 0.5) * p.h / rh - 0.5;
                int c = sample(p, fx, fy);
                int i = y * rw + x;
                double dr = ((c >> 16) & 255) - ref[0][i], dg = ((c >> 8) & 255) - ref[1][i], db = (c & 255) - ref[2][i];
                se += dr * dr + dg * dg + db * db;
            }
        double mse = se / (3.0 * rw * rh) + 1e-9;
        return 10 * Math.log10(255.0 * 255.0 / mse);
    }

    /** Билинейная выборка пикселя картинки. */
    public static int sample(Picture p, double fx, double fy) {
        fx = Math.max(0, Math.min(p.w - 1, fx));
        fy = Math.max(0, Math.min(p.h - 1, fy));
        int x0 = (int) fx, y0 = (int) fy, x1 = Math.min(p.w - 1, x0 + 1), y1 = Math.min(p.h - 1, y0 + 1);
        double ax = fx - x0, ay = fy - y0;
        int c00 = p.argb[y0 * p.w + x0], c10 = p.argb[y0 * p.w + x1], c01 = p.argb[y1 * p.w + x0], c11 = p.argb[y1 * p.w + x1];
        int out = 0xFF000000;
        for (int sh = 16; sh >= 0; sh -= 8) {
            double a = ((c00 >> sh) & 255) * (1 - ax) + ((c10 >> sh) & 255) * ax;
            double b = ((c01 >> sh) & 255) * (1 - ax) + ((c11 >> sh) & 255) * ax;
            out |= clamp(a * (1 - ay) + b * ay) << sh;
        }
        return out;
    }

    /** Плавно увеличить картинку (для показа на экране). */
    public static int[] upscale(Picture p, int tw, int th) {
        int[] out = new int[tw * th];
        for (int y = 0; y < th; y++)
            for (int x = 0; x < tw; x++)
                out[y * tw + x] = sample(p, (x + 0.5) * p.w / tw - 0.5, (y + 0.5) * p.h / th - 0.5);
        return out;
    }

    // ---------------- фильтр "экран ZX Spectrum" (только для показа) ----------------
    private static final int[][] BAYER = {{0, 8, 2, 10}, {12, 4, 14, 6}, {3, 11, 1, 9}, {15, 7, 13, 5}};

    /**
     * Перерисовать картинку как экран Спектрума: в каждой клетке 8x8 только 2 цвета (INK/PAPER)
     * из палитры ZX с общим BRIGHT, плюс упорядоченный дизеринг. Результат в tw x th.
     */
    public static int[] zxify(Picture p, int tw, int th) {
        int[] img = upscale(p, tw, th);
        int[] out = new int[tw * th];
        int[][] pal = new int[2][8];
        for (int br = 0; br < 2; br++)
            for (int c = 0; c < 8; c++) {
                int v = br == 1 ? 255 : 215;
                int r = (c & 2) != 0 ? v : 0, g = (c & 4) != 0 ? v : 0, b = (c & 1) != 0 ? v : 0;
                pal[br][c] = (r << 16) | (g << 8) | b;
            }
        for (int cy = 0; cy < th; cy += 8)
            for (int cx = 0; cx < tw; cx += 8) {
                int bestErr = Integer.MAX_VALUE, bi = 0, bp = 0, bb = 0;
                for (int br = 0; br < 2; br++)
                    for (int ink = 0; ink < 8; ink++)
                        for (int paper = ink; paper < 8; paper++) {
                            int err = 0;
                            for (int y = cy; y < Math.min(th, cy + 8) && err < bestErr; y++)
                                for (int x = cx; x < Math.min(tw, cx + 8); x++) {
                                    int c = img[y * tw + x];
                                    err += Math.min(dist(c, pal[br][ink]), dist(c, pal[br][paper]));
                                }
                            if (err < bestErr) {
                                bestErr = err;
                                bi = ink;
                                bp = paper;
                                bb = br;
                            }
                        }
                int a = pal[bb][bi], b = pal[bb][bp];
                for (int y = cy; y < Math.min(th, cy + 8); y++)
                    for (int x = cx; x < Math.min(tw, cx + 8); x++) {
                        int c = img[y * tw + x];
                        double t = project(c, a, b);
                        double thr = (BAYER[y & 3][x & 3] + 0.5) / 16.0;
                        out[y * tw + x] = 0xFF000000 | (t > thr ? b : a);
                    }
            }
        return out;
    }

    private static int dist(int c1, int c2) {
        int dr = ((c1 >> 16) & 255) - ((c2 >> 16) & 255), dg = ((c1 >> 8) & 255) - ((c2 >> 8) & 255), db = (c1 & 255) - (c2 & 255);
        return dr * dr * 3 + dg * dg * 4 + db * db * 2;
    }

    /** Положение цвета c на отрезке a..b (0..1). */
    private static double project(int c, int a, int b) {
        double[] vc = {(c >> 16) & 255, (c >> 8) & 255, c & 255};
        double[] va = {(a >> 16) & 255, (a >> 8) & 255, a & 255};
        double[] vb = {(b >> 16) & 255, (b >> 8) & 255, b & 255};
        double num = 0, den = 0;
        for (int i = 0; i < 3; i++) {
            num += (vc[i] - va[i]) * (vb[i] - va[i]);
            den += (vb[i] - va[i]) * (vb[i] - va[i]);
        }
        if (den == 0) return 0;
        return Math.max(0, Math.min(1, num / den));
    }
}
