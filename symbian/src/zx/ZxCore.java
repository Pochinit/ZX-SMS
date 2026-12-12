package zx;

import java.io.InputStream;
import java.util.Hashtable;
import java.util.Random;
import java.util.Vector;

/**
 * Ядро ZX-SMS для Java ME (Symbian, кнопочные Nokia/Sony Ericsson/Samsung): текст и формулы.
 * Бит в бит совпадает с Android-версией (ZxCodec/ZxModel): PPM-3 по тому же corpus.txt,
 * тот же арифметический кодер, кадр "ZX" + 158 цифр по основанию 77 (990 бит, CRC-8).
 * Написано в стиле Java 1.3: CLDC 1.1 не знает коллекций Java 5, BigInteger и регулярных выражений.
 */
public final class ZxCore {
    public static final int VERSION = 3;
    public static final String PREFIX = "ZX";
    public static final String DIGITS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789!#%()*+,-./:;=?";
    public static final int RADIX = 77, FRAME_CHARS = 158, FRAME_LEN = 160, FRAME_BITS = 990, CRC_BITS = 8;
    public static final int HDR_BITS = 25, PAYLOAD_BITS = FRAME_BITS - HDR_BITS - CRC_BITS, MAX_PARTS = 32;
    public static final int TYPE_TEXT = 0, TYPE_IMAGE = 1, TYPE_FORMULA = 2, TYPE_VOICE = 3, TYPE_BEACON = 4, TYPE_VECTOR = 5, TYPE_SERVICE = 6;

    // ---------------- арифметический кодер ----------------
    static final long TOP = 0xFFFFFFFFL, HALF = 0x80000000L, Q1 = 0x40000000L, Q3 = 0xC0000000L;

    public static final class Bits {
        public boolean[] b = new boolean[1024];
        public int n;

        void put(boolean v) {
            if (n == b.length) {
                boolean[] x = new boolean[n * 2];
                System.arraycopy(b, 0, x, 0, n);
                b = x;
            }
            b[n++] = v;
        }
    }

    static final class Enc {
        long low = 0, high = TOP;
        int pending = 0;
        final Bits out = new Bits();

        private void emit(boolean bit) {
            out.put(bit);
            for (; pending > 0; pending--) out.put(!bit);
        }

        void encode(int lo, int hi, int tot) {
            long range = high - low + 1;
            high = low + range * hi / tot - 1;
            low = low + range * lo / tot;
            while (true) {
                if (high < HALF) emit(false);
                else if (low >= HALF) {
                    emit(true);
                    low -= HALF;
                    high -= HALF;
                } else if (low >= Q1 && high < Q3) {
                    pending++;
                    low -= Q1;
                    high -= Q1;
                } else break;
                low = low << 1;
                high = (high << 1) | 1;
            }
        }

        void bits(int v, int n) {
            for (int i = n - 1; i >= 0; i--) {
                int b = (v >> i) & 1;
                encode(b, b + 1, 2);
            }
        }

        void finish() {
            pending++;
            emit(low >= Q1);
        }
    }

    static final class Dec {
        long low = 0, high = TOP, value = 0;
        final boolean[] in;
        final int n;
        int pos = 0;

        Dec(boolean[] in, int n) {
            this.in = in;
            this.n = n;
            for (int i = 0; i < 32; i++) value = (value << 1) | next();
        }

        private int next() {
            int v = (pos < n && in[pos]) ? 1 : 0;
            pos++;
            return v;
        }

        int target(int tot) {
            long range = high - low + 1;
            return (int) (((value - low + 1) * tot - 1) / range);
        }

        void consume(int lo, int hi, int tot) {
            long range = high - low + 1;
            high = low + range * hi / tot - 1;
            low = low + range * lo / tot;
            while (true) {
                if (high < HALF) {
                    // ничего
                } else if (low >= HALF) {
                    low -= HALF;
                    high -= HALF;
                    value -= HALF;
                } else if (low >= Q1 && high < Q3) {
                    low -= Q1;
                    high -= Q1;
                    value -= Q1;
                } else break;
                low = low << 1;
                high = (high << 1) | 1;
                value = (value << 1) | next();
            }
        }

