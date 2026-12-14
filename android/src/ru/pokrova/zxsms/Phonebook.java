package ru.pokrova.zxsms;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.ContactsContract;

import java.util.List;

/**
 * Имена из телефонной книги Android (только чтение, только на телефоне, никуда не отправляется).
 * Включается в НАСТРОЙКАХ: тогда у чатов без имени появляется имя из книги телефона, а собеседники
 * с ZX-SMS сами попадают в КНИГУ ZX-SMS под этим именем. Свои переименования не перезаписываются.
 */
public final class Phonebook {
    private Phonebook() {}

    public static boolean wanted(Context c) {
        return Zx.prefs(c).getBoolean("phonebook", false);
    }

    public static boolean allowed(Context c) {
        return Build.VERSION.SDK_INT < 23
                || c.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean active(Context c) {
        return wanted(c) && allowed(c);
    }

    /** Имя по номеру или null. */
    public static String name(Context c, String phone) {
        if (phone == null || phone.isEmpty() || !allowed(c)) return null;
        Uri u = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(phone));
        try (Cursor cur = c.getContentResolver().query(u, new String[]{ContactsContract.PhoneLookup.DISPLAY_NAME}, null, null, null)) {
            if (cur != null && cur.moveToFirst()) {
                String n = cur.getString(0);
                return n == null || n.trim().isEmpty() ? null : n.trim();
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** Один абонент: имя из книги телефона; если у него ZX-SMS — добавить в КНИГУ ZX-SMS. */
    static boolean syncOne(Context c, String k, String phone) {
        if (!active(c)) return false;
        String n = name(c, phone);
        if (n == null) return false;
        Db db = Db.get(c);
        boolean changed = db.setNameIfEmpty(k, n);
        Folders.known(c, k); // есть в телефонной книге — знакомый, в ОБЩИЕ
        return changed;
    }

    /** Все чаты и контакты (в фоне). true — что-то поменялось, надо перерисовать. */
    static boolean syncAll(Context c) {
        if (!active(c)) return false;
        boolean changed = false;
        List<String[]> all = Db.get(c).allNumbers();
        for (String[] kp : all) changed |= syncOne(c, kp[0], kp[1]);
        return changed;
    }

    /** Не чаще раза в 10 минут — при открытии приложения. */
    static void syncSoon(final Context c, final Runnable onChange) {
        if (!active(c)) return;
        long now = System.currentTimeMillis();
        if (now - Zx.prefs(c).getLong("pbSyncAt", 0) < 10 * 60_000L) return;
        Zx.prefs(c).edit().putLong("pbSyncAt", now).apply();
        final Context app = c.getApplicationContext();
        new Thread(() -> {
            if (syncAll(app) && onChange != null) new android.os.Handler(android.os.Looper.getMainLooper()).post(onChange);
        }).start();
    }
}
