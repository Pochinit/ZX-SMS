package ru.pokrova.zxsms;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Отчёты об отправке и доставке каждой части; будильник отложенной отправки. */
public class StatusReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        long row = i.getLongExtra("row", -1);
        long id = i.getLongExtra("id", -1);
        if (Sender.ACTION_SENT.equals(i.getAction())) {
            if (row >= 0) Sender.onSent(c.getApplicationContext(), row, getResultCode(), getResultCode() == Activity.RESULT_OK);
        } else if (Sender.ACTION_WAKE.equals(i.getAction())) {
            Sender.kick(c.getApplicationContext()); // пора отправить отложенное (или снова проверить сеть)
        } else if (Sender.ACTION_DELIV.equals(i.getAction())) {
            if (id >= 0) Db.get(c).partDelivered(id);
            Zx.notifyUi(c);
        }
    }
}