        int bits(int n) {
            int v = 0;
            for (int i = 0; i < n; i++) {
                int t = target(2);
                int b = t >= 1 ? 1 : 0;
                consume(b, b + 1, 2);
                v = (v << 1) | b;
            }
            return v;
        }

        boolean overrun() {
            return pos > n + 64;
        }
    }

    // ---------------- модель текста (как ZxModel) ----------------
    static final class Model {
        static final int EOF = 0, ESC = 1, TOT = 1 << 20;
        static final String CHARS = " \nабвгдеёжзийклмнопрстуфхцчшщъыьэюя"
                + "АБВГДЕЁЖЗИЙКЛМНОПРСТУФХЦЧШЩЪЫЬЭЮЯ"
                + "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
                + "0123456789"
                + ".,!?-:;()\"'«»—–/+=%@#*&_…№<>[]{}~^$€₽|\\";
        final int A = 2 + CHARS.length(), NL, maxOrder = 3, adaptWeight = 2;
        final Hashtable[] ctx = new Hashtable[4], stat = new Hashtable[4];
        final char[] chr = new char[A];

        Model(String corpus) {
            for (int i = 0; i < CHARS.length(); i++) chr[i + 2] = CHARS.charAt(i);
            NL = symOf('\n');
            for (int k = 0; k <= maxOrder; k++) {
                ctx[k] = new Hashtable();
                stat[k] = new Hashtable();
            }
            train(corpus);
        }

        int symOf(char ch) {
            int i = CHARS.indexOf(ch);
            return i < 0 ? ESC : i + 2;
        }

        private void train(String corpus) {
            int[] h = new int[maxOrder];
            int start = 0, n = corpus.length();
            while (start <= n) {
                int end = corpus.indexOf('\n', start);
                if (end < 0) end = n;
                String line = corpus.substring(start, end);
                start = end + 1;
                if (line.length() > 0 && line.charAt(line.length() - 1) == '\r') line = line.substring(0, line.length() - 1);
                if (blank(line) || line.startsWith("##")) continue;
                String text = replaceAll(line, "\\n", "\n");
                for (int j = 0; j < maxOrder; j++) h[j] = NL;
                for (int i = 0; i <= text.length(); i++) {
                    int s = i == text.length() ? EOF : symOf(text.charAt(i));
                    count(h, s, 1);
                    push(h, s);
                }
            }
        }

        private static boolean blank(String s) {
            for (int i = 0; i < s.length(); i++) if (s.charAt(i) > ' ') return false;
            return true;
        }

        void push(int[] h, int s) {
            for (int i = h.length - 1; i > 0; i--) h[i] = h[i - 1];
            if (h.length > 0) h[0] = s;
        }

        private Long key(int[] h, int k) {
            long key = k;
            for (int i = 0; i < k; i++) key = key * 1000 + h[i];
            return new Long(key);
        }

        private void count(int[] h, int s, int w) {
            for (int k = 0; k <= maxOrder; k++) {
                Long kk = key(h, k);
                int[] a = (int[]) ctx[k].get(kk);
                int[] st = (int[]) stat[k].get(kk);
                if (a == null) {
                    if (w < 0) continue;
                    a = new int[A];
                    st = new int[2];
                    ctx[k].put(kk, a);
                    stat[k].put(kk, st);
                }
                int before = a[s];
                a[s] += w;
                st[0] += w;
                if (before == 0 && a[s] > 0) st[1]++;
                if (before > 0 && a[s] == 0) st[1]--;
            }
        }

        private int[] freqs(int[] h) {
            long[] f = new long[A];
            int[] a0 = (int[]) ctx[0].get(key(h, 0));
            long t = 0;
            for (int i = 0; i < A; i++) {
                f[i] = (a0 == null ? 0 : a0[i]) + 1;
                t += f[i];
            }
            for (int k = 1; k <= maxOrder; k++) {
                Long kk = key(h, k);
                int[] a = (int[]) ctx[k].get(kk);
                if (a == null) continue;
                int[] st = (int[]) stat[k].get(kk);
                if (st[0] <= 0) continue;
                long d = st[1];
                for (int i = 0; i < A; i++) f[i] = (long) a[i] * t + d * f[i];
                t = (st[0] + d) * t;
                while (t > (1L << 31)) {
                    t = 0;
                    for (int i = 0; i < A; i++) {
                        f[i] >>= 1;
                        t += f[i];
                    }
                }
            }
            int[] q = new int[A + 1];
            long span = TOT - A;
            for (int i = 0; i < A; i++) q[i + 1] = q[i] + 1 + (int) (f[i] * span / t);
            return q;
        }

