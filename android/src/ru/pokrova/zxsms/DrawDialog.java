package ru.pokrova.zxsms;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * РИС: рисунок пальцем, уходит вектором (ZxVector) — линии, а не пиксели. Схема «как пройти» — 1–2 SMS,
 * и у получателя она чёткая при любом увеличении. Холст 3:4, сетка 256 клеток по длинной стороне.
 */
public final class DrawDialog {
    private DrawDialog() {}

    public interface Done {
        void send(ZxCodec.BitOut stream, int parts);
    }

    /** Цвета кисти (RGB 4:4:4 — ровно то, что уйдёт в палитру): ZX-набор. */
    private static final int[] COLORS = {0x000000, 0xFFFFFF, 0xDD0000, 0x00BB00, 0x0000DD, 0xDDDD00, 0x00DDDD, 0xDD00DD};
    private static final String[] COLOR_NAMES = {"ЧЁРН", "БЕЛ", "КРАС", "ЗЕЛ", "СИН", "ЖЁЛТ", "ГОЛУБ", "ПУРП"};
    /** Толщины: индексы в ZxVector.WIDTHS. */
    private static final int[] WIDTH_IDX = {1, 3, 5};
    private static final String[] WIDTH_NAMES = {"ТОНКО", "СРЕДНЕ", "ТОЛСТО"};
    private static final int GW = 192, GH = 256, MAX_PARTS = 16;

    private static final class Stroke {
        int color, width;
        final List<float[]> pts = new ArrayList<>(); // в клетках сетки
        int[] simple;                                  // упрощённая ломаная (целые клетки)
    }

    public static void show(final Context c, final Done done) {
        show(c, 0, done);
    }

    /** fmt — формат рисунка: 1 (плотнее) только для собеседника с ZX-SMS 3.8+. */
    public static void show(final Context c, final int fmt, final Done done) {
        final Dialog d = new Dialog(c, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        final List<Stroke> strokes = new ArrayList<>();
        final int[] state = {0, 1, 0xFFFFFF}; // цвет кисти, толщина, фон

        LinearLayout root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Zx.BLACK);
        int pad = Zx.dp(c, 8);
        root.setPadding(pad, pad, pad, pad);

        final TextView info = Zx.text(c, "", 9, Zx.B_YELLOW);
        info.setPadding(0, 0, 0, pad);
        root.addView(info);

        FrameLayout holder = new FrameLayout(c);
        root.addView(holder, Zx.lp(-1, 0, 1));
        final Canvas3x4 canvas = new Canvas3x4(c, strokes, state);
        holder.addView(canvas, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));

        // цвета
        LinearLayout colors = new LinearLayout(c);
        colors.setOrientation(LinearLayout.HORIZONTAL);
        final TextView[] cb = new TextView[COLORS.length];
        for (int i = 0; i < COLORS.length; i++) {
            final int ci = i;
            cb[i] = Zx.text(c, "", 8, 0);
            cb[i].setMinHeight(Zx.dp(c, 40));
            cb[i].setClickable(true);
            cb[i].setContentDescription(COLOR_NAMES[i]);
            cb[i].setOnClickListener(v -> {
                state[0] = ci;
                Snd.ui(c, Snd.CLICK);
                canvas.paintChips(cb);
            });
            LinearLayout.LayoutParams l = Zx.lp(0, Zx.dp(c, 40), 1);
            if (i > 0) l.leftMargin = Zx.dp(c, 4);
            colors.addView(cb[i], l);
        }
        LinearLayout.LayoutParams cl = Zx.lp(-1, -2, 0);
        cl.topMargin = pad;
        root.addView(colors, cl);

        // толщина и действия
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        final TextView width = Zx.button(c, WIDTH_NAMES[state[1]], Zx.CYAN, Zx.BLACK);
        final TextView bg = Zx.button(c, "ФОН", Zx.WHITE, Zx.BLACK);
        final TextView undo = Zx.button(c, "ОТМЕНА", Zx.YELLOW, Zx.BLACK);
        final TextView clear = Zx.button(c, "СТЕРЕТЬ", Zx.MAGENTA, Zx.B_WHITE);
        View[] rv = {width, bg, undo, clear};
        for (int i = 0; i < rv.length; i++) {
            LinearLayout.LayoutParams l = Zx.lp(0, -2, 1);
            if (i > 0) l.leftMargin = Zx.dp(c, 4);
            row.addView(rv[i], l);
        }
        Zx.fitRow(row);
        LinearLayout.LayoutParams rl = Zx.lp(-1, -2, 0);
        rl.topMargin = pad;
        root.addView(row, rl);

        LinearLayout act = new LinearLayout(c);
        act.setOrientation(LinearLayout.HORIZONTAL);
        TextView close = Zx.button(c, "<", Zx.YELLOW, Zx.BLACK);
        final TextView send = Zx.button(c, "ПУСК", Zx.RED, Zx.B_WHITE);
        act.addView(close, Zx.lp(-2, -2, 0));
        LinearLayout.LayoutParams sl = Zx.lp(0, -2, 1);
        sl.leftMargin = Zx.dp(c, 6);
        act.addView(send, sl);
        Zx.fitRow(act);
        LinearLayout.LayoutParams al = Zx.lp(-1, -2, 0);
        al.topMargin = pad;
        root.addView(act, al);

