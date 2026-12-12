package ru.pokrova.zxsms;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;

/**
 * Контекстная модель текста (PPM order-3 -> 0, PPMC-смешивание) для арифметического кодера.
 * Обучается на корпусе (одинаковом у отправителя и получателя) и подстраивается под само сообщение.
 * Используется для обычного текста (corpus.txt) и для формул (formulas.txt).
 * Вся арифметика целочисленная — одинаковый результат на любом устройстве и в JS.
 */
public final class ZxModel {

    static final int EOF = 0, ESC = 1;
    static final String CHARS =
            " \nабвгдеёжзийклмнопрстуфхцчшщъыьэюя"
                    + "АБВГДЕЁЖЗИЙКЛМНОПРСТУФХЦЧШЩЪЫЬЭЮЯ"
                    + "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
                    + "0123456789"
                    + ".,!?-:;()\"'«»—–/+=%@#*&_…№<>[]{}~^$€₽|\\";
    private static final int TOT = 1 << 20;

    private final int A;
    private final HashMap<Character, Integer> sym = new HashMap<>();
    private final char[] chr;
    private final int NL;
    private final int maxOrder;
    private final int adaptWeight;
    private final HashMap<Long, int[]>[] ctx;
    private final HashMap<Long, int[]>[] stat;

    public ZxModel(String corpus) {
        this(corpus, 3, 2);
    }

    @SuppressWarnings("unchecked")
    public ZxModel(String corpus, int maxOrder, int adaptWeight) {
        this.maxOrder = maxOrder;
        this.adaptWeight = adaptWeight;
        A = 2 + CHARS.length();
        chr = new char[A];
        for (int i = 0; i < CHARS.length(); i++) {
            char c = CHARS.charAt(i);
            sym.put(c, i + 2);
            chr[i + 2] = c;
        }
        NL = sym.get('\n');
        ctx = new HashMap[maxOrder + 1];
        stat = new HashMap[maxOrder + 1];
        for (int k = 0; k <= maxOrder; k++) {
            ctx[k] = new HashMap<>();
            stat[k] = new HashMap<>();
        }
        train(corpus);
    }

    private int symOf(char ch) {
        Integer v = sym.get(ch);
        return v == null ? ESC : v;
    }

