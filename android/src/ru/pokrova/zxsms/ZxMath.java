package ru.pokrova.zxsms;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/**
 * Формулы ZX-SMS: линейная запись -> дерево -> вёрстка как в учебнике.
 * Запись: sin(x)^2+cos(x)^2=1, (a+b)/(c-d), sqrt(x), root(3, x), x_1, x^(n+1), abs(x), pi, alpha, inf, 30deg,
 *         sum(i=1, n, i^2), int(0, 1, x^2 dx), lim(x->0, sin(x)/x), log(2, x), +-, <=, >=, !=, ~=, ->
 * Рисование через Painter — один и тот же код для Android Canvas и для проверки на ПК.
 * Тот же алгоритм на JS — в zxmath.js. Приложение создал GeX, г. Севастополь, 2026.
 */
public final class ZxMath {
    private ZxMath() {}

    /** Чем рисовать. style: 0 прямой, 1 курсив. */
    public interface Painter {
        float width(String s, float size, int style);

        void text(String s, float x, float baseline, float size, int style);

        void line(float x1, float y1, float x2, float y2, float w);

        void poly(float[] xy, float w);
    }

    // ---------------- лексер ----------------
    private static final class Tok {
        final String t;
        final int kind; // 0 число, 1 имя, 2 знак
        final boolean spaceBefore;

        Tok(String t, int kind, boolean sp) {
            this.t = t;
            this.kind = kind;
            this.spaceBefore = sp;
        }
    }

    private static boolean isLetter(char c) {
        return Character.isLetter(c);
    }

