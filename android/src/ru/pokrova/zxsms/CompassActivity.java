package ru.pokrova.zxsms;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.hardware.GeomagneticField;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Looper;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Компас к точке из сообщения («Я здесь: …», «SOS! …»): расстояние и направление по GPS и датчику
 * компаса, без интернета. Работает, пока экран открыт; экран не гаснет.
 */
public class CompassActivity extends Activity implements SensorEventListener, LocationListener {
    private CompassView view;
    private double lat, lon;
    private SensorManager sm;
    private LocationManager lm;
    private final float[] rot = new float[9], ori = new float[3], grav = new float[3], mag = new float[3];
    private boolean haveGrav, haveMag, haveRotation;
    private float hx = Float.NaN, hy, declination;
    private Location me;

    /** Открыть компас к точке; label — подпись сверху (имя, «SOS», время). */
    public static void open(Context c, double lat, double lon, String label) {
        c.startActivity(new Intent(c, CompassActivity.class).putExtra("lat", lat).putExtra("lon", lon).putExtra("label", label));
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Zx.window(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        lat = getIntent().getDoubleExtra("lat", 0);
        lon = getIntent().getDoubleExtra("lon", 0);
        String label = getIntent().getStringExtra("label");

        LinearLayout root = Zx.paper(this, Zx.BLUE);
        TextView back = Zx.button(this, "<", Zx.YELLOW, Zx.BLACK);
        back.setOnClickListener(v -> finish());
        root.addView(Zx.header(this, back, "КОМПАС", String.format(java.util.Locale.US, "%.5f, %.5f", lat, lon)));

        view = new CompassView(this);
        view.setTitle(label == null ? "К ТОЧКЕ" : label);
        LinearLayout.LayoutParams vl = Zx.lp(-1, 0, 1);
        vl.topMargin = Zx.dp(this, 6);
        root.addView(view, vl);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        TextView map = Zx.button(this, "НА КАРТЕ", Zx.CYAN, Zx.BLACK);
        map.setOnClickListener(v -> Locator.openMap(this, lat, lon));
        TextView copy = Zx.button(this, "КООРДИНАТЫ", Zx.WHITE, Zx.BLACK);
        copy.setOnClickListener(v -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("geo", String.format(java.util.Locale.US, "%.5f, %.5f", lat, lon)));
            android.widget.Toast.makeText(this, "Координаты скопированы", android.widget.Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams bl = Zx.lp(0, -2, 1);
        bl.rightMargin = Zx.dp(this, 6);
        row.addView(map, bl);
        row.addView(copy, Zx.lp(0, -2, 1));
        LinearLayout.LayoutParams rl = Zx.lp(-1, -2, 0);
        rl.topMargin = Zx.dp(this, 6);
        root.addView(row, rl);
        setContentView(root);

        sm = (SensorManager) getSystemService(SENSOR_SERVICE);
        lm = (LocationManager) getSystemService(LOCATION_SERVICE);
    }

    @SuppressLint("MissingPermission")
    @Override
    protected void onResume() {
        super.onResume();
        if (sm != null) {
            Sensor rv = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
            haveRotation = rv != null;
            if (rv != null) sm.registerListener(this, rv, SensorManager.SENSOR_DELAY_GAME);
            Sensor a = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER), m = sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD);
            if (m != null) sm.registerListener(this, m, SensorManager.SENSOR_DELAY_GAME); // и для точности, и как запасной путь
            if (rv == null && a != null) sm.registerListener(this, a, SensorManager.SENSOR_DELAY_GAME);
            if (rv == null && (a == null || m == null)) view.setHeading(Float.NaN, 0);
        }
        try {
            for (String p : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
                Location l = lm.getLastKnownLocation(p);
                if (l != null && (me == null || l.getTime() > me.getTime())) me = l;
                if (lm.isProviderEnabled(p)) lm.requestLocationUpdates(p, 1000, 0, this, Looper.getMainLooper());
            }
        } catch (Exception e) {
            view.setStatus("НЕТ ДОСТУПА К ГЕОПОЗИЦИИ");
        }
        if (me != null) onLocationChanged(me);
        else view.setStatus("ВКЛЮЧИТЕ GPS И ВЫЙДИТЕ ПОД НЕБО");
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (sm != null) sm.unregisterListener(this);
        try {
            lm.removeUpdates(this);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onSensorChanged(SensorEvent e) {
        int t = e.sensor.getType();
        if (t == Sensor.TYPE_ROTATION_VECTOR) {
            SensorManager.getRotationMatrixFromVector(rot, e.values);
        } else {
            if (t == Sensor.TYPE_ACCELEROMETER) {
                System.arraycopy(e.values, 0, grav, 0, 3);
                haveGrav = true;
            } else if (t == Sensor.TYPE_MAGNETIC_FIELD) {
                System.arraycopy(e.values, 0, mag, 0, 3);
                haveMag = true;
            }
            if (haveRotation || !haveGrav || !haveMag || !SensorManager.getRotationMatrix(rot, null, grav, mag)) return;
        }
        SensorManager.getOrientation(rot, ori);
        double az = ori[0] + Math.toRadians(declination); // магнитный север → истинный
        // сглаживание по единичному вектору: без скачка 359° → 0°
        float cx = (float) Math.cos(az), cy = (float) Math.sin(az);
        if (Float.isNaN(hx)) {
            hx = cx;
            hy = cy;
        } else {
            hx = hx * 0.85f + cx * 0.15f;
            hy = hy * 0.85f + cy * 0.15f;
        }
        float hd = (float) ((Math.toDegrees(Math.atan2(hy, hx)) + 360) % 360);
        view.setHeading(hd, (float) Math.toDegrees(ori[1]));
    }

    @Override
    public void onAccuracyChanged(Sensor s, int accuracy) {
        if (s.getType() == Sensor.TYPE_MAGNETIC_FIELD) view.setLowAccuracy(accuracy <= SensorManager.SENSOR_STATUS_ACCURACY_LOW);
    }

    @Override
    public void onLocationChanged(Location l) {
        if (me != null && l.getTime() < me.getTime() - 30_000) return;
        me = l;
        declination = new GeomagneticField((float) l.getLatitude(), (float) l.getLongitude(), (float) l.getAltitude(), System.currentTimeMillis()).getDeclination();
        float[] r = new float[2];
        Location.distanceBetween(l.getLatitude(), l.getLongitude(), lat, lon, r);
        view.setTarget((r[1] + 360) % 360, r[0], l.hasAccuracy() ? l.getAccuracy() : -1);
        long age = (System.currentTimeMillis() - l.getTime()) / 1000;
        view.setStatus(age > 120 ? "МОЯ ТОЧКА — " + age / 60 + " МИН НАЗАД, ЖДУ СВЕЖУЮ" : "ПО ПРЯМОЙ • ДЕРЖИТЕ ТЕЛЕФОН ГОРИЗОНТАЛЬНО");
    }

    @Override
    public void onStatusChanged(String p, int s, Bundle b) {
    }

    @Override
    public void onProviderEnabled(String p) {
    }

    @Override
    public void onProviderDisabled(String p) {
    }
}
