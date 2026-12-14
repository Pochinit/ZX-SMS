package ru.pokrova.zxsms;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;

/** Локальная база: чаты, сообщения, очередь отправки, недособранные части, записная книжка ZX. */
public final class Db extends SQLiteOpenHelper {

    public static final int ST_SENDING = 0, ST_SENT = 1, ST_DELIVERED = 2, ST_ERROR = -1, ST_IN = 3, ST_READ = 4;
    public static final int KIND_TEXT = 0, KIND_IMAGE = 1, KIND_FORMULA = 2, KIND_VOICE = 3, KIND_BEACON = 4, KIND_SMS = 5;
    public static final int Q_PENDING = 0, Q_INFLIGHT = 1, Q_DONE = 2, Q_FAILED = 3;

    private static Db inst;

    public static synchronized Db get(Context c) {
        if (inst == null) inst = new Db(c.getApplicationContext());
        return inst;
    }

    private Db(Context c) {
        super(c, "zxsms.db", null, 3);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE chats(k TEXT PRIMARY KEY, phone TEXT, name TEXT, last_ts INTEGER DEFAULT 0, last_text TEXT, unread INTEGER DEFAULT 0)");
        db.execSQL("CREATE TABLE msgs(id INTEGER PRIMARY KEY AUTOINCREMENT, k TEXT, out INTEGER, text TEXT, ts INTEGER, status INTEGER, parts INTEGER, plain INTEGER, sent_cnt INTEGER DEFAULT 0, deliv_cnt INTEGER DEFAULT 0, kind INTEGER DEFAULT 0, data TEXT)");
        db.execSQL("CREATE INDEX msgs_k ON msgs(k, ts)");
        db.execSQL("CREATE TABLE frags(sender TEXT, mid INTEGER, idx INTEGER, total INTEGER, bits TEXT, ts INTEGER, PRIMARY KEY(sender, mid, idx))");
        createV3(db);
    }

