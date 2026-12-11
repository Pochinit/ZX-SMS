package ru.pokrova.zxsms;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.text.Layout;
import android.widget.EditText;

/**
 * Поле ввода с курсором как в Sinclair BASIC: мигающая инверсная «L» после текста.
 *
 * Курсор рисуется поверх текста в onDraw и мигает перерисовкой (invalidate), а не сменой подсказки:
 * раскладка поля не пересчитывается, поэтому ни текст, ни подсказка не дёргаются.
 * Пока человек печатает, курсор горит ровно и начинает мигать через полпериода после последнего нажатия —
 * как у обычного курсора. В «современной» теме — обычный системный курсор.
 */
public class ZxInput extends EditText {
    /** FLASH у ZX Spectrum: 16 кадров по 1/50 с = 320 мс. */
    private static final long FLASH_MS = 320;

    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private boolean zx = true;
    private long epoch = SystemClock.uptimeMillis();

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            invalidate();
            if (zx && isFocused() && isShown()) postDelayed(this, FLASH_MS - (SystemClock.uptimeMillis() - epoch) % FLASH_MS);
        }
    };

    public ZxInput(Context c) {
        super(c);
        setZxCursor(!Zx.modern(c));
    }

    /**
     * true — курсор «L» как у Спектрума, false — системный.
     *
     * Системный курсор не выключаем (setCursorVisible(false)): без него Android отключает ручку вставки,
     * и «Вставить» работало только в пустом поле. Вместо этого он прозрачный, а «L» рисуем сами.
     */
    public void setZxCursor(boolean on) {
        zx = on;
        setCursorVisible(true);
        if (on) hideSystemCursor();
        restart();
    }

    private void hideSystemCursor() {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                setTextCursorDrawable(R.drawable.zx_no_cursor);
            } else { // до Android 10 — только через поле TextView (есть во всех версиях 6–9)
                java.lang.reflect.Field f = android.widget.TextView.class.getDeclaredField("mCursorDrawableRes");
                f.setAccessible(true);
                f.setInt(this, R.drawable.zx_no_cursor);
            }
        } catch (Throwable ignored) {
            // не вышло — останется тонкий системный курсор рядом с «L»: некрасиво, но вставка работает
        }
    }

    private void restart() {
        epoch = SystemClock.uptimeMillis();
        removeCallbacks(tick);
        if (zx && isFocused()) postDelayed(tick, FLASH_MS);
        invalidate();
    }

    @Override
    protected void onSelectionChanged(int selStart, int selEnd) {
        super.onSelectionChanged(selStart, selEnd);
        restart(); // курсор сдвинулся — показать его сразу, не дожидаясь мигания
    }

    @Override
    protected void onTextChanged(CharSequence text, int start, int before, int after) {
        super.onTextChanged(text, start, before, after);
        restart();
        // щелчок клавиши — только на набор и стирание по букве, не на вставку и не на очистку после отправки
        boolean typed = (before == 0 && after > 0 && after <= 2) || (after == 0 && before > 0 && before <= 2);
        if (typed && isAttachedToWindow()) Snd.ui(getContext(), Snd.KEY);
    }

    @Override
    protected void onFocusChanged(boolean focused, int direction, android.graphics.Rect prev) {
        super.onFocusChanged(focused, direction, prev);
        restart();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        restart();
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(tick);
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!zx || !isFocused()) return;
        if (((SystemClock.uptimeMillis() - epoch) / FLASH_MS) % 2 == 1) return; // фаза «погашен»
        Layout l = getLayout();
        if (l == null) return;
        int sel = Math.max(0, getSelectionEnd());
        if (getSelectionStart() != getSelectionEnd()) return; // при выделении — без курсора
        int line = l.getLineForOffset(sel);
        float x = getCompoundPaddingLeft() + l.getPrimaryHorizontal(sel);
        // getLineBounds учитывает отступы И вертикальное выравнивание поля (EditText центрирует текст по высоте) —
        // без этого «L» рисовалась выше строки
        android.graphics.Rect lb = new android.graphics.Rect();
        float base = getLineBounds(line, lb);
        Paint tp = getPaint();
        Paint.FontMetrics fm = tp.getFontMetrics();
        float cellTop = base + fm.ascent, cellBottom = base + fm.descent;
        int text = getCurrentTextColor();
        ink.setColor(text);
        if (sel < length() && getText().charAt(sel) != '\n') {
            // курсор внутри строки — узкая полоса в пустой колонке справа от предыдущей буквы
            // (у пиксельного шрифта она есть у каждой буквы), чтобы не закрыть следующую
            float w = Math.max(2f, tp.getTextSize() / 8f);
            canvas.drawRect(x - w, cellTop, x, cellBottom, ink);
            return;
        }
        // в конце текста — инверсная «L» шириной в одну букву
        float w = tp.measureText("L");
        canvas.drawRect(x, cellTop, x + w, cellBottom, ink);
        ink.setColor(Zx.BLACK);
        ink.setTypeface(tp.getTypeface());
        ink.setTextSize(tp.getTextSize());
        canvas.drawText("L", x, base, ink);
    }
}
