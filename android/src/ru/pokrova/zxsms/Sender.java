package ru.pokrova.zxsms;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.telephony.SmsManager;
import android.telephony.SmsMessage;
import android.telephony.SubscriptionManager;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Отправка ZX-SMS через очередь.
 *
 * Почему очередь: некоторые прошивки (ColorOS/OPPO, MIUI, часть Samsung) теряют или отклоняют SMS,
 * если приложение отдаёт их системе пачкой без паузы. Здесь кадры уходят строго по одному:
 * следующий — только после подтверждения оператора (SENT) о предыдущем, при ошибке — до 3 повторов
 * с нарастающей паузой. Если прошивка решила кодировать SMS в Юникоде и делит кадр на части,
 * кадр уходит составной SMS (приёмник ZX-SMS склеит) и пользователь получает предупреждение.
 */
public final class Sender {
    private Sender() {}

    public static final String ACTION_SENT = "ru.pokrova.zxsms.SENT";
    public static final String ACTION_DELIV = "ru.pokrova.zxsms.DELIV";
    private static final int MAX_TRIES = 3;
    private static final long GAP_MS = 700;      // пауза между кадрами
    private static final long TIMEOUT_MS = 60000; // нет ответа от системы — считаем попытку неудачной

    private static final Handler H = new Handler(Looper.getMainLooper());

    // ---------------- выбор SIM ----------------
    /** -1 = по умолчанию системы. */
    public static int simId(Context c) {
        return Zx.prefs(c).getInt("subId", -1);
    }

    /** Режим «только эта SIM»: ZX-кадры принимаются и отправляются только через выбранную SIM. */
    public static boolean onlySim(Context c) {
        return simId(c) >= 0 && Zx.prefs(c).getBoolean("onlySim", false);
    }

    /** Пришедший кадр с SIM subId нужно обработать? (-1 — система не сообщила SIM, тогда принимаем) */
    public static boolean acceptsSim(Context c, int subId) {
        return !onlySim(c) || subId < 0 || subId == simId(c);
    }

    /** Системная SIM для SMS не выбрана ("спрашивать каждый раз") — нужно выбрать в приложении. */
    public static boolean needsSimChoice(Context c) {
        if (simId(c) >= 0 || Build.VERSION.SDK_INT < 24) return false;
        return SmsManager.getDefaultSmsSubscriptionId() == SubscriptionManager.INVALID_SUBSCRIPTION_ID;
    }

    @SuppressWarnings("deprecation")
    static SmsManager sms(Context c) {
        int sub = simId(c);
        if (sub >= 0) {
            if (Build.VERSION.SDK_INT >= 31) {
                SmsManager m = c.getSystemService(SmsManager.class);
                if (m != null) return m.createForSubscriptionId(sub);
            }
            return SmsManager.getSmsManagerForSubscriptionId(sub);
        }
        SmsManager m = null;
        if (Build.VERSION.SDK_INT >= 31) m = c.getSystemService(SmsManager.class);
        if (m == null) m = SmsManager.getDefault();
        return m;
    }

    // ---------------- постановка в очередь ----------------
    public static long send(Context c, String k, String phone, String text) {
        return sendZx(c, k, phone, text, Zx.codec(c).encode(text));
    }

    /** Настройка «обычной SMS, если дешевле» (по умолчанию включена). */
    public static boolean autoPlain(Context c) {
        return Zx.prefs(c).getBoolean("autoPlain", true);
    }

    /**
     * Сколько обычных SMS уйдёт вместо ZX, если так не дороже: 0 — отправлять через ZX.
     * Сравниваем честно: обычная длинная — отдельными SMS «1/3 …» (как и ZX-кадры, без риска MMS).
     * При равенстве выигрывает обычная — её прочитает любой телефон.
     */
    public static int plainIfCheaper(Context c, String text, int zxParts) {
        if (!autoPlain(c) || text.isEmpty()) return 0;
        int n = splitPlain(text).size();
        return n <= zxParts ? n : 0;
    }

    /** Текст из поля ввода: ZX или обычной SMS — что дешевле. Возвращает id сообщения; plain[0] — ушло обычной. */
    public static long sendBest(Context c, String k, String phone, String text, boolean[] plain) {
        ZxCodec.Encoded e = Zx.codec(c).encode(text);
        boolean p = plainIfCheaper(c, text, e.frames.size()) > 0;
        if (plain != null && plain.length > 0) plain[0] = p;
        if (p) {
            log(c, "обычной SMS: так не дороже, чем " + e.frames.size() + " ZX-кадр(а)");
            return sendPlainSplit(c, k, phone, text);
        }
        return sendZx(c, k, phone, text, e);
    }

