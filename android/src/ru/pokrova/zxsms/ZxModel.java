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
