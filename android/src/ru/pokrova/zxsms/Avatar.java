package ru.pokrova.zxsms;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * Картинка абонента: маленький квадрат у имени (книга, список чатов, шапка чата).
 * Хранится только на телефоне: files/av/&lt;ключ&gt;.png. Два вида:
 * ФОТО — 96×96 из галереи (центр, квадрат); ПИКСЕЛИ — 24×24, нарисованные в редакторе или
 * переведённые из фото в палитру ZX Spectrum. Рисуется в цветах выбранной темы.
 */
public final class Avatar {
    private Avatar() {}

    public static final int REQ_PICK = 77;
    static final int PIX = 24, PHOTO = 96;
    private static String pendingKey;
    private static Runnable pendingDone;
    private static final LruCache<String, Bitmap> cache = new LruCache<>(64);
    private static final Bitmap NONE = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);

    private static File file(Context c, String k) {
        File d = new File(c.getFilesDir(), "av");
        if (!d.exists()) d.mkdirs();
        return new File(d, k.replaceAll("[^0-9A-Za-z+_-]", "_") + ".png");
    }

    /** Картинка абонента или null. */
    public static Bitmap get(Context c, String k) {
        if (k == null) return null;
        Bitmap b = cache.get(k);
        if (b == null) {
            File f = file(c, k);
            b = f.exists() ? BitmapFactory.decodeFile(f.getPath()) : null;
            cache.put(k, b == null ? NONE : b);
        }
        return b == NONE ? null : b;
    }

    public static void save(Context c, String k, Bitmap b) {
        try (FileOutputStream o = new FileOutputStream(file(c, k))) {
            b.compress(Bitmap.CompressFormat.PNG, 100, o);
        } catch (Exception e) {
            Toast.makeText(c, "Не удалось сохранить картинку", Toast.LENGTH_SHORT).show();
            return;
        }
        cache.put(k, b);
    }

    static void remove(Context c, String k) {
        file(c, k).delete();
        cache.put(k, NONE);
    }

    /** Квадратик для строки списка / шапки. */
    public static AvatarView view(Context c, String k, String title, int dp) {
        AvatarView v = new AvatarView(c);
        v.bind(k, title);
        v.setLayoutParams(new LinearLayout.LayoutParams(Zx.dp(c, dp), Zx.dp(c, dp)));
        return v;
    }

    // ---------------- меню ----------------

    /** КАРТИНКА: загрузить / нарисовать / в пиксели / убрать. done — перерисовать экран. */
    public static void menu(final Activity a, final String k, final String title, final Runnable done) {
        final boolean has = get(a, k) != null;
        String[] items = has
                ? new String[]{"ЗАГРУЗИТЬ ИЗ ГАЛЕРЕИ", "НАРИСОВАТЬ / ПОДПРАВИТЬ", "ПЕРЕВЕСТИ В ПИКСЕЛИ ZX", "УБРАТЬ КАРТИНКУ"}
                : new String[]{"ЗАГРУЗИТЬ ИЗ ГАЛЕРЕИ", "НАРИСОВАТЬ"};
        new ZxDialog(a).setTitle("КАРТИНКА: " + title).setItems(items, (d, w) -> {
            if (w == 0) pick(a, k, done);
            else if (w == 1) editor(a, k, done);
            else if (w == 2) {
                save(a, k, toPixels(get(a, k)));
                done.run();
            } else {
                remove(a, k);
                done.run();
            }
        }).setNegativeButton("ОТМЕНА", null).show();
    }

    static void pick(Activity a, String k, Runnable done) {
        pendingKey = k;
        pendingDone = done;
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("image/*");
        i.addCategory(Intent.CATEGORY_OPENABLE);
        try {
            a.startActivityForResult(Intent.createChooser(i, "Картинка абонента"), REQ_PICK);
        } catch (Exception e) {
            Toast.makeText(a, "Нет приложения галереи", Toast.LENGTH_SHORT).show();
        }
    }

    /** Вызывать из onActivityResult экрана. true — результат наш. */
    public static boolean onResult(final Activity a, int rc, int res, Intent data) {
        if (rc != REQ_PICK) return false;
        final String k = pendingKey;
        final Runnable done = pendingDone;
        pendingKey = null;
        pendingDone = null;
        if (res != Activity.RESULT_OK || data == null || data.getData() == null || k == null) return true;
        final Uri u = data.getData();
        final Handler h = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            try {
                final Bitmap sq = square(a, u, PHOTO);
                h.post(() -> new ZxDialog(a).setTitle("КАК СОХРАНИТЬ?")
                        .setItems(new String[]{"ФОТО КАК ЕСТЬ", "ПИКСЕЛИ ZX (24×24, ПАЛИТРА СПЕКТРУМА)"}, (d, w) -> {
                            save(a, k, w == 0 ? sq : toPixels(sq));
                            if (done != null) done.run();
                        }).show());
            } catch (final Exception e) {
                h.post(() -> Toast.makeText(a, "Не открылась: " + e.getMessage(), Toast.LENGTH_SHORT).show());
            }
        }).start();
        return true;
    }

    /** Открыть, вырезать центр-квадрат и уменьшить до size. */
    private static Bitmap square(Context c, Uri u, int size) throws Exception {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        try (InputStream in = c.getContentResolver().openInputStream(u)) {
            BitmapFactory.decodeStream(in, null, o);
        }
        if (o.outWidth <= 0) throw new Exception("не картинка");
        int s = 1;
        while (Math.min(o.outWidth, o.outHeight) / (s * 2) >= size * 2) s *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = s;
        Bitmap b;
        try (InputStream in = c.getContentResolver().openInputStream(u)) {
            b = BitmapFactory.decodeStream(in, null, o2);
        }
        if (b == null) throw new Exception("не удалось открыть");
        int m = Math.min(b.getWidth(), b.getHeight());
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        new Canvas(out).drawBitmap(b, new Rect((b.getWidth() - m) / 2, (b.getHeight() - m) / 2, (b.getWidth() + m) / 2, (b.getHeight() + m) / 2),
                new Rect(0, 0, size, size), p);
        return out;
    }

    /** Перевод в 24×24 палитры ZX (15 цветов) с упорядоченным сглаживанием — как на Спектруме. */
    public static Bitmap toPixels(Bitmap src) {
        Bitmap small = Bitmap.createScaledBitmap(src, PIX, PIX, true);
        Bitmap out = Bitmap.createBitmap(PIX, PIX, Bitmap.Config.ARGB_8888);
        int[] bayer = {0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5};
        for (int y = 0; y < PIX; y++)
            for (int x = 0; x < PIX; x++) {
                int c = small.getPixel(x, y);
                float d = (bayer[(y & 3) * 4 + (x & 3)] / 16f - 0.5f) * 48;
                int r = clamp(((c >> 16) & 255) + d), g = clamp(((c >> 8) & 255) + d), bl = clamp((c & 255) + d);
                out.setPixel(x, y, nearest(r, g, bl));
            }
        return out;
    }

    private static int clamp(float v) {
        return v < 0 ? 0 : v > 255 ? 255 : (int) v;
    }

    private static int nearest(int r, int g, int b) {
        int best = Zx.ZX_PAL[0];
        long bd = Long.MAX_VALUE;
        for (int p : Zx.ZX_PAL) {
            int dr = r - ((p >> 16) & 255), dg = g - ((p >> 8) & 255), db = b - (p & 255);
            long dd = 3L * dr * dr + 4L * dg * dg + 2L * db * db;
            if (dd < bd) {
                bd = dd;
                best = p;
            }
        }
        return best;
    }

    /** Цвет пикселя в палитре темы: ЖК — оливковые чернила, PIPBOY — зелёный люминофор. */
    static int themed(Context c, int col) {
        int t = Zx.theme(c);
        if (t == Zx.THEME_LCD) return Zx.mix(0xFFD4DCAC, 0xFF0C1406, (float) Math.pow(Zx.lum(col), 0.55));
        if (t == Zx.THEME_TERM) return Zx.mix(0xFF000000, 0xFF5CFF8A, (float) Math.pow(Zx.lum(col), 0.75));
        return col;
    }

    /** Картинка, уже перекрашенная под тему (для ЖК/PIPBOY). */
    static Bitmap themedBitmap(Context c, Bitmap b) {
        int t = Zx.theme(c);
        if (t != Zx.THEME_LCD && t != Zx.THEME_TERM) return b;
        Bitmap o = b.copy(Bitmap.Config.ARGB_8888, true);
        int[] px = new int[o.getWidth() * o.getHeight()];
        o.getPixels(px, 0, o.getWidth(), 0, 0, o.getWidth(), o.getHeight());
        for (int i = 0; i < px.length; i++) px[i] = themed(c, px[i] | 0xFF000000);
        o.setPixels(px, 0, o.getWidth(), 0, 0, o.getWidth(), o.getHeight());
        return o;
    }

    // ---------------- отображение ----------------

    public static final class AvatarView extends View {
        private String k, title;
        private Bitmap bmp;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final Path clip = new Path();

        AvatarView(Context c) {
            super(c);
            tp.setTextAlign(Paint.Align.CENTER);
        }

        public void bind(String k, String title) {
            this.k = k;
            this.title = title;
            Bitmap b = get(getContext(), k);
            bmp = b == null ? null : themedBitmap(getContext(), b);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas cv) {
            Context c = getContext();
            int w = getWidth(), h = getHeight();
            int t = Zx.theme(c);
            boolean modern = Zx.modern(c);
            r.set(0, 0, w, h);
            cv.save();
            if (modern) {
                clip.reset();
                if (t == Zx.THEME_TG) clip.addOval(r, Path.Direction.CW);
                else clip.addRoundRect(r, w * 0.22f, h * 0.22f, Path.Direction.CW);
                cv.clipPath(clip);
            }
            if (bmp != null) {
                Paint bp = new Paint();
                bp.setFilterBitmap(modern || bmp.getWidth() > PIX); // пиксели — чёткими квадратами
                cv.drawBitmap(bmp, null, r, bp);
            } else {
                // заглушка: первая буква на цветном квадрате (цвет — от номера, всегда один и тот же)
                int[] cols = {Zx.BLUE, Zx.RED, Zx.MAGENTA, Zx.GREEN, Zx.CYAN, Zx.YELLOW};
                int bg = cols[Math.abs((k == null ? 0 : k.hashCode()) % cols.length)];
                p.setColor(bg);
                cv.drawRect(r, p);
                String tt = title == null ? "" : title.trim();
                String s = tt.isEmpty() ? "?" : tt.matches("\\+?[\\d\\s()-]{7,}") ? "#" : tt.substring(0, 1).toUpperCase(); // номер без имени — «#»
                tp.setColor(Zx.lum(bg) > 0.55f ? Zx.BLACK : Zx.B_WHITE);
                tp.setTypeface(modern ? android.graphics.Typeface.DEFAULT_BOLD : Zx.font(c));
                tp.setTextSize(h * (modern ? 0.5f : 0.42f));
                Paint.FontMetrics fm = tp.getFontMetrics();
                cv.drawText(s, w / 2f, h / 2f - (fm.ascent + fm.descent) / 2, tp);
            }
            cv.restore();
            if (!modern) { // рамка в стиле темы
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(2, w / 24f));
                p.setColor(Zx.B_WHITE);
                cv.drawRect(r.left + p.getStrokeWidth() / 2, r.top + p.getStrokeWidth() / 2, r.right - p.getStrokeWidth() / 2, r.bottom - p.getStrokeWidth() / 2, p);
                p.setStyle(Paint.Style.FILL);
            }
        }
    }

    // ---------------- пиксельный редактор 24×24 ----------------

    public static void editor(final Activity a, final String k, final Runnable done) {
        final Dialog d = new Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        final int[] px = new int[PIX * PIX];
        Bitmap cur = get(a, k);
        if (cur != null) {
            Bitmap s = cur.getWidth() == PIX ? cur : toPixels(cur);
            s.getPixels(px, 0, PIX, 0, 0, PIX, PIX);
        } else java.util.Arrays.fill(px, Zx.ZX_PAL[7]);
        final int[] brush = {Zx.ZX_PAL[0]};

        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Zx.BLACK);
        int pad = Zx.dp(a, 10);
        root.setPadding(pad, pad, pad, pad);
        TextView info = Zx.text(a, "РИСУЙ ПАЛЬЦЕМ • 24×24 • ПАЛИТРА ZX SPECTRUM", 9, Zx.B_YELLOW);
        info.setPadding(0, 0, 0, pad);
        root.addView(info);

        final Grid grid = new Grid(a, px, brush);
        FrameLayout holder = new FrameLayout(a);
        holder.addView(grid, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        root.addView(holder, Zx.lp(-1, 0, 1));

        // палитра: 2 ряда по 8 (обычные + яркие; чёрный один, второй слот — «пипетка»)
        final TextView[] sw = new TextView[16];
        for (int row = 0; row < 2; row++) {
            LinearLayout line = new LinearLayout(a);
            LinearLayout.LayoutParams ll = Zx.lp(-1, Zx.dp(a, 40), 0);
            ll.topMargin = Zx.dp(a, 6);
            root.addView(line, ll);
            for (int i = 0; i < 8; i++) {
                final int idx = row * 8 + i;
                final int col = idx == 0 ? Zx.ZX_PAL[0] : idx < 8 ? Zx.ZX_PAL[idx] : idx == 8 ? 0 : Zx.ZX_PAL[idx - 1];
                TextView b = Zx.text(a, idx == 8 ? "ПИП" : "", 7, Zx.B_WHITE);
                b.setGravity(Gravity.CENTER);
                b.setBackgroundColor(idx == 8 ? Zx.META : themed(a, col));
                b.setOnClickListener(v -> {
                    if (idx == 8) grid.pipette = true;
                    else {
                        brush[0] = col;
                        grid.pipette = false;
                    }
                    for (int j = 0; j < 16; j++) sw[j].setText(j == 8 ? "ПИП" : "");
                    ((TextView) v).setText(idx == 8 ? "[ПИП]" : "■");
                    ((TextView) v).setTextColor(Zx.lum(col) > 0.5f ? 0xFF000000 : 0xFFFFFFFF);
                });
                sw[idx] = b;
                LinearLayout.LayoutParams bl = Zx.lp(0, -1, 1);
                if (i > 0) bl.leftMargin = Zx.dp(a, 3);
                line.addView(b, bl);
            }
        }
        sw[0].setText("■");
        sw[0].setTextColor(0xFFFFFFFF);

        LinearLayout bar = new LinearLayout(a);
        LinearLayout.LayoutParams barl = Zx.lp(-1, -2, 0);
        barl.topMargin = Zx.dp(a, 8);
        root.addView(bar, barl);
        TextView clear = Zx.button(a, "ЗАЛИТЬ", Zx.WHITE, Zx.BLACK);
        clear.setOnClickListener(v -> {
            java.util.Arrays.fill(px, brush[0]);
            grid.invalidate();
        });
        TextView cancel = Zx.button(a, "ОТМЕНА", Zx.YELLOW, Zx.BLACK);
        cancel.setOnClickListener(v -> d.dismiss());
        TextView ok = Zx.button(a, "СОХРАНИТЬ", Zx.GREEN, Zx.BLACK);
        ok.setOnClickListener(v -> {
            Bitmap b = Bitmap.createBitmap(PIX, PIX, Bitmap.Config.ARGB_8888);
            b.setPixels(px, 0, PIX, 0, 0, PIX, PIX);
            save(a, k, b);
            d.dismiss();
            if (done != null) done.run();
        });
        bar.addView(clear, Zx.lp(0, -2, 1));
        LinearLayout.LayoutParams l2 = Zx.lp(0, -2, 1);
        l2.leftMargin = Zx.dp(a, 6);
        bar.addView(cancel, l2);
        LinearLayout.LayoutParams l3 = Zx.lp(0, -2, 1);
        l3.leftMargin = Zx.dp(a, 6);
        bar.addView(ok, l3);
        Zx.fitRow(bar);

        d.setContentView(root);
        d.show();
    }

    private static final class Grid extends View {
        final int[] px, brush;
        boolean pipette;
        private final Paint p = new Paint();

        Grid(Context c, int[] px, int[] brush) {
            super(c);
            this.px = px;
            this.brush = brush;
        }

        private float cell() {
            return Math.min(getWidth(), getHeight()) / (float) PIX;
        }

        @Override
        protected void onDraw(Canvas cv) {
            float s = cell(), ox = (getWidth() - s * PIX) / 2, oy = (getHeight() - s * PIX) / 2;
            for (int y = 0; y < PIX; y++)
                for (int x = 0; x < PIX; x++) {
                    p.setColor(themed(getContext(), px[y * PIX + x]));
                    cv.drawRect(ox + x * s, oy + y * s, ox + (x + 1) * s, oy + (y + 1) * s, p);
                }
            p.setColor(0x40808080); // сетка
            for (int i = 0; i <= PIX; i++) {
                cv.drawLine(ox + i * s, oy, ox + i * s, oy + PIX * s, p);
                cv.drawLine(ox, oy + i * s, ox + PIX * s, oy + i * s, p);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            float s = cell(), ox = (getWidth() - s * PIX) / 2, oy = (getHeight() - s * PIX) / 2;
            int x = (int) ((e.getX() - ox) / s), y = (int) ((e.getY() - oy) / s);
            if (x >= 0 && y >= 0 && x < PIX && y < PIX) {
                if (pipette) {
                    if (e.getAction() == MotionEvent.ACTION_DOWN) {
                        brush[0] = px[y * PIX + x];
                        pipette = false; // взял цвет — дальше снова кисть
                    }
                } else if (px[y * PIX + x] != brush[0]) {
                    px[y * PIX + x] = brush[0];
                    invalidate();
                }
            }
            return true;
        }
    }
}
