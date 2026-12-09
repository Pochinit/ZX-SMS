package ru.pokrova.zxsms;

import android.app.Activity;
import android.app.role.RoleManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.provider.Telephony;

/**
 * Системная переписка Android (content://sms).
 *
 * Правило Android (с 4.4): писать в общую переписку и отмечать SMS прочитанными может ТОЛЬКО
 * основное SMS-приложение. Поэтому автопрочтение ZX-кадров работает, когда ZX-SMS назначено основным
 * (МЕНЮ → ОСНОВНОЕ SMS-ПРИЛОЖЕНИЕ). Тогда:
 *  - каждая входящая SMS записывается сюда (это обязанность основного приложения);
 *  - ZX-кадры отмечаются прочитанными, как только чат открыт в ZX-SMS (или нажато «ПРОЧИТАНО» в уведомлении);
 *  - обычные SMS тоже показываются в ZX-SMS и отмечаются прочитанными так же.
 */
public final class SmsStore {
    private SmsStore() {}

    public static final int REQ_ROLE = 41;

    public static boolean isDefault(Context c) {
        if (Build.VERSION.SDK_INT >= 29) {
            RoleManager rm = c.getSystemService(RoleManager.class);
            if (rm != null) return rm.isRoleHeld(RoleManager.ROLE_SMS);
        }
        return c.getPackageName().equals(Telephony.Sms.getDefaultSmsPackage(c));
    }

    /** Попросить систему сделать ZX-SMS основным SMS-приложением. */
    @SuppressWarnings("deprecation")
    public static void request(Activity a) {
        if (Build.VERSION.SDK_INT >= 29) {
            RoleManager rm = a.getSystemService(RoleManager.class);
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_SMS)) {
                a.startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_SMS), REQ_ROLE);
                return;
            }
        }
        Intent i = new Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT);
        i.putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, a.getPackageName());
        a.startActivityForResult(i, REQ_ROLE);
    }

    /** Вернуть прежнее SMS-приложение — экран «Приложения по умолчанию». */
    public static void openDefaultApps(Activity a) {
        try {
            a.startActivity(new Intent(Build.VERSION.SDK_INT >= 24 ? Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS : Settings.ACTION_WIRELESS_SETTINGS));
        } catch (Exception e) {
            a.startActivity(new Intent(Settings.ACTION_SETTINGS));
        }
    }

    /** Записать входящую SMS в общую переписку (только для основного приложения). */
    public static void insertInbox(Context c, String address, String body, long sentDate, int subId) {
        if (!isDefault(c)) return;
        try {
            ContentValues v = new ContentValues();
            v.put(Telephony.Sms.ADDRESS, address);
            v.put(Telephony.Sms.BODY, body);
            v.put(Telephony.Sms.DATE, System.currentTimeMillis());
            v.put(Telephony.Sms.DATE_SENT, sentDate);
            v.put(Telephony.Sms.READ, 0);
            v.put(Telephony.Sms.SEEN, 0);
            v.put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX);
            if (subId >= 0) v.put(Telephony.Sms.SUBSCRIPTION_ID, subId);
            c.getContentResolver().insert(Telephony.Sms.Inbox.CONTENT_URI, v);
        } catch (Exception ignored) {
        }
    }

    /** Записать отправленную SMS в «Отправленные» (основное приложение делает это само). */
    public static void insertSent(Context c, String address, String body) {
        if (!isDefault(c)) return;
        try {
            ContentValues v = new ContentValues();
            v.put(Telephony.Sms.ADDRESS, address);
            v.put(Telephony.Sms.BODY, body);
            v.put(Telephony.Sms.DATE, System.currentTimeMillis());
            v.put(Telephony.Sms.READ, 1);
            v.put(Telephony.Sms.SEEN, 1);
            v.put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_SENT);
            c.getContentResolver().insert(Telephony.Sms.Sent.CONTENT_URI, v);
        } catch (Exception ignored) {
        }
    }

    /**
     * Отметить прочитанными все непрочитанные SMS от абонента (ключ — последние 10 цифр номера).
     * @return сколько отмечено (0, если ZX-SMS не основное приложение)
     */
    public static int markRead(Context c, String k) {
        if (!isDefault(c) || k == null) return 0;
        int n = 0;
        try (Cursor cur = c.getContentResolver().query(Telephony.Sms.Inbox.CONTENT_URI,
                new String[]{Telephony.Sms._ID, Telephony.Sms.ADDRESS}, Telephony.Sms.READ + "=0", null, null)) {
            if (cur == null) return 0;
            ContentValues v = new ContentValues();
            v.put(Telephony.Sms.READ, 1);
            v.put(Telephony.Sms.SEEN, 1);
            while (cur.moveToNext()) {
                if (!k.equals(Zx.keyOf(cur.getString(1)))) continue;
                n += c.getContentResolver().update(Uri.withAppendedPath(Telephony.Sms.CONTENT_URI, String.valueOf(cur.getLong(0))), v, null, null);
            }
        } catch (Exception ignored) {
        }
        return n;
    }

    /** Отметить прочитанным в фоне. */
    public static void markReadAsync(Context c, String k) {
        final Context app = c.getApplicationContext();
        new Thread(() -> markRead(app, k)).start();
    }
}