        synchronized void compress(Enc e, String text) {
            int[] h = new int[maxOrder];
            for (int j = 0; j < maxOrder; j++) h[j] = NL;
            Vector undo = new Vector();
            try {
                for (int i = 0; i <= text.length(); i++) {
                    char ch = i == text.length() ? 0 : text.charAt(i);
                    int s = i == text.length() ? EOF : symOf(ch);
                    int[] q = freqs(h);
                    e.encode(q[s], q[s + 1], q[A]);
                    if (s == ESC) e.bits(ch, 16);
                    adapt(h, s, undo);
                    push(h, s);
                }
            } finally {
                revert(undo);
            }
        }

        synchronized String decompress(Dec d) {
            StringBuffer sb = new StringBuffer();
            int[] h = new int[maxOrder];
            for (int j = 0; j < maxOrder; j++) h[j] = NL;
            Vector undo = new Vector();
            try {
                for (int guard = 0; guard < 20000; guard++) {
                    int[] q = freqs(h);
                    int t = d.target(q[A]);
                    int lo = 0, hi = A - 1;
                    while (lo < hi) {
                        int mid = (lo + hi + 1) >>> 1;
                        if (q[mid] <= t) lo = mid;
                        else hi = mid - 1;
                    }
                    int s = lo;
                    d.consume(q[s], q[s + 1], q[A]);
                    if (s == EOF) return sb.toString();
                    if (s == ESC) sb.append((char) d.bits(16));
                    else sb.append(chr[s]);
                    adapt(h, s, undo);
                    push(h, s);
                    if (d.overrun()) break;
                }
            } finally {
                revert(undo);
            }
            throw new IllegalStateException("нет конца сообщения");
        }

        private void adapt(int[] h, int s, Vector undo) {
            count(h, s, adaptWeight);
            int[] rec = new int[maxOrder + 1];
            System.arraycopy(h, 0, rec, 0, maxOrder);
            rec[maxOrder] = s;
            undo.addElement(rec);
        }

        private void revert(Vector undo) {
            for (int i = undo.size() - 1; i >= 0; i--) {
                int[] rec = (int[]) undo.elementAt(i);
                int[] h = new int[maxOrder];
                System.arraycopy(rec, 0, h, 0, maxOrder);
                count(h, rec[maxOrder], -adaptWeight);
            }
        }
    }

    // ---------------- кадры ----------------
    private final Model text, formula;
    private final Random rnd = new Random();

    public ZxCore(String corpus, String formulas) {
        text = new Model(corpus);
        formula = new Model(formulas);
    }

