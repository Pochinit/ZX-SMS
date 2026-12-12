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
 * если приложение отдаёт их системе пачкой без паузы, а операторы режут «пачки» как спам. Здесь кадры
 * уходят строго по одному: следующий — только после подтверждения оператора (SENT) о предыдущем и паузы
 * (НАСТРОЙКИ › ПАУЗА МЕЖДУ SMS; в режиме АВТО — 1,5 с, с 4-й SMS подряд 5 с, с 11-й 10 с, а после каждой
 * ошибки пауза удваивается до минуты и потом плавно сходит). При ошибке — до 5 повторов. Если прошивка решила кодировать SMS в Юникоде и делит кадр на части,
 * кадр уходит составной SMS (приёмник ZX-SMS склеит) и пользователь получает предупреждение.
 */
public final class Sender {
    private Sender() {}

    public static final String ACTION_SENT = "ru.pokrova.zxsms.SENT";
    public static final String ACTION_DELIV = "ru.pokrova.zxsms.DELIV";
    public static final String ACTION_WAKE = "ru.pokrova.zxsms.WAKE";
    /** Нет сети: ждём её до суток, проверяя раз в 2 минуты (попытки при этом не тратятся). */
    private static final long NET_WAIT_MS = 24 * 3600_000L, NET_RETRY_MS = 120_000L;
    /** Сколько раз досылать части одного сообщения по просьбе получателя. */
    private static final int MAX_RESEND = 3;
    private static final int MAX_TRIES = 5;
    private static final long GAP_MS = 700;      // минимальная пауза между кадрами
    /** Пачка: сколько SMS ушло подряд (паузы меньше минуты) и штраф за недавние ошибки. */
    private static int burst;
    private static long lastSentAt, penalty;

    /** Пауза между SMS из настроек, секунды; -1 — АВТО. */
    public static int pauseSetting(Context c) {
        return Zx.prefs(c).getInt("smsPause", -1);
    }

    /** Сколько ждать перед следующей SMS очереди. */
    private static long gap(Context c) {
        int p = pauseSetting(c);
        long base;
        if (p >= 0) base = Math.max(GAP_MS, p * 1000L);
        else base = burst < 3 ? 1500 : burst < 10 ? 5000 : 10000;
        return base + penalty;
    }

    /** Ошибка отправки: следующая попытка и все SMS после неё — реже (оператор или прошивка режут пачку). */
    private static void slowDown(int resultCode) {
        penalty = resultCode == 5 ? 60_000 : Math.min(60_000, Math.max(10_000, penalty * 2));
    }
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
        return sendZx(c, k, phone, text, encodeFor(c, k, text), 0);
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

    /** Собеседник с ZX-SMS 3.8+: читает английский словарь и рисунки fmt 1. */
    public static boolean peerNew(Context c, String k) {
        return (Db.get(c).caps(k) & ZxCodec.CAP_NEW) != 0;
    }

    /** Собеседник отвечает на служебные: «прочитано» и дозапрос частей (Android 3.8+; iPhone-версия — нет). */
    public static boolean peerSvc(Context c, String k) {
        return (Db.get(c).caps(k) & ZxCodec.CAP_SVC) != 0;
    }

    /** Текст для этого собеседника: русским словарём или (если он умеет и так короче) английским. */
    public static ZxCodec.Encoded encodeFor(Context c, String k, String text) {
        return Zx.codec(c).encodeBest(text, Db.get(c).caps(k));
    }

    /** Каким словарём закодирован текст: "en", "dict" или null (обычный). Тип 6 = 110, вид 010 / 011. */
    static String textKind(ZxCodec.Encoded e) {
        boolean[] s = e.stream;
        if (s.length < 6 || !(s[0] && s[1] && !s[2])) return null;
        if (!s[3] && s[4] && !s[5]) return "en";
        if (!s[3] && s[4] && s[5]) return "dict";
        return null;
    }

    /** Текст из поля ввода: ZX или обычной SMS — что дешевле. Возвращает id сообщения; plain[0] — ушло обычной. */
    public static long sendBest(Context c, String k, String phone, String text, boolean[] plain) {
        return sendBest(c, k, phone, text, plain, 0);
    }

    /** То же с отложенной отправкой: at — время в мс (0 — сразу). */
    public static long sendBest(Context c, String k, String phone, String text, boolean[] plain, long at) {
        ZxCodec.Encoded e = encodeFor(c, k, text);
        boolean p = plainIfCheaper(c, text, e.frames.size()) > 0;
        if (plain != null && plain.length > 0) plain[0] = p;
        long id;
        if (p) {
            log(c, "обычной SMS: так не дороже, чем " + e.frames.size() + " ZX-кадр(а)");
            id = sendPlainSplit(c, k, phone, text, at);
        } else id = sendZx(c, k, phone, text, e, at);
        return id;
    }

