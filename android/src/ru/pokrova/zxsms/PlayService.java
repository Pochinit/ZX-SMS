package ru.pokrova.zxsms;

import android.app.Notification;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.util.Locale;

/** Проигрывает голосовое прямо из уведомления (кнопка «▶ СЛУШАТЬ»), не открывая приложение. */
public class PlayService extends Service {
    private final Handler h = new Handler(Looper.getMainLooper());

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        long id = intent == null ? -1 : intent.getLongExtra("id", -1);
        Db.Msg m = id < 0 ? null : Db.get(this).msg(id);
        ZxVoice.Voice v = m == null ? null : Zx.voice(this, m);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, Notifier.CH_PLAY) : new Notification.Builder(this);
        Notifier.nm(this);
        b.setSmallIcon(android.R.drawable.ic_media_play).setContentTitle("ZX-SMS")
                .setContentText(v == null ? "Голосовое не найдено" : String.format(Locale.US, "▶ Голосовое %.1f с", v.seconds()))
                .setColor(Zx.BLUE);
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(91, b.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            else startForeground(91, b.build());
        } catch (Exception e) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (v == null || !Codec2.OK) {
            h.postDelayed(this::finish, 1500);
            return START_NOT_STICKY;
        }
        new Thread(() -> VoiceIO.play(v)).start();
        h.postDelayed(this::finish, (long) (v.seconds() * 1000) + 800);
        return START_NOT_STICKY;
    }

    @SuppressWarnings("deprecation")
    private void finish() {
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE);
        else stopForeground(true);
        stopSelf();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
