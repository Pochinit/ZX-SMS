package ru.pokrova.zxsms;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.View;

import java.util.Locale;

/**
 * 3D-компас к точке: диск лежит «на столе» в перспективе и поворачивается по сторонам света, над ним —
 * объёмная стрелка к цели и маячок на краю диска с расстоянием. Наклон телефона чуть меняет угол взгляда.
 *
 * Тема задаёт не только цвета (роли палитры Zx), но и вид: ZX — крупные пиксели без сглаживания,
 * ЖК — пиксели с «тенью» жидких кристаллов, PIPBOY — свечение люминофора и строки развёртки,
 * MODERN и TELEGRAM — гладкий диск с объёмной заливкой.
 */
public final class CompassView extends View {
    /** Направление телефона от истинного севера, градусы; NaN — компаса нет. */
    private float heading = Float.NaN;
    /** Наклон телефона (тангаж), градусы: даёт параллакс. */
    private float pitch;
    /** Азимут на цель от истинного севера и расстояние (м); distance < 0 — своей точки ещё нет. */
    private float bearing, distance = -1, myAccuracy = -1;
    private boolean lowAccuracy;
    private String title = "", status = "";

    private final int theme;
    private final Paint fill = new Paint(), line = new Paint(), text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private Bitmap low;
    private Canvas lowCanvas;

