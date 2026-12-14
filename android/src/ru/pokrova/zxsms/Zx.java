package ru.pokrova.zxsms;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/** Палитра ZX Spectrum, шрифт, кнопки и общие утилиты. */
public final class Zx {
    private Zx() {}

    // Палитра текущей темы. Роли цветов везде одни и те же (BLACK — фон, B_WHITE — текст на фоне и т.д.),
    // тема лишь подменяет значения. Исходная палитра ZX Spectrum — в ZX_PAL.
    // обычная яркость
    public static int BLACK = 0xFF000000, BLUE = 0xFF0000D7, RED = 0xFFD70000, MAGENTA = 0xFFD700D7,
            GREEN = 0xFF00D700, CYAN = 0xFF00D7D7, YELLOW = 0xFFD7D700, WHITE = 0xFFD7D7D7;
    // BRIGHT 1
    public static int B_BLUE = 0xFF0000FF, B_RED = 0xFFFF0000, B_MAGENTA = 0xFFFF00FF,
            B_GREEN = 0xFF00FF00, B_CYAN = 0xFF00FFFF, B_YELLOW = 0xFFFFFF00, B_WHITE = 0xFFFFFFFF;
    /** Подсказка в полях ввода и мелкий текст на пузырях. */
    public static int HINT = 0xFF7070FF, META = 0xFF202020;
    /**
     * Пузыри переписки. В большинстве тем они выводятся из основных ролей (входящий — B_WHITE с текстом BLACK,
     * исходящий — CYAN/B_CYAN), а тема TELEGRAM задаёт их сама: тёмные пузыри со светлым текстом.
     */
    public static int BUB_IN = 0xFFFFFFFF, BUB_OUT = 0xFF00D7D7, BUB_OUT_OK = 0xFF00FFFF, BUB_ERR = 0xFFFF0000,
            BUB_TEXT = 0xFF000000, BUB_META = 0xFF202020, BUB_SMS = 0xFFD7D7D7, BUB_BEACON = 0xFFFFFF00;

    public static final String ACTION_UPDATE = "ru.pokrova.zxsms.UPDATE_UI";

    /** «Написать автору»: номер не показывается нигде в интерфейсе, только имя. */
    public static final String AUTHOR_PHONE = "+79787200307", AUTHOR_NAME = "GeX";

    public static boolean isAuthor(String k) {
        return k != null && k.equals(keyOf(AUTHOR_PHONE));
    }

    // ---------------- темы ----------------
    public static final int THEME_ZX = 0, THEME_LCD = 1, THEME_TERM = 2, THEME_MODERN = 3, THEME_TG = 4, THEMES = 5;
    public static final String[] THEME_NAMES = {"ZX SPECTRUM", "ЖК-ЭКРАН", "PIPBOY", "MODERN", "TELEGRAM"};
    /** Порядок: BLACK, BLUE, RED, MAGENTA, GREEN, CYAN, YELLOW, WHITE, B_BLUE, B_RED, B_MAGENTA, B_GREEN, B_CYAN, B_YELLOW, B_WHITE. */
    static final int[] ZX_PAL = {0xFF000000, 0xFF0000D7, 0xFFD70000, 0xFFD700D7, 0xFF00D700, 0xFF00D7D7, 0xFFD7D700, 0xFFD7D7D7,
            0xFF0000FF, 0xFFFF0000, 0xFFFF00FF, 0xFF00FF00, 0xFF00FFFF, 0xFFFFFF00, 0xFFFFFFFF};
    private static final int[] MODERN_PAL = {0xFF111827, 0xFF1E293B, 0xFFDC2626, 0xFF7C3AED, 0xFF22C55E, 0xFF38BDF8, 0xFFFACC15, 0xFFE5E7EB,
            0xFF3B82F6, 0xFFF87171, 0xFFA78BFA, 0xFF4ADE80, 0xFF7DD3FC, 0xFFFDE047, 0xFFF9FAFB};
    /** Мессенджер в ночных цветах: тёмно-синий фон, голубые акценты, тёмные пузыри. */
    private static final int[] TG_PAL = {0xFF0E1621, 0xFF17212B, 0xFFE0645C, 0xFF8E6FD8, 0xFF4FAE4E, 0xFF3E7FBF, 0xFFE5A64B, 0xFF8A9BAC,
            0xFF5288C1, 0xFFEC7A71, 0xFFA98BEA, 0xFF6CC36B, 0xFF6AB3F3, 0xFFF0C25C, 0xFFF1F4F7};
    private static int theme = -1;

    public static int theme(Context c) {
        if (theme < 0) applyTheme(c);
        return theme;
    }

