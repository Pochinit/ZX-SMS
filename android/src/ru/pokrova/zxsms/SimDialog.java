package ru.pokrova.zxsms;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.pm.PackageManager;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** Выбор SIM для отправки ZX-SMS (на двухсимочных телефонах с «спрашивать каждый раз»). */
public final class SimDialog {
    private SimDialog() {}

    public static void show(final Activity a, final Runnable after) {
        if (a.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            a.requestPermissions(new String[]{Manifest.permission.READ_PHONE_STATE}, 8);
            return;
        }
        List<SubscriptionInfo> subs = null;
        try {
            SubscriptionManager sm = (SubscriptionManager) a.getSystemService(Activity.TELEPHONY_SUBSCRIPTION_SERVICE);
            if (sm != null) subs = sm.getActiveSubscriptionInfoList();
        } catch (SecurityException e) {
            subs = null;
        }
        final List<Integer> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        ids.add(-1);
        names.add("КАК В НАСТРОЙКАХ ТЕЛЕФОНА");
        if (subs != null)
            for (SubscriptionInfo s : subs) {
                ids.add(s.getSubscriptionId());
                names.add("SIM " + (s.getSimSlotIndex() + 1) + " • " + s.getDisplayName() + (s.getCarrierName() != null ? " (" + s.getCarrierName() + ")" : ""));
            }
        if (ids.size() == 1) {
            Toast.makeText(a, "Активных SIM не найдено", Toast.LENGTH_LONG).show();
            return;
        }
        int cur = ids.indexOf(Sender.simId(a));
        new AlertDialog.Builder(a).setTitle("SIM ДЛЯ ZX-SMS")
                .setSingleChoiceItems(names.toArray(new String[0]), Math.max(0, cur), (d, w) -> {
                    Zx.prefs(a).edit().putInt("subId", ids.get(w)).apply();
                    d.dismiss();
                    Toast.makeText(a, "0 OK, 0:1", Toast.LENGTH_SHORT).show();
                    if (after != null) after.run();
                }).show();
    }
}