    public CompassView(Context c) {
        super(c);
        theme = Zx.theme(c);
        boolean aa = Zx.modern(c);
        fill.setAntiAlias(aa);
        line.setAntiAlias(aa);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.SQUARE);
        text.setTypeface(Zx.font(c));
        text.setTextAlign(Paint.Align.CENTER);
    }

    public void setHeading(float h, float pitchDeg) {
        heading = h;
        pitch = pitchDeg;
        postInvalidateOnAnimation();
    }

    public void setTarget(float bearingDeg, float meters, float accuracy) {
        bearing = bearingDeg;
        distance = meters;
        myAccuracy = accuracy;
        postInvalidateOnAnimation();
    }

    public void setLowAccuracy(boolean low) {
        lowAccuracy = low;
        postInvalidateOnAnimation();
    }

    public void setTitle(String t) {
        title = t == null ? "" : t;
        invalidate();
    }

    public void setStatus(String s) {
        status = s == null ? "" : s;
        invalidate();
    }

    /** Во сколько раз уменьшать картинку диска, чтобы вышли «крупные пиксели» темы. */
    private int pixel() {
        switch (theme) {
            case Zx.THEME_ZX:
                return 4;
            case Zx.THEME_LCD:
                return 3;
            case Zx.THEME_TERM:
                return 2;
            default:
                return 1;
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        canvas.drawColor(Zx.BLACK);
        int px = pixel();
        int lw = Math.max(1, w / px), lh = Math.max(1, (int) (h * 0.62f) / px);
        if (px > 1) {
            if (low == null || low.getWidth() != lw || low.getHeight() != lh) {
                low = Bitmap.createBitmap(lw, lh, Bitmap.Config.ARGB_8888);
                lowCanvas = new Canvas(low);
            }
            low.eraseColor(0);
            drawDial(lowCanvas, lw, lh, 1f / px);
            Paint bp = new Paint();
            bp.setFilterBitmap(false);
            if (theme == Zx.THEME_LCD) { // «призрак» жидких кристаллов: тень на 1 пиксель вправо-вниз
                bp.setAlpha(60);
                canvas.save();
                canvas.translate(px, px);
                canvas.scale(px, px);
                canvas.drawBitmap(low, 0, 0, bp);
                canvas.restore();
                bp.setAlpha(255);
            }
            if (theme == Zx.THEME_TERM) { // свечение люминофора
                Paint glow = new Paint();
                glow.setFilterBitmap(true);
                glow.setMaskFilter(new BlurMaskFilter(px * 6, BlurMaskFilter.Blur.NORMAL));
                glow.setAlpha(150);
                canvas.save();
                canvas.scale(px, px);
                canvas.drawBitmap(low, 0, 0, glow);
                canvas.restore();
            }
            canvas.save();
            canvas.scale(px, px);
            canvas.drawBitmap(low, 0, 0, bp);
            canvas.restore();
            if (theme == Zx.THEME_TERM) { // строки развёртки
                Paint sl = new Paint();
                sl.setColor(0x33000000);
                for (int y = 0; y < h; y += px * 2) canvas.drawRect(0, y, w, y + px, sl);
            }
        } else drawDial(canvas, w, (int) (h * 0.62f), 1f);
        drawInfo(canvas, w, h);
    }

    // ---------------- 3D ----------------
    private float cx, cy, R, cosT, sinT, F;
    private float[] P = new float[3]; // экранные x, y и масштаб последней проекции

    /** Точка диска: угол phi от севера по часовой (градусы), радиус r (доли R), высота z (доли R). */
    private void proj(float phiDeg, float r, float z) {
        float hd = Float.isNaN(heading) ? 0 : heading;
        double a = Math.toRadians(phiDeg - hd);
        float X = (float) (R * r * Math.sin(a)), Y = (float) (R * r * Math.cos(a)), Z = R * z;
        float yc = Y * cosT + Z * sinT, zc = Y * sinT - Z * cosT;
        float s = F / (F + zc);
        P[0] = cx + X * s;
        P[1] = cy - yc * s;
        P[2] = s;
    }

    private void ring(Path p, float r, float z) {
        p.reset();
        for (int i = 0; i <= 72; i++) {
            proj(i * 5, r, z);
            if (i == 0) p.moveTo(P[0], P[1]);
            else p.lineTo(P[0], P[1]);
        }
        p.close();
    }

    private void drawDial(Canvas c, int w, int h, float k) {
        float tilt = 58f - Math.max(-12f, Math.min(12f, pitch * 0.25f));
        cosT = (float) Math.cos(Math.toRadians(tilt));
        sinT = (float) Math.sin(Math.toRadians(tilt));
        R = Math.min(w * 0.40f, h * 0.62f);
        F = R * 3.2f;
        cx = w / 2f;
        cy = h * 0.55f;
        boolean smooth = Zx.modern(getContext());
        float sw = Math.max(1f, R * 0.018f);

        // тень и бок диска
        ring(path, 1.0f, -0.10f);
        fill.setShader(null);
        fill.setColor(Zx.mix(Zx.BLUE, Zx.BLACK, 0.55f));
        c.drawPath(path, fill);
        // верх диска
        ring(path, 1.0f, 0f);
        if (smooth) {
            proj(0, 0, 0);
            fill.setShader(new RadialGradient(P[0], P[1] - R * 0.2f, R * 1.1f,
                    Zx.mix(Zx.BLUE, Zx.B_WHITE, 0.18f), Zx.mix(Zx.BLUE, Zx.BLACK, 0.35f), Shader.TileMode.CLAMP));
        } else fill.setColor(Zx.BLUE);
        c.drawPath(path, fill);
        fill.setShader(null);
        line.setColor(Zx.B_WHITE);
        line.setStrokeWidth(sw);
        c.drawPath(path, line);
        ring(path, 0.62f, 0f);
        line.setColor(Zx.mix(Zx.BLUE, Zx.B_WHITE, 0.35f));
        c.drawPath(path, line);

        // деления
        for (int d = 0; d < 360; d += 5) {
            boolean big = d % 30 == 0;
            proj(d, 0.98f, 0);
            float x1 = P[0], y1 = P[1];
            proj(d, big ? 0.84f : 0.91f, 0);
            line.setColor(d % 90 == 0 ? Zx.B_YELLOW : Zx.B_WHITE);
            line.setStrokeWidth(big ? sw * 1.6f : sw);
            c.drawLine(x1, y1, P[0], P[1], line);
        }
        // стороны света
        String[] cardinal = {"С", "В", "Ю", "З"};
        text.setTypeface(Zx.font(getContext()));
        for (int i = 0; i < 4; i++) {
            proj(i * 90, 0.73f, 0);
            text.setTextSize(R * 0.15f * P[2]);
            text.setColor(i == 0 ? Zx.B_RED : Zx.B_WHITE);
            text.setAntiAlias(smooth);
            c.drawText(cardinal[i], P[0], P[1] + text.getTextSize() * 0.4f, text);
        }
        // север — красный треугольник на краю
        tri(c, 0, 1.0f, 0.86f, 0.06f, Zx.B_RED);

        if (distance >= 0) {
            arrow(c, bearing);
            beacon(c, bearing, k);
        } else { // своей точки ещё нет — стрелка «дышит» по кругу
            float spin = (System.currentTimeMillis() / 8) % 360;
            tri(c, spin, 0.97f, 0.80f, 0.05f, Zx.HINT);
            postInvalidateDelayed(60);
        }
        // куда смотрит телефон — метка сверху
        if (!Float.isNaN(heading)) {
            proj(heading, 1.06f, 0);
            float x = P[0], y = P[1];
            path.reset();
            path.moveTo(x, y + R * 0.02f);
            path.lineTo(x - R * 0.06f, y - R * 0.08f);
            path.lineTo(x + R * 0.06f, y - R * 0.08f);
            path.close();
            fill.setColor(Zx.B_CYAN);
            c.drawPath(path, fill);
        }
    }

    /** Треугольник на диске у края: вершина на r1, основание на r2, полуширина — в градусах. */
    private void tri(Canvas c, float phi, float r1, float r2, float halfW, int color) {
        proj(phi, r1, 0.001f);
        path.reset();
        path.moveTo(P[0], P[1]);
        float dw = (float) Math.toDegrees(halfW / r2);
        proj(phi - dw, r2, 0.001f);
        path.lineTo(P[0], P[1]);
        proj(phi + dw, r2, 0.001f);
        path.lineTo(P[0], P[1]);
        path.close();
        fill.setColor(color);
        c.drawPath(path, fill);
    }

    /** Объёмная стрелка к цели: плоская фигура, поднятая над диском на толщину, с освещёнными боками. */
    private void arrow(Canvas c, float phi) {
        // контур стрелки в «полярных» координатах диска: (угол относительно направления на цель, радиус)
        float[][] shape = {{0, 0.80f}, {16, 0.50f}, {7, 0.52f}, {170, 0.36f}, {190, 0.36f}, {-7, 0.52f}, {-16, 0.50f}};
        int n = shape.length;
        float zTop = 0.07f;
        float[][] top = new float[n][2], bot = new float[n][2];
        float[] depth = new float[n];
        for (int i = 0; i < n; i++) {
            proj(phi + shape[i][0], shape[i][1], 0.005f);
            bot[i][0] = P[0];
            bot[i][1] = P[1];
            proj(phi + shape[i][0], shape[i][1], zTop);
            top[i][0] = P[0];
            top[i][1] = P[1];
            depth[i] = P[2];
        }
        // тень на диске
        path.reset();
        for (int i = 0; i < n; i++) {
            proj(phi + shape[i][0] + 3, shape[i][1], 0.002f);
            if (i == 0) path.moveTo(P[0], P[1] + R * 0.02f);
            else path.lineTo(P[0], P[1] + R * 0.02f);
        }
        path.close();
        fill.setColor(Zx.mix(Zx.BLUE, Zx.BLACK, 0.6f));
        c.drawPath(path, fill);
        // бока: сначала дальние (меньший масштаб)
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) order[i] = i;
        java.util.Arrays.sort(order, (a, b) -> Float.compare(depth[a] + depth[(a + 1) % n], depth[b] + depth[(b + 1) % n]));
        for (int oi = 0; oi < n; oi++) {
            int i = order[oi], j = (i + 1) % n;
            path.reset();
            path.moveTo(bot[i][0], bot[i][1]);
            path.lineTo(bot[j][0], bot[j][1]);
            path.lineTo(top[j][0], top[j][1]);
            path.lineTo(top[i][0], top[i][1]);
            path.close();
            // освещение: бока, смотрящие на зрителя (вниз по экрану), — светлее
            float nx = top[j][1] - top[i][1];
            fill.setColor(nx > 0 ? Zx.RED : Zx.mix(Zx.RED, Zx.BLACK, 0.45f));
            c.drawPath(path, fill);
        }
        path.reset();
        for (int i = 0; i < n; i++) {
            if (i == 0) path.moveTo(top[i][0], top[i][1]);
            else path.lineTo(top[i][0], top[i][1]);
        }
        path.close();
        fill.setColor(Zx.B_YELLOW);
        c.drawPath(path, fill);
        line.setColor(Zx.mix(Zx.B_YELLOW, Zx.BLACK, 0.5f));
        line.setStrokeWidth(Math.max(1f, R * 0.01f));
        c.drawPath(path, line);
    }

    /** Маячок цели на краю диска: столбик и флажок. */
    private void beacon(Canvas c, float phi, float k) {
        proj(phi, 1.0f, 0);
        float x0 = P[0], y0 = P[1];
        proj(phi, 1.0f, 0.42f);
        float x1 = P[0], y1 = P[1], s = P[2];
        line.setColor(Zx.B_CYAN);
        line.setStrokeWidth(Math.max(1f, R * 0.025f * s));
        c.drawLine(x0, y0, x1, y1, line);
        float fw = R * 0.16f * s, fh = R * 0.10f * s;
        fill.setColor(Zx.B_CYAN);
        path.reset();
        path.moveTo(x1, y1);
        path.lineTo(x1 + fw, y1 + fh * 0.5f);
        path.lineTo(x1, y1 + fh);
        path.close();
        c.drawPath(path, fill);
        // «пульс» вокруг основания
        float t = (System.currentTimeMillis() % 1500) / 1500f;
        line.setStrokeWidth(Math.max(1f, R * 0.012f));
        line.setColor(Zx.mix(Zx.B_CYAN, Zx.BLUE, t));
        float rr = R * (0.04f + 0.10f * t) * s;
        c.drawOval(x0 - rr, y0 - rr * 0.45f, x0 + rr, y0 + rr * 0.45f, line);
        postInvalidateDelayed(50);
    }

    // ---------------- подписи ----------------
    private void drawInfo(Canvas c, int w, int h) {
        Context ctx = getContext();
        boolean m = Zx.modern(ctx);
        float base = Math.min(w, h) / (m ? 16f : 22f);
        text.setAntiAlias(true);
        text.setTypeface(Zx.font(ctx));
        text.setTextSize(base * 0.75f);
        text.setColor(Zx.CYAN);
        fit(c, title, w / 2f, base * 1.3f, w);

        float y = h * 0.66f;
        if (distance >= 0) {
            text.setTextSize(base * 2.0f);
            text.setColor(Zx.B_WHITE);
            fit(c, dist(distance), w / 2f, y + base * 1.6f, w);
            text.setTextSize(base * 0.8f);
            text.setColor(Zx.B_YELLOW);
            fit(c, Locator.direction(bearing) + "  " + Math.round((bearing + 360) % 360) + "°", w / 2f, y + base * 3.0f, w);
            text.setColor(Zx.B_GREEN);
            fit(c, turnHint(), w / 2f, y + base * 4.3f, w);
        } else {
            text.setTextSize(base * 0.9f);
            text.setColor(Zx.B_WHITE);
            fit(c, "ИЩУ СПУТНИКИ...", w / 2f, y + base * 1.6f, w);
        }
        text.setTextSize(base * 0.6f);
        text.setColor(lowAccuracy ? Zx.B_RED : Zx.HINT);
        String s2 = lowAccuracy ? "КОМПАС СБИТ: ПОКРУТИТЕ ТЕЛЕФОН ВОСЬМЁРКОЙ" : Float.isNaN(heading) ? "НЕТ ДАТЧИКА КОМПАСА: СЕВЕР ВВЕРХУ" : status;
        fit(c, s2, w / 2f, y + base * 5.6f, w);
        if (myAccuracy > 0) {
            text.setColor(Zx.HINT);
            fit(c, "ТОЧНОСТЬ GPS ±" + Math.round(myAccuracy) + " М", w / 2f, y + base * 6.6f, w);
        }
    }

    /** Подпись по центру; длинная — мельче, чтобы не вылезала за края. */
    private void fit(Canvas c, String s, float x, float y, int w) {
        float size = text.getTextSize(), max = w * 0.94f, mw = text.measureText(s);
        if (mw > max) text.setTextSize(size * max / mw);
        c.drawText(s, x, y, text);
        text.setTextSize(size);
    }

    private String turnHint() {
        if (Float.isNaN(heading)) return "ДЕРЖИТЕ ТЕЛЕФОН ГОРИЗОНТАЛЬНО";
        if (distance >= 0 && distance < Math.max(15, myAccuracy)) return "ВЫ НА МЕСТЕ";
        float d = ((bearing - heading) % 360 + 540) % 360 - 180;
        if (Math.abs(d) < 12) return "ИДИТЕ ПРЯМО";
        return (d > 0 ? "ПОВЕРНИТЕ НАПРАВО " : "ПОВЕРНИТЕ НАЛЕВО ") + Math.round(Math.abs(d)) + "°";
    }

    static String dist(float m) {
        if (m < 1000) return Math.round(m) + " М";
        if (m < 100_000) return String.format(Locale.US, "%.1f КМ", m / 1000f).replace('.', ',');
        return Math.round(m / 1000f) + " КМ";
    }
}