    private static boolean blank(String s) {
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) > ' ') return false;
        return true;
    }

    private void train(String corpus) {
        String[] lines = corpus.replace("\r", "").split("\n");
        int[] h = new int[maxOrder];
        for (String line : lines) {
            if (blank(line) || line.startsWith("##")) continue;
            String text = line.replace("\\n", "\n");
            Arrays.fill(h, NL);
            for (int i = 0; i <= text.length(); i++) {
                int s = i == text.length() ? EOF : symOf(text.charAt(i));
                count(h, s, 1);
                push(h, s);
            }
        }
    }

    private static void push(int[] h, int s) {
        for (int i = h.length - 1; i > 0; i--) h[i] = h[i - 1];
        if (h.length > 0) h[0] = s;
    }

    private long key(int[] h, int k) {
        long key = k;
        for (int i = 0; i < k; i++) key = key * 1000 + h[i];
        return key;
    }

    private void count(int[] h, int s, int w) {
        for (int k = 0; k <= maxOrder; k++) {
            long kk = key(h, k);
            int[] a = ctx[k].get(kk);
            int[] st = stat[k].get(kk);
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
        int[] a0 = ctx[0].get(key(h, 0));
        long t = 0;
        for (int i = 0; i < A; i++) {
            f[i] = (a0 == null ? 0 : a0[i]) + 1;
            t += f[i];
        }
        for (int k = 1; k <= maxOrder; k++) {
            long kk = key(h, k);
            int[] a = ctx[k].get(kk);
            if (a == null) continue;
            int[] st = stat[k].get(kk);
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

    public synchronized void compress(ZxCodec.Enc e, String text) {
        int[] h = new int[maxOrder];
        Arrays.fill(h, NL);
        List<int[]> undo = new ArrayList<>();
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

    public synchronized String decompress(ZxCodec.Dec d) {
        StringBuilder sb = new StringBuilder();
        int[] h = new int[maxOrder];
        Arrays.fill(h, NL);
        List<int[]> undo = new ArrayList<>();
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

    // ---------------- словарь слов (с 3.10) ----------------
    /**
     * Частотный словарь: слова в порядке частоты, вероятность слова — по закону Ципфа от его места
     * (целые числа, одинаково в Java и JS). Слово из словаря кодируется номером (~8–14 бит) вместо
     * побуквенного кода (~2,5–3 бита на букву), если так короче; модель букв всё равно «видит» слово.
     */
    public static final class Dict {
        final String[] words;
        final HashMap<String, Integer> rank = new HashMap<>();
        final int[] cum;
        final int total;
        private static final int R0 = 4;

        public Dict(String list) {
            List<String> w = new ArrayList<>();
            List<Integer> fq = new ArrayList<>();
            for (String line : list.replace("\r", "").split("\n")) {
                String t = line.trim();
                if (t.isEmpty() || t.startsWith("#")) continue;
                int tab = t.indexOf('\t');
                int f = tab > 0 ? Integer.parseInt(t.substring(tab + 1)) : 0;
                if (tab > 0) t = t.substring(0, tab);
                if (!rank.containsKey(t)) {
                    rank.put(t, w.size());
                    w.add(t);
                    fq.add(f);
                }
            }
            words = w.toArray(new String[0]);
            int n = words.length;
            if (n > 0 && fq.get(0) > 0) {
                cum = new int[n + 1];
                for (int r = 0; r < n; r++) cum[r + 1] = cum[r] + fq.get(r);
                total = cum[n];
                return;
            }
            // K — наибольший, при котором сумма частот не больше 2^20
            long lo = 1, hi = 1L << 22;
            while (lo < hi) {
                long mid = (lo + hi + 1) / 2;
                long sum = 0;
                for (int r = 0; r < n; r++) sum += mid / (r + R0) + 1;
                if (sum <= (1 << 20)) lo = mid;
                else hi = mid - 1;
            }
            cum = new int[n + 1];
            for (int r = 0; r < n; r++) cum[r + 1] = cum[r] + (int) (lo / (r + R0)) + 1;
            total = cum[n];
        }

        public int size() {
            return words.length;
        }

        double cost(int r) {
            return Math.log((double) total / (cum[r + 1] - cum[r])) / Math.log(2);
        }
    }

    static boolean cyr(char c) {
        return (c >= 'а' && c <= 'я') || (c >= 'А' && c <= 'Я') || c == 'ё' || c == 'Ё';
    }

    /** Регистр слова: 0 — строчные, 1 — с заглавной, 2 — все заглавные; -1 — смешанный. */
    static int caseOf(String w) {
        boolean firstUp = Character.isUpperCase(w.charAt(0)), restUp = true, restLow = true;
        for (int i = 1; i < w.length(); i++) {
            if (Character.isUpperCase(w.charAt(i))) restLow = false;
            else restUp = false;
        }
        if (!firstUp) return restLow ? 0 : -1;
        if (restLow) return 1;
        return restUp ? 2 : -1;
    }

    static String applyCase(String w, int c) {
        if (c == 0) return w;
        if (c == 2) return w.toUpperCase(java.util.Locale.ROOT);
        return Character.toUpperCase(w.charAt(0)) + w.substring(1);
    }

    /** Адаптивные счётчики флага «слово из словаря» (2 контекста) и регистра. */
    private static final class DictState {
        final int[][] flag = {{2, 3}, {12, 1}}; // [после пробела/начала, после прочего][0/1]
        final int[] cs = {8, 3, 1};
    }

    /** Контекст флага: после пробела, перевода строки или в начале (там слова и начинаются) — или после прочего. */
    private static int flagCtx(int prev) {
        return prev == 2 || prev == 3 ? 0 : 1; // CHARS начинается с " \n": пробел = 2, перевод строки = 3
    }

    private static double bitsOf(int f, int tot) {
        return Math.log((double) tot / f) / Math.log(2);
    }

    /** Цена побуквенного кода слова text[i..j) при текущем состоянии (модель потом возвращается как была). */
    private double spellCost(int[] h, String text, int i, int j) {
        int[] hh = h.clone();
        List<int[]> undo = new ArrayList<>();
        double c = 0;
        try {
            for (int k = i; k < j; k++) {
                int s = symOf(text.charAt(k));
                int[] q = freqs(hh);
                c += bitsOf(q[s + 1] - q[s], q[A]);
                adapt(hh, s, undo);
                push(hh, s);
            }
        } finally {
            revert(undo);
        }
        return c;
    }

    public synchronized void compress(ZxCodec.Enc e, String text, Dict dict) {
        int[] h = new int[maxOrder];
        Arrays.fill(h, NL);
        List<int[]> undo = new ArrayList<>();
        DictState ds = new DictState();
        try {
            int i = 0;
            while (i <= text.length()) {
                if (i == 0 || !cyr(text.charAt(i - 1))) {
                    int j = i;
                    while (j < text.length() && cyr(text.charAt(j))) j++;
                    int fc = flagCtx(h[0]);
                    int[] fl = ds.flag[fc];
                    boolean use = false;
                    int r = -1, cc = -1;
                    if (j > i) {
                        String w = text.substring(i, j);
                        cc = caseOf(w);
                        Integer rr = cc < 0 ? null : dict.rank.get(w.toLowerCase(java.util.Locale.ROOT));
                        if (rr != null) {
                            r = rr;
                            double cd = bitsOf(fl[1], fl[0] + fl[1]) + dict.cost(r) + bitsOf(ds.cs[cc], ds.cs[0] + ds.cs[1] + ds.cs[2]);
                            double cp = bitsOf(fl[0], fl[0] + fl[1]) + spellCost(h, text, i, j);
                            use = cd < cp;
                        }
                    }
                    if (use) {
                        e.encode(fl[0], fl[0] + fl[1], fl[0] + fl[1]);
                        fl[1] += 2;
                        e.encode(dict.cum[r], dict.cum[r + 1], dict.total);
                        int t3 = ds.cs[0] + ds.cs[1] + ds.cs[2], lo3 = cc == 0 ? 0 : cc == 1 ? ds.cs[0] : ds.cs[0] + ds.cs[1];
                        e.encode(lo3, lo3 + ds.cs[cc], t3);
                        ds.cs[cc] += 2;
                        for (int k = i; k < j; k++) {
                            int s = symOf(text.charAt(k));
                            adapt(h, s, undo);
                            push(h, s);
                        }
                        i = j;
                        continue;
                    }
                    e.encode(0, fl[0], fl[0] + fl[1]);
                    fl[0] += 2;
                }
                char ch = i == text.length() ? 0 : text.charAt(i);
                int s = i == text.length() ? EOF : symOf(ch);
                int[] q = freqs(h);
                e.encode(q[s], q[s + 1], q[A]);
                if (s == ESC) e.bits(ch, 16);
                adapt(h, s, undo);
                push(h, s);
                i++;
            }
        } finally {
            revert(undo);
        }
    }

    public synchronized String decompress(ZxCodec.Dec d, Dict dict) {
        StringBuilder sb = new StringBuilder();
        int[] h = new int[maxOrder];
        Arrays.fill(h, NL);
        List<int[]> undo = new ArrayList<>();
        DictState ds = new DictState();
        try {
            for (int guard = 0; guard < 20000; guard++) {
                int n = sb.length();
                if (n == 0 || !cyr(sb.charAt(n - 1))) {
                    int[] fl = ds.flag[flagCtx(h[0])];
                    int ft = d.target(fl[0] + fl[1]);
                    if (ft >= fl[0]) {
                        d.consume(fl[0], fl[0] + fl[1], fl[0] + fl[1]);
                        fl[1] += 2;
                        int t = d.target(dict.total), lo = 0, hi = dict.size() - 1;
                        while (lo < hi) {
                            int mid = (lo + hi + 1) >>> 1;
                            if (dict.cum[mid] <= t) lo = mid;
                            else hi = mid - 1;
                        }
                        d.consume(dict.cum[lo], dict.cum[lo + 1], dict.total);
                        int t3 = ds.cs[0] + ds.cs[1] + ds.cs[2], ct = d.target(t3);
                        int cc = ct < ds.cs[0] ? 0 : ct < ds.cs[0] + ds.cs[1] ? 1 : 2;
                        int lo3 = cc == 0 ? 0 : cc == 1 ? ds.cs[0] : ds.cs[0] + ds.cs[1];
                        d.consume(lo3, lo3 + ds.cs[cc], t3);
                        ds.cs[cc] += 2;
                        String w = applyCase(dict.words[lo], cc);
                        for (int k = 0; k < w.length(); k++) {
                            int s = symOf(w.charAt(k));
                            adapt(h, s, undo);
                            push(h, s);
                        }
                        sb.append(w);
                        if (d.overrun()) break;
                        continue;
                    }
                    d.consume(0, fl[0], fl[0] + fl[1]);
                    fl[0] += 2;
                }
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

    private void adapt(int[] h, int s, List<int[]> undo) {
        if (adaptWeight <= 0) return;
        count(h, s, adaptWeight);
        int[] rec = new int[maxOrder + 1];
        System.arraycopy(h, 0, rec, 0, maxOrder);
        rec[maxOrder] = s;
        undo.add(rec);
    }

    private void revert(List<int[]> undo) {
        for (int i = undo.size() - 1; i >= 0; i--) {
            int[] rec = undo.get(i);
            int[] h = Arrays.copyOf(rec, maxOrder);
            count(h, rec[maxOrder], -adaptWeight);
        }
    }
}
