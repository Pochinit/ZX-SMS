package ru.pokrova.zxsms;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/**
 * Векторные картинки ZX-SMS (тип сообщения 5): палитра + фигуры (заливки и линии) на целочисленной сетке.
 * Чистая Java без Android — тестируется на JVM; JavaScript-версия (zxcodec.js) совпадает бит в бит,
 * включая растеризатор: одинаковый поток даёт одинаковые пиксели.
 *
 * Поток (после 3 бит типа):
 * <pre>
 *   формат 2 бит (=0) | сетка 2 бит: G = 64 &lt;&lt; g | ширина-1, высота-1 по log2(G) бит | сглаживание 1 бит
 *   K-1 4 бит | палитра K × 12 бит (RGB 4:4:4) | фон ⌈log2 K⌉ бит
 *   фигуры: [ещё=1 | вид | цвет | ...]* ещё=0
 *     заливка: n-3, первая точка — разность с первой точкой прошлой фигуры, далее приращения
 *     линия:   толщина 3 бит, число ломаных-1, у каждой: n-1, первая точка, приращения
 * </pre>
 * Все числа после палитры — адаптивным арифметическим кодированием (ступени Эксп-Голомба с контекстами).
 */
public final class ZxVector {
    private ZxVector() {}

    /** Толщина линии — доля большей стороны холста. */
    public static final double[] WIDTHS = {0.006, 0.010, 0.016, 0.024, 0.035, 0.05, 0.07, 0.1};
    /** Сторона картинки, которую получает человек (растр из вектора). */
    public static final int RENDER_SIDE = 480;

    public static final class Shape {
        public boolean line;
        public int color, width;
        /** Заливка: один контур; линия: несколько ломаных. Каждая — x0,y0,x1,y1,... в клетках сетки. */
        public final List<int[]> paths = new ArrayList<>();
    }

    public static final class Drawing {
        public int fmt, grid = 256, w, h;
        public boolean smooth;
        public int[] palette = {0xFFFFFF};
        public int bg;
        public final List<Shape> shapes = new ArrayList<>();
    }

    // ================================================================ кодирование

    private static final int PT = 1 << 16;

    private static final class Bin {
        int c0 = 1, c1 = 1, n0, n1;

        int p0() {
            int p = (int) ((long) PT * c0 / (c0 + c1));
            return Math.max(24, Math.min(PT - 24, p));
        }

        void update(int bit) {
            if (bit == 0) n0++;
            else n1++;
            if (bit == 0) c0 += 2;
            else c1 += 2;
            if (c0 + c1 > 1000) {
                c0 = (c0 + 1) >> 1;
                c1 = (c1 + 1) >> 1;
            }
        }
    }

    /** Кодер и декодер с одним интерфейсом: один и тот же обход работает в обе стороны. */
    private interface Coder {
        int bit(Bin b, int bit);

        int raw(int v, int n);

        /** Декодер: поток кончился (битый или обрезанный) — дальше читать бессмысленно. */
        boolean over();
    }

    private static final class EncC implements Coder {
        final ZxCodec.Enc e;

        EncC(ZxCodec.Enc e) {
            this.e = e;
        }

        public int bit(Bin b, int bit) {
            int p = b.p0();
            if (bit == 0) e.encode(0, p, PT);
            else e.encode(p, PT, PT);
            b.update(bit);
            return bit;
        }

        public int raw(int v, int n) {
            e.bits(v, n);
            return v;
        }

        public boolean over() {
            return false;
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

        public int raw(int ignored, int n) {
            if (d.overrun()) throw new IllegalArgumentException("вектор: поток кончился");
            return d.bits(n);
        }

        public boolean over() {
            return d.overrun();
        }
    }

    /** Набор контекстов одного вида чисел: префикс Эксп-Голомба и знак. */
    private static final class Num {
        final Bin zero = new Bin(), sign = new Bin();
        final Bin[] pre = new Bin[20];
        /** fmt 1: старший бит хвоста тоже адаптивно (по длине префикса), а не «как есть». */
        Bin[] top;

        Num() {
            for (int i = 0; i < pre.length; i++) pre[i] = new Bin();
        }

        Num tops() {
            top = new Bin[20];
            for (int i = 0; i < top.length; i++) top[i] = new Bin();
            return this;
        }

        /** v >= 0: Эксп-Голомб 0-го порядка, префикс адаптивный. */
        int u(Coder c, int v) {
            int m = v + 1, nb = 0;
            while ((m >> (nb + 1)) != 0) nb++;
            int got = 0;
            while (true) {
                int one = c.bit(pre[Math.min(got, pre.length - 1)], got < nb ? 1 : 0);
                if (one == 0) break;
                if (++got > 24) throw new IllegalArgumentException("вектор: число вне диапазона");
            }
            int rest;
            if (got == 0) rest = 0;
            else if (top == null) rest = c.raw(m & ((1 << got) - 1), got);
            else {
                int r = c.bit(top[Math.min(got, 19)], (m >> (got - 1)) & 1), low = got - 1;
                rest = low == 0 ? r : (r << low) | c.raw(m & ((1 << low) - 1), low);
            }
            return ((1 << got) | rest) - 1;
        }

        int s(Coder c, int v) {
            if (c.bit(zero, v == 0 ? 1 : 0) == 1) return 0;
            int neg = c.bit(sign, v < 0 ? 1 : 0);
            int m = u(c, Math.abs(v) - 1) + 1;
            return neg == 1 ? -m : m;
        }
    }

    /** Двоичное дерево контекстов для небольшого алфавита (цвет, толщина). */
    private static final class Sym {
        final Bin[] t;
        final int bits;

        Sym(int bits) {
            this.bits = bits;
            t = new Bin[1 << Math.max(bits, 1)];
            for (int i = 0; i < t.length; i++) t[i] = new Bin();
        }

        int code(Coder c, int v) {
            int node = 1;
            for (int i = bits - 1; i >= 0; i--) {
                int b = c.bit(t[node], (v >> i) & 1);
                node = (node << 1) | b;
            }
            return node - (1 << bits);
        }
    }

    public static int log2ceil(int k) {
        int b = 0;
        while ((1 << b) < k) b++;
        return b;
    }

