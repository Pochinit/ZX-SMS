package ru.pokrova.zxsms;

import android.app.RemoteInput;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

/** Кнопки в уведомлении: «ПРОЧИТАНО» и «ОТВЕТИТЬ» (ответ уходит ZX-сообщением). */
public class NotifReceiver extends BroadcastReceiver {
    public static final String ACTION_READ = "ru.pokrova.zxsms.READ", ACTION_REPLY = "ru.pokrova.zxsms.REPLY";
    public static final String KEY_TEXT = "reply";

    @Override
    public void onReceive(Context ctx, Intent i) {
        final Context c = ctx.getApplicationContext();
        final String k = i.getStringExtra("k");
        if (k == null) return;
        final PendingResult pr = goAsync();
        new Thread(() -> {
            try {
                Db db = Db.get(c);
                if (ACTION_READ.equals(i.getAction())) {
                    db.clearUnread(k);
                    SmsStore.markRead(c, k);
                    Notifier.cancel(c, k);
                } else if (ACTION_REPLY.equals(i.getAction())) {
                    Bundle r = RemoteInput.getResultsFromIntent(i);
                    CharSequence t = r == null ? null : r.getCharSequence(KEY_TEXT);
                    Db.Chat ch = db.chat(k);
                    if (t != null && t.toString().trim().length() > 0 && ch != null) {
                        String text = t.toString().trim();
                        Sender.sendBest(c, k, ch.phone, text, null);
                        db.clearUnread(k);
                        SmsStore.markRead(c, k);
                        Notifier.replied(c, k, ch.title(), text);
                    }
                }
                Zx.notifyUi(c);
            } finally {
                pr.finish();
            }
        }).start();
    }
}
