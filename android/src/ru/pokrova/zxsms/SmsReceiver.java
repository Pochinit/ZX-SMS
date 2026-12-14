package ru.pokrova.zxsms;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.provider.Telephony;
import android.telephony.SmsMessage;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Ловит входящие SMS, отбирает кадры ZX, собирает и расшифровывает сообщение. */
public class SmsReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context ctx, Intent intent) {
        String act = intent.getAction();
        boolean deliver = Telephony.Sms.Intents.SMS_DELIVER_ACTION.equals(act);
        if (!deliver && !Telephony.Sms.Intents.SMS_RECEIVED_ACTION.equals(act)) return;
        // Основное SMS-приложение получает оба события — обрабатываем только SMS_DELIVER, чтобы не было дублей
        final boolean isDefault = SmsStore.isDefault(ctx);
        if (!deliver && isDefault) return;
        SmsMessage[] msgs = Telephony.Sms.Intents.getMessagesFromIntent(intent);
        if (msgs == null || msgs.length == 0) return;
        final int subId = intent.getIntExtra("subscription", intent.getIntExtra("android.telephony.extra.SUBSCRIPTION_INDEX", -1));
        // Если оператор разбил SMS на PDU — склеиваем по отправителю
        final Map<String, StringBuilder> bodies = new LinkedHashMap<>();
        final Map<String, Long> dates = new LinkedHashMap<>();
        for (SmsMessage m : msgs) {
            if (m == null) continue;
            String from = m.getDisplayOriginatingAddress();
            if (from == null) from = m.getOriginatingAddress();
            if (from == null) continue;
            StringBuilder sb = bodies.get(from);
            if (sb == null) bodies.put(from, sb = new StringBuilder());
            sb.append(m.getMessageBody());
            dates.put(from, m.getTimestampMillis());
        }
        // режим «только эта SIM»: ZX-кадры с другой SIM не трогаем — для нас это обычная SMS
        final boolean simOk = Sender.acceptsSim(ctx, subId);
        boolean ours = false;
        if (simOk) for (StringBuilder sb : bodies.values()) if (!ZxCodec.findFrames(sb.toString()).isEmpty()) ours = true;
        if (!ours && !isDefault) return; // обычная SMS — её покажет основное SMS-приложение

