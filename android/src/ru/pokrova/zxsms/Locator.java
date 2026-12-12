package ru.pokrova.zxsms;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * «Где я»: координаты со спутников GPS — работает без интернета и без сотовой сети.
 * Ловим самую точную позицию: хорошую (±30 м) берём сразу, иначе через 25 с — лучшую из пойманных.
 * Координаты уходят обычным текстом («Я здесь: 44.61623, 33.52528 (±12 м)»), поэтому их понимает
 * любая версия ZX-SMS и любой телефон; у получателя они открываются на карте.
 */
public final class Locator {
    private Locator() {}

    public interface Callback {
        void onLocation(Location l);
    }

    private static final long WAIT_MS = 25_000, GOOD_ACCURACY_M = 30, FRESH_MS = 2 * 60_000;

    /** Координаты в тексте: широта, долгота с 4–7 знаками после точки. */
    private static final Pattern GEO = Pattern.compile("(?<![\\d.])(-?\\d{1,2}\\.\\d{4,7})\\s*,\\s*(-?\\d{1,3}\\.\\d{4,7})(?![\\d.])");

    /** Найти координаты в тексте: {широта, долгота, начало, конец} или null. */
    public static double[] find(String text) {
        if (text == null) return null;
        Matcher m = GEO.matcher(text);
        while (m.find()) {
            double lat = Double.parseDouble(m.group(1)), lon = Double.parseDouble(m.group(2));
            if (Math.abs(lat) <= 90 && Math.abs(lon) <= 180) return new double[]{lat, lon, m.start(), m.end()};
        }
        return null;
    }

    /**
     * Текст для отправки: «Я здесь: 44.61623, 33.52528» ≈ 235 бит — четверть SMS.
     * 5 знаков после точки ≈ 1 м: точнее GPS телефона всё равно не даёт. Точность приписываем, только если она
     * хуже 50 м (тогда это важно): знак «±» модели незнаком и стоит 46 бит, поэтому пишем «примерно».
     */
    public static String format(Location l) {
        String s = String.format(Locale.US, "Я здесь: %.5f, %.5f", l.getLatitude(), l.getLongitude());
        if (l.hasAccuracy() && l.getAccuracy() > 50) s += " (примерно " + Math.round(l.getAccuracy()) + " м)";
        return s;
    }

    private static final String[] DIRS = {"СЕВЕР", "СЕВЕРО-ВОСТОК", "ВОСТОК", "ЮГО-ВОСТОК", "ЮГ", "ЮГО-ЗАПАД", "ЗАПАД", "СЕВЕРО-ЗАПАД"};

    /** Сторона света по азимуту: «СЕВЕРО-ВОСТОК». */
    public static String direction(float bearing) {
        float az = (bearing + 360f) % 360f;
        return DIRS[Math.round(az / 45f) % 8];
    }

    /** «2,4 км на северо-восток (азимут 47°)» — по расстоянию в метрах и начальному азимуту. */
    public static String describe(float meters, float bearing, float myAccuracy) {
        String d = meters < 1000 ? Math.round(meters) + " М" : String.format(Locale.US, "%.1f КМ", meters / 1000f).replace('.', ',');
        float az = (bearing + 360f) % 360f;
        String dir = DIRS[Math.round(az / 45f) % 8];
        String s = "РАССТОЯНИЕ: " + d + "\nНАПРАВЛЕНИЕ: " + dir + "\nАЗИМУТ: " + Math.round(az) + "° (от севера по часовой)";
        if (myAccuracy > 0) s += "\n\nМОЯ ТОЧНОСТЬ: ±" + Math.round(myAccuracy) + " М";
        s += "\n\nПо прямой. Север найдёте по компасу телефона или по солнцу.";
        return s;
    }