    private static long sendZx(Context c, String k, String phone, String text, ZxCodec.Encoded e, long at) {
        long id = Db.get(c).insertMsg(k, true, ZxCodec.normalize(text), System.currentTimeMillis(), Db.ST_SENDING,
                e.frames.size(), ZxCodec.plainSmsCount(text), Db.KIND_TEXT, textKind(e));
        return queue(c, id, phone, e, at);
    }

    /** Время отложенной отправки — подпись в пузыре. */
    private static void markLater(Context c, long id, long at) {
        if (at <= System.currentTimeMillis()) return;
        Db.get(c).schedule(id, at);
        Db.get(c).setStatus(id, Db.ST_SENDING, Db.LATER + " " + new SimpleDateFormat("dd.MM HH:mm", Locale.US).format(new Date(at)));
    }

    // ---------------- служебные: «прочитано» и «дошли не все» ----------------
    /** Сообщить собеседнику, что его сообщения прочитаны (одна SMS на пачку до 16 сообщений). */
    public static void sendRead(Context c, String phone, int[] mids) {
        if (mids.length == 0) return;
        ZxCodec.Encoded e = Zx.codec(c).encodeRead(mids);
        log(c, "«прочитано» (" + mids.length + " сообщ.) → " + phone);
        service(c, phone, e);
    }

    /** Попросить собеседника дослать недошедшие части его сообщения. */
    public static void sendNack(Context c, String phone, int mid, int total, boolean[] missing) {
        ZxCodec.Encoded e = Zx.codec(c).encodeNack(mid, total, missing);
        log(c, "дозапрос частей сообщения #" + mid + " → " + phone);
        service(c, phone, e);
    }

    /** Служебная SMS: в чате не видна, в счётчике учитывается отдельно. */
    private static void service(Context c, String phone, ZxCodec.Encoded e) {
        Db.get(c).enqueue(-1, phone, e.frames);
        String key = "svc" + new SimpleDateFormat("yyyyMM", Locale.US).format(new Date());
        Zx.prefs(c).edit().putInt(key, Zx.prefs(c).getInt(key, 0) + e.frames.size()).apply();
        kick(c.getApplicationContext());
    }

    /** Получатель просит дослать части нашего сообщения mid: шлём только их, не больше MAX_RESEND раз. */
    static void onNack(Context c, String k, int mid, boolean[] missing) {
        Db db = Db.get(c);
        long[] o = db.outByMid(k, mid);
        Db.Chat ch = db.chat(k);
        if (o == null || ch == null) {
            log(c, "дозапрос #" + mid + ": такого сообщения нет (удалено?)");
            return;
        }
        if (o[1] >= MAX_RESEND) {
            log(c, "дозапрос #" + mid + ": уже досылали " + o[1] + " раза — хватит");
            return;
        }
        List<String> all = db.framesOf(o[0]);
        List<Integer> idx = new ArrayList<>();
        List<String> fr = new ArrayList<>();
        StringBuilder which = new StringBuilder();
        for (int i = 0; i < missing.length && i < all.size(); i++)
            if (missing[i] && all.get(i) != null) {
                idx.add(i);
                fr.add(all.get(i));
                which.append(which.length() > 0 ? "," : "").append(i + 1);
            }
        if (fr.isEmpty()) {
            log(c, "дозапрос #" + mid + ": кадров уже нет в очереди");
            return;
        }
        db.addResend(o[0]);
        db.enqueueIdx(o[0], ch.phone, idx, fr);
        db.setStatus(o[0], Db.ST_SENDING, "досылаю части " + which);
        log(c, "msg " + o[0] + ": получатель просит части " + which + " — досылаю");
        Zx.notifyUi(c);
        kick(c.getApplicationContext());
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
        return sendPlainSplit(c, k, phone, text, 0);
    }