        final PendingResult pr = goAsync();
        final Context c = ctx.getApplicationContext();
        new Thread(() -> {
            try {
                for (Map.Entry<String, StringBuilder> e : bodies.entrySet()) {
                    String from = e.getKey(), body = e.getValue().toString();
                    // СПАМ с настройкой «удалять сразу»: не сохраняем вовсе
                    if (Folders.spamDays(c) == 0 && Folders.isSpam(c, Zx.keyOf(from))) continue;
                    Long d = dates.get(from);
                    long date = d == null ? System.currentTimeMillis() : d;
                    if (simOk && !ZxCodec.findFrames(body).isEmpty()) {
                        // ZX: в общую переписку (если мы основное приложение) запишем расшифровку, когда соберутся все части
                        handle(c, from, body, isDefault ? new Store(date, subId) : null);
                    } else if (isDefault) { // обязанность основного приложения — сохранить SMS в общую переписку
                        SmsStore.insertInbox(c, from, body, date, subId);
                        plain(c, from, body);
                    }
                }
            } finally {
                pr.finish();
            }
        }).start();
    }

    /** Обычная (не ZX) SMS, когда ZX-SMS — основное приложение. */
    static void plain(Context c, String from, String body) {
        String k = Zx.keyOf(from);
        Db db = Db.get(c);
        db.ensureChat(k, from, null);
        Phonebook.syncOne(c, k, from); // имя из телефонной книги (если включено)
        long id = db.insertMsg(k, false, body, System.currentTimeMillis(), Db.ST_IN, 1, ZxCodec.plainSmsCount(body), Db.KIND_SMS, null);
        Folders.autoFile(c, k, from, body); // разложить по папкам (банк, гос, акции, сервисы)
        Zx.notifyUi(c);
        Db.Chat ch = db.chat(k);
        Db.Msg m = db.msg(id);
        if (m != null) Notifier.message(c, k, ch != null ? ch.title() : from, m);
    }

    /** Куда записать расшифровку в общую переписку Android (только когда ZX-SMS — основное приложение). */
    static final class Store {
        final long date;
        final int subId;

        Store(long date, int subId) {
            this.date = date;
            this.subId = subId;
        }
    }

    static void handle(Context c, String from, String body, Store store) {
        // одна SMS = один кадр (Android), или несколько кадров склеены в одну длинную SMS (iPhone)
        for (ZxCodec.Frame f : ZxCodec.findFrames(body)) handleFrame(c, from, f, store);
    }

    /** Кадры, вставленные вручную (спутниковый телефон, другой телефон): в общую переписку не пишем. */
    static int handlePasted(Context c, String from, String text) {
        List<ZxCodec.Frame> fs = ZxCodec.findFrames(text);
        for (ZxCodec.Frame f : fs) handleFrame(c, from, f, null);
        return fs.size();
    }

    static void handleFrame(Context c, String from, ZxCodec.Frame f, Store store) {
        String k = Zx.keyOf(from);
        Db db = Db.get(c);
        db.ensureChat(k, from, null);
        db.seenZx(k, from, null, -1, f.version);
        Phonebook.syncOne(c, k, from); // у него ZX-SMS: в книгу ZX-SMS под именем из телефонной книги
        if (f.payload == null) {
            String why = f.version < ZxCodec.VERSION
                    ? "[ZX: у собеседника старая версия ZX-SMS (протокол v" + f.version + "). Попросите его обновиться]"
                    : "[ZX: сообщение протокола v" + f.version + ". Обновите приложение: МЕНЮ > ОБНОВЛЕНИЕ]";
            db.insertMsg(k, false, why, System.currentTimeMillis(), Db.ST_IN, 1, 0);
            if (store != null) SmsStore.insertInbox(c, from, why, store.date, store.subId);
            Zx.notifyUi(c);
            return;
        }
        List<boolean[]> parts = db.addFragment(k, f);
        if (parts == null) {
            Zx.notifyUi(c); // показать "принимаю части..."
            return;
        }
        boolean[] all = ZxCodec.joinPayloads(parts);
        if (f.version == ZxCodec.VERSION) { // метка 3.8+: собеседнику можно слать служебные, английский, рисунки fmt 1
            int caps = ZxCodec.capsOf(all);
            if (caps > 0 && caps != db.caps(k)) db.setCaps(k, caps);
        }
        String text, data = null, note;
        int kind = Db.KIND_TEXT, plain = 0;
        try {
            ZxCodec.Content ct = Zx.codec(c).decodeStream(all, all.length, f.version);
            if (ct.type == ZxCodec.TYPE_SERVICE && ct.svc == ZxCodec.SVC_READ) {
                if (db.markRead(k, ct.mids) > 0) Zx.notifyUi(c); // в чате не показываем — только «ПРОЧИТАНО» у своих
                return;
            }
            if (ct.type == ZxCodec.TYPE_SERVICE && ct.svc == ZxCodec.SVC_NACK) {
                Sender.onNack(c, k, ct.mid, ct.missing);
                return;
            }
            switch (ct.type) {
                case ZxCodec.TYPE_IMAGE:
                    kind = Db.KIND_IMAGE;
                    data = f.version + ":" + ZxCodec.bitsToString(all);
                    text = "[КАРТИНКА " + ct.picture.w + "x" + ct.picture.h + "]";
                    note = "Картинка";
                    break;
                case ZxCodec.TYPE_VECTOR:
                    kind = Db.KIND_IMAGE;
                    data = f.version + ":" + ZxCodec.bitsToString(all);
                    text = "[РИСУНОК]";
                    note = "Рисунок";
                    break;
                case ZxCodec.TYPE_FORMULA:
                    kind = Db.KIND_FORMULA;
                    text = ct.text;
                    note = "Формула: " + ct.text;
                    break;
                case ZxCodec.TYPE_VOICE:
                    kind = Db.KIND_VOICE;
                    data = f.version + ":" + ZxCodec.bitsToString(all);
                    text = String.format(java.util.Locale.US, "%.1f с", ct.voice.seconds());
                    note = "Голосовое " + text;
                    break;
                case ZxCodec.TYPE_BEACON:
                    kind = Db.KIND_BEACON;
                    text = ct.text;
                    db.seenZx(k, from, ct.text, ct.platform, f.version);
                    db.ensureChat(k, from, ct.text);
                    note = "Визитка: " + ct.text;
                    break;
                case ZxCodec.TYPE_SERVICE: // текст английским словарём или русским со словарём слов
                    text = ct.text;
                    data = ct.svc == ZxCodec.SVC_DICT ? "dict" : "en";
                    plain = ZxCodec.plainSmsCount(text);
                    note = text;
                    break;
                default:
                    text = ct.text;
                    plain = ZxCodec.plainSmsCount(text);
                    note = text;
            }
        } catch (Exception ex) {
            // тип из будущей версии (6, 7...) — честно сказать «обнови», а не «не удалось»
            boolean newer = ex.getMessage() != null && (ex.getMessage().startsWith("неизвестный тип") || ex.getMessage().startsWith("вектор: неизвестный формат"));
            text = newer ? "[ZX: сообщение нового вида — обнови ZX-SMS: МЕНЮ → ОБНОВЛЕНИЕ]" : "[ZX: не удалось расшифровать сообщение]";
            note = text;
        }
        long id = db.insertMsg(k, false, text, System.currentTimeMillis(), Db.ST_IN, parts.size(), plain, kind, data);
        if (f.version == ZxCodec.VERSION) db.setMid(id, f.msgId);
        if (store != null) SmsStore.insertInbox(c, from, Zx.readable(kind, text), store.date, store.subId);
        Zx.notifyUi(c);
        Db.Chat ch = db.chat(k);
        Db.Msg m = db.msg(id);
        if (m == null) return;
        Notifier.message(c, k, ch != null ? ch.title() : from, m);
        // автовоспроизведение голосовых (МЕНЮ → АВТОВОСПРОИЗВЕДЕНИЕ), только короткие — пока жив приёмник
        if (kind == Db.KIND_VOICE && Zx.prefs(c).getBoolean("autoPlay", false) && Codec2.OK) {
            ZxVoice.Voice v = Zx.voice(c, m);
            if (v != null && v.seconds() <= 8.5) {
                VoiceIO.play(v);
                try {
                    Thread.sleep((long) (v.seconds() * 1000) + 300);
                } catch (InterruptedException ignored) {
                }
            }
        }
    }
}
