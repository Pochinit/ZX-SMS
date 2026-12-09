package ru.pokrova.zxsms;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ListView;
import android.widget.TextView;

/**
 * Диалог в стиле приложения: тот же AlertDialog.Builder, но после show() окно оформлено цветами и шрифтом темы —
 * фон, рамка, заголовок, текст, кнопки и пункты списка. Логика диалогов не меняется: достаточно писать
 * {@code new ZxDialog(this)} вместо {@code new AlertDialog.Builder(this)}.
 */
public class ZxDialog extends AlertDialog.Builder {
    private final Context ctx;

    public ZxDialog(Context c) {
        super(c);
        ctx = c;
    }

    @Override
    public AlertDialog show() {
        AlertDialog d = super.show();
        style(ctx, d);
        return d;
    }

    /** Оформить уже показанный диалог. */
    public static void style(Context c, AlertDialog d) {
        Zx.applyTheme(c);
        boolean modern = Zx.modern(c);
        int pad = Zx.dp(c, 16);

        // окно: чёрное поле в синей рамке (в «современной» теме — скруглённая карточка)
        GradientDrawable face = new GradientDrawable();
        face.setColor(Zx.BLACK);
        face.setCornerRadius(Zx.dp(c, modern ? 16 : 3));
        if (!modern) face.setStroke(Zx.dp(c, 3), Zx.BLUE == Zx.BLACK ? Zx.WHITE : Zx.BLUE);
        else face.setStroke(Zx.dp(c, 1), Zx.mix(Zx.BLACK, Zx.B_WHITE, 0.15f));
        // отступ внутри рамки: собственное содержимое окна (кадры, смайлики) ложится внутрь, не закрывая рамку
        android.graphics.drawable.LayerDrawable framed = new android.graphics.drawable.LayerDrawable(new Drawable[]{face});
        int border = Zx.dp(c, modern ? 1 : 3);
        framed.setPadding(border, border, border, border);
        Drawable bg = new InsetDrawable(framed, pad);
        if (d.getWindow() != null) d.getWindow().setBackgroundDrawable(bg);

        // заголовок и текст
        int titleId = c.getResources().getIdentifier("alertTitle", "id", "android");
        TextView title = titleId != 0 ? d.findViewById(titleId) : null;
        if (title != null) font(c, title, 11, Zx.B_YELLOW);
        TextView msg = d.findViewById(android.R.id.message);
        if (msg != null) {
            font(c, msg, 9, Zx.B_WHITE);
            msg.setLineSpacing(0, 1.5f);
        }

        // кнопки: главная — зелёная, остальные — голубые
        int[] which = {AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEUTRAL, AlertDialog.BUTTON_NEGATIVE};
        for (int w : which) {
            Button b = d.getButton(w);
            if (b == null) continue;
            font(c, b, 9, w == AlertDialog.BUTTON_POSITIVE ? Zx.B_GREEN : Zx.CYAN);
            b.setAllCaps(false);
        }

        // список пунктов: тот же шрифт, разделители цвета рамки
        final ListView list = d.getListView();
        if (list != null) {
            list.setDivider(new ColorDrawable(modern ? Zx.mix(Zx.BLACK, Zx.B_WHITE, 0.12f) : Zx.BLUE));
            list.setDividerHeight(Math.max(1, Zx.dp(c, modern ? 1 : 2)));
            list.setSelector(new ColorDrawable(0x33000000 | (Zx.B_BLUE & 0x00FFFFFF)));
            final Context fc = c;
            list.addOnLayoutChangeListener((v, l, t, r, bt, ol, ot, or, ob) -> styleItems(fc, list));
            list.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
                @Override
                public void onChildViewAdded(View parent, View child) {
                    styleItem(fc, child);
                }

                @Override
                public void onChildViewRemoved(View parent, View child) {
                }
            });
            styleItems(c, list);
        }
    }

    private static void styleItems(Context c, ListView list) {
        for (int i = 0; i < list.getChildCount(); i++) styleItem(c, list.getChildAt(i));
    }

    private static void styleItem(Context c, View v) {
        if (!(v instanceof TextView)) return;
        TextView t = (TextView) v;
        if (Boolean.TRUE.equals(t.getTag(R_STYLED))) return;
        font(c, t, 9, Zx.B_WHITE);
        t.setLineSpacing(0, 1.4f);
        int p = Zx.dp(c, 14);
        t.setPadding(Zx.dp(c, 20), p, Zx.dp(c, 20), p);
        t.setTag(R_STYLED, Boolean.TRUE);
    }

    private static final int R_STYLED = 0x7f0f0002;

    private static void font(Context c, TextView t, float sp, int color) {
        t.setTypeface(Zx.font(c));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * Zx.fontScale(c));
        t.setTextColor(color);
    }
}