    private static long sendZx(Context c, String k, String phone, String text, ZxCodec.Encoded e) {
        long id = Db.get(c).insertMsg(k, true, ZxCodec.normalize(text), System.currentTimeMillis(), Db.ST_SENDING,
                e.frames.size(), ZxCodec.plainSmsCount(text));
        return queue(c, id, phone, e);
    }

    public static long sendFormula(Context c, String k, String phone, String f) {
        ZxCodec.Encoded e = Zx.codec(c).encodeFormula(f);
        long id = Db.get(c).insertMsg(k, true, f, System.currentTimeMillis(), Db.ST_SENDING, e.frames.size(),
                ZxCodec.plainSmsCount(f), Db.KIND_FORMULA, null);
        return queue(c, id, phone, e);
    }

    public static long sendPicture(Context c, String k, String phone, ZxImage.Fit f) {
        ZxCodec.Encoded e = Zx.codec(c).pack(f.stream);
        String label = f.preview != null && f.preview.vector ? "[РИСУНОК]" : "[КАРТИНКА " + f.w + "x" + f.h + "]";
        long id = Db.get(c).insertMsg(k, true, label, System.currentTimeMillis(),
                Db.ST_SENDING, e.frames.size(), 0, Db.KIND_IMAGE, "3:" + ZxCodec.bitsToString(e.stream));
        return queue(c, id, phone, e);
    }

    public static long sendVoice(Context c, String k, String phone, ZxCodec.BitOut stream, double seconds) {
        ZxCodec.Encoded e = Zx.codec(c).pack(stream);
        long id = Db.get(c).insertMsg(k, true, String.format(Locale.US, "%.1f с", seconds), System.currentTimeMillis(),
                Db.ST_SENDING, e.frames.size(), 0, Db.KIND_VOICE, "3:" + ZxCodec.bitsToString(e.stream));
        return queue(c, id, phone, e);
    }

    /**
     * Разбить текст на самостоятельные SMS с пометкой «1/3 », каждая — ровно одна SMS.
     * Нужно, когда у получателя длинная (составная) SMS превращается в MMS или не доходит.
     */
    public static List<String> splitPlain(String text) {
        List<String> out = new ArrayList<>();
        int[] all = SmsMessage.calculateLength(text, false);
        if (all[0] <= 1) {
            out.add(text);
            return out;
        }
        boolean ucs = all[3] == SmsMessage.ENCODING_16BIT;
        int cap = ucs ? 70 : 160;
        int n = (int) Math.ceil(text.length() / (double) (cap - 4));
        for (int attempt = 0; attempt < 4; attempt++) { // n влияет на длину пометки «n/N » — уточняем
            out.clear();
            int pos = 0, idx = 1;
            while (pos < text.length()) {
                String pre = idx + "/" + n + " ";
                int end = Math.min(text.length(), pos + cap - pre.length());
                if (end < text.length()) { // резать по пробелу, если он недалеко
                    int sp = text.lastIndexOf(' ', end);
                    if (sp > pos + (cap - pre.length()) / 2) end = sp + 1;
                }
                // символы вроде € занимают в GSM-7 по два места — подрезаем, пока не станет ровно одна SMS
                while (end > pos + 1 && SmsMessage.calculateLength(pre + text.substring(pos, end), false)[0] > 1) end--;
                out.add(pre + text.substring(pos, end).trim());
                pos = end;
                idx++;
            }
            if (out.size() == n) break;
            n = out.size();
        }
        // финальная нумерация по фактическому количеству
        for (int i = 0; i < out.size(); i++) {
            String s = out.get(i);
            out.set(i, (i + 1) + "/" + out.size() + " " + s.substring(s.indexOf(' ') + 1));
        }
        return out;
    }

    /** Обычная SMS отдельными сообщениями «1/3 …» (без склейки — не превратится в MMS). */
    public static long sendPlainSplit(Context c, String k, String phone, String text) {
        List<String> parts = splitPlain(text);
        long id = Db.get(c).insertMsg(k, true, text, System.currentTimeMillis(), Db.ST_SENDING, parts.size(), parts.size(), Db.KIND_SMS, null);
        Db.get(c).enqueue(id, phone, parts);
        log(c, "msg " + id + ": обычная SMS отдельными частями (" + parts.size() + " шт.) → " + phone);
        Zx.notifyUi(c);
        kick(c.getApplicationContext());
        return id;
    }