    private static List<Tok> lex(String s) {
        List<Tok> out = new ArrayList<>();
        int i = 0;
        boolean sp = false;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\t' || c == '\n') {
                sp = true;
                i++;
                continue;
            }
            if (Character.isDigit(c) || (c == '.' && i + 1 < s.length() && Character.isDigit(s.charAt(i + 1)))) {
                int j = i;
                while (j < s.length() && (Character.isDigit(s.charAt(j)) || (s.charAt(j) == '.' && j + 1 < s.length() && Character.isDigit(s.charAt(j + 1))))) j++;
                out.add(new Tok(s.substring(i, j), 0, sp));
                i = j;
            } else if (isLetter(c)) {
                int j = i;
                while (j < s.length() && isLetter(s.charAt(j))) j++;
                out.add(new Tok(s.substring(i, j), 1, sp));
                i = j;
            } else {
                String two = i + 1 < s.length() ? s.substring(i, i + 2) : "";
                String three = i + 2 < s.length() ? s.substring(i, i + 3) : "";
                String op;
                if (three.equals("...")) op = three;
                else if (two.equals("<=") || two.equals(">=") || two.equals("!=") || two.equals("~=") || two.equals("->") || two.equals("+-") || two.equals("-+"))
                    op = two;
                else op = String.valueOf(c);
                out.add(new Tok(op, 2, sp));
                i += op.length();
            }
            sp = false;
        }
        return out;
    }

    // ---------------- дерево ----------------
    static final class Node {
        String kind; // num, id, fn, op, row, frac, sup, sub, sqrt, root, paren, abs, big, lim, text
        String text;
        List<Node> kids = new ArrayList<>();

        Node(String kind, String text) {
            this.kind = kind;
            this.text = text;
        }

        Node add(Node n) {
            kids.add(n);
            return this;
        }
    }

    private static final HashMap<String, String> GREEK = new HashMap<>();
    private static final java.util.HashSet<String> FUNCS = new java.util.HashSet<>();

    static {
        String[] g = {"alpha", "α", "beta", "β", "gamma", "γ", "delta", "δ", "epsilon", "ε", "zeta", "ζ", "eta", "η", "theta", "θ",
                "iota", "ι", "kappa", "κ", "lambda", "λ", "mu", "μ", "nu", "ν", "xi", "ξ", "pi", "π", "rho", "ρ", "sigma", "σ",
                "tau", "τ", "phi", "φ", "chi", "χ", "psi", "ψ", "omega", "ω", "Gamma", "Γ", "Delta", "Δ", "Theta", "Θ", "Lambda", "Λ",
                "Pi", "Π", "Sigma", "Σ", "Phi", "Φ", "Psi", "Ψ", "Omega", "Ω", "inf", "∞"};
        for (int i = 0; i < g.length; i += 2) GREEK.put(g[i], g[i + 1]);
        for (String f : new String[]{"sin", "cos", "tg", "ctg", "tan", "cot", "arcsin", "arccos", "arctg", "arcctg", "arctan",
                "sh", "ch", "th", "log", "ln", "lg", "exp", "max", "min", "sgn", "det", "mod", "gcd", "lcm", "НОД", "НОК"})
            FUNCS.add(f);
    }

    private static final class Parser {
        final List<Tok> t;
        int p = 0;

        Parser(List<Tok> t) {
            this.t = t;
        }

        Tok peek() {
            return p < t.size() ? t.get(p) : null;
        }

        boolean is(String s) {
            Tok k = peek();
            return k != null && k.kind == 2 && k.t.equals(s);
        }

        Node relation() {
            Node row = new Node("row", null);
            row.add(additive());
            while (true) {
                Tok k = peek();
                if (k == null || k.kind != 2) break;
                String m = REL.get(k.t);
                if (m == null) break;
                p++;
                row.add(new Node("op", m));
                row.add(additive());
            }
            return row.kids.size() == 1 ? row.kids.get(0) : row;
        }

        Node additive() {
            Node row = new Node("row", null);
            if (is("-") || is("+") || is("+-") || is("-+")) {
                String o = peek().t;
                p++;
                row.add(new Node("pre", o.equals("+-") ? "±" : o.equals("-+") ? "∓" : o.equals("-") ? "−" : "+"));
            }
            row.add(term());
            while (is("+") || is("-") || is("+-") || is("-+")) {
                String o = peek().t;
                p++;
                row.add(new Node("op", o.equals("+") ? "+" : o.equals("-") ? "−" : o.equals("+-") ? "±" : "∓"));
                row.add(term());
            }
            return row.kids.size() == 1 ? row.kids.get(0) : row;
        }

        boolean startsPrimary() {
            Tok k = peek();
            if (k == null) return false;
            if (k.kind != 2) return true;
            return k.t.equals("(") || k.t.equals("[") || k.t.equals("|") || k.t.equals("...");
        }

        Node term() {
            Node acc = postfix();
            while (true) {
                if (is("*")) {
                    p++;
                    Node r = postfix();
                    acc = mul(acc, r, true);
                } else if (is("/")) {
                    p++;
                    Node r = postfix();
                    acc = new Node("frac", null).add(strip(acc)).add(strip(r));
                } else if (is(":")) {
                    p++;
                    Node r = postfix();
                    acc = row(acc, new Node("op", ":"), r);
                } else if (startsPrimary() && !is("|")) {
                    Node r = postfix();
                    acc = mul(acc, r, false);
                } else break;
            }
            return acc;
        }

        Node row(Node... ns) {
            Node r = new Node("row", null);
            for (Node n : ns) {
                if (n.kind.equals("row") && n.text == null) r.kids.addAll(n.kids);
                else r.add(n);
            }
            return r;
        }

        /** Умножение: 2*a -> 2a, a*b -> a·b. */
        Node mul(Node a, Node b, boolean explicit) {
            boolean dot = explicit && !(endsWithNum(a) && startsWithLetter(b));
            if (dot) return row(a, new Node("op", "·"), b);
            return row(a, new Node("gap", null), b);
        }

        Node postfix() {
            Node base = unary();
            while (true) {
                if (is("^")) {
                    p++;
                    Node e = is("-") ? neg() : primary();
                    if (base.kind.equals("fnapp")) { // sin(x)^2 -> sin²x
                        Node f = base.kids.get(0);
                        base.kids.set(0, new Node("sup", null).add(f).add(strip(e)));
                    } else base = new Node("sup", null).add(base).add(strip(e));
                } else if (is("_")) {
                    p++;
                    Node e = primary();
                    base = new Node("sub", null).add(base).add(strip(e));
                } else if (is("!") ) {
                    p++;
                    base = row(base, new Node("id0", "!"));
                } else if (is("'")) {
                    p++;
                    base = row(base, new Node("id0", "′"));
                } else if (is("%")) {
                    p++;
                    base = row(base, new Node("id0", "%"));
                } else break;
            }
            return base;
        }

        Node neg() {
            p++;
            return row(new Node("pre", "−"), primary());
        }

        Node unary() {
            if (is("-")) return neg();
            return primary();
        }

        List<Node> args() {
            List<Node> a = new ArrayList<>();
            p++; // (
            if (is(")")) {
                p++;
                return a;
            }
            while (true) {
                a.add(relation());
                if (is(",")) {
                    p++;
                    continue;
                }
                if (is(")")) p++;
                break;
            }
            return a;
        }

        Node primary() {
            Tok k = peek();
            if (k == null) return new Node("id0", "");
            if (k.kind == 0) {
                p++;
                Tok n = peek();
                if (n != null && n.kind == 1 && n.t.equals("deg") && !n.spaceBefore) {
                    p++;
                    return new Node("num", k.t + "°");
                }
                return new Node("num", k.t);
            }
            if (k.kind == 1) {
                p++;
                String name = k.t;
                boolean call = is("(") && !peek().spaceBefore;
                if (call) {
                    List<Node> a = args();
                    return call(name, a);
                }
                if (name.equals("in")) return new Node("op", "∈");
                if (GREEK.containsKey(name)) return new Node("id0", GREEK.get(name));
                if (FUNCS.contains(name)) return new Node("fn", name);
                if (name.equals("deg")) return new Node("id0", "°");
                return new Node("id", name);
            }
            String s = k.t;
            if (s.equals("(") || s.equals("[")) {
                p++;
                Node in = relation();
                List<Node> more = new ArrayList<>();
                while (is(",")) {
                    p++;
                    more.add(relation());
                }
                String close = s.equals("(") ? ")" : "]";
                if (is(")") || is("]")) {
                    close = peek().t;
                    p++;
                }
                Node par = new Node("paren", s + close);
                if (more.isEmpty()) par.add(in);
                else {
                    Node r = new Node("row", null).add(in);
                    for (Node m : more) {
                        r.add(new Node("op", ","));
                        r.add(m);
                    }
                    par.add(r);
                }
                return par;
            }
            if (s.equals("|")) {
                p++;
                Node in = relation();
                if (is("|")) p++;
                return new Node("abs", null).add(in);
            }
            if (s.equals("...")) {
                p++;
                return new Node("id0", "…");
            }
            p++;
            return new Node("op", s);
        }

        Node call(String name, List<Node> a) {
            if (name.equals("sqrt") && a.size() >= 1) return new Node("sqrt", null).add(a.get(0));
            if (name.equals("root") && a.size() >= 2) return new Node("root", null).add(a.get(0)).add(a.get(1));
            if (name.equals("abs") && a.size() >= 1) return new Node("abs", null).add(a.get(0));
            if (name.equals("frac") && a.size() >= 2) return new Node("frac", null).add(a.get(0)).add(a.get(1));
            if (name.equals("sum") || name.equals("prod")) {
                Node b = new Node("big", name.equals("sum") ? "Σ" : "Π");
                if (a.size() >= 3) b.add(a.get(0)).add(a.get(1)).add(a.get(2));
                else if (a.size() == 1) b.add(new Node("id0", "")).add(new Node("id0", "")).add(a.get(0));
                else return generic(name, a);
                return b;
            }
            if (name.equals("int")) {
                Node b = new Node("big", "∫");
                if (a.size() >= 3) b.add(a.get(0)).add(a.get(1)).add(a.get(2));
                else if (a.size() == 1) b.add(new Node("id0", "")).add(new Node("id0", "")).add(a.get(0));
                else return generic(name, a);
                return b;
            }
            if (name.equals("lim") && a.size() >= 2) return new Node("lim", null).add(a.get(0)).add(a.get(1));
            if (name.equals("log") && a.size() == 2)
                return new Node("fnapp", null).add(new Node("sub", null).add(new Node("fn", "log")).add(a.get(0))).add(wrapArg(a.get(1)));
            if (FUNCS.contains(name) && a.size() == 1) return new Node("fnapp", null).add(new Node("fn", name)).add(wrapArg(a.get(0)));
            return generic(name, a);
        }

        /** Аргумент функции: простой (x, 2x, π) без скобок, сложный — в скобках. */
        Node wrapArg(Node a) {
            if (simple(a)) return a;
            return new Node("paren", "()").add(a);
        }

        Node generic(String name, List<Node> a) {
            Node base = GREEK.containsKey(name) ? new Node("id0", GREEK.get(name)) : FUNCS.contains(name) ? new Node("fn", name) : new Node("id", name);
            Node in = new Node("row", null);
            for (int i = 0; i < a.size(); i++) {
                if (i > 0) in.add(new Node("op", ","));
                in.add(a.get(i));
            }
            return row(base, new Node("paren", "()").add(in));
        }
    }

    private static final HashMap<String, String> REL = new HashMap<>();

    static {
        String[] r = {"=", "=", "<", "<", ">", ">", "<=", "≤", ">=", "≥", "!=", "≠", "~=", "≈", "->", "→"};
        for (int i = 0; i < r.length; i += 2) REL.put(r[i], r[i + 1]);
    }

    private static boolean simple(Node n) {
        if (n.kind.equals("num") || n.kind.equals("id") || n.kind.equals("id0")) return true;
        if (n.kind.equals("sup") || n.kind.equals("sub")) return simple(n.kids.get(0));
        if (n.kind.equals("row") && n.text == null) {
            for (Node k : n.kids)
                if (!(k.kind.equals("num") || k.kind.equals("id") || k.kind.equals("id0") || k.kind.equals("gap") || k.kind.equals("sup") || k.kind.equals("sub")))
                    return false;
            return n.kids.size() <= 3;
        }
        return false;
    }

    private static Node strip(Node n) {
        if (n.kind.equals("paren") && "()".equals(n.text)) return n.kids.get(0);
        return n;
    }

    private static boolean endsWithNum(Node n) {
        if (n.kind.equals("num")) return true;
        if (n.kind.equals("row") && !n.kids.isEmpty()) return endsWithNum(n.kids.get(n.kids.size() - 1));
        return false;
    }

    private static boolean startsWithLetter(Node n) {
        if (n.kind.equals("id") || n.kind.equals("id0") || n.kind.equals("fn") || n.kind.equals("fnapp") || n.kind.equals("sqrt") || n.kind.equals("paren")) return true;
        if (n.kind.equals("sup") || n.kind.equals("sub")) return startsWithLetter(n.kids.get(0));
        if (n.kind.equals("row") && !n.kids.isEmpty()) return startsWithLetter(n.kids.get(0));
        return false;
    }

    public static Node parse(String s) {
        Parser p = new Parser(lex(s));
        Node r = p.relation();
        Node all = new Node("row", null).add(r);
        while (p.peek() != null) { // несколько формул через запятую, или хвост, который не разобрался
            Tok k = p.peek();
            int before = p.p;
            if (k.kind == 2 && (k.t.equals(",") || k.t.equals(";"))) {
                p.p++;
                all.add(new Node("op", k.t));
            } else if (k.kind == 2 && REL.containsKey(k.t)) {
                p.p++;
                all.add(new Node("op", REL.get(k.t)));
            }
            if (p.peek() == null) break;
            all.add(p.relation());
            if (p.p == before) { // не продвинулись — вывести как есть
                Tok t = p.peek();
                p.p++;
                all.add(new Node(t.kind == 0 ? "num" : t.kind == 1 ? "id" : "op", t.t));
            }
        }
        return all;
    }

    // ---------------- вёрстка ----------------
    /** Прямоугольник с базовой линией. */
    public static final class Box {
        float w, asc, desc;
        final List<Object[]> ops = new ArrayList<>(); // {"t", text, x, y, size, style} / {"l", x1,y1,x2,y2,w} / {"p", xy, w}
        final List<Object[]> kids = new ArrayList<>(); // {Box, dx, dy}

        public float width() {
            return w;
        }

        public float height() {
            return asc + desc;
        }

        public float ascent() {
            return asc;
        }

        void place(Box b, float dx, float dy) {
            kids.add(new Object[]{b, dx, dy});
        }

        public void draw(Painter pt, float x, float baseline) {
            for (Object[] o : ops) {
                String k = (String) o[0];
                if (k.equals("t"))
                    pt.text((String) o[1], x + (Float) o[2], baseline + (Float) o[3], (Float) o[4], (Integer) o[5]);
                else if (k.equals("l"))
                    pt.line(x + (Float) o[1], baseline + (Float) o[2], x + (Float) o[3], baseline + (Float) o[4], (Float) o[5]);
                else {
                    float[] xy = ((float[]) o[1]).clone();
                    for (int i = 0; i < xy.length; i += 2) {
                        xy[i] += x;
                        xy[i + 1] += baseline;
                    }
                    pt.poly(xy, (Float) o[2]);
                }
            }
            for (Object[] k : kids) ((Box) k[0]).draw(pt, x + (Float) k[1], baseline + (Float) k[2]);
        }
    }

    private static Box text(Painter pt, String s, float size, int style) {
        Box b = new Box();
        b.w = pt.width(s, size, style);
        b.asc = size * 0.75f;
        b.desc = size * 0.25f;
        b.ops.add(new Object[]{"t", s, 0f, 0f, size, style});
        return b;
    }

    private static Box hrow(List<Box> parts) {
        Box r = new Box();
        float x = 0;
        for (Box b : parts) {
            r.place(b, x, 0f);
            x += b.w;
            r.asc = Math.max(r.asc, b.asc);
            r.desc = Math.max(r.desc, b.desc);
        }
        r.w = x;
        return r;
    }

    public static Box layout(Node n, Painter pt, float size) {
        String k = n.kind;
        float S = size;
        switch (k) {
            case "num":
                return text(pt, n.text, S, 0);
            case "id":
                return text(pt, n.text, S, n.text.length() == 1 || n.text.length() == 2 ? 1 : 0);
            case "id0":
                return text(pt, n.text, S, n.text.matches("[α-ωΑ-Ω]") ? 1 : 0);
            case "fn":
                return text(pt, n.text, S, 0);
            case "gap": {
                Box b = new Box();
                b.w = S * 0.12f;
                return b;
            }
            case "op": {
                String o = n.text;
                boolean wide = !o.equals(",") && !o.equals(":") || o.equals(":");
                Box t = text(pt, o, S, 0);
                Box b = new Box();
                float pad = o.equals(",") ? S * 0.05f : S * 0.22f;
                b.w = t.w + pad * (o.equals(",") ? 1 : 2) + (o.equals(",") ? S * 0.2f : 0);
                b.asc = t.asc;
                b.desc = t.desc;
                b.place(t, o.equals(",") ? 0 : pad, 0f);
                return b;
            }
            case "pre": {
                Box t = text(pt, n.text, S, 0);
                t.w += S * 0.05f;
                return t;
            }
            case "fnapp": {
                List<Box> parts = new ArrayList<>();
                parts.add(layout(n.kids.get(0), pt, S));
                Box g = new Box();
                g.w = S * 0.12f;
                parts.add(g);
                parts.add(layout(n.kids.get(1), pt, S));
                return hrow(parts);
            }
            case "row": {
                List<Box> parts = new ArrayList<>();
                for (Node c : n.kids) parts.add(layout(c, pt, S));
                return hrow(parts);
            }
            case "frac": {
                float s2 = Math.max(S * 0.6f, S * 0.88f);
                Box a = layout(n.kids.get(0), pt, s2), b = layout(n.kids.get(1), pt, s2);
                Box r = new Box();
                float pad = S * 0.15f, w = Math.max(a.w, b.w) + pad * 2;
                float axis = -S * 0.28f, gap = S * 0.12f;
                r.place(a, (w - a.w) / 2, axis - gap - a.desc);
                r.place(b, (w - b.w) / 2, axis + gap + b.asc);
                r.ops.add(new Object[]{"l", S * 0.05f, axis, w - S * 0.05f, axis, Math.max(1f, S * 0.06f)});
                r.w = w + S * 0.1f;
                r.asc = -axis + gap + a.desc + a.asc;
                r.desc = axis + gap + b.asc + b.desc;
                return r;
            }
            case "sup": {
                Box base = layout(n.kids.get(0), pt, S);
                Box e = layout(n.kids.get(1), pt, Math.max(S * 0.5f, S * 0.68f));
                Box r = new Box();
                r.place(base, 0f, 0f);
                float dy = -Math.max(base.asc - e.asc * 0.45f, S * 0.42f) - e.desc * 0.3f;
                r.place(e, base.w + S * 0.03f, dy);
                r.w = base.w + e.w + S * 0.06f;
                r.asc = Math.max(base.asc, -dy + e.asc);
                r.desc = Math.max(base.desc, dy + e.desc);
                return r;
            }
            case "sub": {
                Box base = layout(n.kids.get(0), pt, S);
                Box e = layout(n.kids.get(1), pt, Math.max(S * 0.5f, S * 0.68f));
                Box r = new Box();
                r.place(base, 0f, 0f);
                float dy = base.desc + e.asc * 0.35f;
                r.place(e, base.w + S * 0.02f, dy);
                r.w = base.w + e.w + S * 0.06f;
                r.asc = base.asc;
                r.desc = Math.max(base.desc, dy + e.desc);
                return r;
            }
            case "sqrt":
            case "root": {
                Box in = layout(n.kids.get(k.equals("sqrt") ? 0 : 1), pt, S);
                Box idx = k.equals("root") ? layout(n.kids.get(0), pt, S * 0.55f) : null;
                Box r = new Box();
                float lw = Math.max(1f, S * 0.06f);
                float top = -in.asc - S * 0.12f, bot = in.desc;
                float x0 = idx != null ? Math.max(0, idx.w - S * 0.25f) : 0;
                float hook = S * 0.55f;
                r.ops.add(new Object[]{"p", new float[]{x0, (top + bot) * 0.55f + S * 0.1f, x0 + hook * 0.25f, (top + bot) * 0.5f, x0 + hook * 0.5f, bot,
                        x0 + hook, top, x0 + hook + in.w + S * 0.15f, top}, lw});
                r.place(in, x0 + hook + S * 0.08f, 0f);
                if (idx != null) r.place(idx, 0f, (top + bot) * 0.5f - S * 0.12f);
                r.w = x0 + hook + in.w + S * 0.25f;
                r.asc = -top + lw;
                r.desc = in.desc;
                return r;
            }
            case "paren": {
                Box in = layout(n.kids.get(0), pt, S);
                String o = n.text.substring(0, 1), c = n.text.length() > 1 ? n.text.substring(1) : ")";
                return fence(pt, in, o, c, S);
            }
            case "abs": {
                Box in = layout(n.kids.get(0), pt, S);
                return fence(pt, in, "|", "|", S);
            }
            case "big": {
                Box lo = layout(n.kids.get(0), pt, S * 0.6f), hi = layout(n.kids.get(1), pt, S * 0.6f), body = layout(n.kids.get(2), pt, S);
                boolean integ = n.text.equals("∫");
                float bs = integ ? S * 1.9f : S * 1.5f;
                Box sym = text(pt, n.text, bs, 0);
                Box r = new Box();
                float symAsc = bs * 0.72f, symDesc = bs * 0.22f;
                float cw;
                if (integ) {
                    r.place(sym, 0f, bs * 0.12f);
                    float lx = sym.w * 0.85f;
                    r.place(hi, lx, -symAsc + hi.asc * 0.6f);
                    r.place(lo, lx * 0.6f, symDesc + lo.asc * 0.9f);
                    cw = Math.max(sym.w, lx + Math.max(hi.w, lo.w)) + S * 0.1f;
                } else {
                    cw = Math.max(sym.w, Math.max(lo.w, hi.w));
                    r.place(sym, (cw - sym.w) / 2, bs * 0.08f);
                    r.place(hi, (cw - hi.w) / 2, -symAsc - hi.desc - S * 0.05f);
                    r.place(lo, (cw - lo.w) / 2, symDesc + lo.asc + S * 0.05f);
                }
                r.place(body, cw + S * 0.12f, 0f);
                r.w = cw + S * 0.12f + body.w;
                r.asc = Math.max(body.asc, symAsc + (integ ? 0 : hi.height() + S * 0.05f));
                r.desc = Math.max(body.desc, symDesc + lo.height() + S * 0.05f);
                return r;
            }
            case "lim": {
                Box sub = layout(n.kids.get(0), pt, S * 0.6f), body = layout(n.kids.get(1), pt, S);
                Box l = text(pt, "lim", S, 0);
                Box r = new Box();
                float cw = Math.max(l.w, sub.w);
                r.place(l, (cw - l.w) / 2, 0f);
                r.place(sub, (cw - sub.w) / 2, l.desc + sub.asc);
                r.place(body, cw + S * 0.2f, 0f);
                r.w = cw + S * 0.2f + body.w;
                r.asc = Math.max(l.asc, body.asc);
                r.desc = Math.max(l.desc + sub.height(), body.desc);
                return r;
            }
            default:
                return text(pt, n.text == null ? "" : n.text, S, 0);
        }
    }

    /** Скобки, растянутые по высоте содержимого. */
    private static Box fence(Painter pt, Box in, String open, String close, float S) {
        Box r = new Box();
        float lw = Math.max(1f, S * 0.065f);
        float top = -Math.max(in.asc, S * 0.72f) - S * 0.04f, bot = Math.max(in.desc, S * 0.22f) + S * 0.04f;
        float fw = S * 0.32f;
        drawFence(r, open, 0, fw, top, bot, lw, true);
        r.place(in, fw, 0f);
        drawFence(r, close, fw + in.w, fw, top, bot, lw, false);
        r.w = fw * 2 + in.w;
        r.asc = -top;
        r.desc = bot;
        return r;
    }

    private static void drawFence(Box r, String c, float x, float fw, float top, float bot, float lw, boolean left) {
        float mid = (top + bot) / 2, a = fw * 0.25f, b = fw * 0.75f;
        float[] xy;
        if (c.equals("|")) xy = new float[]{x + fw / 2, top, x + fw / 2, bot};
        else if (c.equals("[") || c.equals("]")) {
            float in = left ? b : a, out = left ? a + fw * 0.15f : b - fw * 0.15f;
            xy = new float[]{x + in, top, x + out, top, x + out, bot, x + in, bot};
        } else {
            // дуга окружности ±55°
            int np = 17;
            xy = new float[np * 2];
            double tm = 0.96;
            for (int i = 0; i < np; i++) {
                double th = -tm + 2 * tm * i / (np - 1);
                float y = (float) (mid + (bot - top) / 2 * Math.sin(th) / Math.sin(tm));
                float bulge = (float) ((Math.cos(th) - Math.cos(tm)) / (1 - Math.cos(tm)));
                float px = left ? x + b - (b - a) * bulge : x + a + (b - a) * bulge;
                xy[i * 2] = px;
                xy[i * 2 + 1] = y;
            }
        }
        r.ops.add(new Object[]{"p", xy, lw});
    }

    /** Дерево разбора в виде строки (для проверки совпадения с JS). */
    public static String dump(String formula) {
        StringBuilder sb = new StringBuilder();
        dump(parse(formula), sb);
        return sb.toString();
    }

    private static void dump(Node n, StringBuilder sb) {
        sb.append(n.kind);
        if (n.text != null) sb.append('"').append(n.text).append('"');
        if (!n.kids.isEmpty()) {
            sb.append('[');
            for (int i = 0; i < n.kids.size(); i++) {
                if (i > 0) sb.append(',');
                dump(n.kids.get(i), sb);
            }
            sb.append(']');
        }
    }

    /** Разобрать и сверстать. */
    public static Box render(String formula, Painter pt, float size) {
        return layout(parse(formula), pt, size);
    }
}
