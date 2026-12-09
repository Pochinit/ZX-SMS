package ru.pokrova.zxsms;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Обязательная часть основного SMS-приложения. MMS ZX-SMS не разбирает —
 * честно сообщает пользователю, чтобы MMS не потерялось незаметно.
 */
public class MmsReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        Notifier.mms(c.getApplicationContext());
    }
}