    /** «Современный» вид: обычный шрифт, скруглённые углы, системный курсор (темы MODERN и TELEGRAM). */
    public static boolean modern(Context c) {
        int t = theme(c);
        return t == THEME_MODERN || t == THEME_TG;
    }

    /** Светлый фон (статус-бар с тёмными значками). */
    public static boolean lightTheme(Context c) {
        return theme(c) == THEME_LCD;
    }

    static float lum(int c) {
        return (0.30f * ((c >> 16) & 255) + 0.59f * ((c >> 8) & 255) + 0.11f * (c & 255)) / 255f;
    }

    public static int mix(int a, int b, float t) {
        int r = Math.round(((a >> 16) & 255) * (1 - t) + ((b >> 16) & 255) * t);
        int g = Math.round(((a >> 8) & 255) * (1 - t) + ((b >> 8) & 255) * t);
        int bl = Math.round((a & 255) * (1 - t) + (b & 255) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }

    /** Подставить палитру выбранной темы. Вызывать в onCreate каждого экрана (дёшево, повторно — без эффекта). */
    public static synchronized void applyTheme(Context c) {
        int t = prefs(c).getInt("theme", THEME_ZX);
        if (t < 0 || t >= THEMES) t = THEME_ZX;
        if (t == theme) return;
        theme = t;
        int[] p = new int[15];
        for (int i = 0; i < 15; i++) {
            float l = lum(ZX_PAL[i]);
            switch (t) {
                case THEME_LCD: // ЖК: тёмные «чернила» на оливковом стекле, яркость перевёрнута
                    p[i] = mix(0xFFD4DCAC, 0xFF0C1406, (float) Math.pow(l, 0.55));
                    break;
                case THEME_TERM: // зелёный люминофор на чёрном
                    p[i] = mix(0xFF000000, 0xFF5CFF8A, (float) Math.pow(l, 0.75));
                    break;
                case THEME_MODERN:
                    p[i] = MODERN_PAL[i];
                    break;
                case THEME_TG:
                    p[i] = TG_PAL[i];
                    break;
                default:
                    p[i] = ZX_PAL[i];
            }
        }
        BLACK = p[0]; BLUE = p[1]; RED = p[2]; MAGENTA = p[3]; GREEN = p[4]; CYAN = p[5]; YELLOW = p[6]; WHITE = p[7];
        B_BLUE = p[8]; B_RED = p[9]; B_MAGENTA = p[10]; B_GREEN = p[11]; B_CYAN = p[12]; B_YELLOW = p[13]; B_WHITE = p[14];
        HINT = t == THEME_ZX ? 0xFF7070FF : mix(BLACK, B_WHITE, 0.45f);
        META = mix(BLACK, B_WHITE, 0.12f);
        if (t == THEME_TG) {
            BUB_IN = 0xFF182533; BUB_OUT = 0xFF2B5278; BUB_OUT_OK = 0xFF2B5278; BUB_ERR = 0xFF6E2E35;
            BUB_TEXT = 0xFFF1F4F7; BUB_META = 0xFF8FA6BC; BUB_SMS = 0xFF1F2C3A; BUB_BEACON = 0xFF2F3B22;
        } else {
            BUB_IN = B_WHITE; BUB_OUT = CYAN; BUB_OUT_OK = B_CYAN; BUB_ERR = B_RED;
            BUB_TEXT = BLACK; BUB_META = META; BUB_SMS = WHITE; BUB_BEACON = B_YELLOW;
        }
        smileCache.evictAll();
    }

    public static void setTheme(Context c, int t) {
        prefs(c).edit().putInt("theme", t).apply();
        applyTheme(c);
    }

    /** Цвет статус-бара и панели навигации под тему. */
    @SuppressWarnings("deprecation")
    public static void window(android.app.Activity a) {
        applyTheme(a);
        Snd.prepare(a);
        android.view.Window w = a.getWindow();
        w.setStatusBarColor(BLACK);
        w.setNavigationBarColor(BLACK);
        View d = w.getDecorView();
        int f = d.getSystemUiVisibility();
        if (lightTheme(a)) f |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        else f &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        d.setSystemUiVisibility(f);
    }

    private static Typeface font;
    private static ZxCodec codec;

    /** Шрифт интерфейса: пиксельный Press Start 2P (OFL) или обычный в «современной» теме. */
    public static synchronized Typeface font(Context c) {
        if (modern(c)) return Typeface.create("sans-serif-medium", Typeface.NORMAL);
        if (font == null) {
            try {
                font = Typeface.createFromAsset(c.getAssets(), "zx.ttf");
            } catch (Exception e) {
                font = Typeface.MONOSPACE;
            }
        }
        return font;
    }

    /** Пиксельный шрифт мелкий по размеру — обычный шрифт в «современной» теме увеличиваем. */
    public static float fontScale(Context c) {
        return modern(c) ? 1.35f : 1f;
    }

    public static synchronized ZxCodec codec(Context c) {
        if (codec == null) codec = new ZxCodec(asset(c, "corpus.txt"), asset(c, "formulas.txt"), asset(c, "corpus_en.txt"), asset(c, "dict_ru.txt"));
        return codec;
    }

    static String asset(Context c, String name) {
        try (InputStream in = c.getApplicationContext().getAssets().open(name)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("zx", Context.MODE_PRIVATE);
    }

    /** Пиксельный шрифт в пузырях сообщений (можно выключить в МЕНЮ ради читаемости). */
    public static boolean pixelMessages(Context c) {
        return !modern(c) && prefs(c).getBoolean("pixelMsgs", true);
    }

    public static int dp(Context c, float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics());
    }

    public static TextView text(Context c, String s, float sp, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTypeface(font(c));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * fontScale(c));
        t.setTextColor(color);
        t.setLineSpacing(0, 1.35f);
        t.setIncludeFontPadding(false);
        return t;
    }