    /** Общий обход: при кодировании читает d, при декодировании заполняет. */
    private static void walk(Coder c, Drawing d, boolean decoding) {
        int g = c.raw(d.fmt, 2);                              // версия формата
        if (g > 1) throw new IllegalArgumentException("вектор: неизвестный формат " + g);
        d.fmt = g;
        int gsh = c.raw(Integer.numberOfTrailingZeros(d.grid >> 6), 2);
        d.grid = 64 << gsh;
        int gb = 6 + gsh;
        d.w = c.raw(d.w - 1, gb) + 1;
        d.h = c.raw(d.h - 1, gb) + 1;
        d.smooth = c.raw(d.smooth ? 1 : 0, 1) == 1;
        int k = c.raw(d.palette.length - 1, 4) + 1;
        if (decoding) d.palette = new int[k];
        for (int i = 0; i < k; i++) {
            int p = d.palette[i];
            int q = c.raw(((p >> 20) & 15) << 8 | ((p >> 12) & 15) << 4 | ((p >> 4) & 15), 12);
            d.palette[i] = ((q >> 8) & 15) * 0x110000 + ((q >> 4) & 15) * 0x1100 + (q & 15) * 0x11;
        }
        int cb = log2ceil(k);
        d.bg = cb == 0 ? 0 : c.raw(d.bg, cb);
        Bin more = new Bin(), kind = new Bin();
        Sym col = new Sym(cb), wid = new Sym(3);
        Num nPoly = new Num(), nLines = new Num(), nPts = new Num(), start = new Num(), dx = new Num(), dy = new Num();
        // fmt 1: приращение x — в контексте величины прошлого x; y — прошлого y и только что выпавшего x.
        // Начальные вероятности всех счётчиков — из обучения на 40 картинках (PRIOR), а не 50/50:
        // в рисунке всего 50–300 точек, «учиться с нуля» на каждом слишком дорого.
        Num[] cdx = new Num[4], cdy = new Num[16];
        for (int i = 0; i < 16; i++) {
            if (i < 4) cdx[i] = new Num().tops();
            cdy[i] = new Num().tops();
        }
        List<Bin> order = new ArrayList<>();
        if (g == 1) {
            order.add(more);
            order.add(kind);
            for (Num q : new Num[]{nPoly, nLines, nPts, start}) addNum(order, q);
            for (Num q : cdx) addNum(order, q);
            for (Num q : cdy) addNum(order, q);
            int[] pr = PRIOR != null ? PRIOR : prior();
            for (int i = 0; i < order.size() && i < pr.length; i++) {
                order.get(i).c0 = 1 + pr[i];
                order.get(i).c1 = 17 - pr[i];
            }
        }
        int px = 0, py = 0;
        for (int si = 0; ; si++) {
            boolean has = c.bit(more, decoding || si < d.shapes.size() ? 1 : 0) == 1;
            if (decoding && !has) break;
            if (!decoding && si == d.shapes.size()) break;
            if (c.over() || si > 20000) throw new IllegalArgumentException("вектор: поток кончился");
            Shape s = decoding ? new Shape() : d.shapes.get(si);
            s.line = c.bit(kind, s.line ? 1 : 0) == 1;
            s.color = cb == 0 ? 0 : col.code(c, s.color);
            if (s.color >= k) throw new IllegalArgumentException("вектор: цвет вне палитры");
            int lines = 1;
            if (s.line) {
                s.width = wid.code(c, s.width);
                lines = nLines.u(c, decoding ? 0 : s.paths.size() - 1) + 1;
            }
            for (int li = 0; li < lines; li++) {
                int[] p = decoding ? null : s.paths.get(li);
                int n = s.line ? nPts.u(c, decoding ? 0 : p.length / 2 - 1) + 1 : nPoly.u(c, decoding ? 0 : p.length / 2 - 3) + 3;
                if (n > 4096) throw new IllegalArgumentException("вектор: слишком много точек");
                if (decoding) p = new int[n * 2];
                int x = px + start.s(c, decoding ? 0 : p[0] - px), y = py + start.s(c, decoding ? 0 : p[1] - py);
                p[0] = x;
                p[1] = y;
                px = x;
                py = y;
                int qx = 0, qy = 0, first = 1;
                for (int i = 1; i < n; i++) {
                    if (c.over()) throw new IllegalArgumentException("вектор: поток кончился");
                    if (g == 0) {
                        x += dx.s(c, decoding ? 0 : p[2 * i] - p[2 * i - 2]);
                        y += dy.s(c, decoding ? 0 : p[2 * i + 1] - p[2 * i - 1]);
                    } else {
                        int vx = cdx[first == 1 ? 3 : mag(qx)].s(c, decoding ? 0 : p[2 * i] - p[2 * i - 2]);
                        int vy = cdy[(first == 1 ? 3 : mag(qy)) * 4 + magA(vx)].s(c, decoding ? 0 : p[2 * i + 1] - p[2 * i - 1]);
                        x += vx;
                        y += vy;
                        qx = vx;
                        qy = vy;
                        first = 0;
                    }
                    p[2 * i] = x;
                    p[2 * i + 1] = y;
                }
                if (decoding) s.paths.add(p);
            }
            if (decoding) d.shapes.add(s);
        }
        if (REC != null && g == 1) for (int i = 0; i < order.size(); i++) {
            REC[i][0] += order.get(i).n0;
            REC[i][1] += order.get(i).n1;
        }
    }

    /** Для обучения (research/vector): подменить начальные вероятности и собрать статистику счётчиков. */
    static int[] PRIOR;
    static long[][] REC;

    /** Начальные вероятности fmt 1: шестнадцатеричная цифра q — P(0) ≈ q/16; дальше строки — 8 (50/50). */
    static final String PRIOR_HEX = "168816679bcd888888ff8888888888881e79ae888888fa112347bf8888f758bb97e888888abc7da8888888888888c748abdee8888889bc9b58888888888888e7247bede88888899acdb8888888888888ce3777cabf88888b9b8c9c888888888888fc777686d888888a6b7ab8888888888888fa8a9bf88888888cc85888888888888888f918dfe888888887bdb888888888888888f9129cf888888881aab888888888888888f838aacc8888888bcadb88888888888888b959baf88888888aca5888888888888888c937cef888888887adb888888888888888c8336bdae88888877acdb8888888888888f91568cae888888adcdef8888888888888e9468bdf8888888a9abb88888888888888e8237bef888888889acc88888888888888e82249ef8888888a99ce88888888888888ff3aba9b8888888ccd67888888888888887f6777bb8888888a99bf888888888888887f588a9c8888888acbbf888888888888889f566ae88888888c89a";
    private static int[] priorCache;

    private static int[] prior() {
        if (priorCache == null) {
            int[] p = new int[PRIOR_HEX.length()];
            for (int i = 0; i < p.length; i++) p[i] = Character.digit(PRIOR_HEX.charAt(i), 16);
            priorCache = p;
        }
        return priorCache;
    }

    private static void addNum(List<Bin> o, Num q) {
        o.add(q.zero);
        o.add(q.sign);
        for (int i = 0; i < 12; i++) o.add(q.pre[i]);
        if (q.top != null) for (int i = 0; i < 20; i++) o.add(q.top[i]);
    }

    private static int mag(int v) {
        v = Math.abs(v);
        return v == 0 ? 0 : v <= 3 ? 1 : 2;
    }

    private static int magA(int v) {
        v = Math.abs(v);
        return v == 0 ? 0 : v <= 2 ? 1 : v <= 8 ? 2 : 3;
    }

    /** Записать рисунок в кодер (после бит типа). */
    public static void encode(ZxCodec.Enc e, Drawing d) {
        walk(new EncC(e), d, false);
    }

    public static Drawing decode(ZxCodec.Dec dec) {
        Drawing d = new Drawing();
        walk(new DecC(dec), d, true);
        return d;
    }

    /** Полный поток (с типом) для рисунка. */
    public static ZxCodec.BitOut stream(Drawing d) {
        ZxCodec.Enc e = new ZxCodec.Enc();
        e.bits(ZxCodec.TYPE_VECTOR, ZxCodec.TYPE_BITS);
        encode(e, d);
        e.finish();
        return e.out;
    }

    // ================================================================ растеризатор
    // Только + - * / sqrt floor ceil над double — так JavaScript получает те же пиксели.

    private static final int SS = 3; // сглаживание: 3×3 отсчёта на пиксель