        final Runnable update = () -> {
            canvas.invalidate();
            if (strokes.isEmpty()) {
                info.setText("РИСУЙ ПАЛЬЦЕМ. УЙДЁТ ВЕКТОРОМ: ЛИНИИ, А НЕ ТОЧКИ —\nЧЁТКО ПРИ ЛЮБОМ УВЕЛИЧЕНИИ И ДЁШЕВО");
                info.setTextColor(Zx.B_YELLOW);
                send.setEnabled(false);
                undo.setEnabled(false);
                clear.setEnabled(false);
                return;
            }
            int bits = stream(strokes, state[2], fmt).n, parts = ZxCodec.partsFor(bits);
            boolean over = parts > MAX_PARTS;
            info.setText((over ? "СЛИШКОМ МНОГО: " : "") + parts + " SMS • " + bits + " БИТ • ЛИНИЙ: " + strokes.size()
                    + "\nПОСЛЕДНЯЯ SMS ЗАПОЛНЕНА НА " + (100 * (bits - (parts - 1) * ZxCodec.PAYLOAD_BITS) / ZxCodec.PAYLOAD_BITS) + "%"
                    + (over ? " • МАКС " + MAX_PARTS + " SMS — ОТМЕНИ ЛИШНЕЕ" : ""));
            info.setTextColor(over ? Zx.B_RED : parts <= 2 ? Zx.B_GREEN : Zx.B_YELLOW);
            send.setEnabled(!over);
            undo.setEnabled(true);
            clear.setEnabled(true);
        };
        canvas.onChange = update;
        width.setOnClickListener(v -> {
            state[1] = (state[1] + 1) % WIDTH_IDX.length;
            width.setText(WIDTH_NAMES[state[1]]);
        });
        bg.setOnClickListener(v -> {
            int i = 0;
            while (i < COLORS.length && COLORS[i] != state[2]) i++;
            state[2] = COLORS[(i + 1) % COLORS.length];
            update.run();
        });
        undo.setOnClickListener(v -> {
            if (!strokes.isEmpty()) strokes.remove(strokes.size() - 1);
            update.run();
        });
        clear.setOnClickListener(v -> new ZxDialog(c).setMessage("Стереть весь рисунок?")
                .setPositiveButton("СТЕРЕТЬ", (dd, w) -> {
                    strokes.clear();
                    update.run();
                }).setNegativeButton("НЕТ", null).show());
        close.setOnClickListener(v -> {
            if (strokes.isEmpty()) d.dismiss();
            else new ZxDialog(c).setMessage("Закрыть без отправки? Рисунок пропадёт.")
                    .setPositiveButton("ЗАКРЫТЬ", (dd, w) -> d.dismiss()).setNegativeButton("НЕТ", null).show();
        });
        send.setOnClickListener(v -> {
            ZxCodec.BitOut s = stream(strokes, state[2], fmt);
            d.dismiss();
            done.send(s, ZxCodec.partsFor(s.n));
        });
        canvas.paintChips(cb);
        update.run();
        d.setContentView(root);
        d.show();
    }

    /** Штрихи → рисунок ZxVector: палитра из использованных цветов, подряд идущие штрихи одного цвета и толщины — одна фигура. */
    static ZxVector.Drawing drawing(List<Stroke> strokes, int bgColor) {
        ZxVector.Drawing d = new ZxVector.Drawing();
        d.grid = 256;
        d.w = GW;
        d.h = GH;
        List<Integer> pal = new ArrayList<>();
        pal.add(bgColor);
        d.bg = 0;
        ZxVector.Shape cur = null;
        for (Stroke s : strokes) {
            int rgb = COLORS[s.color];
            int ci = pal.indexOf(rgb);
            if (ci < 0) {
                pal.add(rgb);
                ci = pal.size() - 1;
            }
            int w = WIDTH_IDX[s.width];
            if (cur == null || cur.color != ci || cur.width != w) {
                cur = new ZxVector.Shape();
                cur.line = true;
                cur.color = ci;
                cur.width = w;
                d.shapes.add(cur);
            }
            cur.paths.add(s.simple);
        }
        d.palette = new int[pal.size()];
        for (int i = 0; i < pal.size(); i++) d.palette[i] = pal.get(i);
        return d;
    }

    static ZxCodec.BitOut stream(List<Stroke> strokes, int bgColor, int fmt) {
        ZxVector.Drawing d = drawing(strokes, bgColor);
        d.fmt = fmt;
        return ZxVector.stream(d);
    }

    /** Упростить штрих (Дуглас-Пекер, полклетки) и округлить до клеток сетки. */
    private static void finish(Stroke s) {
        double[] p = new double[s.pts.size() * 2];
        for (int i = 0; i < s.pts.size(); i++) {
            p[2 * i] = s.pts.get(i)[0];
            p[2 * i + 1] = s.pts.get(i)[1];
        }
        double[] q = p.length >= 6 ? ZxVector.simplify(p, 0.6, false) : p;
        int[] o = new int[q.length];
        int m = 0;
        for (int i = 0; i < q.length / 2; i++) {
            int x = (int) Math.floor(q[2 * i] + 0.5), y = (int) Math.floor(q[2 * i + 1] + 0.5);
            if (m > 0 && o[2 * m - 2] == x && o[2 * m - 1] == y) continue;
            o[2 * m] = x;
            o[2 * m + 1] = y;
            m++;
        }
        s.simple = java.util.Arrays.copyOf(o, m * 2);
    }

    /** Холст 3:4 по центру доступного места; рисует так же, как увидит получатель (круглые концы линий). */
    private static final class Canvas3x4 extends View {
        private final List<Stroke> strokes;
        private final int[] state;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private Stroke cur;
        Runnable onChange;
        private float ox, oy, scale; // экран = o + клетка * scale

        Canvas3x4(Context c, List<Stroke> strokes, int[] state) {
            super(c);
            this.strokes = strokes;
            this.state = state;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        void paintChips(TextView[] cb) {
            for (int i = 0; i < cb.length; i++) {
                android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
                g.setColor(0xFF000000 | COLORS[i]);
                g.setCornerRadius(Zx.dp(getContext(), 4));
                g.setStroke(Zx.dp(getContext(), i == state[0] ? 4 : 1), i == state[0] ? Zx.B_YELLOW : Zx.mix(Zx.BLACK, Zx.B_WHITE, 0.4f));
                cb[i].setBackground(g);
            }
        }

        private void layoutGrid() {
            float w = getWidth(), h = getHeight();
            scale = Math.min(w / GW, h / GH);
            ox = (w - GW * scale) / 2;
            oy = (h - GH * scale) / 2;
        }

        @Override
        protected void onDraw(Canvas cv) {
            layoutGrid();
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF000000 | state[2]);
            cv.drawRect(ox, oy, ox + GW * scale, oy + GH * scale, p);
            p.setStyle(Paint.Style.STROKE);
            for (Stroke s : strokes) draw(cv, s, true);
            if (cur != null) draw(cv, cur, false);
            p.setColor(Zx.mix(Zx.BLACK, Zx.B_WHITE, 0.4f));
            p.setStrokeWidth(Zx.dp(getContext(), 1));
            cv.drawRect(ox, oy, ox + GW * scale, oy + GH * scale, p);
        }

        private void draw(Canvas cv, Stroke s, boolean simple) {
            p.setColor(0xFF000000 | COLORS[s.color]);
            p.setStrokeWidth((float) (ZxVector.WIDTHS[WIDTH_IDX[s.width]] * GH * scale));
            Path path = new Path();
            if (simple && s.simple != null) {
                int n = s.simple.length / 2;
                path.moveTo(ox + s.simple[0] * scale, oy + s.simple[1] * scale);
                for (int i = 1; i < n; i++) path.lineTo(ox + s.simple[2 * i] * scale, oy + s.simple[2 * i + 1] * scale);
                if (n == 1) path.lineTo(ox + s.simple[0] * scale + 0.01f, oy + s.simple[1] * scale);
            } else {
                for (int i = 0; i < s.pts.size(); i++) {
                    float x = ox + s.pts.get(i)[0] * scale, y = oy + s.pts.get(i)[1] * scale;
                    if (i == 0) path.moveTo(x, y);
                    else path.lineTo(x, y);
                }
                if (s.pts.size() == 1) path.lineTo(ox + s.pts.get(0)[0] * scale + 0.01f, oy + s.pts.get(0)[1] * scale);
            }
            cv.drawPath(path, p);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            layoutGrid();
            float gx = Math.max(0, Math.min(GW, (e.getX() - ox) / scale)), gy = Math.max(0, Math.min(GH, (e.getY() - oy) / scale));
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    getParent().requestDisallowInterceptTouchEvent(true);
                    cur = new Stroke();
                    cur.color = state[0];
                    cur.width = state[1];
                    cur.pts.add(new float[]{gx, gy});
                    invalidate();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (cur == null) return true;
                    for (int i = 0; i < e.getHistorySize(); i++)
                        cur.pts.add(new float[]{Math.max(0, Math.min(GW, (e.getHistoricalX(i) - ox) / scale)),
                                Math.max(0, Math.min(GH, (e.getHistoricalY(i) - oy) / scale))});
                    cur.pts.add(new float[]{gx, gy});
                    invalidate();
                    return true;
                case MotionEvent.ACTION_UP:
                    if (cur != null) {
                        finish(cur);
                        strokes.add(cur);
                        cur = null;
                        if (onChange != null) onChange.run();
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    cur = null;
                    invalidate();
                    return true;
            }
            return true;
        }
    }
}
