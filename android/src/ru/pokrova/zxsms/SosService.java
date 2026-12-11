package ru.pokrova.zxsms;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * SOS-маяк: сразу и потом каждые N минут — обычная SMS «SOS! Я здесь: широта, долгота».
 * Обычная, а не ZX: её прочтёт любой телефон, у спасателя или родственника может не быть ZX-SMS.
 * Работает без интернета, с выключенным экраном (служба на переднем плане + частичная блокировка сна),
 * сам выключается через 12 часов. Остановить — из уведомления или «ГДЕ Я» в чате.
 */
public class SosService extends Service implements LocationListener {
    private static final String CH = "sos", ACTION_STOP = "ru.pokrova.zxsms.SOS_STOP";
    private static final int NOTIF = 0x505;
    private static final long MAX_MS = 12 * 3600_000L;

    private final Handler h = new Handler(Looper.getMainLooper());
    private LocationManager lm;
    private PowerManager.WakeLock lock;
    private Location best;
    private String k, phone;
    private long every, started;
    private int sent;

    public static void start(Context c, String k, String phone, int minutes) {
        Intent i = new Intent(c, SosService.class).putExtra("k", k).putExtra("phone", phone).putExtra("min", minutes);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
        else c.startService(i);
    }

    public static void stop(Context c) {
        c.stopService(new Intent(c, SosService.class));
    }

    /** Маяк включён для этого чата? */
    public static boolean activeFor(Context c, String k) {
        return k.equals(Zx.prefs(c).getString("sosK", null));
    }

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    @SuppressLint({"MissingPermission", "WakelockTimeout"})
    @Override
    public int onStartCommand(Intent i, int flags, int id) {
        if (i != null && ACTION_STOP.equals(i.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (i == null || i.getStringExtra("phone") == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        k = i.getStringExtra("k");
        phone = i.getStringExtra("phone");
        every = i.getIntExtra("min", 15) * 60_000L;
        started = System.currentTimeMillis();
        sent = 0;
        Zx.prefs(this).edit().putString("sosK", k).apply();
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF, notif("Ищу спутники..."), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
        else startForeground(NOTIF, notif("Ищу спутники..."));
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm != null && lock == null) {
            lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "zxsms:sos");
            lock.acquire(MAX_MS + 60_000L);
        }
        lm = (LocationManager) getSystemService(LOCATION_SERVICE);
        try {
            for (String p : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
                Location l = lm.getLastKnownLocation(p);
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
                if (lm.isProviderEnabled(p)) lm.requestLocationUpdates(p, 5000, 0, this, Looper.getMainLooper());
            }
        } catch (Exception e) {
            Sender.log(this, "SOS: геопозиция недоступна: " + e.getMessage());
        }
        h.removeCallbacksAndMessages(null);
        h.postDelayed(this::beat, 30_000); // первая — через полминуты: успеть поймать спутники
        return START_REDELIVER_INTENT;
    }

    /** Отправить координаты и запланировать следующую. */
    private void beat() {
        if (System.currentTimeMillis() - started > MAX_MS) {
            stopSelf();
            return;
        }
        String t;
        if (best == null) t = "SOS! Нет спутников, координаты неизвестны. Попробую снова через " + every / 60_000 + " мин";
        else {
            t = "SOS! " + Locator.format(best);
            long age = (System.currentTimeMillis() - best.getTime()) / 60_000;
            if (age >= 2) t += ", " + age + " мин назад";
        }
        Sender.sendPlain(this, k, phone, t);
        sent++;
        String next = new SimpleDateFormat("HH:mm", Locale.US).format(new Date(System.currentTimeMillis() + every));
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(NOTIF, notif("Отправлено: " + sent + " • следующая в " + next));
        h.postDelayed(this::beat, every);
    }

    @Override
    public void onLocationChanged(Location l) {
        // свежая точка важнее чуть более точной старой
        if (best == null || l.getTime() - best.getTime() > 60_000 || (l.hasAccuracy() && (!best.hasAccuracy() || l.getAccuracy() <= best.getAccuracy())))
            best = l;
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

    @Override
    public void onDestroy() {
        h.removeCallbacksAndMessages(null);
        try {
            if (lm != null) lm.removeUpdates(this);
        } catch (Exception ignored) {
        }
        if (lock != null && lock.isHeld()) lock.release();
        Zx.prefs(this).edit().remove("sosK").apply();
        Zx.notifyUi(this);
        super.onDestroy();
    }

    private Notification notif(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm != null && nm.getNotificationChannel(CH) == null)
            nm.createNotificationChannel(new NotificationChannel(CH, "SOS-маяк", NotificationManager.IMPORTANCE_LOW));
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, SosService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CH) : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.ic_dialog_alert).setContentTitle("SOS-МАЯК ВКЛЮЧЁН").setContentText(text)
                .setOngoing(true).addAction(new Notification.Action.Builder(null, "СТОП", stop).build());
        Intent open = new Intent(this, ChatActivity.class).putExtra("k", k).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        b.setContentIntent(PendingIntent.getActivity(this, 2, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        return b.build();
    }
}