    /** Обычная SMS без ZX (приглашение, ответ на звонок, собеседник без ZX-SMS). Длинная — составной SMS. */
    public static long sendPlain(Context c, String k, String phone, String text) {
        int plain = ZxCodec.plainSmsCount(text);
        long id = Db.get(c).insertMsg(k, true, text, System.currentTimeMillis(), Db.ST_SENDING, 1, plain, Db.KIND_SMS, null);
        java.util.List<String> one = new java.util.ArrayList<>();
        one.add(text);
        Db.get(c).enqueue(id, phone, one);
        log(c, "msg " + id + ": обычная SMS (" + plain + " шт.) → " + phone);
        Zx.notifyUi(c);
        kick(c.getApplicationContext());
        return id;
    }

    public static long sendBeacon(Context c, String k, String phone, String name) {
        ZxCodec.Encoded e = Zx.codec(c).encodeBeacon(name, ZxCodec.PLATFORM_ANDROID);
        long id = Db.get(c).insertMsg(k, true, name, System.currentTimeMillis(), Db.ST_SENDING, e.frames.size(), 0, Db.KIND_BEACON, null);
        return queue(c, id, phone, e);
    }

    /** Повторить сообщение целиком (уже закодированные кадры собираем заново из базы нельзя — кодируем заново). */
    private static long queue(Context c, long id, String phone, ZxCodec.Encoded e) {
        Db.get(c).enqueue(id, phone, e.frames);
        log(c, "msg " + id + ": в очереди " + e.frames.size() + " SMS → " + phone);
        Zx.notifyUi(c);
        kick(c.getApplicationContext());
        return id;
    }

    // ---------------- обработчик очереди ----------------
    /** Запустить/продолжить отправку. Можно вызывать сколько угодно раз. */
    public static synchronized void kick(Context c) {
        final Context app = c.getApplicationContext();
        Db db = Db.get(app);
        Db.OutFrame cur = db.inflight();
        if (cur != null) {
            if (System.currentTimeMillis() - cur.ts < TIMEOUT_MS) return; // ждём ответ
            log(app, "msg " + cur.msgId + " часть " + (cur.idx + 1) + ": нет ответа системы 60 с");
            failAttempt(app, cur, "нет ответа от системы");
            return;
        }
        Db.OutFrame f = db.nextPending();
        if (f == null) {
            db.cleanOutbox();
            return;
        }
        transmit(app, f);
    }