    public static String readResource(String name) {
        try {
            InputStream in = ZxCore.class.getResourceAsStream(name);
            if (in == null) return "";
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            for (int r; (r = in.read(buf)) > 0; ) bo.write(buf, 0, r);
            in.close();
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    static String replaceAll(String s, String a, String b) {
        StringBuffer sb = new StringBuffer();
        int i = 0;
        while (true) {
            int j = s.indexOf(a, i);
            if (j < 0) break;
            sb.append(s.substring(i, j)).append(b);
            i = j + a.length();
        }
        sb.append(s.substring(i));
        return sb.toString();
    }

    public static String normalize(String t) {
        return replaceAll(t, "\r\n", "\n").replace('\r', '\n');
    }

    public static int partsFor(int bits) {
        return Math.max(1, (bits + PAYLOAD_BITS - 1) / PAYLOAD_BITS);
    }

    private Enc textStream(String t) {
        Enc e = new Enc();
        e.bits(TYPE_TEXT, 3);
        text.compress(e, normalize(t));
        e.finish();
        return e;
    }

    public int bitLength(String t) {
        return textStream(t).out.n;
    }

    /** Текст → кадры SMS (по 160 знаков, каждая — одна обычная SMS). */
    public String[] encode(String t) {
        return pack(textStream(t).out, rnd.nextInt(4096));
    }

    public static String[] pack(Bits bo, int mid) {
        int parts = partsFor(bo.n);
        if (parts > MAX_PARTS) throw new IllegalArgumentException("Слишком длинно: больше 32 SMS");
        String[] out = new String[parts];
        for (int p = 0; p < parts; p++) {
            boolean[] f = new boolean[FRAME_BITS];
            int k = 0;
            k = putBits(f, k, VERSION, 3);
            k = putBits(f, k, mid & 4095, 12);
            k = putBits(f, k, p, 5);
            k = putBits(f, k, parts - 1, 5);
            for (int i = 0; i < PAYLOAD_BITS; i++) {
                int src = p * PAYLOAD_BITS + i;
                f[k++] = src < bo.n && bo.b[src];
            }
            putBits(f, k, crc8(f, k), 8);
            out[p] = PREFIX + toDigits(f);
        }
        return out;
    }

    /** Кадр: {версия, номер, часть, всего} + данные. */
    public static final class Frame {
        public int version, msgId, index, total;
        public boolean[] payload;
    }

    public static Frame parseFrame(String sms) {
        if (sms == null || sms.length() != FRAME_LEN || !sms.startsWith(PREFIX)) return null;
        // 158 цифр по основанию 77 → 990 бит: «большое число» в массиве по 16 бит
        int[] v = new int[(FRAME_BITS + 15) / 16 + 1];
        for (int i = PREFIX.length(); i < FRAME_LEN; i++) {
            int dgt = DIGITS.indexOf(sms.charAt(i));
            if (dgt < 0) return null;
            long carry = dgt;
            for (int j = v.length - 1; j >= 0; j--) {
                long x = (long) v[j] * RADIX + carry;
                v[j] = (int) (x & 0xFFFF);
                carry = x >>> 16;
            }
            if (carry != 0) return null;
        }
        int totalBits = v.length * 16;
        boolean[] all = new boolean[totalBits];
        for (int j = 0; j < v.length; j++)
            for (int b = 0; b < 16; b++) all[j * 16 + b] = ((v[j] >> (15 - b)) & 1) == 1;
        for (int i = 0; i < totalBits - FRAME_BITS; i++) if (all[i]) return null;
        boolean[] f = new boolean[FRAME_BITS];
        System.arraycopy(all, totalBits - FRAME_BITS, f, 0, FRAME_BITS);
        int k = FRAME_BITS - CRC_BITS;
        if (crc8(f, k) != getBits(f, k, 8)) return null;
        Frame fr = new Frame();
        fr.version = getBits(f, 0, 3);
        fr.msgId = getBits(f, 3, 12);
        if (fr.version != VERSION) {
            fr.total = 1;
            return fr;
        }
        fr.index = getBits(f, 15, 5);
        fr.total = getBits(f, 20, 5) + 1;
        if (fr.index >= fr.total) return null;
        fr.payload = new boolean[PAYLOAD_BITS];
        System.arraycopy(f, HDR_BITS, fr.payload, 0, PAYLOAD_BITS);
        return fr;
    }

    /** Все кадры в тексте (несколько SMS подряд, пробелы и переносы не мешают). */
    public static Vector findFrames(String t) {
        StringBuffer sb = new StringBuffer();
        for (int i = 0; i < t.length(); i++) if (t.charAt(i) > ' ') sb.append(t.charAt(i));
        String s = sb.toString();
        Vector out = new Vector();
        int i = 0;
        while (i + FRAME_LEN <= s.length()) {
            int j = s.indexOf(PREFIX, i);
            if (j < 0 || j + FRAME_LEN > s.length()) break;
            Frame fr = parseFrame(s.substring(j, j + FRAME_LEN));
            if (fr != null) {
                out.addElement(fr);
                i = j + FRAME_LEN;
            } else i = j + 1;
        }
        return out;
    }

    /** Расшифровать все сообщения из вставленного текста: по сообщению на строку результата. */
    public String decodeAll(String pasted) {
        Vector fs = findFrames(pasted);
        if (fs.isEmpty()) return null;
        StringBuffer out = new StringBuffer();
        Vector done = new Vector();
        for (int a = 0; a < fs.size(); a++) {
            Frame f0 = (Frame) fs.elementAt(a);
            Integer id = new Integer(f0.msgId * 8 + f0.version);
            if (done.contains(id)) continue;
            done.addElement(id);
            if (out.length() > 0) out.append("\n\n");
            if (f0.version != VERSION) {
                out.append("[кадр другой версии ZX-SMS — обновите программу]");
                continue;
            }
            Frame[] got = new Frame[f0.total];
            for (int b = a; b < fs.size(); b++) {
                Frame f = (Frame) fs.elementAt(b);
                if (f.msgId == f0.msgId && f.version == f0.version && f.total == f0.total) got[f.index] = f;
            }
            int have = 0;
            for (int i = 0; i < got.length; i++) if (got[i] != null) have++;
            if (have < got.length) {
                out.append("[пришло " + have + " из " + got.length + " частей — вставьте остальные]");
                continue;
            }
            boolean[] all = new boolean[got.length * PAYLOAD_BITS];
            for (int i = 0; i < got.length; i++) System.arraycopy(got[i].payload, 0, all, i * PAYLOAD_BITS, PAYLOAD_BITS);
            out.append(decodeStream(all));
        }
        return out.toString();
    }

    String decodeStream(boolean[] all) {
        Dec d = new Dec(all, all.length);
        int type = d.bits(3);
        try {
            switch (type) {
                case TYPE_TEXT:
                    return text.decompress(d);
                case TYPE_FORMULA:
                    return "[формула] " + formula.decompress(d);
                case TYPE_BEACON:
                    d.bits(2);
                    return "[визитка ZX-SMS] " + text.decompress(d);
                case TYPE_IMAGE:
                case TYPE_VECTOR:
                    return "[картинка — её покажет ZX-SMS на Android или в браузере: покрова.рф/zxsms]";
                case TYPE_VOICE:
                    return "[голосовое — его проиграет ZX-SMS на Android или в браузере: покрова.рф/zxsms]";
                default:
                    return "[сообщение нового вида — его покажет ZX-SMS на Android или в браузере]";
            }
        } catch (RuntimeException e) {
            return "[не удалось расшифровать: " + e.getMessage() + "]";
        }
    }

    private static int putBits(boolean[] f, int k, int v, int n) {
        for (int i = n - 1; i >= 0; i--) f[k++] = ((v >> i) & 1) == 1;
        return k;
    }

    private static int getBits(boolean[] f, int k, int n) {
        int v = 0;
        for (int i = 0; i < n; i++) v = (v << 1) | (f[k + i] ? 1 : 0);
        return v;
    }

    private static int crc8(boolean[] f, int n) {
        int crc = 0;
        for (int i = 0; i < n; i++) {
            int top = (crc >> 7) & 1;
            crc = (crc << 1) & 0xFF;
            if ((top ^ (f[i] ? 1 : 0)) == 1) crc ^= 0x07;
        }
        return crc;
    }

    /** 990 бит → 158 цифр по основанию 77 (деление «большого числа» по 16 бит). */
    private static String toDigits(boolean[] f) {
        int[] v = new int[(FRAME_BITS + 15) / 16];
        int off = v.length * 16 - FRAME_BITS;
        for (int i = 0; i < FRAME_BITS; i++) if (f[i]) v[(i + off) / 16] |= 1 << (15 - (i + off) % 16);
        char[] out = new char[FRAME_CHARS];
        for (int p = FRAME_CHARS - 1; p >= 0; p--) {
            long rem = 0;
            for (int j = 0; j < v.length; j++) {
                long x = (rem << 16) | v[j];
                v[j] = (int) (x / RADIX);
                rem = x % RADIX;
            }
            out[p] = DIGITS.charAt((int) rem);
        }
        return new String(out);
    }

    /** Сколько обычных SMS ушло бы без ZX (кириллица — по 70/67 знаков). */
    public static int plainSms(String t) {
        int n = t.length();
        if (n == 0) return 0;
        boolean ascii = true;
        for (int i = 0; i < n; i++) if (t.charAt(i) > 126) ascii = false;
        if (ascii) return n <= 160 ? 1 : (n + 152) / 153;
        return n <= 70 ? 1 : (n + 66) / 67;
    }
}