    /** Открыть точку в картах: подойдут и офлайн-карты (OsmAnd, Organic Maps, 2ГИС, Яндекс с загруженным городом). */
    public static void openMap(Activity a, double lat, double lon) {
        String ll = String.format(Locale.US, "%.6f,%.6f", lat, lon);
        try {
            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("geo:" + ll + "?q=" + ll + "(ZX-SMS)")));
        } catch (Exception e) {
            new ZxDialog(a).setTitle("НЕТ ПРИЛОЖЕНИЯ КАРТ")
                    .setMessage("Координаты: " + ll + "\n\nУстановите карты, которые работают без интернета, например OsmAnd или Organic Maps.")
                    .setPositiveButton("OK", null).show();
        }
    }

    /** Поймать позицию. Разрешение на геопозицию должно быть уже выдано. */
    @SuppressLint("MissingPermission")
    @SuppressWarnings("deprecation")
    public static void get(final Activity a, final Callback cb) {
        final LocationManager lm = (LocationManager) a.getSystemService(Context.LOCATION_SERVICE);
        if (lm == null) {
            Toast.makeText(a, "На этом телефоне нет геопозиции", Toast.LENGTH_LONG).show();
            return;
        }
        boolean gps = lm.isProviderEnabled(LocationManager.GPS_PROVIDER);
        boolean net = lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
        if (!gps && !net) {
            new ZxDialog(a).setTitle("ГЕОПОЗИЦИЯ ВЫКЛЮЧЕНА")
                    .setMessage("Включите «Местоположение» в настройках. GPS работает и без интернета — нужно только видеть небо.")
                    .setPositiveButton("НАСТРОЙКИ", (d, w) -> {
                        try {
                            a.startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));
                        } catch (Exception ignored) {
                        }
                    })
                    .setNegativeButton("ОТМЕНА", null).show();
            return;
        }

        final Location[] best = {null};
        // свежая позиция, которую телефон уже знает, — сразу как запасной вариант
        for (String p : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
            try {
                Location l = lm.getLastKnownLocation(p);
                if (l != null && System.currentTimeMillis() - l.getTime() < FRESH_MS && better(l, best[0])) best[0] = l;
            } catch (Exception ignored) {
            }
        }

        final Fix fix = new Fix(a, lm, best[0], cb);
        try {
            if (gps) lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0, fix, Looper.getMainLooper());
            if (net) lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 1000, 0, fix, Looper.getMainLooper());
        } catch (Exception e) {
            Toast.makeText(a, "Геопозиция недоступна: " + e.getMessage(), Toast.LENGTH_LONG).show();
            return;
        }
        fix.dialog = new ZxDialog(a).setTitle("ИЩУ СПУТНИКИ...")
                .setMessage("Без интернета GPS ловит дольше — до полуминуты. Лучше выйти на открытое место.")
                .setNegativeButton("ОТМЕНА", (d, w) -> fix.cancel())
                .setCancelable(false).show();
        fix.h.postDelayed(fix::finish, WAIT_MS); // время вышло — отдаём лучшее, что поймали
    }

    /** Ожидание позиции: копит лучшую, заканчивается по хорошей точности, таймауту или отмене. */
    private static final class Fix implements LocationListener {
        final Handler h = new Handler(Looper.getMainLooper());
        final Activity a;
        final LocationManager lm;
        final Callback cb;
        Location best;
        AlertDialog dialog;
        boolean done;

        Fix(Activity a, LocationManager lm, Location start, Callback cb) {
            this.a = a;
            this.lm = lm;
            this.best = start;
            this.cb = cb;
        }

        @Override
        public void onLocationChanged(Location l) {
            if (better(l, best)) best = l;
            if (l.hasAccuracy() && l.getAccuracy() <= GOOD_ACCURACY_M) finish();
        }

        @Override
        public void onStatusChanged(String provider, int status, Bundle extras) {
        }

        @Override
        public void onProviderEnabled(String provider) {
        }

        @Override
        public void onProviderDisabled(String provider) {
        }

        private void stop() {
            done = true;
            lm.removeUpdates(this);
            h.removeCallbacksAndMessages(null);
            if (dialog != null && dialog.isShowing()) dialog.dismiss();
        }

        void cancel() {
            if (!done) stop();
        }

        void finish() {
            if (done) return;
            stop();
            if (best != null) cb.onLocation(best);
            else Toast.makeText(a, "Спутники не поймались. Выйдите на открытое место и попробуйте снова", Toast.LENGTH_LONG).show();
        }
    }

    private static boolean better(Location l, Location than) {
        if (than == null) return true;
        if (!l.hasAccuracy()) return false;
        return !than.hasAccuracy() || l.getAccuracy() < than.getAccuracy();
    }
}