    private static void transmit(Context c, Db.OutFrame f) {
        Db db = Db.get(c);
        try {
            SmsManager m = sms(c);
            ArrayList<String> parts = m.divideMessage(f.frame);
            int req = (int) (f.id & 0x3FFFFFFF);
            Intent di = new Intent(ACTION_DELIV).setClass(c, StatusReceiver.class).putExtra("row", f.id).putExtra("id", f.msgId);
            PendingIntent dp = PendingIntent.getBroadcast(c, req ^ 0x40000000, di, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            db.setOut(f.id, Db.Q_INFLIGHT, f.tries, parts.size());
            if (parts.size() <= 1) {
                Intent si = new Intent(ACTION_SENT).setClass(c, StatusReceiver.class).putExtra("row", f.id).putExtra("id", f.msgId);
                PendingIntent sp = PendingIntent.getBroadcast(c, req, si, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                m.sendTextMessage(f.phone, null, f.frame, sp, dp);
            } else {
                // прошивка кодирует ZX-кадр в Юникоде — уйдёт составной SMS (дороже, но дойдёт)
                Zx.prefs(c).edit().putBoolean("unicodeWarn", true).apply();
                ArrayList<PendingIntent> sents = new ArrayList<>(), delivs = new ArrayList<>();
                for (int i = 0; i < parts.size(); i++) {
                    Intent si = new Intent(ACTION_SENT).setClass(c, StatusReceiver.class).putExtra("row", f.id).putExtra("id", f.msgId).putExtra("sub", i);
                    sents.add(PendingIntent.getBroadcast(c, (req * 8 + i) & 0x3FFFFFFF, si, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
                    delivs.add(i == parts.size() - 1 ? dp : null);
                }
                m.sendMultipartTextMessage(f.phone, null, parts, sents, delivs);
                log(c, "msg " + f.msgId + " часть " + (f.idx + 1) + ": прошивка делит кадр на " + parts.size() + " (Юникод)");
            }
            log(c, "msg " + f.msgId + " часть " + (f.idx + 1) + ": отдана системе" + (f.tries > 0 ? " (повтор " + f.tries + ")" : ""));
            // сторож: если система так и не ответит
            H.postDelayed(() -> kick(c), TIMEOUT_MS + 1000);
        } catch (Exception ex) {
            log(c, "msg " + f.msgId + " часть " + (f.idx + 1) + ": исключение " + ex.getClass().getSimpleName() + " " + ex.getMessage());
            failAttempt(c, f, ex.getClass().getSimpleName() + ": " + ex.getMessage());
        }
    }

    /** Ответ системы о части SMS (вызывает StatusReceiver). */
    static synchronized void onSent(Context c, long row, int resultCode, boolean ok) {
        Db db = Db.get(c);
        Db.OutFrame f = db.outFrame(row);
        if (f == null || f.state != Db.Q_INFLIGHT) return;
        if (!ok) {
            String why = reason(resultCode);
            log(c, "msg " + f.msgId + " часть " + (f.idx + 1) + ": ОШИБКА " + resultCode + " — " + why);
            failAttempt(c, f, why);
            return;
        }
        int left = f.subLeft - 1;
        if (left > 0) {
            db.setOut(f.id, Db.Q_INFLIGHT, f.tries, left);
            return;
        }
        db.setOut(f.id, Db.Q_DONE, f.tries, 0);
        db.partSent(f.msgId);
        // в «Отправленные» общей переписки (если ZX-SMS — основное приложение): один раз и расшифровкой, а не кадрами
        Db.Msg m = db.msg(f.msgId);
        if (m != null && m.sent >= m.parts) SmsStore.insertSent(c, f.phone, Zx.readable(m.kind, m.text));
        log(c, "msg " + f.msgId + " часть " + (f.idx + 1) + ": 0 OK");
        Zx.notifyUi(c);
        H.postDelayed(() -> kick(c), GAP_MS);
    }

    private static void failAttempt(Context c, Db.OutFrame f, String why) {
        Db db = Db.get(c);
        int tries = f.tries + 1;
        if (tries < MAX_TRIES) {
            db.setOut(f.id, Db.Q_PENDING, tries, 0);
            db.setStatus(f.msgId, Db.ST_SENDING, "повтор " + tries + ": " + why);
            H.postDelayed(() -> kick(c), 3000L * tries);
        } else {
            db.setOut(f.id, Db.Q_FAILED, tries, 0);
            db.failRest(f.msgId);
            db.setStatus(f.msgId, Db.ST_ERROR, why);
            log(c, "msg " + f.msgId + ": НЕ ОТПРАВЛЕНО после " + tries + " попыток");
            H.postDelayed(() -> kick(c), GAP_MS);
        }
        Zx.notifyUi(c);
    }

    /** Отправить сообщение с ошибкой ещё раз (сначала оставшиеся части). */
    public static void retry(Context c, long msgId) {
        Db db = Db.get(c);
        db.getWritableDatabase().execSQL("UPDATE outbox SET state=0, tries=0 WHERE msg_id=? AND state=3", new Object[]{msgId});
        db.setStatus(msgId, Db.ST_SENDING, null);
        Zx.notifyUi(c);
        kick(c);
    }

    static String reason(int code) {
        switch (code) {
            case SmsManager.RESULT_ERROR_GENERIC_FAILURE: return "общий сбой (часто: прошивка не разрешила отправку, выбрана не та SIM или нет денег)";
            case SmsManager.RESULT_ERROR_RADIO_OFF: return "радио выключено (режим полёта)";
            case SmsManager.RESULT_ERROR_NULL_PDU: return "ошибка формирования SMS";
            case SmsManager.RESULT_ERROR_NO_SERVICE: return "нет сети";
            case 5: return "превышен лимит SMS (система просит подтверждение)";
            case 6: return "запрещено фиксированным набором (FDN)";
            case 7: case 8: return "короткие номера запрещены";
            case 9: return "радиомодуль недоступен";
            case 10: return "сеть отклонила SMS";
            default: return "код " + code;
        }
    }

    // ---------------- журнал отправки (для диагностики) ----------------
    public static synchronized void log(Context c, String s) {
        String old = Zx.prefs(c).getString("sendLog", "");
        String line = new SimpleDateFormat("dd.MM HH:mm:ss", Locale.US).format(new Date()) + "  " + s;
        String all = line + "\n" + old;
        if (all.length() > 6000) all = all.substring(0, 6000);
        Zx.prefs(c).edit().putString("sendLog", all).apply();
    }
}