    public static long sendPlainSplit(Context c, String k, String phone, String text, long at) {
        List<String> parts = splitPlain(text);
        long id = Db.get(c).insertMsg(k, true, text, System.currentTimeMillis(), Db.ST_SENDING, parts.size(), parts.size(), Db.KIND_SMS, null);
        Db.get(c).enqueue(id, phone, parts);
        markLater(c, id, at);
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

    private static long queue(Context c, long id, String phone, ZxCodec.Encoded e) {
        return queue(c, id, phone, e, 0);
    }

    private static long queue(Context c, long id, String phone, ZxCodec.Encoded e, long at) {
        Db.get(c).enqueue(id, phone, e.frames);
        Db.get(c).setMid(id, e.mid);
        markLater(c, id, at);
        log(c, "msg " + id + ": в очереди " + e.frames.size() + " SMS → " + phone);
        Zx.notifyUi(c);
        kick(c.getApplicationContext());
        return id;
    }

    // ---------------- обработчик очереди ----------------
    /** Запустить/продолжить отправку. Можно вызывать сколько угодно раз. */
    /** Раньше этого времени следующую SMS не отдаём, кто бы ни позвал kick (экран, новое сообщение, будильник). */
    private static long notBefore;
    private static Context appCtx;
    private static final Runnable KICK = () -> {
        if (appCtx != null) kick(appCtx);
    };

    /** Следующая SMS очереди — не раньше чем через ms. */
    private static void pause(Context c, long ms) {
        appCtx = c.getApplicationContext();
        notBefore = System.currentTimeMillis() + ms;
        H.removeCallbacks(KICK);
        H.postDelayed(KICK, ms);
    }

    public static synchronized void kick(Context c) {
        final Context app = c.getApplicationContext();
        long wait = notBefore - System.currentTimeMillis();
        if (wait > 0) { // пауза между SMS ещё идёт — не сокращаем её
            appCtx = app;
            H.removeCallbacks(KICK);
            H.postDelayed(KICK, wait + 50);
            return;
        }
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
            wake(app, db.nextWake());
            return;
        }
        transmit(app, f);
    }

    /** Будильник для отложенных частей: сработает и при закрытом приложении (неточно — в пределах минут). */
    private static void wake(Context c, long at) {
        android.app.AlarmManager am = (android.app.AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Intent i = new Intent(ACTION_WAKE).setClass(c, StatusReceiver.class);
        PendingIntent pi = PendingIntent.getBroadcast(c, 0x2A7E, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        if (at <= 0) {
            am.cancel(pi);
            return;
        }
        am.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, at, pi);
        H.postDelayed(() -> kick(c), Math.max(1000, at - System.currentTimeMillis() + 500)); // пока приложение живо — точнее
    }

    private static void transmit(Context c, Db.OutFrame f) {
        Db db = Db.get(c);
        // отложенное сообщение пошло — убрать «⏰»
        db.getWritableDatabase().execSQL("UPDATE msgs SET err=NULL WHERE id=? AND err LIKE ?", new Object[]{f.msgId, Db.LATER + "%"});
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
            boolean noNet = resultCode == SmsManager.RESULT_ERROR_NO_SERVICE || resultCode == SmsManager.RESULT_ERROR_RADIO_OFF;
            Db.Msg m = f.msgId >= 0 ? db.msg(f.msgId) : null;
            if (noNet && (m == null || System.currentTimeMillis() - m.ts < NET_WAIT_MS)) {
                // нет сети — не ошибка: ждём её и пробуем снова, пока не появится (до суток)
                db.later(f.id, System.currentTimeMillis() + NET_RETRY_MS, f.tries);
                if (m != null) db.setStatus(f.msgId, Db.ST_SENDING, "ЖДУ СЕТЬ");
                Zx.notifyUi(c);
                pause(c, GAP_MS);
                return;
            }
            slowDown(resultCode);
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
        long now = System.currentTimeMillis();
        burst = now - lastSentAt < 60_000 ? burst + 1 : 1;
        lastSentAt = now;
        penalty = penalty < 2000 ? 0 : penalty / 2;
        // в «Отправленные» общей переписки (если ZX-SMS — основное приложение): один раз и расшифровкой, а не кадрами
        Db.Msg m = db.msg(f.msgId);
        if (m != null && m.sent >= m.parts) SmsStore.insertSent(c, f.phone, Zx.readable(m.kind, m.text));
        log(c, "msg " + f.msgId + " часть " + (f.idx + 1) + ": 0 OK");
        Zx.notifyUi(c);
        long g = gap(c);
        if (g > 3000) log(c, "пауза " + g / 1000 + " с перед следующей SMS");
        pause(c, g);
    }

    private static void failAttempt(Context c, Db.OutFrame f, String why) {
        Db db = Db.get(c);
        int tries = f.tries + 1;
        if (tries < MAX_TRIES) {
            db.setOut(f.id, Db.Q_PENDING, tries, 0);
            db.setStatus(f.msgId, Db.ST_SENDING, "повтор " + tries + ": " + why);
            pause(c, 3000L * tries + penalty);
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