    public static ZxImage.Picture render(Drawing d, int maxSide) {
        double s = (double) maxSide / Math.max(d.w, d.h);
        int ow = Math.max(1, (int) Math.floor(d.w * s + 0.5)), oh = Math.max(1, (int) Math.floor(d.h * s + 0.5));
        int W = ow * SS, H = oh * SS;
        int[] buf = new int[W * H];
        Arrays.fill(buf, d.palette[d.bg]);
        double k = s * SS, side = Math.max(d.w, d.h);
        for (Shape sh : d.shapes) {
            int rgb = d.palette[sh.color];
            if (!sh.line) {
                int[] p = sh.paths.get(0);
                double[] pts = d.smooth && p.length >= 8 ? catmull(p) : toD(p);
                for (int i = 0; i < pts.length; i++) pts[i] *= k;
                fillPoly(buf, W, H, pts, rgb);
            } else {
                double r = Math.max(WIDTHS[sh.width] * side * k / 2, SS * 0.5);
                for (int[] p : sh.paths) {
                    int n = p.length / 2;
                    for (int i = 0; i < n; i++) disc(buf, W, H, p[2 * i] * k, p[2 * i + 1] * k, r, rgb);
                    for (int i = 0; i + 1 < n; i++) segment(buf, W, H, p[2 * i] * k, p[2 * i + 1] * k, p[2 * i + 2] * k, p[2 * i + 3] * k, r, rgb);
                }
            }
        }
        ZxImage.Picture pic = new ZxImage.Picture();
        pic.w = ow;
        pic.h = oh;
        pic.color = true;
        pic.vector = true;
        pic.argb = new int[ow * oh];
        for (int y = 0; y < oh; y++)
            for (int x = 0; x < ow; x++) {
                int r = 0, g = 0, b = 0;
                for (int j = 0; j < SS; j++)
                    for (int i = 0; i < SS; i++) {
                        int v = buf[(y * SS + j) * W + x * SS + i];
                        r += (v >> 16) & 255;
                        g += (v >> 8) & 255;
                        b += v & 255;
                    }
                int nn = SS * SS, hf = nn / 2;
                pic.argb[y * ow + x] = 0xFF000000 | ((r + hf) / nn) << 16 | ((g + hf) / nn) << 8 | ((b + hf) / nn);
            }
        return pic;
    }

    private static double[] toD(int[] p) {
        double[] o = new double[p.length];
        for (int i = 0; i < p.length; i++) o[i] = p[i];
        return o;
    }

    /** Замкнутый сплайн Катмулла-Рома через вершины: 6 отрезков на ребро. */
    static double[] catmull(int[] p) {
        int n = p.length / 2, st = 6;
        double[] o = new double[n * st * 2];
        int w = 0;
        for (int i = 0; i < n; i++) {
            int a = (i + n - 1) % n, b = i, c = (i + 1) % n, e = (i + 2) % n;
            for (int j = 0; j < st; j++) {
                double t = (double) j / st, t2 = t * t, t3 = t2 * t;
                for (int q = 0; q < 2; q++) {
                    double p0 = p[2 * a + q], p1 = p[2 * b + q], p2 = p[2 * c + q], p3 = p[2 * e + q];
                    o[w++] = 0.5 * (2 * p1 + (p2 - p0) * t + (2 * p0 - 5 * p1 + 4 * p2 - p3) * t2 + (3 * p1 - p0 - 3 * p2 + p3) * t3);
                }
            }
        }
        return o;
    }

    /** Заливка многоугольника по правилу чёт-нечет, отсчёты в центрах пикселей. */
    static void fillPoly(int[] buf, int W, int H, double[] pts, int rgb) {
        int n = pts.length / 2;
        if (n < 3) return;
        double ymin = pts[1], ymax = pts[1];
        for (int i = 1; i < n; i++) {
            ymin = Math.min(ymin, pts[2 * i + 1]);
            ymax = Math.max(ymax, pts[2 * i + 1]);
        }
        int y0 = Math.max(0, (int) Math.floor(ymin)), y1 = Math.min(H - 1, (int) Math.ceil(ymax));
        double[] xs = new double[n];
        int col = 0xFF000000 | rgb;
        for (int y = y0; y <= y1; y++) {
            double py = y + 0.5;
            int m = 0;
            for (int i = 0, j = n - 1; i < n; j = i++) {
                double ay = pts[2 * j + 1], by = pts[2 * i + 1];
                if ((ay <= py && by > py) || (by <= py && ay > py)) {
                    double ax = pts[2 * j], bx = pts[2 * i];
                    xs[m++] = ax + (py - ay) * (bx - ax) / (by - ay);
                }
            }
            sortD(xs, m);
            for (int i = 0; i + 1 < m; i += 2) {
                int xa = Math.max(0, (int) Math.ceil(xs[i] - 0.5)), xb = Math.min(W - 1, (int) Math.floor(xs[i + 1] - 0.5));
                for (int x = xa; x <= xb; x++) buf[y * W + x] = col;
            }
        }
    }

    /** Сортировка вставками: одинаково на Java и JS, без зависимости от библиотечной сортировки. */
    private static void sortD(double[] a, int n) {
        for (int i = 1; i < n; i++) {
            double v = a[i];
            int j = i - 1;
            while (j >= 0 && a[j] > v) {
                a[j + 1] = a[j];
                j--;
            }
            a[j + 1] = v;
        }
    }

    static void disc(int[] buf, int W, int H, double cx, double cy, double r, int rgb) {
        int col = 0xFF000000 | rgb;
        int y0 = Math.max(0, (int) Math.floor(cy - r)), y1 = Math.min(H - 1, (int) Math.ceil(cy + r));
        for (int y = y0; y <= y1; y++) {
            double dy = y + 0.5 - cy, q = r * r - dy * dy;
            if (q < 0) continue;
            double hw = Math.sqrt(q);
            int xa = Math.max(0, (int) Math.ceil(cx - hw - 0.5)), xb = Math.min(W - 1, (int) Math.floor(cx + hw - 0.5));
            for (int x = xa; x <= xb; x++) buf[y * W + x] = col;
        }
    }

    static void segment(int[] buf, int W, int H, double ax, double ay, double bx, double by, double r, int rgb) {
        double vx = bx - ax, vy = by - ay, len = Math.sqrt(vx * vx + vy * vy);
        if (len == 0) return;
        double nx = -vy / len * r, ny = vx / len * r;
        fillPoly(buf, W, H, new double[]{ax + nx, ay + ny, bx + nx, by + ny, bx - nx, by - ny, ax - nx, ay - ny}, rgb);
    }

    // ================================================================ трассировка: картинка → вектор

    /** Рабочее разрешение трассировки (большая сторона). */
    static final int WORK = 256;

    private static final class Region {
        int color, area, x0, y0, bw, bh;
        double enclosed, thick;
        int[] contour;        // x,y центров граничных пикселей
        boolean[] mask;       // bw*bh
    }

    private static final class Traced {
        int[] palette;
        List<Region> regions;
    }

    /** Картинка в рабочем разрешении: средним по площади. */
    static int[] downscale(int[] src, int sw, int sh, int w, int h) {
        int[] out = new int[w * h];
        for (int y = 0; y < h; y++) {
            int sy0 = y * sh / h, sy1 = Math.max(sy0 + 1, (y + 1) * sh / h);
            for (int x = 0; x < w; x++) {
                int sx0 = x * sw / w, sx1 = Math.max(sx0 + 1, (x + 1) * sw / w);
                long r = 0, g = 0, b = 0;
                int n = 0;
                for (int yy = sy0; yy < sy1; yy++)
                    for (int xx = sx0; xx < sx1; xx++) {
                        int v = src[yy * sw + xx];
                        r += (v >> 16) & 255;
                        g += (v >> 8) & 255;
                        b += v & 255;
                        n++;
                    }
                out[y * w + x] = (int) (r / n) << 16 | (int) (g / n) << 8 | (int) (b / n);
            }
        }
        return out;
    }

