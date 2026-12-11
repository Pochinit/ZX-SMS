package ru.pokrova.zxsms;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** После перезагрузки телефона — снова завести будильник отложенных сообщений (будильники при перезагрузке теряются). */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        if (Intent.ACTION_BOOT_COMPLETED.equals(i.getAction())) Sender.kick(c.getApplicationContext());
    }
}