    /** Блок цвета с "пиксельной" тенью. */
    public static Drawable block(Context c, int color, boolean shadow) {
        GradientDrawable face = new GradientDrawable();
        face.setColor(color);
        boolean m = modern(c);
        face.setCornerRadius(dp(c, m ? 14 : 3));
        if (!shadow || m) return face;
        GradientDrawable sh = new GradientDrawable();
        sh.setColor(0xFF000000);
        sh.setCornerRadius(dp(c, 3));
        LayerDrawable ld = new LayerDrawable(new Drawable[]{sh, face});
        int s = dp(c, 4);
        ld.setLayerInset(0, s, s, 0, 0);
        ld.setLayerInset(1, 0, 0, s, s);
        return ld;
    }

    /**
     * Ряд кнопок: надписи в одну строку и одним кеглем. Если какая-то не влезает (узкий экран, шесть кнопок в ряд),
     * шрифт уменьшается у всех кнопок ряда сразу — ряд остаётся ровным. Выравнивание по базовой линии текста
     * отключено: иначе кнопка с другой высотой строки «проваливается» ниже соседей.
     */
    public static void fitRow(final LinearLayout row) {
        row.setBaselineAligned(false);
        for (int i = 0; i < row.getChildCount(); i++) {
            View v = row.getChildAt(i);
            if (!(v instanceof TextView)) continue;
            TextView t = (TextView) v;
            t.setSingleLine(true);
            t.setEllipsize(null);
            t.setTag(R_BASE_SIZE, t.getTextSize());
        }
        row.addOnLayoutChangeListener((v, l, top, r, b, ol, ot, or, ob) -> {
            if (r - l == or - ol) return; // ширина ряда не менялась
            row.post(() -> {
                float scale = 1f;
                for (int i = 0; i < row.getChildCount(); i++) {
                    View c = row.getChildAt(i);
                    if (!(c instanceof TextView) || c.getWidth() == 0) continue;
                    TextView t = (TextView) c;
                    float base = (Float) t.getTag(R_BASE_SIZE), now = t.getTextSize();
                    float need = t.getPaint().measureText(t.getText().toString()) * base / now;
                    float avail = t.getWidth() - t.getTotalPaddingLeft() - t.getTotalPaddingRight();
                    if (need > 0 && avail > 0) scale = Math.min(scale, avail / need);
                }
                for (int i = 0; i < row.getChildCount(); i++) {
                    View c = row.getChildAt(i);
                    if (!(c instanceof TextView)) continue;
                    TextView t = (TextView) c;
                    float want = (Float) t.getTag(R_BASE_SIZE) * scale * (scale < 1f ? 0.96f : 1f);
                    if (Math.abs(t.getTextSize() - want) > 0.5f) t.setTextSize(TypedValue.COMPLEX_UNIT_PX, want);
                }
            });
        });
    }

    /** Ключ тега для исходного кегля кнопки (свой id, чтобы не конфликтовать с setTag(Object)). */
    private static final int R_BASE_SIZE = 0x7f0f0001;