    /** Двусторонний фильтр 5×5: сглаживает шум, не размывая границ. */
    private static int[] bilateral(int[] img, int w, int h) {
        int[] out = new int[w * h];
        double[] ws = new double[25];
        for (int j = -2; j <= 2; j++) for (int i = -2; i <= 2; i++) ws[(j + 2) * 5 + i + 2] = Math.exp(-(i * i + j * j) / (2 * 2.0 * 2.0));
        double sc = 2 * 30.0 * 30.0;
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                int c = img[y * w + x];
                int cr = (c >> 16) & 255, cg = (c >> 8) & 255, cbl = c & 255;
                double sr = 0, sg = 0, sb = 0, sw = 0;
                for (int j = -2; j <= 2; j++) {
                    int yy = Math.min(h - 1, Math.max(0, y + j));
                    for (int i = -2; i <= 2; i++) {
                        int xx = Math.min(w - 1, Math.max(0, x + i));
                        int v = img[yy * w + xx];
                        int r = (v >> 16) & 255, g = (v >> 8) & 255, b = v & 255;
                        double dc = (r - cr) * (r - cr) + (g - cg) * (g - cg) + (b - cbl) * (b - cbl);
                        double wt = ws[(j + 2) * 5 + i + 2] * Math.exp(-dc / sc);
                        sr += wt * r;
                        sg += wt * g;
                        sb += wt * b;
                        sw += wt;
                    }
                }
                out[y * w + x] = (int) (sr / sw + 0.5) << 16 | (int) (sg / sw + 0.5) << 8 | (int) (sb / sw + 0.5);
            }
        return out;
    }

