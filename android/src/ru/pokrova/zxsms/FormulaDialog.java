package ru.pokrova.zxsms;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Редактор формул: линейная запись + клавиатура + предпросмотр как в учебнике. */
public final class FormulaDialog {
    private FormulaDialog() {}

    public interface OnSend {
        void send(String formula);
    }

    /** {надпись, что вставить, сдвиг курсора от конца вставки} */
    private static final String[][] KEYS = {
            {"sin", "sin()", "1"}, {"cos", "cos()", "1"}, {"tg", "tg()", "1"}, {"ctg", "ctg()", "1"}, {"log", "log(, )", "3"}, {"ln", "ln()", "1"},
            {"√", "sqrt()", "1"}, {"ⁿ√", "root(3, )", "1"}, {"x²", "^2", "0"}, {"xⁿ", "^()", "1"}, {"x₁", "_", "0"}, {"a/b", "()/()", "4"},
            {"π", "pi", "0"}, {"α", "alpha", "0"}, {"β", "beta", "0"}, {"γ", "gamma", "0"}, {"Δ", "Delta", "0"}, {"∞", "inf", "0"},
            {"(", "(", "0"}, {")", ")", "0"}, {"=", "=", "0"}, {"±", "+-", "0"}, {"≤", "<=", "0"}, {"≥", ">=", "0"},
            {"∫", "int(0, 1,  dx)", "4"}, {"Σ", "sum(i=1, n, )", "1"}, {"lim", "lim(x->0, )", "1"}, {"|x|", "abs()", "1"}, {"°", "deg", "0"}, {"⌫", "", "0"},
            {"·", "*", "0"}, {"≠", "!=", "0"}, {"≈", "~=", "0"}, {"→", "->", "0"}, {",", ", ", "0"}, {"x", "x", "0"},
    };

