package ru.pokrova.zxsms;

import android.app.Service;
import android.content.Intent;
import android.net.Uri;
import android.os.IBinder;

/**
 * Обязательная часть основного SMS-приложения: «Ответить сообщением» на экране входящего звонка.
 * Такие ответы уходят обычной SMS (у звонящего может не быть ZX-SMS).
 */
public class RespondService extends Service {
    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            if (intent != null && intent.getData() != null) {
                Uri u = intent.getData();
                String phone = u.getSchemeSpecificPart();
                String text = intent.getStringExtra(Intent.EXTRA_TEXT);
                if (phone != null && text != null && !text.trim().isEmpty()) {
                    String k = Zx.keyOf(phone);
                    Db.get(this).ensureChat(k, phone, null);
                    Sender.sendPlain(this, k, phone, text.trim());
                }
            }
        } catch (Exception ignored) {
        }
        stopSelf(startId);
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