    /** Большая кнопка: при нажатии — INVERSE VIDEO, как курсор на Спектруме. */
    public static TextView button(Context c, String label, int bg, int fg) {
        if (theme(c) == THEME_LCD) { // ЖК-экран не умеет цвета: все кнопки — тёмная плашка со светлыми буквами
            bg = mix(B_WHITE, BLACK, 0.08f);
            fg = BLACK;
        }
        final TextView b = text(c, label, 13, fg);
        b.setGravity(Gravity.CENTER);
        // в ряду кнопок не выравнивать по базовой линии текста: иначе кнопка в две строки «проваливается» ниже соседей
        b.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                if (v.getParent() instanceof LinearLayout) ((LinearLayout) v.getParent()).setBaselineAligned(false);
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
            }
        });
        b.setMinHeight(dp(c, 56));
        b.setMinWidth(dp(c, 56));
        int p = dp(c, 14);
        b.setPadding(p, p, p + dp(c, 4), p + dp(c, 4));
        StateListDrawable sl = new StateListDrawable();
        sl.addState(new int[]{android.R.attr.state_pressed}, block(c, fg, true));
        sl.addState(new int[]{-android.R.attr.state_enabled}, block(c, 0xFF404040, true));
        sl.addState(new int[]{}, block(c, bg, true));
        b.setBackground(sl);
        b.setClickable(true);
        b.setFocusable(true);
        final int bgC = bg, fgC = fg;
        b.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    b.setTextColor(bgC);
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    Snd.ui(c, Snd.CLICK);
                    break;
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    b.setTextColor(fgC);
                    break;
            }
            return false;
        });
        return b;
    }

    public static LinearLayout.LayoutParams lp(int w, int h, float weight) {
        return new LinearLayout.LayoutParams(w, h, weight);
    }

    /** Классический логотип-радуга: красный, жёлтый, зелёный, голубой. */
    public static final class Rainbow extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int[] cols = {B_RED, B_YELLOW, B_GREEN, B_CYAN};

        public Rainbow(Context c) {
            super(c);
        }

        @Override
        protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight();
            float sw = w / 6f;
            for (int i = 0; i < 4; i++) {
                Path path = new Path();
                float x0 = i * sw;
                path.moveTo(x0, h);
                path.lineTo(x0 + sw, h);
                path.lineTo(x0 + sw + h * 0.9f, 0);
                path.lineTo(x0 + h * 0.9f, 0);
                path.close();
                p.setColor(cols[i]);
                cv.drawPath(path, p);
            }
        }
    }

    /** Шапка экрана: чёрная полоса, надпись и радуга справа. */
    public static LinearLayout header(Context c, View left, String title, String sub) {
        return header(c, left, null, title, sub);
    }

    /** То же с картинкой абонента между кнопкой и именем. */
    public static LinearLayout header(Context c, View left, View avatar, String title, String sub) {
        LinearLayout h = new LinearLayout(c);
        h.setOrientation(LinearLayout.HORIZONTAL);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setBackgroundColor(BLACK);
        int p = dp(c, 8);
        h.setPadding(p, p, 0, p);
        if (left != null) {
            LinearLayout.LayoutParams l = lp(-2, -2, 0);
            l.rightMargin = dp(c, 10);
            h.addView(left, l);
        }
        if (avatar != null) {
            LinearLayout.LayoutParams l = lp(dp(c, 40), dp(c, 40), 0);
            l.rightMargin = dp(c, 10);
            h.addView(avatar, l);
        }
        LinearLayout tt = new LinearLayout(c);
        tt.setOrientation(LinearLayout.VERTICAL);
        TextView t1 = text(c, title, 15, B_WHITE);
        t1.setSingleLine(true);
        t1.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tt.addView(t1);
        if (sub != null) {
            TextView t2 = text(c, sub, 8, CYAN);
            t2.setPadding(0, dp(c, 6), 0, 0);
            t2.setSingleLine(true);
            tt.addView(t2);
        }
        h.addView(tt, lp(0, -2, 1));
        if (!modern(c)) {
            Rainbow r = new Rainbow(c);
            h.addView(r, lp(dp(c, 90), dp(c, 40), 0));
        }
        return h;
    }

    /** Синий BORDER вокруг "бумаги". */
    public static LinearLayout paper(Context c, int border) {
        LinearLayout root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(border);
        int p = dp(c, 6);
        root.setPadding(p, p, p, p);
        return root;
    }

    public static ColorDrawable solid(int c) {
        return new ColorDrawable(c);
    }

    public static String keyOf(String phone) {
        if (phone == null) return "";
        StringBuilder d = new StringBuilder();
        for (char ch : phone.toCharArray()) if (Character.isDigit(ch)) d.append(ch);
        String s = d.toString();
        if (s.length() >= 10) return s.substring(s.length() - 10);
        return s.isEmpty() ? phone.trim() : s;
    }

    public static String time(long ts) {
        Calendar now = Calendar.getInstance(), t = Calendar.getInstance();
        t.setTimeInMillis(ts);
        boolean today = now.get(Calendar.YEAR) == t.get(Calendar.YEAR)
                && now.get(Calendar.DAY_OF_YEAR) == t.get(Calendar.DAY_OF_YEAR);
        return new SimpleDateFormat(today ? "HH:mm" : "dd.MM HH:mm", Locale.US).format(new Date(ts));
    }

    // ---------------- картинки, голос, формулы из сообщений ----------------
    private static final android.util.LruCache<Long, ZxCodec.Content> contents = new android.util.LruCache<>(60);

    /** Расшифровать содержимое сообщения (картинка/голос) с кэшем. data: "3:биты", "2:биты" или биты v2. */
    public static ZxCodec.Content content(Context c, Db.Msg m) {
        if (m.data == null) return null;
        ZxCodec.Content ct = contents.get(m.id);
        if (ct != null) return ct;
        try {
            String d = m.data;
            int ver = 2;
            if (d.length() > 2 && d.charAt(1) == ':') {
                ver = d.charAt(0) - '0';
                d = d.substring(2);
            }
            boolean[] b = ZxCodec.stringToBits(d);
            ct = codec(c).decodeStream(b, b.length, ver);
            contents.put(m.id, ct);
            return ct;
        } catch (Exception e) {
            return null;
        }
    }

    public static ZxImage.Picture picture(Context c, Db.Msg m) {
        ZxCodec.Content ct = content(c, m);
        return ct == null ? null : ct.picture;
    }

    public static ZxVoice.Voice voice(Context c, Db.Msg m) {
        ZxCodec.Content ct = content(c, m);
        return ct == null ? null : ct.voice;
    }

    /** Художник формул для Android Canvas. */
    public static final class MathPainter implements ZxMath.Painter {
        private final android.graphics.Canvas cv;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Typeface reg = Typeface.create(Typeface.SERIF, Typeface.NORMAL), ital = Typeface.create(Typeface.SERIF, Typeface.ITALIC);

        public MathPainter(android.graphics.Canvas cv, int color) {
            this.cv = cv;
            p.setColor(color);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        private void font(float size, int style) {
            p.setTypeface(style == 1 ? ital : reg);
            p.setTextSize(size);
        }

        public float width(String s, float size, int style) {
            font(size, style);
            return p.measureText(s);
        }

        public void text(String s, float x, float y, float size, int style) {
            if (cv == null) return;
            font(size, style);
            p.setStyle(Paint.Style.FILL);
            cv.drawText(s, x, y, p);
        }

        public void line(float x1, float y1, float x2, float y2, float w) {
            if (cv == null) return;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(w);
            cv.drawLine(x1, y1, x2, y2, p);
        }

        public void poly(float[] xy, float w) {
            if (cv == null) return;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(w);
            Path path = new Path();
            path.moveTo(xy[0], xy[1]);
            for (int i = 2; i < xy.length; i += 2) path.lineTo(xy[i], xy[i + 1]);
            cv.drawPath(path, p);
        }
    }

    /** Нарисовать формулу в картинку. */
    public static android.graphics.Bitmap formulaBitmap(Context c, String f, float sp, int color) {
        float size = sp * c.getResources().getDisplayMetrics().scaledDensity;
        ZxMath.Box box;
        try {
            box = ZxMath.render(f, new MathPainter(null, color), size);
        } catch (Exception e) {
            box = ZxMath.render("?", new MathPainter(null, color), size);
        }
        int pad = (int) (size * 0.3f);
        int w = Math.max(1, (int) Math.ceil(box.width()) + pad * 2), h = Math.max(1, (int) Math.ceil(box.height()) + pad * 2);
        if (w > 4000) w = 4000;
        android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas cv = new android.graphics.Canvas(bmp);
        box.draw(new MathPainter(cv, color), pad, pad + box.ascent());
        return bmp;
    }

    public static android.graphics.Bitmap bitmap(ZxImage.Picture p) {
        return android.graphics.Bitmap.createBitmap(p.argb, p.w, p.h, android.graphics.Bitmap.Config.ARGB_8888);
    }

    /** Та же картинка в виде экрана ZX Spectrum: 256 точек по ширине, клетки атрибутов 8x8. */
    public static android.graphics.Bitmap zxBitmap(ZxImage.Picture p) {
        int tw = 256, th = Math.max(8, Math.round(256f * p.h / p.w / 8) * 8);
        if (th > 256) {
            th = 256;
            tw = Math.max(8, Math.round(256f * p.w / p.h / 8) * 8);
        }
        return android.graphics.Bitmap.createBitmap(ZxImage.zxify(p, tw, th), tw, th, android.graphics.Bitmap.Config.ARGB_8888);
    }

    /**
     * Подпись из частей «08.12 16:21 • 1 SMS • ФОРМУЛА»: переносится только между частями, и новая строка
     * начинается с «•» — точка не повисает в конце строки, а «1 SMS» не разрывается.
     */
    public static String metaLine(String... parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p == null || p.isEmpty()) continue;
            if (sb.length() > 0) sb.append(" •\u00A0");
            sb.append(p.trim().replace(' ', '\u00A0'));
        }
        return sb.toString();
    }

    // ---------------- текст для общей переписки Android ----------------

    /**
     * Человекочитаемый вид сообщения для системной базы SMS (когда ZX-SMS — основное приложение).
     * Туда пишется не набор символов кадра, а расшифровка: если потом переключиться на другое SMS-приложение,
     * переписка останется читаемой.
     */
    public static String readable(int kind, String text) {
        if (text == null) text = "";
        switch (kind) {
            case Db.KIND_SMS:
                return text;
            case Db.KIND_IMAGE:
                return "ZX› [картинка — откройте в ZX-SMS]";
            case Db.KIND_VOICE:
                return "ZX› [голосовое " + text + " — откройте в ZX-SMS]";
            case Db.KIND_FORMULA:
                return "ZX› формула: " + text;
            case Db.KIND_BEACON:
                return "ZX› визитка ZX-SMS: " + text;
            default:
                return "ZX› " + text;
        }
    }

    /** Кадры ZX для ручной отправки: заново кодируем сообщение (id кадров будет новый, это нормально). */
    public static java.util.List<String> framesOf(Context c, Db.Msg m) {
        ZxCodec cd = codec(c);
        switch (m.kind) {
            case Db.KIND_TEXT:
                if ("en".equals(m.data)) return cd.encodeEnglish(m.text).frames;
                if ("dict".equals(m.data)) return cd.encodeDict(m.text).frames;
                return cd.encode(m.text).frames;
            case Db.KIND_FORMULA:
                return cd.encodeFormula(m.text).frames;
            case Db.KIND_BEACON:
                return cd.encodeBeacon(m.text, ZxCodec.PLATFORM_ANDROID).frames;
            case Db.KIND_IMAGE:
            case Db.KIND_VOICE: {
                if (m.data == null || !m.data.startsWith("3:")) return null; // старый формат v2 — заново не упаковать
                ZxCodec.BitOut bo = new ZxCodec.BitOut();
                bo.b = ZxCodec.stringToBits(m.data.substring(2));
                bo.n = bo.b.length;
                return cd.pack(bo).frames;
            }
            default:
                return null;
        }
    }

    // ---------------- смайлики в стиле ICQ ----------------
    // Передаются обычным текстом («:)» ≈ 27 бит), поэтому протокол не меняется: старые версии и iPhone без
    // поддержки просто увидят «:)». Первый код — тот, что вставляет кнопка, остальные — варианты набора.
    public static final String[][] SMILES = {
            {":)", "🙂", ":-)"}, {":D", "😃", ":-D"}, {";)", "😉", ";-)"}, {":(", "🙁", ":-("},
            {":'(", "😢"}, {":P", "😛", ":p", ":Р", ":р"}, {":O", "😮", ":o", ":О", ":о"}, {":*", "😘"},
            {"<3", "❤\uFE0F"}, {"8-)", "😎"}, {":|", "😐"}, {">:(", "😠"},
            {"XD", "😆", "xD", "ХD"}, {"(y)", "👍", "(Y)"}, {"(n)", "👎", "(N)"}, {"(f)", "🌹", "(F)"}};

    private static boolean wordChar(char ch) {
        return Character.isLetterOrDigit(ch);
    }

    /** Найти смайлик в позиции i: индекс в SMILES*1000 + длина кода, иначе -1.
     *  «спасибо:)» — смайлик (код начинается со знака), а «f(n)» и «пункт 8)» — нет. */
    private static int smileAt(String s, int i) {
        boolean afterWord = i > 0 && wordChar(s.charAt(i - 1));
        int best = -1, bestLen = 0;
        for (int k = 0; k < SMILES.length; k++) {
            String[] row = SMILES[k];
            for (int v = 0; v < row.length; v++) {
                if (v == 1) continue;
                String code = row[v];
                char c0 = code.charAt(0);
                if (afterWord && (wordChar(c0) || c0 == '(')) continue;
                int e = i + code.length();
                if (code.length() > bestLen && s.startsWith(code, i) && (e >= s.length() || !wordChar(s.charAt(e)) || !wordChar(code.charAt(code.length() - 1)))) {
                    best = k;
                    bestLen = code.length();
                }
            }
        }
        return best < 0 ? -1 : best * 1000 + bestLen;
    }

    /** Коды → эмодзи (для уведомлений и списка чатов). */
    public static String toEmoji(String s) {
        if (s == null) return null;
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); ) {
            int m = smileAt(s, i);
            if (m >= 0) {
                out.append(SMILES[m / 1000][1]);
                i += m % 1000;
            } else out.append(s.charAt(i++));
        }
        return out.toString();
    }

    private static final android.util.LruCache<String, android.graphics.Bitmap> smileCache = new android.util.LruCache<>(48);

    /** Смайлик картинкой: эмодзи, рисованный в 16x16 точек и сведённый к палитре темы (в «современной» — как есть). */
    public static android.graphics.Bitmap smileBitmap(Context c, int k, int size) {
        boolean m = modern(c);
        String key = k + "/" + size + "/" + m;
        android.graphics.Bitmap cached = smileCache.get(key);
        if (cached != null) return cached;
        android.graphics.Bitmap out;
        if (m) {
            out = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setTextSize(size * 0.82f);
            p.setTextAlign(Paint.Align.CENTER);
            Paint.FontMetrics fm = p.getFontMetrics();
            new Canvas(out).drawText(SMILES[k][1], size / 2f, size / 2f - (fm.ascent + fm.descent) / 2f, p);
        } else {
            final int n = 16;
            android.graphics.Bitmap small = android.graphics.Bitmap.createBitmap(n, n, android.graphics.Bitmap.Config.ARGB_8888);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setTextSize(n * 0.9f);
            p.setTextAlign(Paint.Align.CENTER);
            Paint.FontMetrics fm = p.getFontMetrics();
            new Canvas(small).drawText(SMILES[k][1], n / 2f, n / 2f - (fm.ascent + fm.descent) / 2f, p);
            int[] px = new int[n * n];
            small.getPixels(px, 0, n, 0, 0, n, n);
            int[] cur = {BLACK, BLUE, RED, MAGENTA, GREEN, CYAN, YELLOW, WHITE, B_BLUE, B_RED, B_MAGENTA, B_GREEN, B_CYAN, B_YELLOW, B_WHITE};
            for (int i = 0; i < px.length; i++) {
                int a = px[i] >>> 24;
                if (a < 110) {
                    px[i] = 0;
                    continue;
                }
                // снять премультипликацию и найти ближайший цвет ZX, затем взять цвет той же роли в теме
                int r = Math.min(255, ((px[i] >> 16) & 255) * 255 / a), g = Math.min(255, ((px[i] >> 8) & 255) * 255 / a), b = Math.min(255, (px[i] & 255) * 255 / a);
                int bi = 0, bd = Integer.MAX_VALUE;
                for (int j = 0; j < ZX_PAL.length; j++) {
                    int dr = r - ((ZX_PAL[j] >> 16) & 255), dg = g - ((ZX_PAL[j] >> 8) & 255), db = b - (ZX_PAL[j] & 255);
                    int d = 3 * dr * dr + 4 * dg * dg + 2 * db * db;
                    if (d < bd) {
                        bd = d;
                        bi = j;
                    }
                }
                px[i] = cur[bi];
            }
            small.setPixels(px, 0, n, 0, 0, n, n);
            out = android.graphics.Bitmap.createScaledBitmap(small, size, size, false); // крупные «пиксели»
        }
        smileCache.put(key, out);
        return out;
    }

    /** Текст пузыря: коды смайликов заменены картинками высотой со строку. */
    public static CharSequence smileText(Context c, String s, float textPx) {
        if (s == null) return "";
        android.text.SpannableStringBuilder sb = null;
        int size = Math.max(8, Math.round(textPx * (modern(c) ? 1.25f : 1.5f)));
        for (int i = 0; i < s.length(); ) {
            int m = smileAt(s, i);
            if (m < 0) {
                i++;
                continue;
            }
            if (sb == null) sb = new android.text.SpannableStringBuilder(s);
            android.graphics.drawable.BitmapDrawable d = new android.graphics.drawable.BitmapDrawable(c.getResources(), smileBitmap(c, m / 1000, size));
            d.setFilterBitmap(false);
            d.setBounds(0, 0, size, size);
            sb.setSpan(new android.text.style.ImageSpan(d, android.text.style.DynamicDrawableSpan.ALIGN_BOTTOM), i, i + m % 1000,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            i += m % 1000;
        }
        double[] geo = Locator.find(s); // координаты — подчёркнуты: по нажатию откроется карта
        if (geo != null) {
            if (sb == null) sb = new android.text.SpannableStringBuilder(s);
            for (int i = (int) geo[2]; i < (int) geo[3]; i++) // не разрывать координаты переносом строки
                if (sb.charAt(i) == ' ') sb.replace(i, i + 1, "\u00A0");
            sb.setSpan(new android.text.style.UnderlineSpan(), (int) geo[2], (int) geo[3], android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return sb == null ? s : sb;
    }

    /** Смайлик в строке ввода: картинка поверх кода, сам текст (и его сжатие) не меняется. */
    public static final class SmileSpan extends android.text.style.ImageSpan {
        SmileSpan(android.graphics.drawable.Drawable d) {
            super(d, android.text.style.DynamicDrawableSpan.ALIGN_BOTTOM);
        }
    }

    /** Показать смайлики прямо при наборе: старые картинки снять, по кодам повесить новые. */
    public static void smileSpans(Context c, android.text.Editable e, float textPx) {
        for (SmileSpan sp : e.getSpans(0, e.length(), SmileSpan.class)) e.removeSpan(sp);
        String s = e.toString();
        int size = Math.max(8, Math.round(textPx * (modern(c) ? 1.25f : 1.5f)));
        for (int i = 0; i < s.length(); ) {
            int m = smileAt(s, i);
            if (m < 0) {
                i++;
                continue;
            }
            android.graphics.drawable.BitmapDrawable d = new android.graphics.drawable.BitmapDrawable(c.getResources(), smileBitmap(c, m / 1000, size));
            d.setFilterBitmap(false);
            d.setBounds(0, 0, size, size);
            e.setSpan(new SmileSpan(d), i, i + m % 1000, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            i += m % 1000;
        }
    }

    /** Прошивка, которая сама спрашивает про каждую SMS стороннего приложения (даже основного). */
    public static String askingFirmware() {
        String m = (android.os.Build.MANUFACTURER + " " + android.os.Build.BRAND).toLowerCase(java.util.Locale.ROOT);
        if (m.contains("xiaomi") || m.contains("redmi") || m.contains("poco")) return "xiaomi";
        if (m.contains("oppo") || m.contains("realme") || m.contains("oneplus")) return "oppo";
        if (m.contains("vivo") || m.contains("iqoo")) return "vivo";
        if (m.contains("meizu")) return "meizu";
        return null;
    }

    /** Открыть разрешения ZX-SMS: на Xiaomi — сразу экран «Другие разрешения» (там «Отправка SMS»). */
    public static void openSmsPermissions(Context c) {
        String pkg = c.getPackageName();
        android.content.Intent[] tries = {
                new android.content.Intent("miui.intent.action.APP_PERM_EDITOR")
                        .setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
                        .putExtra("extra_pkgname", pkg),
                new android.content.Intent("miui.intent.action.APP_PERM_EDITOR").putExtra("extra_pkgname", pkg),
                new android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.fromParts("package", pkg, null))};
        for (android.content.Intent i : tries) {
            try {
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(i);
                return;
            } catch (Exception ignored) {
            }
        }
    }

    /** Что нажать, чтобы прошивка перестала спрашивать про каждую SMS. */
    public static String smsAskHelp(String fw) {
        if ("xiaomi".equals(fw))
            return "Xiaomi / Redmi / POCO (MIUI, HyperOS) спрашивает про каждую SMS стороннего приложения — даже если оно основное. "
                    + "Это настройка самой прошивки, приложение её обойти не может.\n\n"
                    + "Нажмите НАСТРОЙКИ ниже → «Другие разрешения» (или «Разрешения») → «Отправка SMS» → «Разрешить». "
                    + "Если кнопка открыла не то: Настройки › Приложения › Все приложения › ZX-SMS › Разрешения приложений › Другие разрешения.";
        if ("oppo".equals(fw))
            return "OPPO / realme / OnePlus (ColorOS) спрашивает про каждую SMS стороннего приложения.\n\n"
                    + "Нажмите НАСТРОЙКИ ниже → Разрешения → SMS → «Разрешить»; если есть пункт «Отправка SMS» или «Платные SMS» — тоже «Разрешить».";
        if ("vivo".equals(fw))
            return "vivo / iQOO спрашивает про каждую SMS стороннего приложения.\n\n"
                    + "Нажмите НАСТРОЙКИ ниже → Разрешения → «Отправка SMS» → «Разрешить» (или i Manager › Диспетчер приложений › Разрешения).";
        return "Если система спрашивает про каждую SMS: НАСТРОЙКИ ниже → Разрешения → SMS / «Отправка SMS» → «Разрешить».";
    }

    public static void notifyUi(Context c) {
        android.content.Intent i = new android.content.Intent(ACTION_UPDATE);
        i.setPackage(c.getPackageName());
        c.sendBroadcast(i);
    }
}