    public static void show(final Activity a, final OnSend cb) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Zx.BLUE);
        int p = Zx.dp(a, 10);
        box.setPadding(p, p, p, p);
        box.addView(Zx.text(a, "ФОРМУЛА В ZX-SMS", 11, Zx.B_WHITE));

        // предпросмотр
        final ImageView pv = new ImageView(a);
        pv.setBackgroundColor(Zx.B_WHITE);
        pv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        pv.setMinimumHeight(Zx.dp(a, 90));
        HorizontalScrollView hs = new HorizontalScrollView(a);
        hs.setBackgroundColor(Zx.B_WHITE);
        hs.addView(pv);
        LinearLayout.LayoutParams pl = Zx.lp(-1, -2, 0);
        pl.topMargin = p;
        box.addView(hs, pl);

        final TextView stats = Zx.text(a, "", 8, Zx.B_YELLOW);
        stats.setBackgroundColor(Zx.BLACK);
        stats.setPadding(p, p, p, p);
        box.addView(stats, Zx.lp(-1, -2, 0));

        final EditText in = new EditText(a);
        in.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        in.setTypeface(Typeface.MONOSPACE);
        in.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        in.setTextColor(Zx.B_YELLOW);
        in.setHintTextColor(Zx.HINT);
        in.setHint("sin(x)^2+cos(x)^2=1");
        in.setBackground(Zx.block(a, Zx.BLACK, false));
        in.setPadding(p, p, p, p);
        String last = Zx.prefs(a).getString("lastFormula", "");
        in.setText(last);
        in.setSelection(last.length());
        LinearLayout.LayoutParams il = Zx.lp(-1, -2, 0);
        il.topMargin = Zx.dp(a, 6);
        box.addView(in, il);

        // клавиатура 6 x N
        int cols = 6;
        LinearLayout row = null;
        for (int i = 0; i < KEYS.length; i++) {
            if (i % cols == 0) {
                row = new LinearLayout(a);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rl = Zx.lp(-1, -2, 0);
                rl.topMargin = Zx.dp(a, 5);
                box.addView(row, rl);
            }
            final String[] key = KEYS[i];
            TextView b = new TextView(a);
            b.setText(key[0]);
            b.setGravity(Gravity.CENTER);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, key[0].length() > 2 ? 13 : 18);
            b.setTypeface(Typeface.SERIF);
            boolean del = key[0].equals("⌫");
            b.setTextColor(del ? Zx.B_WHITE : Zx.BLACK);
            b.setBackground(Zx.block(a, del ? Zx.RED : (i < 12 ? Zx.CYAN : i < 18 ? Zx.WHITE : Zx.YELLOW), true));
            b.setMinHeight(Zx.dp(a, 46));
            b.setPadding(0, 0, Zx.dp(a, 4), Zx.dp(a, 4));
            b.setOnClickListener(v -> {
                v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
                int s0 = Math.max(0, in.getSelectionStart()), s1 = Math.max(0, in.getSelectionEnd());
                Editable e = in.getText();
                if (key[0].equals("⌫")) {
                    if (s1 > s0) e.delete(s0, s1);
                    else if (s0 > 0) e.delete(s0 - 1, s0);
                    return;
                }
                e.replace(Math.min(s0, s1), Math.max(s0, s1), key[1]);
                int pos = Math.min(s0, s1) + key[1].length() - Integer.parseInt(key[2]);
                in.setSelection(Math.max(0, Math.min(e.length(), pos)));
            });
            LinearLayout.LayoutParams bl = Zx.lp(0, -2, 1);
            if (i % cols > 0) bl.leftMargin = Zx.dp(a, 5);
            row.addView(b, bl);
        }

        LinearLayout act = new LinearLayout(a);
        act.setOrientation(LinearLayout.HORIZONTAL);
        TextView cancel = Zx.button(a, "ОТМЕНА", Zx.MAGENTA, Zx.B_WHITE);
        final TextView go = Zx.button(a, "ПУСК", Zx.RED, Zx.B_WHITE);
        act.addView(cancel, Zx.lp(0, -2, 1));
        LinearLayout.LayoutParams gl = Zx.lp(0, -2, 1);
        gl.leftMargin = Zx.dp(a, 6);
        act.addView(go, gl);
        Zx.fitRow(act);
        LinearLayout.LayoutParams al = Zx.lp(-1, -2, 0);
        al.topMargin = Zx.dp(a, 10);
        box.addView(act, al);

        TextView help = Zx.text(a, "ЗАПИСЬ: a/b дробь • x^2 степень • x_1 индекс • sqrt(x) корень • pi, alpha • int(0, 1, x dx) • sum(i=1, n, i) • lim(x->0, f)", 7, Zx.WHITE);
        help.setPadding(0, p, 0, 0);
        box.addView(help);

        ScrollView sv = new ScrollView(a);
        sv.addView(box);
        final AlertDialog dlg = new ZxDialog(a).setView(sv).show();

        final Runnable upd = () -> {
            String f = in.getText().toString().trim();
            if (f.isEmpty()) {
                pv.setImageDrawable(null);
                stats.setText("НАБЕРИ ФОРМУЛУ КНОПКАМИ ИЛИ С КЛАВИАТУРЫ");
                go.setEnabled(false);
                return;
            }
            pv.setImageBitmap(Zx.formulaBitmap(a, f, 24, Zx.BLACK));
            int bits = Zx.codec(a).formulaBitLength(f);
            int parts = ZxCodec.partsFor(bits);
            stats.setText("ZX: " + parts + " SMS • " + bits + " БИТ  │  ОБЫЧНОЙ SMS: " + ZxCodec.plainSmsCount(f) + "\nПОЛУЧАТЕЛЬ УВИДИТ ТАК ЖЕ, КАК ВВЕРХУ");
            go.setEnabled(parts <= ZxCodec.MAX_PARTS);
        };
        in.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int x, int y, int z) {}

            public void onTextChanged(CharSequence s, int x, int y, int z) {}

            public void afterTextChanged(Editable e) {
                upd.run();
            }
        });
        cancel.setOnClickListener(v -> dlg.dismiss());
        final boolean[] sent = {false};
        go.setOnClickListener(v -> {
            String f = in.getText().toString().trim();
            if (f.isEmpty()) return;
            sent[0] = true;
            Zx.prefs(a).edit().putString("lastFormula", "").apply();
            dlg.dismiss();
            cb.send(f);
        });
        dlg.setOnDismissListener(d -> { // черновик сохраняется, если окно закрыли без отправки
            if (!sent[0]) Zx.prefs(a).edit().putString("lastFormula", in.getText().toString()).apply();
        });
        upd.run();
    }
}
