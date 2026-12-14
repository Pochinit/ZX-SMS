package ru.pokrova.zxsms;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Icon;
import android.os.Build;

import java.util.Locale;

/**
 * Уведомления ZX-SMS: краткий текст, миниатюра картинки или формулы прямо в шторке,
 * для голосовых — кнопка «▶ СЛУШАТЬ» (играет, не открывая приложение),
 * «ОТВЕТИТЬ» (ответ ZX-сообщением прямо из шторки) и «ПРОЧИТАНО».
 */
public final class Notifier {
    private Notifier() {}

    /** msgs2 — беззвучный канал: звук оповещения играет само приложение (см. Snd). Старый канал msgs удаляется. */
    public static final String CH_MSGS = "msgs2", CH_PLAY = "play";

    static NotificationManager nm(Context c) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= 26) {
            if (nm.getNotificationChannel("msgs") != null) nm.deleteNotificationChannel("msgs");
            NotificationChannel ch = new NotificationChannel(CH_MSGS, "Сообщения ZX-SMS", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("Новые ZX-сообщения: текст, картинки, формулы, голос. Звук выбирается в приложении: МЕНЮ → ЗВУКИ");
            ch.setSound(null, null);
            ch.enableVibration(true);
            nm.createNotificationChannel(ch);
            NotificationChannel pl = new NotificationChannel(CH_PLAY, "Воспроизведение голосовых", NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(pl);
        }
        return nm;
    }

    public static int idFor(String k) {
        return k.hashCode() & 0x7FFFFFF;
    }

    /** Показать уведомление о входящем сообщении m в чате k. */
    public static void message(Context c, String k, String title, Db.Msg m) {
        if (Folders.isSpam(c, k)) return; // СПАМ хранится молча: без уведомления и звука
        if (k.equals(ChatActivity.openChat)) { // чат открыт — сообщение и так на экране, хватит короткого звука
            Snd.ui(c, Snd.RECV);
            return;
        }
        NotificationManager nm = nm(c);
        if (nm == null) return;
        int nid = idFor(k);
        Intent open = new Intent(c, ChatActivity.class).putExtra("k", k).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(c, nid, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        String text = summary(m);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(c, CH_MSGS) : new Notification.Builder(c);
        b.setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle("ZX> " + title)
                .setContentText(text)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .setColor(Zx.BLUE)
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setWhen(m.ts)
                .setShowWhen(true);
        if (Build.VERSION.SDK_INT < 26) b.setDefaults(Notification.DEFAULT_VIBRATE | Notification.DEFAULT_LIGHTS).setPriority(Notification.PRIORITY_HIGH);

        // миниатюры
        Bitmap big = null;
        if (m.kind == Db.KIND_IMAGE) {
            ZxImage.Picture p = Zx.picture(c, m);
            if (p != null) {
                int tw = 512, th = Math.max(8, 512 * p.h / p.w);
                big = Bitmap.createBitmap(ZxImage.upscale(p, tw, th), tw, th, Bitmap.Config.ARGB_8888);
            }
        } else if (m.kind == Db.KIND_FORMULA) {
            big = onWhite(Zx.formulaBitmap(c, m.text, 22, 0xFF000000));
        }
        if (big != null) {
            b.setLargeIcon(thumb(big));
            Notification.BigPictureStyle st = new Notification.BigPictureStyle().bigPicture(big).setSummaryText(text);
            st.bigLargeIcon((Bitmap) null);
            b.setStyle(st);
        } else b.setStyle(new Notification.BigTextStyle().bigText(text));

        // приватность на заблокированном экране
        Notification.Builder pub = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(c, CH_MSGS) : new Notification.Builder(c);
        pub.setSmallIcon(android.R.drawable.stat_notify_chat).setContentTitle("ZX-SMS").setContentText("Новое сообщение").setColor(Zx.BLUE);
        b.setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(pub.build());

        // кнопки
        if (m.kind == Db.KIND_VOICE) b.addAction(playAction(c, m.id, nid));
        if (Build.VERSION.SDK_INT >= 24) b.addAction(replyAction(c, k, nid));
        Intent rd = new Intent(c, NotifReceiver.class).setAction(NotifReceiver.ACTION_READ).putExtra("k", k);
        PendingIntent rpi = PendingIntent.getBroadcast(c, nid * 4 + 1, rd, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        b.addAction(new Notification.Action.Builder(Icon.createWithResource(c, android.R.drawable.checkbox_on_background), "ПРОЧИТАНО", rpi).build());

        try {
            nm.notify(nid, b.build());
            Snd.notifyMessage(c);
        } catch (SecurityException ignored) {
            // нет разрешения на уведомления
        }
    }

    /** Короткая подпись сообщения для шторки. */
    static String summary(Db.Msg m) {
        switch (m.kind) {
            case Db.KIND_IMAGE: return "🖼 Картинка (" + m.parts + " SMS)";
            case Db.KIND_FORMULA: return "∑ Формула: " + m.text;
            case Db.KIND_VOICE: return "🎤 Голосовое " + m.text;
            case Db.KIND_BEACON: return "📇 Визитка: " + m.text + " — добавлен в книгу ZX";
            case Db.KIND_SMS: return Zx.toEmoji(m.text);
            default: return Zx.toEmoji(m.text);
        }
    }

    private static Notification.Action playAction(Context c, long msgId, int nid) {
        Intent pi = new Intent(c, PlayService.class).putExtra("id", msgId).putExtra("nid", nid);
        PendingIntent p = Build.VERSION.SDK_INT >= 26
                ? PendingIntent.getForegroundService(c, nid * 4 + 2, pi, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE)
                : PendingIntent.getService(c, nid * 4 + 2, pi, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Action.Builder(Icon.createWithResource(c, android.R.drawable.ic_media_play), "▶ СЛУШАТЬ", p).build();
    }

    private static Notification.Action replyAction(Context c, String k, int nid) {
        RemoteInput ri = new RemoteInput.Builder(NotifReceiver.KEY_TEXT).setLabel("Ответ ZX-сообщением").build();
        Intent i = new Intent(c, NotifReceiver.class).setAction(NotifReceiver.ACTION_REPLY).putExtra("k", k);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
        PendingIntent p = PendingIntent.getBroadcast(c, nid * 4 + 3, i, flags);
        return new Notification.Action.Builder(Icon.createWithResource(c, android.R.drawable.ic_menu_send), "ОТВЕТИТЬ", p)
                .addRemoteInput(ri).build();
    }

    /** После ответа из шторки — короткое подтверждение вместо крутилки. */
    static void replied(Context c, String k, String title, String text) {
        NotificationManager nm = nm(c);
        if (nm == null) return;
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(c, CH_MSGS) : new Notification.Builder(c);
        Intent open = new Intent(c, ChatActivity.class).putExtra("k", k).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        b.setSmallIcon(android.R.drawable.stat_notify_chat).setContentTitle("ZX> " + title)
                .setContentText(String.format(Locale.US, "Вы: %s  (0 OK, 0:1)", text))
                .setContentIntent(PendingIntent.getActivity(c, idFor(k), open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE))
                .setAutoCancel(true).setColor(Zx.BLUE).setOnlyAlertOnce(true);
        if (Build.VERSION.SDK_INT >= 26) b.setTimeoutAfter(8000);
        try {
            nm.notify(idFor(k), b.build());
        } catch (SecurityException ignored) {
        }
    }

    /** Уведомление о пришедшем MMS (MMS ZX-SMS не поддерживает). */
    static void mms(Context c) {
        NotificationManager nm = nm(c);
        if (nm == null) return;
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(c, CH_MSGS) : new Notification.Builder(c);
        b.setSmallIcon(android.R.drawable.stat_notify_chat).setContentTitle("Пришло MMS")
                .setStyle(new Notification.BigTextStyle().bigText("ZX-SMS не умеет MMS. Чтобы получить его, временно сделайте основным "
                        + "другое SMS-приложение (МЕНЮ → ОСНОВНОЕ SMS-ПРИЛОЖЕНИЕ) — оператор пришлёт MMS повторно или его можно запросить заново."))
                .setContentText("ZX-SMS не умеет MMS — откройте другое SMS-приложение").setColor(Zx.RED).setAutoCancel(true);
        try {
            nm.notify(77, b.build());
            Snd.notifyMessage(c);
        } catch (SecurityException ignored) {
        }
    }

    public static void cancel(Context c, String k) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(idFor(k));
    }

    private static Bitmap onWhite(Bitmap src) {
        int pad = 24;
        Bitmap out = Bitmap.createBitmap(src.getWidth() + pad * 2, src.getHeight() + pad * 2, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(out);
        cv.drawColor(0xFFFFFFFF);
        cv.drawBitmap(src, pad, pad, null);
        return out;
    }

    private static Bitmap thumb(Bitmap src) {
        int s = 128;
        float k = Math.min(s / (float) src.getWidth(), s / (float) src.getHeight());
        return Bitmap.createScaledBitmap(src, Math.max(1, (int) (src.getWidth() * k)), Math.max(1, (int) (src.getHeight() * k)), true);
    }
}