    private static double[] lab(int v) {
        double[] c = new double[3];
        for (int i = 0; i < 3; i++) {
            double u = ((v >> (16 - 8 * i)) & 255) / 255.0;
            c[i] = u <= 0.04045 ? u / 12.92 : Math.pow((u + 0.055) / 1.055, 2.4);
        }
        double X = (0.4124 * c[0] + 0.3576 * c[1] + 0.1805 * c[2]) / 0.95047;
        double Y = 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2];
        double Z = (0.0193 * c[0] + 0.1192 * c[1] + 0.9505 * c[2]) / 1.08883;
        double fx = f(X), fy = f(Y), fz = f(Z);
        return new double[]{116 * fy - 16, 500 * (fx - fy), 200 * (fy - fz)};
    }

    private static double f(double t) {
        return t > 0.008856 ? Math.cbrt(t) : 7.787 * t + 16.0 / 116;
    }

    /** K-средних в Lab (детерминированно), затем сглаживание меток большинством 3×3. */
    private static int[] quantize(int[] img, int[] smooth, int w, int h, int k, int[] palOut) {
        int n = w * h;
        double[][] px = new double[n][];
        for (int i = 0; i < n; i++) px[i] = lab(smooth[i]);
        Random rnd = new Random(1982 + k);
        double[][] cen = new double[k][];
        cen[0] = px[rnd.nextInt(n)];
        double[] dist = new double[n];
        for (int c = 1; c < k; c++) { // k-means++
            double tot = 0;
            for (int i = 0; i < n; i++) {
                double best = Double.MAX_VALUE;
                for (int j = 0; j < c; j++) best = Math.min(best, d2(px[i], cen[j]));
                dist[i] = best;
                tot += best;
            }
            double r = rnd.nextDouble() * tot;
            int pick = n - 1;
            for (int i = 0; i < n; i++) {
                r -= dist[i];
                if (r <= 0) {
                    pick = i;
                    break;
                }
            }
            cen[c] = px[pick];
        }
        int[] lbl = new int[n];
        for (int it = 0; it < 20; it++) {
            boolean moved = false;
            double[][] sum = new double[k][3];
            int[] cnt = new int[k];
            for (int i = 0; i < n; i++) {
                int bj = 0;
                double bd = Double.MAX_VALUE;
                for (int j = 0; j < k; j++) {
                    double dd = d2(px[i], cen[j]);
                    if (dd < bd) {
                        bd = dd;
                        bj = j;
                    }
                }
                if (lbl[i] != bj || it == 0) moved = true;
                lbl[i] = bj;
                cnt[bj]++;
                for (int q = 0; q < 3; q++) sum[bj][q] += px[i][q];
            }
            for (int j = 0; j < k; j++)
                if (cnt[j] > 0) cen[j] = new double[]{sum[j][0] / cnt[j], sum[j][1] / cnt[j], sum[j][2] / cnt[j]};
            if (!moved) break;
        }
        long[][] acc = new long[k][4];
        for (int i = 0; i < n; i++) {
            int v = img[i];
            acc[lbl[i]][0] += (v >> 16) & 255;
            acc[lbl[i]][1] += (v >> 8) & 255;
            acc[lbl[i]][2] += v & 255;
            acc[lbl[i]][3]++;
        }
        for (int j = 0; j < k; j++) {
            long c = Math.max(1, acc[j][3]);
            int r = q4(acc[j][0] / (double) c), g = q4(acc[j][1] / (double) c), b = q4(acc[j][2] / (double) c);
            palOut[j] = r * 0x110000 + g * 0x1100 + b * 0x11;
        }
        int[] out = new int[n];
        int[] votes = new int[k];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                Arrays.fill(votes, 0);
                for (int j = -1; j <= 1; j++)
                    for (int i = -1; i <= 1; i++) {
                        int yy = y + j, xx = x + i;
                        if (yy >= 0 && yy < h && xx >= 0 && xx < w) votes[lbl[yy * w + xx]]++;
                    }
                int own = lbl[y * w + x], best = own;
                for (int j = 0; j < k; j++) if (votes[j] > votes[best]) best = j;
                out[y * w + x] = votes[best] >= 5 ? best : own;
            }
        return out;
    }

    private static int q4(double v) {
        return Math.max(0, Math.min(15, (int) Math.floor(v / 17 + 0.5)));
    }

    private static double d2(double[] a, double[] b) {
        double x = a[0] - b[0], y = a[1] - b[1], z = a[2] - b[2];
        return x * x + y * y + z * z;
    }

    /** Связные области (4-связность) всех цветов с внешним контуром (обход Мура). */
    private static List<Region> regions(int[] lbl, int w, int h) {
        int[] comp = new int[w * h];
        Arrays.fill(comp, -1);
        List<Region> out = new ArrayList<>();
        int[] stack = new int[w * h];
        for (int s = 0; s < w * h; s++) {
            if (comp[s] >= 0) continue;
            int id = out.size(), color = lbl[s], sp = 0, area = 0;
            int x0 = w, y0 = h, x1 = -1, y1 = -1;
            stack[sp++] = s;
            comp[s] = id;
            while (sp > 0) {
                int p = stack[--sp], x = p % w, y = p / w;
                area++;
                x0 = Math.min(x0, x);
                y0 = Math.min(y0, y);
                x1 = Math.max(x1, x);
                y1 = Math.max(y1, y);
                if (x > 0 && comp[p - 1] < 0 && lbl[p - 1] == color) { comp[p - 1] = id; stack[sp++] = p - 1; }
                if (x < w - 1 && comp[p + 1] < 0 && lbl[p + 1] == color) { comp[p + 1] = id; stack[sp++] = p + 1; }
                if (y > 0 && comp[p - w] < 0 && lbl[p - w] == color) { comp[p - w] = id; stack[sp++] = p - w; }
                if (y < h - 1 && comp[p + w] < 0 && lbl[p + w] == color) { comp[p + w] = id; stack[sp++] = p + w; }
            }
            Region r = new Region();
            r.color = color;
            r.area = area;
            r.x0 = x0;
            r.y0 = y0;
            r.bw = x1 - x0 + 1;
            r.bh = y1 - y0 + 1;
            r.mask = new boolean[r.bw * r.bh];
            out.add(r);
        }
        for (int p = 0; p < w * h; p++) {
            Region r = out.get(comp[p]);
            r.mask[(p / w - r.y0) * r.bw + (p % w - r.x0)] = true;
        }
        for (Region r : out) {
            r.contour = moore(r.mask, r.bw, r.bh, r.x0, r.y0);
            double per = 0, sh = 0;
            int n = r.contour.length / 2;
            for (int i = 0; i < n; i++) {
                int j = (i + 1) % n;
                double ax = r.contour[2 * i], ay = r.contour[2 * i + 1], bx = r.contour[2 * j], by = r.contour[2 * j + 1];
                per += Math.sqrt((bx - ax) * (bx - ax) + (by - ay) * (by - ay));
                sh += ax * by - bx * ay;
            }
            r.thick = 2.0 * r.area / Math.max(1, per);
            r.enclosed = Math.max(Math.abs(sh) / 2, r.area);
        }
        return out;
    }

    private static final int[] MX = {1, 1, 0, -1, -1, -1, 0, 1}, MY = {0, 1, 1, 1, 0, -1, -1, -1};

    /** Внешний контур области: обход соседей Мура по часовой стрелке. */
    static int[] moore(boolean[] m, int w, int h, int ox, int oy) {
        int start = -1;
        for (int i = 0; i < m.length && start < 0; i++) if (m[i]) start = i;
        int sx = start % w, sy = start / w;
        List<int[]> pts = new ArrayList<>();
        pts.add(new int[]{sx, sy});
        int x = sx, y = sy, dir = 4; // пришли «с запада»: начинаем осмотр с соседа слева
        int limit = 4 * m.length + 8, firstDir = -1;
        for (int step = 0; step < limit; step++) {
            int found = -1;
            for (int t = 0; t < 8; t++) {
                int d = (dir + 1 + t) % 8, nx = x + MX[d], ny = y + MY[d];
                if (nx >= 0 && ny >= 0 && nx < w && ny < h && m[ny * w + nx]) {
                    found = d;
                    break;
                }
            }
            if (found < 0) break; // одиночный пиксель
            if (x == sx && y == sy) { // критерий Джейкоба: стоп, когда из старта уходим тем же ходом, что в начале
                if (firstDir < 0) firstDir = found;
                else if (found == firstDir) break;
            }
            x += MX[found];
            y += MY[found];
            dir = (found + 4) % 8; // откуда пришли
            pts.add(new int[]{x, y});
        }
        if (pts.size() > 1) { // последняя точка — снова старт
            int[] last = pts.get(pts.size() - 1);
            if (last[0] == sx && last[1] == sy) pts.remove(pts.size() - 1);
        }
        int[] o = new int[pts.size() * 2];
        for (int i = 0; i < pts.size(); i++) {
            o[2 * i] = pts.get(i)[0] + ox;
            o[2 * i + 1] = pts.get(i)[1] + oy;
        }
        return o;
    }

    /** Дуглас-Пекер для ломаной (closed — замкнутый контур). Возвращает оставленные точки. */
    static double[] simplify(double[] p, double eps, boolean closed) {
        int n = p.length / 2;
        if (n <= 2) return p.clone();
        boolean[] keep = new boolean[n];
        if (closed) {
            int far = 0;
            double best = -1;
            for (int i = 1; i < n; i++) {
                double dx = p[2 * i] - p[0], dy = p[2 * i + 1] - p[1], dd = dx * dx + dy * dy;
                if (dd > best) {
                    best = dd;
                    far = i;
                }
            }
            keep[0] = keep[far] = true;
            dp(p, 0, far, eps, keep);
            double[] ext = Arrays.copyOf(p, p.length + 2);
            ext[p.length] = p[0];
            ext[p.length + 1] = p[1];
            boolean[] k2 = new boolean[n + 1];
            dp(ext, far, n, eps, k2);
            for (int i = far + 1; i < n; i++) keep[i] |= k2[i];
        } else {
            keep[0] = keep[n - 1] = true;
            dp(p, 0, n - 1, eps, keep);
        }
        int m = 0;
        for (boolean b : keep) if (b) m++;
        double[] o = new double[m * 2];
        int w = 0;
        for (int i = 0; i < n; i++)
            if (keep[i]) {
                o[w++] = p[2 * i];
                o[w++] = p[2 * i + 1];
            }
        return o;
    }

    /**
     * Оптимальный многоугольник с допуском eps: наименьшее число вершин, при котором каждая точка контура
     * лежит не дальше eps от своей стороны (как первый шаг Potrace, П. Селинджер, 2003). Дуглас-Пекер этого
     * не гарантирует и обычно ставит лишние вершины. Для каждой точки i «клином» допустимых направлений
     * находится самая дальняя j, до которой можно провести одну сторону; дальше — прыжки на самую дальнюю,
     * а для замкнутого контура выбирается лучшая стартовая точка.
     */
    static double[] optimalPolygon(double[] p, double eps, boolean closed) {
        int n = p.length / 2;
        if (n <= 3) return p.clone();
        int m = closed ? 2 * n : n;
        int[] lon = new int[m];
        for (int i = 0; i < m; i++) {
            double ix = p[2 * (i % n)], iy = p[2 * (i % n) + 1];
            double lo = -Math.PI, hi = Math.PI, base = 0;
            boolean have = false;
            int j = i + 1, lim = Math.min(m - 1, i + n - 1);
            lon[i] = Math.min(i + 1, m - 1);
            for (; j <= lim; j++) {
                double dx = p[2 * (j % n)] - ix, dy = p[2 * (j % n) + 1] - iy, r = Math.sqrt(dx * dx + dy * dy);
                if (r <= eps) {
                    lon[i] = j;
                    continue;
                }
                double phi = Math.atan2(dy, dx);
                if (!have) {
                    base = phi;
                    have = true;
                }
                double a = phi - base; // угол относительно первого направления, в (-π, π]
                while (a > Math.PI) a -= 2 * Math.PI;
                while (a <= -Math.PI) a += 2 * Math.PI;
                if (a < lo || a > hi) break; // точку j одной стороной уже не достать
                lon[i] = j;
                double w = Math.asin(Math.min(1, eps / r));
                lo = Math.max(lo, a - w);
                hi = Math.min(hi, a + w);
                if (lo > hi) break;
            }
        }
        List<Integer> best = null;
        int starts = closed ? n : 1;
        for (int s0 = 0; s0 < starts; s0++) {
            List<Integer> v = new ArrayList<>();
            int i = s0, end = closed ? s0 + n : n - 1;
            v.add(s0);
            while (i < end) {
                int nx = Math.min(lon[i], end);
                if (nx <= i) nx = i + 1;
                i = nx;
                if (i < end || !closed) v.add(i % n);
                if (best != null && v.size() >= best.size()) break;
            }
            if (best == null || v.size() < best.size()) best = v;
        }
        double[] o = new double[best.size() * 2];
        for (int i = 0; i < best.size(); i++) {
            o[2 * i] = p[2 * best.get(i)];
            o[2 * i + 1] = p[2 * best.get(i) + 1];
        }
        return o;
    }

    /** Переключатель для сравнения в тестах: оптимальный многоугольник вместо Дугласа-Пекера. */
    static boolean OPT = false; // замер: Potrace-многоугольник в нашем кодировании дельт проиграл Дугласу-Пекеру

    private static double[] simplifyBest(double[] p, double eps, boolean closed) {
        return OPT ? optimalPolygon(p, eps, closed) : simplify(p, eps, closed);
    }

    private static void dp(double[] p, int a, int b, double eps, boolean[] keep) {
        if (b <= a + 1) return;
        double ax = p[2 * a], ay = p[2 * a + 1], bx = p[2 * b], by = p[2 * b + 1];
        double vx = bx - ax, vy = by - ay, len = Math.sqrt(vx * vx + vy * vy);
        int idx = -1;
        double best = eps;
        for (int i = a + 1; i < b; i++) {
            double d = len == 0 ? Math.hypot(p[2 * i] - ax, p[2 * i + 1] - ay)
                    : Math.abs(vx * (p[2 * i + 1] - ay) - vy * (p[2 * i] - ax)) / len;
            if (d > best) {
                best = d;
                idx = i;
            }
        }
        if (idx < 0) return;
        keep[idx] = true;
        dp(p, a, idx, eps, keep);
        dp(p, idx, b, eps, keep);
    }

    private static final int[][] OFF = {{0, -1}, {1, -1}, {1, 0}, {1, 1}, {0, 1}, {-1, 1}, {-1, 0}, {-1, -1}};

    /** Утончение Чжана-Суня: осевая линия тонкой области. */
    private static boolean[] thin(boolean[] m0, int w, int h) {
        boolean[] m = m0.clone();
        boolean[] nb = new boolean[8];
        boolean changed = true;
        List<Integer> del = new ArrayList<>();
        while (changed) {
            changed = false;
            for (int pass = 0; pass < 2; pass++) {
                del.clear();
                for (int y = 0; y < h; y++)
                    for (int x = 0; x < w; x++) {
                        if (!m[y * w + x]) continue;
                        int b = 0;
                        for (int i = 0; i < 8; i++) {
                            int xx = x + OFF[i][0], yy = y + OFF[i][1];
                            nb[i] = xx >= 0 && yy >= 0 && xx < w && yy < h && m[yy * w + xx];
                            if (nb[i]) b++;
                        }
                        if (b < 2 || b > 6) continue;
                        int a = 0;
                        for (int i = 0; i < 8; i++) if (!nb[i] && nb[(i + 1) % 8]) a++;
                        if (a != 1) continue;
                        boolean p2 = nb[0], p4 = nb[2], p6 = nb[4], p8 = nb[6];
                        if (pass == 0 ? (p2 && p4 && p6) || (p4 && p6 && p8) : (p2 && p4 && p8) || (p2 && p6 && p8)) continue;
                        del.add(y * w + x);
                    }
                for (int i : del) m[i] = false;
                if (!del.isEmpty()) changed = true;
            }
        }
        return m;
    }

    /** Скелет → ломаные: от концов, потом оставшиеся петли. Координаты — центры пикселей. */
    private static List<double[]> traceSkeleton(boolean[] sk, int w, int h, int ox, int oy) {
        boolean[] left = sk.clone();
        List<double[]> paths = new ArrayList<>();
        while (true) {
            int start = -1;
            for (int i = 0; i < left.length && start < 0; i++) if (left[i] && neighbors(left, w, h, i) == 1) start = i;
            if (start < 0) for (int i = 0; i < left.length && start < 0; i++) if (left[i]) start = i;
            if (start < 0) break;
            List<Integer> path = new ArrayList<>();
            int cur = start;
            left[cur] = false;
            path.add(cur);
            while (true) {
                int x = cur % w, y = cur / w, nxt = -1, bestCost = 9;
                for (int j = -1; j <= 1; j++)
                    for (int i = -1; i <= 1; i++) {
                        if (i == 0 && j == 0) continue;
                        int xx = x + i, yy = y + j;
                        if (xx < 0 || yy < 0 || xx >= w || yy >= h || !left[yy * w + xx]) continue;
                        int cost = Math.abs(i) + Math.abs(j); // по прямой — раньше, чем по диагонали
                        if (cost < bestCost) {
                            bestCost = cost;
                            nxt = yy * w + xx;
                        }
                    }
                if (nxt < 0) break;
                cur = nxt;
                left[cur] = false;
                path.add(cur);
            }
            if (path.size() >= 3) {
                double[] o = new double[path.size() * 2];
                for (int i = 0; i < path.size(); i++) {
                    o[2 * i] = path.get(i) % w + ox + 0.5;
                    o[2 * i + 1] = path.get(i) / w + oy + 0.5;
                }
                paths.add(o);
            }
        }
        return paths;
    }

    private static int neighbors(boolean[] m, int w, int h, int p) {
        int x = p % w, y = p / w, c = 0;
        for (int j = -1; j <= 1; j++)
            for (int i = -1; i <= 1; i++) {
                if (i == 0 && j == 0) continue;
                int xx = x + i, yy = y + j;
                if (xx >= 0 && yy >= 0 && xx < w && yy < h && m[yy * w + xx]) c++;
            }
        return c;
    }

    private static Traced trace(int[] img, int[] smooth, int w, int h, int k) {
        Traced t = new Traced();
        t.palette = new int[k];
        int[] lbl = quantize(img, smooth, w, h, k, t.palette);
        t.regions = regions(lbl, w, h);
        t.regions.sort((a, b) -> Double.compare(b.enclosed, a.enclosed)); // рамка раньше своей начинки
        return t;
    }

    /** Простая фигура в пикселях рабочей картинки (до квантования на сетку). */
    private static final class Proto {
        boolean line;
        int color, width, area;
        List<double[]> paths = new ArrayList<>();
    }

    /** Упростить все области с данным допуском (не зависит от сетки и порога площади — кешируется). */
    private static List<Proto> protos(Traced t, double eps, int w, int h) {
        List<Proto> out = new ArrayList<>();
        double px256 = 256.0 / Math.max(w, h);
        for (int i = 1; i < t.regions.size(); i++) {
            Region r = t.regions.get(i);
            if (r.thick < 1.1) continue; // «бахрома» сглаживания по краям
            Proto p = new Proto();
            p.color = r.color;
            p.area = r.area;
            if (r.thick <= 4.5 && r.area >= 3) { // тонкое — это линия: осевая и толщина
                p.line = true;
                double tw = r.thick * px256 / 256, bestD = 9;
                for (int q = 0; q < WIDTHS.length; q++)
                    if (Math.abs(WIDTHS[q] - tw) < bestD) {
                        bestD = Math.abs(WIDTHS[q] - tw);
                        p.width = q;
                    }
                for (double[] sk : traceSkeleton(thin(r.mask, r.bw, r.bh), r.bw, r.bh, r.x0, r.y0)) p.paths.add(simplifyBest(sk, eps, false));
                if (p.paths.isEmpty()) p.line = false;
            }
            if (!p.line) {
                double[] c = new double[r.contour.length];
                for (int q = 0; q < c.length; q++) c[q] = r.contour[q] + 0.5;
                p.paths.add(simplifyBest(c, eps, true));
            }
            out.add(p);
        }
        return out;
    }

    /** Собрать рисунок под сетку и порог площади. */
    private static Drawing assemble(Traced t, List<Proto> ps, int w, int h, int grid, boolean smooth, int minArea) {
        Drawing d = new Drawing();
        d.fmt = fitFmt;
        d.grid = grid;
        double sc = (grid - 1.0) / Math.max(w, h);
        d.w = Math.max(1, Math.min(grid, (int) Math.floor(w * sc + 0.5)));
        d.h = Math.max(1, Math.min(grid, (int) Math.floor(h * sc + 0.5)));
        sc = Math.min(d.w / (double) w, d.h / (double) h);
        d.smooth = smooth;
        d.palette = t.palette.clone();
        d.bg = t.regions.get(0).color;
        for (Proto p : ps) {
            if (p.area < minArea) continue;
            Shape s = new Shape();
            s.line = p.line;
            s.color = p.color;
            s.width = p.width;
            for (double[] path : p.paths) {
                int n = path.length / 2;
                int[] q = new int[n * 2];
                int m = 0;
                for (int i = 0; i < n; i++) {
                    int x = (int) Math.floor(path[2 * i] * sc + 0.5), y = (int) Math.floor(path[2 * i + 1] * sc + 0.5);
                    if (m > 0 && q[2 * m - 2] == x && q[2 * m - 1] == y) continue;
                    q[2 * m] = x;
                    q[2 * m + 1] = y;
                    m++;
                }
                if (s.line ? m >= 1 : m >= 3) s.paths.add(Arrays.copyOf(q, m * 2));
            }
            if (!s.paths.isEmpty()) d.shapes.add(s);
        }
        return d;
    }

    // ---------------------------------------------------------------- отбор фигур по «скорость — искажение»
    // Вместо общего порога площади: каждая фигура получает оценку «сколько ошибки убирает» (ΔD) и «сколько стоит» (ΔR),
    // в бюджет берутся фигуры с лучшим отношением ΔD/ΔR (жадное решение задачи о рюкзаке, лагранжев отбор).

    /** Простой растеризатор для анализа (без сглаживания, в рабочем разрешении): отдаёт отрезки строк. */
    private interface Span {
        void fill(int y, int xa, int xb);
    }

    private static void scanPoly(double[] pts, int W, int H, Span f) {
        int n = pts.length / 2;
        if (n < 3) return;
        double ymin = pts[1], ymax = pts[1];
        for (int i = 1; i < n; i++) {
            ymin = Math.min(ymin, pts[2 * i + 1]);
            ymax = Math.max(ymax, pts[2 * i + 1]);
        }
        int y0 = Math.max(0, (int) Math.floor(ymin)), y1 = Math.min(H - 1, (int) Math.ceil(ymax));
        double[] xs = new double[n];
        for (int y = y0; y <= y1; y++) {
            double py = y + 0.5;
            int m = 0;
            for (int i = 0, j = n - 1; i < n; j = i++) {
                double ay = pts[2 * j + 1], by = pts[2 * i + 1];
                if ((ay <= py && by > py) || (by <= py && ay > py))
                    xs[m++] = pts[2 * j] + (py - ay) * (pts[2 * i] - pts[2 * j]) / (by - ay);
            }
            sortD(xs, m);
            for (int i = 0; i + 1 < m; i += 2) {
                int xa = Math.max(0, (int) Math.ceil(xs[i] - 0.5)), xb = Math.min(W - 1, (int) Math.floor(xs[i + 1] - 0.5));
                if (xa <= xb) f.fill(y, xa, xb);
            }
        }
    }

    private static void scanShape(Shape sh, Drawing d, double k, int W, int H, Span f) {
        if (!sh.line) {
            int[] p = sh.paths.get(0);
            double[] pts = d.smooth && p.length >= 8 ? catmull(p) : toD(p);
            for (int i = 0; i < pts.length; i++) pts[i] *= k;
            scanPoly(pts, W, H, f);
            return;
        }
        double r = Math.max(WIDTHS[sh.width] * Math.max(d.w, d.h) * k / 2, 0.5);
        for (int[] p : sh.paths) {
            int n = p.length / 2;
            for (int i = 0; i < n; i++) { // круг — 12-угольником
                double cx = p[2 * i] * k, cy = p[2 * i + 1] * k;
                double[] c = new double[24];
                for (int q = 0; q < 12; q++) {
                    c[2 * q] = cx + r * Math.cos(q * Math.PI / 6);
                    c[2 * q + 1] = cy + r * Math.sin(q * Math.PI / 6);
                }
                scanPoly(c, W, H, f);
            }
            for (int i = 0; i + 1 < n; i++) {
                double ax = p[2 * i] * k, ay = p[2 * i + 1] * k, bx = p[2 * i + 2] * k, by = p[2 * i + 3] * k;
                double vx = bx - ax, vy = by - ay, len = Math.sqrt(vx * vx + vy * vy);
                if (len == 0) continue;
                double nx = -vy / len * r, ny = vx / len * r;
                scanPoly(new double[]{ax + nx, ay + ny, bx + nx, by + ny, bx - nx, by - ny, ax - nx, ay - ny}, W, H, f);
            }
        }
    }

    /** Длина знакового числа в коде Эксп-Голомба (с флагом нуля) — оценка цены координаты. */
    private static int egBits(int v) {
        if (v == 0) return 1;
        int m = Math.abs(v), nb = 0;
        while ((m >> (nb + 1)) != 0) nb++;
        return 2 + 2 * nb + 1;
    }

    private static double shapeCost(Shape sh, int cb) {
        double b = 2 + cb + (sh.line ? 3 + egBits(sh.paths.size()) : 0);
        int px = 0, py = 0;
        for (int[] p : sh.paths) {
            b += egBits(p.length / 2) + egBits(p[0] - px) + egBits(p[1] - py);
            px = p[0];
            py = p[1];
            for (int i = 2; i < p.length; i++) b += egBits(p[i] - p[i - 2]);
        }
        return b * (fitFmt == 1 ? 0.84 : 0.9); // адаптивные контексты кодера сжимают ещё на ~10% (fmt 1 — на ~16%)
    }

    private static int err3(int a, int b) {
        int e = 0;
        for (int s = 0; s <= 16; s += 8) {
            int d = ((a >> s) & 255) - ((b >> s) & 255);
            e += d * d;
        }
        return e;
    }

    /**
     * Рисунок в бюджет с лагранжевым отбором фигур: польза каждой фигуры — насколько она уменьшает ошибку
     * там, где видна в итоге (с учётом того, что под ней), цена — её биты. Две итерации: после первого отбора
     * польза пересчитывается, потому что «то, что под фигурой», зависит от отобранных.
     */
    private static Drawing rdSelect(Traced t, List<Proto> ps, int[] img, int w, int h, int grid, boolean smooth, int budget) {
        Drawing all = assemble(t, ps, w, h, grid, smooth, 0);
        int n = all.shapes.size();
        if (n == 0) return all;
        int cb = log2ceil(all.palette.length);
        double head = 2 + 2 + 2 * (6 + Integer.numberOfTrailingZeros(grid >> 6)) + 1 + 4 + 12 * all.palette.length + cb + 1;
        double[] cost = new double[n];
        for (int i = 0; i < n; i++) cost[i] = shapeCost(all.shapes.get(i), cb);
        boolean[] on = new boolean[n];
        java.util.Arrays.fill(on, true);
        final double k = Math.min(w / (double) all.w, h / (double) all.h);
        int[] owner = new int[w * h], under = new int[w * h];
        for (int iter = 0; iter < 2; iter++) {
            java.util.Arrays.fill(owner, -1);
            for (int i = 0; i < n; i++) {
                if (!on[i]) continue;
                final int id = i;
                scanShape(all.shapes.get(i), all, k, w, h, (y, xa, xb) -> {
                    for (int x = xa; x <= xb; x++) {
                        under[y * w + x] = owner[y * w + x];
                        owner[y * w + x] = id;
                    }
                });
            }
            double[] gain = new double[n];
            int bg = all.palette[all.bg];
            for (int p = 0; p < w * h; p++) {
                int o = owner[p];
                if (o < 0) continue;
                int u = under[p], uc = u < 0 ? bg : all.palette[all.shapes.get(u).color];
                gain[o] += err3(img[p], uc) - err3(img[p], all.palette[all.shapes.get(o).color]);
            }
            Integer[] order = new Integer[n];
            for (int i = 0; i < n; i++) order[i] = i;
            final double[] g = gain;
            java.util.Arrays.sort(order, (a, b) -> Double.compare(g[b] / cost[b], g[a] / cost[a]));
            boolean[] next = new boolean[n];
            double used = head;
            for (int i : order) {
                if (g[i] <= 0 || (iter > 0 && !on[i])) continue; // во втором проходе — только из уже отобранных и с пользой
                if (used + cost[i] > budget) continue;
                used += cost[i];
                next[i] = true;
            }
            if (iter == 0) on = next;
            else {
                // добрать из невошедших, что ещё влезает (по оценке)
                for (int i : order) if (!next[i] && g[i] > 0 && on[i] && used + cost[i] <= budget) { next[i] = true; used += cost[i]; }
                on = next;
            }
        }
        // точная подгонка: оценка цены приблизительная — убираем худшие по пользе, пока не влезет
        Drawing d = subset(all, on);
        while (bits(d) > budget) {
            int worst = -1;
            double wv = Double.MAX_VALUE;
            for (int i = 0; i < n; i++) if (on[i] && cost[i] > 0) {
                double v = area(all.shapes.get(i)) / cost[i];
                if (v < wv) { wv = v; worst = i; }
            }
            if (worst < 0) break;
            on[worst] = false;
            d = subset(all, on);
        }
        return d;
    }

    private static double area(Shape s) {
        int[] p = s.paths.get(0);
        if (s.line) return p.length;
        double a = 0;
        for (int i = 0, n = p.length / 2; i < n; i++) {
            int j = (i + 1) % n;
            a += (double) p[2 * i] * p[2 * j + 1] - (double) p[2 * j] * p[2 * i + 1];
        }
        return Math.abs(a) / 2;
    }

    private static Drawing subset(Drawing all, boolean[] on) {
        Drawing d = new Drawing();
        d.fmt = all.fmt;
        d.grid = all.grid;
        d.w = all.w;
        d.h = all.h;
        d.smooth = all.smooth;
        d.palette = all.palette;
        d.bg = all.bg;
        for (int i = 0; i < all.shapes.size(); i++) if (on[i]) d.shapes.add(all.shapes.get(i));
        return d;
    }

    /** Переключатель для сравнения в тестах: true — лагранжев отбор, false — прежний порог площади. */
    static boolean RD = true;

    private static int bits(Drawing d) {
        return stream(d).n;
    }

    /** Ошибка (сумма квадратов по яркости) между рабочей картинкой и рисунком. */
    private static double error(int[] img, int w, int h, Drawing d) {
        ZxImage.Picture p = render(d, Math.max(w, h));
        int[] a = p.w == w && p.h == h ? p.argb : downscale(p.argb, p.w, p.h, w, h);
        double e = 0;
        for (int i = 0; i < w * h; i++) {
            int u = img[i], v = a[i];
            for (int s = 0; s <= 16; s += 8) {
                int du = ((u >> s) & 255) - ((v >> s) & 255);
                e += du * du;
            }
        }
        return e;
    }

    /** Прогресс подбора (0..1) — для полоски «векторизую…». */
    public interface Progress {
        void at(double f);
    }

    /**
     * Векторизовать картинку в бюджет parts SMS. Перебирает число цветов, сетку, сглаживание и допуски,
     * берёт вариант с наименьшей ошибкой, который влезает. null — не влезает даже самый простой.
     */
    public static ZxImage.Fit fit(int[] src, int sw, int sh, int parts, Progress pr) {
        return fit(src, sw, sh, parts, 0, pr);
    }

    /** Формат, в котором подбирается рисунок (fit вызывается по одному за раз). */
    private static int fitFmt;

    /** fmt 1 — на 5–6 % плотнее, но читается только ZX-SMS 3.8+; собеседнику постарше — fmt 0. */
    public static synchronized ZxImage.Fit fit(int[] src, int sw, int sh, int parts, int fmt, Progress pr) {
        fitFmt = fmt;
        int budget = parts * ZxCodec.PAYLOAD_BITS;
        double k = (double) WORK / Math.max(sw, sh);
        int w = Math.max(8, (int) Math.round(sw * Math.min(1, k))), h = Math.max(8, (int) Math.round(sh * Math.min(1, k)));
        int[] img = downscale(src, sw, sh, w, h);
        int[] sm = bilateral(img, w, h);
        int ew = Math.max(8, w / 2), eh = Math.max(8, h / 2); // ошибку считаем на половинном размере — быстрее
        int[] small = downscale(img, w, h, ew, eh);
        boolean big = parts >= 2; // при большом бюджете — ещё мельче: больше цветов, точнее контуры
        int[] ks = big ? new int[]{2, 3, 4, 6, 8, 12, 16} : new int[]{2, 3, 4, 6, 8};
        double[] epss = big ? new double[]{0.45, 0.7, 1.1, 1.6, 2.4, 3.5, 5.0, 8.0} : new double[]{0.7, 1.1, 1.6, 2.4, 3.5, 5.0, 8.0};
        int[] grids = {64, 128, 256};
        int[] areas = big ? new int[]{2, 4, 12, 30, 80, 200, 600, 1500} : new int[]{4, 12, 30, 80, 200, 600, 1500};
        Drawing best = null;
        double bestErr = Double.MAX_VALUE;
        int total = ks.length * epss.length, done = 0;
        for (int kk : ks) {
            Traced t = trace(img, sm, w, h, kk);
            for (double eps : epss) {
                List<Proto> ps = protos(t, eps, w, h);
                for (int grid : grids)
                    for (int smooth = 0; smooth < 2; smooth++) {
                        if (RD) {
                            Drawing d = rdSelect(t, ps, img, w, h, grid, smooth == 1, budget);
                            if (bits(d) <= budget) {
                            double e = error(small, ew, eh, d);
                            if (e < bestErr) {
                                bestErr = e;
                                best = d;
                            }
                            }
                            // и прежний порог площади тоже: на части картинок он лучше, берём лучшее из двух
                        }
                        for (int a : areas) {
                            Drawing d = assemble(t, ps, w, h, grid, smooth == 1, a);
                            if (bits(d) > budget) continue;
                            double e = error(small, ew, eh, d);
                            if (e < bestErr) {
                                bestErr = e;
                                best = d;
                            }
                            break; // самый мелкий порог, который влез, — лучший при этих параметрах
                        }
                    }
                if (pr != null) pr.at(++done / (double) total);
            }
        }
        if (best == null) return null;
        ZxImage.Fit f = new ZxImage.Fit();
        f.stream = stream(best);
        f.bits = f.stream.n;
        f.preview = render(best, RENDER_SIDE);
        f.w = f.preview.w;
        f.h = f.preview.h;
        f.color = true;
        f.q = best.shapes.size();
        f.psnr = 10 * Math.log10(255.0 * 255 * 3 * ew * eh / Math.max(1, bestErr));
        return f;
    }

    // ================================================================ сравнение качества

    /** SSIM по яркости блоками 8×8 (для подсказки «что лучше: вектор или сжатое»). */
    public static double ssim(int[] a, int aw, int ah, int[] b, int bw, int bh) {
        int w = 128, h = Math.max(8, 128 * ah / aw);
        int[] x = downscale(a, aw, ah, w, h), y = downscale(b, bw, bh, w, h);
        double c1 = 6.5025, c2 = 58.5225, sum = 0;
        int n = 0;
        for (int by = 0; by + 8 <= h; by += 4)
            for (int bx = 0; bx + 8 <= w; bx += 4) {
                double mx = 0, my = 0, vx = 0, vy = 0, cxy = 0;
                for (int j = 0; j < 8; j++)
                    for (int i = 0; i < 8; i++) {
                        double p = luma(x[(by + j) * w + bx + i]), q = luma(y[(by + j) * w + bx + i]);
                        mx += p;
                        my += q;
                        vx += p * p;
                        vy += q * q;
                        cxy += p * q;
                    }
                mx /= 64;
                my /= 64;
                vx = vx / 64 - mx * mx;
                vy = vy / 64 - my * my;
                cxy = cxy / 64 - mx * my;
                sum += ((2 * mx * my + c1) * (2 * cxy + c2)) / ((mx * mx + my * my + c1) * (vx + vy + c2));
                n++;
            }
        return n == 0 ? 0 : sum / n;
    }

    private static double luma(int v) {
        return 0.299 * ((v >> 16) & 255) + 0.587 * ((v >> 8) & 255) + 0.114 * (v & 255);
    }
}