    private static void createV3(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS outbox(id INTEGER PRIMARY KEY AUTOINCREMENT, msg_id INTEGER, idx INTEGER, frame TEXT, phone TEXT, tries INTEGER DEFAULT 0, state INTEGER DEFAULT 0, sub_left INTEGER DEFAULT 0, ts INTEGER DEFAULT 0)");
        db.execSQL("CREATE TABLE IF NOT EXISTS contacts(k TEXT PRIMARY KEY, phone TEXT, name TEXT, platform INTEGER DEFAULT -1, ver INTEGER DEFAULT 0, last_seen INTEGER DEFAULT 0, zx INTEGER DEFAULT 0)");
        // 3.8: номер сообщения в кадрах (для «прочитано» и дозапроса), отметка «прочитано отправлено»,
        // сколько раз дослано, возможности собеседника, время отложенной отправки
        for (String alter : new String[]{"msgs ADD COLUMN err TEXT", "msgs ADD COLUMN mid INTEGER DEFAULT -1",
                "msgs ADD COLUMN ack INTEGER DEFAULT 0", "msgs ADD COLUMN resend INTEGER DEFAULT 0",
                "contacts ADD COLUMN caps INTEGER DEFAULT 0", "outbox ADD COLUMN not_before INTEGER DEFAULT 0",
                // 3.13: папка, выбранная вручную, и автоматическая (для обычных SMS)
                "chats ADD COLUMN folder TEXT", "chats ADD COLUMN auto TEXT"}) {
            try {
                db.execSQL("ALTER TABLE " + alter);
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int o, int n) {
        if (o < 2) {
            db.execSQL("ALTER TABLE msgs ADD COLUMN kind INTEGER DEFAULT 0");
            db.execSQL("ALTER TABLE msgs ADD COLUMN data TEXT");
        }
        if (o < 3) createV3(db);
    }

    @Override
    public void onOpen(SQLiteDatabase db) {
        super.onOpen(db);
        createV3(db); // на случай свежей установки v3 — колонка err
    }

    // ---------------- модели ----------------
    public static final class Chat {
        public String k, phone, name, lastText, folder, auto;
        public long lastTs;
        public int unread;

        public String title() {
            if (Zx.isAuthor(k)) return Zx.AUTHOR_NAME;
            return name != null && !name.isEmpty() ? name : phone;
        }

        /** Вторая строка под именем: номер, а у автора — подпись без номера. */
        public String sub() {
            return Zx.isAuthor(k) ? "АВТОР ZX-SMS" : phone;
        }
    }

    public static final class Msg {
        public long id, ts;
        public boolean out;
        public String text, data, err;
        public int status, parts, plain, kind, sent, mid = -1;

        /** Отложенная отправка: ещё ни одна часть не ушла и стоит время. */
        public boolean scheduled() {
            return out && status == ST_SENDING && err != null && err.startsWith(LATER);
        }
    }

    /** Начало пометки отложенного сообщения в поле err. */
    public static final String LATER = "⏰";

    public static final class Contact {
        public String k, phone, name;
        public int platform, ver;
        public long lastSeen;
        public boolean zx;

        public String title() {
            return name != null && !name.isEmpty() ? name : phone;
        }
    }

    public static final class OutFrame {
        public long id, msgId, ts;
        public int idx, tries, state, subLeft;
        public String frame, phone;
    }

    // ---------------- чаты ----------------
    public synchronized void ensureChat(String k, String phone, String name) {
        SQLiteDatabase db = getWritableDatabase();
        Cursor c = db.rawQuery("SELECT name FROM chats WHERE k=?", new String[]{k});
        boolean exists = c.moveToFirst();
        String oldName = exists ? c.getString(0) : null;
        c.close();
        if (!exists) {
            ContentValues v = new ContentValues();
            v.put("k", k);
            v.put("phone", phone);
            v.put("name", name != null ? name : contactName(k));
            v.put("last_ts", System.currentTimeMillis());
            v.put("last_text", "");
            db.insert("chats", null, v);
        } else if (name != null && !name.isEmpty() && (oldName == null || oldName.isEmpty())) {
            ContentValues v = new ContentValues();
            v.put("name", name);
            db.update("chats", v, "k=?", new String[]{k});
        }
    }

    private String contactName(String k) {
        Cursor c = getReadableDatabase().rawQuery("SELECT name FROM contacts WHERE k=?", new String[]{k});
        String n = c.moveToFirst() ? c.getString(0) : null;
        c.close();
        return n;
    }

    public synchronized void rename(String k, String name) {
        ContentValues v = new ContentValues();
        v.put("name", name);
        getWritableDatabase().update("chats", v, "k=?", new String[]{k});
        getWritableDatabase().update("contacts", v, "k=?", new String[]{k});
    }

    public synchronized Chat chat(String k) {
        Cursor c = getReadableDatabase().rawQuery("SELECT k,phone,name,last_ts,last_text,unread,folder,auto FROM chats WHERE k=?", new String[]{k});
        Chat ch = c.moveToFirst() ? readChat(c) : null;
        c.close();
        return ch;
    }

    public synchronized List<Chat> chats() {
        List<Chat> list = new ArrayList<>();
        Cursor c = getReadableDatabase().rawQuery("SELECT k,phone,name,last_ts,last_text,unread,folder,auto FROM chats ORDER BY last_ts DESC", null);
        while (c.moveToNext()) list.add(readChat(c));
        c.close();
        return list;
    }

    private static Chat readChat(Cursor c) {
        Chat ch = new Chat();
        ch.k = c.getString(0);
        ch.phone = c.getString(1);
        ch.name = c.getString(2);
        ch.lastTs = c.getLong(3);
        ch.lastText = c.getString(4);
        ch.unread = c.getInt(5);
        ch.folder = c.getString(6);
        ch.auto = c.getString(7);
        return ch;
    }

    // ---------------- папки, имена, хранение ----------------

    /** Ручная папка (null — снова автоматически). */
    public synchronized void setFolder(String k, String folder) {
        ContentValues v = new ContentValues();
        v.put("folder", folder);
        getWritableDatabase().update("chats", v, "k=?", new String[]{k});
    }

    public synchronized void setAuto(String k, String auto) {
        ContentValues v = new ContentValues();
        v.put("auto", auto);
        getWritableDatabase().update("chats", v, "k=?", new String[]{k});
    }

    /** Знакомый: автор, есть в книге ZX-SMS, есть имя (своё или из телефонной книги) или ему писали сами. */
    public synchronized boolean known(String k) {
        if (Zx.isAuthor(k)) return true;
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery("SELECT (SELECT COUNT(*) FROM contacts WHERE k=?) + (SELECT COUNT(*) FROM msgs WHERE k=? AND out=1)"
                + " + (SELECT COUNT(*) FROM chats WHERE k=? AND name IS NOT NULL AND name<>'' AND name<>phone)", new String[]{k, k, k});
        boolean r = c.moveToFirst() && c.getInt(0) > 0;
        c.close();
        return r;
    }

    /** Имя из телефонной книги — только туда, где имени ещё нет (своё переименование не трогаем). true — записали. */
    public synchronized boolean setNameIfEmpty(String k, String name) {
        if (name == null || name.isEmpty()) return false;
        ContentValues v = new ContentValues();
        v.put("name", name);
        String w = "k=? AND (name IS NULL OR name='' OR name=phone)";
        int n = getWritableDatabase().update("chats", v, w, new String[]{k});
        n += getWritableDatabase().update("contacts", v, w, new String[]{k});
        return n > 0;
    }

    /** Ключ и номер всех чатов и контактов — для сверки с телефонной книгой. */
    public synchronized List<String[]> allNumbers() {
        List<String[]> list = new ArrayList<>();
        Cursor c = getReadableDatabase().rawQuery("SELECT k,phone FROM chats UNION SELECT k,phone FROM contacts", null);
        while (c.moveToNext()) list.add(new String[]{c.getString(0), c.getString(1)});
        c.close();
        return list;
    }

    /** Собеседники с ZX-SMS (присылали кадры), которых ещё нет в книге — для автодобавления. */
    public synchronized boolean isZx(String k) {
        Cursor c = getReadableDatabase().rawQuery("SELECT zx FROM contacts WHERE k=?", new String[]{k});
        boolean r = c.moveToFirst() && c.getInt(0) == 1;
        c.close();
        return r;
    }

    private static final String BOX = "COALESCE(folder, auto, 'main')";

    /**
     * Удалить сообщения старше cut в чатах из папок boxes. Не трогает автора и неотправленные/отложенные исходящие.
     * Пустые чаты удаляются (кроме тех, что в книге, и СПАМА — чтобы номер остался в спаме).
     */
    public synchronized int deleteOlder(long cut, String[] boxes) {
        if (boxes.length == 0) return 0;
        StringBuilder in = new StringBuilder();
        for (int i = 0; i < boxes.length; i++) in.append(i == 0 ? "?" : ",?");
        SQLiteDatabase db = getWritableDatabase();
        String[] args = new String[boxes.length + 1];
        args[0] = String.valueOf(cut);
        System.arraycopy(boxes, 0, args, 1, boxes.length);
        int n = db.delete("msgs", "ts<? AND NOT (out=1 AND status=" + ST_SENDING + ") AND k IN (SELECT k FROM chats WHERE "
                + BOX + " IN (" + in + ") AND k<>'" + Zx.keyOf(Zx.AUTHOR_PHONE) + "')", args);
        if (n > 0) {
            db.execSQL("DELETE FROM chats WHERE " + BOX + " IN (" + in + ") AND " + BOX + "<>'spam'"
                    + " AND k NOT IN (SELECT DISTINCT k FROM msgs) AND k NOT IN (SELECT k FROM contacts)", boxes);
            db.execSQL("UPDATE chats SET last_text='', unread=0 WHERE k NOT IN (SELECT DISTINCT k FROM msgs)");
            db.execSQL("UPDATE chats SET unread=(SELECT COUNT(*) FROM msgs m WHERE m.k=chats.k AND m.out=0 AND m.status=" + ST_IN + ")"
                    + " WHERE unread > (SELECT COUNT(*) FROM msgs m WHERE m.k=chats.k AND m.out=0)");
        }
        return n;
    }

    public synchronized void clearUnread(String k) {
        ContentValues v = new ContentValues();
        v.put("unread", 0);
        getWritableDatabase().update("chats", v, "k=?", new String[]{k});
    }

    public synchronized void deleteChat(String k) {
        SQLiteDatabase db = getWritableDatabase();
        db.delete("msgs", "k=?", new String[]{k});
        db.delete("chats", "k=?", new String[]{k});
    }

    // ---------------- сообщения ----------------
    public synchronized long insertMsg(String k, boolean out, String text, long ts, int status, int parts, int plain) {
        return insertMsg(k, out, text, ts, status, parts, plain, KIND_TEXT, null);
    }

    public synchronized long insertMsg(String k, boolean out, String text, long ts, int status, int parts, int plain,
                                       int kind, String data) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues v = new ContentValues();
        v.put("k", k);
        v.put("out", out ? 1 : 0);
        v.put("text", text);
        v.put("ts", ts);
        v.put("status", status);
        v.put("parts", parts);
        v.put("plain", plain);
        v.put("kind", kind);
        v.put("data", data);
        long id = db.insert("msgs", null, v);
        String preview = kind == KIND_IMAGE ? "[КАРТИНКА]" : kind == KIND_FORMULA ? "[ФОРМУЛА] " + text
                : kind == KIND_VOICE ? "[ГОЛОС] " + text : kind == KIND_BEACON ? "[ВИЗИТКА] " + text : kind == KIND_SMS ? "SMS: " + text : text;
        db.execSQL("UPDATE chats SET last_ts=?, last_text=?, unread=unread+? WHERE k=?",
                new Object[]{ts, (out ? "> " : "") + preview, out ? 0 : 1, k});
        if (out) db.execSQL("UPDATE chats SET auto=NULL WHERE k=?", new Object[]{k}); // написали сами — знакомый, в ОБЩИЕ
        return id;
    }

    public synchronized List<Msg> msgs(String k) {
        List<Msg> list = new ArrayList<>();
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT id,out,text,ts,status,parts,plain,kind,data,err,sent_cnt,mid FROM msgs WHERE k=? ORDER BY ts, id", new String[]{k});
        while (c.moveToNext()) {
            Msg m = new Msg();
            m.id = c.getLong(0);
            m.out = c.getInt(1) == 1;
            m.text = c.getString(2);
            m.ts = c.getLong(3);
            m.status = c.getInt(4);
            m.parts = c.getInt(5);
            m.plain = c.getInt(6);
            m.kind = c.getInt(7);
            m.data = c.getString(8);
            m.err = c.getString(9);
            m.sent = c.getInt(10);
            m.mid = c.getInt(11);
            list.add(m);
        }
        c.close();
        return list;
    }

    public synchronized Msg msg(long id) {
        Cursor c = getReadableDatabase().rawQuery("SELECT k FROM msgs WHERE id=?", new String[]{String.valueOf(id)});
        String k = c.moveToFirst() ? c.getString(0) : null;
        c.close();
        if (k == null) return null;
        for (Msg m : msgs(k)) if (m.id == id) return m;
        return null;
    }

    public synchronized void setMid(long id, int mid) {
        getWritableDatabase().execSQL("UPDATE msgs SET mid=? WHERE id=?", new Object[]{mid, id});
    }

    /** Входящие от собеседника, о прочтении которых ещё не сообщили (номера сообщений), и отметить их. */
    public synchronized int[] takeUnacked(String k) {
        SQLiteDatabase db = getWritableDatabase();
        Cursor c = db.rawQuery("SELECT id, mid FROM msgs WHERE k=? AND out=0 AND mid>=0 AND ack=0 ORDER BY id DESC LIMIT 16", new String[]{k});
        List<Integer> mids = new ArrayList<>();
        while (c.moveToNext()) {
            mids.add(c.getInt(1));
            db.execSQL("UPDATE msgs SET ack=1 WHERE id=?", new Object[]{c.getLong(0)});
        }
        c.close();
        db.execSQL("UPDATE msgs SET ack=1 WHERE k=? AND out=0 AND ack=0", new Object[]{k}); // старые — уже не нужны
        int[] r = new int[mids.size()];
        for (int i = 0; i < r.length; i++) r[i] = mids.get(i);
        return r;
    }

    /** Собеседник прочитал наши сообщения с этими номерами (берём самое свежее с таким номером). */
    public synchronized int markRead(String k, int[] mids) {
        SQLiteDatabase db = getWritableDatabase();
        int n = 0;
        for (int mid : mids) {
            Cursor c = db.rawQuery("SELECT id FROM msgs WHERE k=? AND out=1 AND mid=? ORDER BY id DESC LIMIT 1", new String[]{k, String.valueOf(mid)});
            if (c.moveToFirst()) {
                db.execSQL("UPDATE msgs SET status=? WHERE id=? AND status<>?", new Object[]{ST_READ, c.getLong(0), ST_ERROR});
                n++;
            }
            c.close();
        }
        return n;
    }

    /** Наше сообщение с номером mid в чате (самое свежее) и сколько раз уже досылали: {id, resend} или null. */
    public synchronized long[] outByMid(String k, int mid) {
        Cursor c = getReadableDatabase().rawQuery("SELECT id, resend FROM msgs WHERE k=? AND out=1 AND mid=? ORDER BY id DESC LIMIT 1",
                new String[]{k, String.valueOf(mid)});
        long[] r = c.moveToFirst() ? new long[]{c.getLong(0), c.getLong(1)} : null;
        c.close();
        return r;
    }

    public synchronized void addResend(long id) {
        getWritableDatabase().execSQL("UPDATE msgs SET resend=resend+1 WHERE id=?", new Object[]{id});
    }

    /** Счётчик: {SMS отправлено, из них ZX-кадров, ZX-сообщений, сэкономлено SMS, принято SMS} с момента since. */
    public synchronized long[] stats(long since) {
        Cursor c = getReadableDatabase().rawQuery("SELECT "
                + "COALESCE(SUM(CASE WHEN out=1 AND status<>-1 THEN sent_cnt END),0),"
                + "COALESCE(SUM(CASE WHEN out=1 AND status<>-1 AND kind<>5 THEN sent_cnt END),0),"
                + "COALESCE(SUM(CASE WHEN out=1 AND status<>-1 AND kind<>5 THEN 1 END),0),"
                + "COALESCE(SUM(CASE WHEN out=1 AND status<>-1 AND kind IN (0,2) AND plain>parts THEN plain-parts END),0),"
                + "COALESCE(SUM(CASE WHEN out=0 THEN parts END),0) FROM msgs WHERE ts>=?", new String[]{String.valueOf(since)});
        long[] r = new long[5];
        if (c.moveToFirst()) for (int i = 0; i < 5; i++) r[i] = c.getLong(i);
        c.close();
        return r;
    }

    public synchronized void deleteMsg(long id) {
        getWritableDatabase().delete("msgs", "id=?", new String[]{String.valueOf(id)});
        getWritableDatabase().delete("outbox", "msg_id=?", new String[]{String.valueOf(id)});
    }

    public synchronized void setStatus(long id, int st, String err) {
        ContentValues v = new ContentValues();
        v.put("status", st);
        v.put("err", err);
        getWritableDatabase().update("msgs", v, "id=?", new String[]{String.valueOf(id)});
    }

    /** Часть сообщения ушла. */
    public synchronized void partSent(long id) {
        SQLiteDatabase db = getWritableDatabase();
        db.execSQL("UPDATE msgs SET sent_cnt=sent_cnt+1 WHERE id=?", new Object[]{id});
        db.execSQL("UPDATE msgs SET status=? WHERE id=? AND status=? AND sent_cnt>=parts", new Object[]{ST_SENT, id, ST_SENDING});
    }

    public synchronized void partDelivered(long id) {
        SQLiteDatabase db = getWritableDatabase();
        db.execSQL("UPDATE msgs SET deliv_cnt=deliv_cnt+1 WHERE id=?", new Object[]{id});
        db.execSQL("UPDATE msgs SET status=? WHERE id=? AND status IN (?,?) AND deliv_cnt>=parts",
                new Object[]{ST_DELIVERED, id, ST_SENT, ST_SENDING});
    }

    // ---------------- очередь отправки ----------------
    public synchronized void enqueue(long msgId, String phone, List<String> frames) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (int i = 0; i < frames.size(); i++) {
                ContentValues v = new ContentValues();
                v.put("msg_id", msgId);
                v.put("idx", i);
                v.put("frame", frames.get(i));
                v.put("phone", phone);
                db.insert("outbox", null, v);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    /** Дослать отдельные части (по просьбе получателя): те же кадры с их номерами. */
    public synchronized void enqueueIdx(long msgId, String phone, List<Integer> idx, List<String> frames) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (int i = 0; i < frames.size(); i++) {
                ContentValues v = new ContentValues();
                v.put("msg_id", msgId);
                v.put("idx", idx.get(i));
                v.put("frame", frames.get(i));
                v.put("phone", phone);
                db.insert("outbox", null, v);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private static OutFrame readOut(Cursor c) {
        OutFrame f = new OutFrame();
        f.id = c.getLong(0);
        f.msgId = c.getLong(1);
        f.idx = c.getInt(2);
        f.frame = c.getString(3);
        f.phone = c.getString(4);
        f.tries = c.getInt(5);
        f.state = c.getInt(6);
        f.subLeft = c.getInt(7);
        f.ts = c.getLong(8);
        return f;
    }

    private static final String OUT_COLS = "id,msg_id,idx,frame,phone,tries,state,sub_left,ts";

    public synchronized OutFrame inflight() {
        Cursor c = getReadableDatabase().rawQuery("SELECT " + OUT_COLS + " FROM outbox WHERE state=? ORDER BY id LIMIT 1", new String[]{String.valueOf(Q_INFLIGHT)});
        OutFrame f = c.moveToFirst() ? readOut(c) : null;
        c.close();
        return f;
    }

    public synchronized OutFrame nextPending() {
        Cursor c = getReadableDatabase().rawQuery("SELECT " + OUT_COLS + " FROM outbox WHERE state=? AND not_before<=? ORDER BY id LIMIT 1",
                new String[]{String.valueOf(Q_PENDING), String.valueOf(System.currentTimeMillis())});
        OutFrame f = c.moveToFirst() ? readOut(c) : null;
        c.close();
        return f;
    }

    /** Когда проснуться ради отложенных частей (0 — таких нет). */
    public synchronized long nextWake() {
        Cursor c = getReadableDatabase().rawQuery("SELECT MIN(not_before) FROM outbox WHERE state=? AND not_before>?",
                new String[]{String.valueOf(Q_PENDING), String.valueOf(System.currentTimeMillis())});
        long t = c.moveToFirst() ? c.getLong(0) : 0;
        c.close();
        return t;
    }

    /** Отложить (или отправить сейчас: when = 0) все ещё не ушедшие части сообщения. */
    public synchronized void schedule(long msgId, long when) {
        ContentValues v = new ContentValues();
        v.put("not_before", when);
        getWritableDatabase().update("outbox", v, "msg_id=? AND state=?", new String[]{String.valueOf(msgId), String.valueOf(Q_PENDING)});
    }

    /** Отложить одну часть (ждём сеть): попытку не тратим. */
    public synchronized void later(long rowId, long when, int tries) {
        ContentValues v = new ContentValues();
        v.put("state", Q_PENDING);
        v.put("tries", tries);
        v.put("sub_left", 0);
        v.put("not_before", when);
        v.put("ts", System.currentTimeMillis());
        getWritableDatabase().update("outbox", v, "id=?", new String[]{String.valueOf(rowId)});
    }

    /** Кадры уже отправленного сообщения по номерам частей (для дозапроса). */
    public synchronized List<String> framesOf(long msgId) {
        List<String> out = new ArrayList<>();
        Cursor c = getReadableDatabase().rawQuery("SELECT idx, frame, phone FROM outbox WHERE msg_id=? ORDER BY idx, id", new String[]{String.valueOf(msgId)});
        while (c.moveToNext()) {
            int idx = c.getInt(0);
            while (out.size() <= idx) out.add(null);
            if (out.get(idx) == null) out.set(idx, c.getString(1));
        }
        c.close();
        return out;
    }

    public synchronized OutFrame outFrame(long id) {
        Cursor c = getReadableDatabase().rawQuery("SELECT " + OUT_COLS + " FROM outbox WHERE id=?", new String[]{String.valueOf(id)});
        OutFrame f = c.moveToFirst() ? readOut(c) : null;
        c.close();
        return f;
    }

    public synchronized void setOut(long id, int state, int tries, int subLeft) {
        ContentValues v = new ContentValues();
        v.put("state", state);
        v.put("tries", tries);
        v.put("sub_left", subLeft);
        v.put("ts", System.currentTimeMillis());
        getWritableDatabase().update("outbox", v, "id=?", new String[]{String.valueOf(id)});
    }

    /** Остановить все оставшиеся части сообщения. */
    public synchronized void failRest(long msgId) {
        ContentValues v = new ContentValues();
        v.put("state", Q_FAILED);
        getWritableDatabase().update("outbox", v, "msg_id=? AND state IN (0,1)", new String[]{String.valueOf(msgId)});
    }

    public synchronized int queued() {
        Cursor c = getReadableDatabase().rawQuery("SELECT COUNT(*) FROM outbox WHERE state IN (0,1)", null);
        int n = c.moveToFirst() ? c.getInt(0) : 0;
        c.close();
        return n;
    }

    public synchronized void cleanOutbox() {
        getWritableDatabase().delete("outbox", "state IN (2,3) AND ts<?", new String[]{String.valueOf(System.currentTimeMillis() - 7L * 86400000)});
    }

    // ---------------- записная книжка ZX ----------------
    /** Отметить, что у абонента стоит ZX-SMS (пришёл кадр или визитка). */
    public synchronized void seenZx(String k, String phone, String name, int platform, int ver) {
        SQLiteDatabase db = getWritableDatabase();
        Cursor c = db.rawQuery("SELECT name FROM contacts WHERE k=?", new String[]{k});
        boolean exists = c.moveToFirst();
        String old = exists ? c.getString(0) : null;
        c.close();
        ContentValues v = new ContentValues();
        v.put("last_seen", System.currentTimeMillis());
        v.put("zx", 1);
        if (ver > 0) v.put("ver", ver);
        if (platform >= 0) v.put("platform", platform);
        if (name != null && !name.isEmpty() && (old == null || old.isEmpty())) v.put("name", name);
        if (exists) db.update("contacts", v, "k=?", new String[]{k});
        else {
            v.put("k", k);
            v.put("phone", phone);
            if (!v.containsKey("name")) v.put("name", chatName(k));
            db.insert("contacts", null, v);
        }
    }

    private String chatName(String k) {
        Cursor c = getReadableDatabase().rawQuery("SELECT name FROM chats WHERE k=?", new String[]{k});
        String n = c.moveToFirst() ? c.getString(0) : null;
        c.close();
        return n;
    }

    public synchronized void addContact(String k, String phone, String name) {
        ContentValues v = new ContentValues();
        v.put("k", k);
        v.put("phone", phone);
        v.put("name", name);
        getWritableDatabase().insertWithOnConflict("contacts", null, v, SQLiteDatabase.CONFLICT_IGNORE);
        getWritableDatabase().execSQL("UPDATE chats SET auto=NULL WHERE k=?", new Object[]{k}); // в книге — в ОБЩИЕ
        ContentValues u = new ContentValues();
        u.put("name", name);
        if (name != null && !name.isEmpty()) getWritableDatabase().update("contacts", u, "k=?", new String[]{k});
    }

    /** Уровень возможностей собеседника (0 — неизвестно или ZX-SMS до 3.8). */
    public synchronized int caps(String k) {
        Cursor c = getReadableDatabase().rawQuery("SELECT caps FROM contacts WHERE k=?", new String[]{k});
        int v = c.moveToFirst() ? c.getInt(0) : 0;
        c.close();
        return v;
    }

    public synchronized void setCaps(String k, int caps) {
        getWritableDatabase().execSQL("UPDATE contacts SET caps=? WHERE k=?", new Object[]{caps, k});
    }

    public synchronized void deleteContact(String k) {
        getWritableDatabase().delete("contacts", "k=?", new String[]{k});
    }

    public synchronized List<Contact> contacts() {
        List<Contact> list = new ArrayList<>();
        Cursor c = getReadableDatabase().rawQuery("SELECT k,phone,name,platform,ver,last_seen,zx FROM contacts ORDER BY zx DESC, last_seen DESC, name", null);
        while (c.moveToNext()) {
            Contact ct = new Contact();
            ct.k = c.getString(0);
            ct.phone = c.getString(1);
            ct.name = c.getString(2);
            ct.platform = c.getInt(3);
            ct.ver = c.getInt(4);
            ct.lastSeen = c.getLong(5);
            ct.zx = c.getInt(6) == 1;
            list.add(ct);
        }
        c.close();
        return list;
    }

    // ---------------- части входящих ----------------
    /** Сохраняет часть. Если собраны все — возвращает их по порядку и удаляет, иначе null. */
    public synchronized List<boolean[]> addFragment(String sender, ZxCodec.Frame f) {
        SQLiteDatabase db = getWritableDatabase();
        long now = System.currentTimeMillis();
        purgeStaleFrags(db, null);
        ContentValues v = new ContentValues();
        v.put("sender", sender);
        v.put("mid", f.msgId * 8 + f.version); // разные версии не смешиваем
        v.put("idx", f.index);
        v.put("total", f.total);
        v.put("bits", ZxCodec.bitsToString(f.payload));
        v.put("ts", now);
        db.insertWithOnConflict("frags", null, v, SQLiteDatabase.CONFLICT_REPLACE);
        String[] a = {sender, String.valueOf(f.msgId * 8 + f.version), String.valueOf(f.total)};
        Cursor c = db.rawQuery("SELECT idx,bits FROM frags WHERE sender=? AND mid=? AND total=? ORDER BY idx", a);
        boolean[][] parts = new boolean[f.total][];
        int got = 0;
        while (c.moveToNext()) {
            int idx = c.getInt(0);
            if (idx < f.total && parts[idx] == null) {
                parts[idx] = ZxCodec.stringToBits(c.getString(1));
                got++;
            }
        }
        c.close();
        if (got < f.total) return null;
        db.delete("frags", "sender=? AND mid=? AND total=?", a);
        List<boolean[]> list = new ArrayList<>();
        for (boolean[] p : parts) list.add(p);
        return list;
    }

    /** Недособранное сообщение: сколько частей пришло из скольких и когда последняя. */
    public static final class Pending {
        public int got, total, mid;
        public long last;
        public boolean[] have;

        /** Пора дозапрашивать: последняя часть пришла больше 3 минут назад. */
        public boolean stale() {
            return System.currentTimeMillis() - last > 3 * 60_000L;
        }
    }

    /** Сколько ждать недостающие части: SMS иногда задерживаются, но не на двое суток. */
    public static final long FRAG_TTL = 2L * 24 * 3600 * 1000;

    /**
     * Недособранные сообщения собеседника (свежие первыми). Заодно выбрасывает те, к которым части
     * не приходили дольше FRAG_TTL: отправитель мог удалить сообщение, и остальные части не придут никогда.
     */
    public synchronized List<Pending> pending(String sender) {
        SQLiteDatabase db = getWritableDatabase();
        purgeStaleFrags(db, sender);
        List<Pending> out = new ArrayList<>();
        Cursor c = db.rawQuery("SELECT COUNT(DISTINCT idx), total, MAX(ts), mid FROM frags WHERE sender=? GROUP BY mid, total ORDER BY MAX(ts) DESC",
                new String[]{sender});
        while (c.moveToNext()) {
            Pending p = new Pending();
            p.got = c.getInt(0);
            p.total = c.getInt(1);
            p.last = c.getLong(2);
            p.mid = c.getInt(3); // msgId*8 + версия
            out.add(p);
        }
        c.close();
        for (Pending p : out) {
            p.have = new boolean[p.total];
            Cursor q = db.rawQuery("SELECT idx FROM frags WHERE sender=? AND mid=? AND total=?",
                    new String[]{sender, String.valueOf(p.mid), String.valueOf(p.total)});
            while (q.moveToNext()) if (q.getInt(0) < p.total) p.have[q.getInt(0)] = true;
            q.close();
        }
        return out;
    }

    /**
     * Убрать группы частей, к которым давно ничего не приходило (срок — от последней части группы, а не от первой).
     * sender == null — у всех собеседников. Ключ группы — mid*64+total (total <= 32; без row values: SQLite в Android 6 их не знает).
     */
    private void purgeStaleFrags(SQLiteDatabase db, String sender) {
        Long edge = System.currentTimeMillis() - FRAG_TTL; // числом: строковый параметр SQLite сравнил бы как текст
        if (sender == null) {
            db.execSQL("DELETE FROM frags WHERE sender||':'||(mid*64+total) IN "
                    + "(SELECT sender||':'||(mid*64+total) FROM frags GROUP BY sender, mid, total HAVING MAX(ts) < ?)", new Object[]{edge});
        } else {
            db.execSQL("DELETE FROM frags WHERE sender=? AND mid*64+total IN "
                    + "(SELECT mid*64+total FROM frags WHERE sender=? GROUP BY mid, total HAVING MAX(ts) < ?)", new Object[]{sender, sender, edge});
        }
    }

    /** Отбросить все недособранные сообщения собеседника (по просьбе человека). */
    public synchronized void dropPending(String sender) {
        getWritableDatabase().delete("frags", "sender=?", new String[]{sender});
    }
}
