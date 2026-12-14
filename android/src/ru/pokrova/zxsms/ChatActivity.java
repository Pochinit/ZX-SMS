package ru.pokrova.zxsms;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class ChatActivity extends Activity {

    private static final int REQ_IMG = 5;
    private static final int[] PART_CHOICES = {1, 2, 4, 8, 16};
    private static final int REQ_MIC = 7, REQ_PHONE = 8, REQ_GEO = 9;

    private String k;
    /** Ключ чата, открытого на экране (null — ни один): входящее в него не поднимает уведомление. */
    static volatile String openChat;
    private Db.Chat chat;
    private final List<Db.Msg> msgs = new ArrayList<>();
    private final android.util.LruCache<Long, Bitmap> fcache = new android.util.LruCache<>(40);
    private MsgAdapter adapter;
    private ListView list;
    private ZxInput input;
    private Avatar.AvatarView avatar;
    private TextView stats, report, pending, sendBtn;
    private final Handler h = new Handler(Looper.getMainLooper());
    /** Собеседник с ZX-SMS 3.8+ (обновляется в refresh): читает новые форматы / отвечает на служебные. */
    private boolean peerNew, peerSvc;
    private int peerCaps;
    private static boolean dictWarm;
    /** «Прочитано» уходит пачкой: через 15 с после последнего входящего (одна SMS вместо нескольких). */
    private final Runnable readAck = this::sendReadAck;
    private static final long READ_DELAY_MS = 15_000;

    private final BroadcastReceiver upd = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            refresh();
        }
    };

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Zx.window(this);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        k = getIntent().getStringExtra("k");
        chat = k == null ? null : Db.get(this).chat(k);
        if (chat == null) {
            finish();
            return;
        }

        LinearLayout root = Zx.paper(this, Zx.BLUE);

        TextView back = Zx.button(this, "<", Zx.YELLOW, Zx.BLACK);
        back.setOnClickListener(v -> finish());
        avatar = Avatar.view(this, k, chat.title(), 40);
        avatar.setOnClickListener(v -> Avatar.menu(this, k, chat.title(), () -> avatar.bind(k, chat.title())));
        root.addView(Zx.header(this, back, avatar, chat.title(), chat.sub()));

        FrameLayout box = new FrameLayout(this);
        box.setBackgroundColor(Zx.BLACK);
        LinearLayout.LayoutParams bl = Zx.lp(-1, 0, 1);
        bl.topMargin = Zx.dp(this, 6);
        root.addView(box, bl);

        list = new ListView(this);
        list.setDivider(null);
        list.setStackFromBottom(true);
        list.setTranscriptMode(AbsListView.TRANSCRIPT_MODE_ALWAYS_SCROLL);
        list.setSelector(Zx.solid(0));
        int lp = Zx.dp(this, 8);
        list.setPadding(lp, lp, lp, lp);
        list.setClipToPadding(false);
        adapter = new MsgAdapter();
        list.setAdapter(adapter);
        box.addView(list, new FrameLayout.LayoutParams(-1, -1));
        list.setOnItemLongClickListener((p, v, pos, id) -> {
            msgMenu(msgs.get(pos));
            return true;
        });

        // недособранное сообщение: строка под перепиской (не поверх картинок), по нажатию — подробности
        pending = Zx.text(this, "", 8, Zx.BLACK);
        pending.setBackgroundColor(Zx.B_YELLOW);
        int pp = Zx.dp(this, 8);
        pending.setPadding(pp, pp, pp, pp);
        pending.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams pl = Zx.lp(-1, -2, 0);
        pl.topMargin = Zx.dp(this, 6);
        root.addView(pending, pl);
        pending.setVisibility(View.GONE);
        pending.setOnClickListener(v -> pendingDialog());

        // строка статистики
        stats = Zx.text(this, "", 8, Zx.B_YELLOW);
        stats.setBackgroundColor(Zx.BLACK);
        int sp = Zx.dp(this, 8);
        stats.setPadding(sp, sp, sp, sp);
        LinearLayout.LayoutParams sl = Zx.lp(-1, -2, 0);
        sl.topMargin = Zx.dp(this, 6);
        root.addView(stats, sl);

        // панель: [IMG] [f(x)] [MIC] [ВИЗ]
        LinearLayout tools = new LinearLayout(this);
        tools.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams tl = Zx.lp(-1, -2, 0);
        tl.topMargin = Zx.dp(this, 6);
        root.addView(tools, tl);
        String[][] tb = {{"IMG", "c"}, {"f(x)", "g"}, {"MIC", "m"}, {":)", "w"}, {"ГДЕ", "r"}, {"ВИЗ", "y"}};
        for (int ti = 0; ti < tb.length; ti++) {
            String col = tb[ti][1];
            TextView b = Zx.button(this, tb[ti][0], col.equals("c") ? Zx.CYAN : col.equals("g") ? Zx.GREEN : col.equals("m") ? Zx.MAGENTA
                            : col.equals("w") ? Zx.WHITE : col.equals("r") ? Zx.RED : Zx.YELLOW,
                    col.equals("m") || col.equals("r") ? Zx.B_WHITE : Zx.BLACK);
            // по 4 dp с боков + 4 dp справа под тень: надпись по центру лица кнопки
            b.setPadding(Zx.dp(this, 4), b.getPaddingTop(), Zx.dp(this, 8), b.getPaddingBottom());
            final int which = ti;
            b.setOnClickListener(v -> tool(which));
            LinearLayout.LayoutParams bl2 = Zx.lp(0, -2, 1);
            if (ti > 0) bl2.leftMargin = Zx.dp(this, 6);
            tools.addView(b, bl2);
        }

        Zx.fitRow(tools);

        // ввод [ПУСК]
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.BOTTOM);
        LinearLayout.LayoutParams rl = Zx.lp(-1, -2, 0);
        rl.topMargin = Zx.dp(this, 6);
        root.addView(row, rl);

        input = new ZxInput(this);
        input.setHint(Zx.modern(this) ? "Сообщение" : "  ТЕКСТ СООБЩЕНИЯ");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | InputType.TYPE_TEXT_FLAG_AUTO_CORRECT);
        input.setMaxLines(6);
        input.setMinHeight(Zx.dp(this, 56));
        input.setTextColor(Zx.B_WHITE);
        input.setHintTextColor(Zx.HINT);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        input.setBackground(Zx.block(this, Zx.BLACK, false));
        int ip = Zx.dp(this, 12);
        input.setPadding(ip, ip, ip, ip);
        row.addView(input, Zx.lp(0, -2, 1));

        sendBtn = Zx.button(this, "ПУСК", Zx.RED, Zx.B_WHITE);
        sendBtn.setMinWidth(Zx.dp(this, 84));
        LinearLayout.LayoutParams sbl = Zx.lp(-2, -2, 0);
        sbl.leftMargin = Zx.dp(this, 6);
        row.addView(sendBtn, sbl);
        sendBtn.setOnClickListener(v -> send());
        sendBtn.setOnLongClickListener(v -> {
            moreSendModes();
            return true;
        });

        // строка отчёта, как у Спектрума: "0 OK, 0:1"
        report = Zx.text(this, "", 8, Zx.BLACK);
        report.setBackgroundColor(Zx.WHITE);
        report.setPadding(sp, sp / 2, sp, sp / 2);
        LinearLayout.LayoutParams repl = Zx.lp(-1, -2, 0);
        repl.topMargin = Zx.dp(this, 6);
        root.addView(report, repl);
        report.setVisibility(View.GONE);

        input.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}

            public void onTextChanged(CharSequence s, int a, int b, int c) {}

            public void afterTextChanged(Editable e) {
                Zx.smileSpans(ChatActivity.this, e, input.getTextSize()); // смайлики сразу картинкой
                updateStats();
            }
        });

        setContentView(root);
        String pre = getIntent().getStringExtra("body"); // текст из чужого приложения (sms:...?body=)
        if (pre != null) input.setText(pre);
        else {
            String draft = Zx.prefs(this).getString("draft_" + k, null); // черновик: не теряем набранное
            if (draft != null) {
                input.setText(draft);
                input.setSelection(input.getText().length());
            }
        }
        applyInputFont();
        updateStats();
    }

    /** Черновик на каждого абонента: сохраняется при уходе из чата (назад, свайп, другое окно). */
    private void saveDraft() {
        if (input == null) return;
        String t = input.getText().toString();
        android.content.SharedPreferences.Editor e = Zx.prefs(this).edit();
        if (t.trim().isEmpty()) e.remove("draft_" + k);
        else e.putString("draft_" + k, t);
        e.apply();
    }

    static String draft(Context c, String k) {
        return Zx.prefs(c).getString("draft_" + k, null);
    }

    private void applyInputFont() {
        if (Zx.pixelMessages(this)) {
            input.setTypeface(Zx.font(this));
            input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            input.setLineSpacing(0, 1.4f);
        } else {
            input.setTypeface(Typeface.DEFAULT);
            input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        }
        Zx.smileSpans(this, input.getText(), input.getTextSize()); // размер картинок — под новый шрифт
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        h.removeCallbacksAndMessages(null);
    }

    @Override
    protected void onResume() {
        super.onResume();
        openChat = k;
        resumed = true;
        IntentFilter f = new IntentFilter(Zx.ACTION_UPDATE);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(upd, f, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(upd, f);
        Notifier.cancel(this, k);
        SmsStore.markReadAsync(this, k); // ZX-кадры и SMS этого абонента — прочитаны (если ZX-SMS основное)
        Sender.kick(this);
        refresh();
        unicodeHint();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (k.equals(openChat)) openChat = null;
        resumed = false;
        saveDraft();
        if (readAckPending) {
            h.removeCallbacks(readAck);
            sendReadAck();
        }
        try {
            unregisterReceiver(upd);
        } catch (Exception ignored) {
        }
    }

    private void unicodeHint() {
        if (!Zx.prefs(this).getBoolean("unicodeWarn", false) || Zx.prefs(this).getBoolean("unicodeWarnShown", false)) return;
        Zx.prefs(this).edit().putBoolean("unicodeWarnShown", true).apply();
        new ZxDialog(this).setTitle("ТЕЛЕФОН ШЛЁТ SMS В ЮНИКОДЕ")
                .setMessage("Ваша прошивка кодирует ZX-кадры в Юникоде, поэтому каждая ZX-SMS уходит как 3 обычных (дороже).\n\n"
                        + "Исправить: Сообщения → Настройки → Дополнительно → «Кодировка SMS» / «Режим ввода» → «GSM-алфавит» или «Автоматически». "
                        + "Сообщения всё равно доходят — ZX-SMS их склеит.")
                .setPositiveButton("ПОНЯТНО", null).show();
    }

    private void refresh() {
        Db db = Db.get(this);
        db.clearUnread(k);
        int caps = db.caps(k);
        peerNew = (caps & ZxCodec.CAP_NEW) != 0;
        peerSvc = (caps & ZxCodec.CAP_SVC) != 0;
        peerCaps = caps;
        if ((caps & ZxCodec.CAP_DICT) != 0 && !dictWarm) { // словарь и модель — заранее, чтобы набор не подтормаживал
            dictWarm = true;
            final Context app = getApplicationContext();
            new Thread(() -> Zx.codec(app).dictBitLength("привет")).start();
        }
        msgs.clear();
        msgs.addAll(db.msgs(k));
        adapter.notifyDataSetChanged();
        List<Db.Pending> pend = db.pending(k);
        pending.setVisibility(pend.isEmpty() ? View.GONE : View.VISIBLE);
        if (!pend.isEmpty()) {
            Db.Pending p = pend.get(0);
            pending.setText("ПРИНЯТО " + p.got + " ИЗ " + p.total + " ЧАСТЕЙ • "
                    + (p.stale() ? "ДОЗАПРОСИТЬ?" : "ЖДУ ОСТАЛЬНЫЕ")
                    + (pend.size() > 1 ? " (+" + (pend.size() - 1) + ")" : "") + " • ПОДРОБНЕЕ");
        }
        // «прочитано»: только если включено и собеседник его понимает
        if (peerSvc && readReceipts(this) && isResumedNow()) {
            for (Db.Msg m : msgs)
                if (!m.out && m.mid >= 0 && m.ts > System.currentTimeMillis() - 7L * 86400000) {
                    h.removeCallbacks(readAck);
                    h.postDelayed(readAck, READ_DELAY_MS);
                    readAckPending = true;
                    break;
                }
        }
    }

    private boolean resumed;

    private boolean isResumedNow() {
        return resumed;
    }

    /** Настройка «ОТЧЁТ О ПРОЧТЕНИИ» (стоит 1 SMS на пачку прочитанных; по умолчанию выключена). */
    static boolean readReceipts(Context c) {
        return Zx.prefs(c).getBoolean("readReceipts", false);
    }

    private boolean readAckPending;

    private void sendReadAck() {
        readAckPending = false;
        if (!readReceipts(this) || !peerSvc) return;
        final Context app = getApplicationContext();
        final String phone = chat.phone, key = k;
        new Thread(() -> {
            int[] mids = Db.get(app).takeUnacked(key);
            if (mids.length > 0) Sender.sendRead(app, phone, mids);
        }).start();
    }

    /** Что с недособранным сообщением и как от него избавиться. */
    private void pendingDialog() {
        List<Db.Pending> pend = Db.get(this).pending(k);
        if (pend.isEmpty()) {
            refresh();
            return;
        }
        StringBuilder sb = new StringBuilder();
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("dd.MM HH:mm", java.util.Locale.US);
        for (Db.Pending p : pend)
            sb.append("• ").append(p.got).append(" из ").append(p.total).append(" частей, последняя — ").append(f.format(new java.util.Date(p.last))).append('\n');
        sb.append("\nОстальные части ещё могут прийти: SMS иногда задерживаются, особенно если телефон был без сети. ")
                .append("Если отправитель удалил сообщение или передумал, они не придут — такие части сами исчезнут через ")
                .append(Db.FRAG_TTL / 3600000 / 24).append(" суток после последней.");
        final Db.Pending p0 = pend.get(0);
        final boolean canAsk = (p0.mid & 7) == ZxCodec.VERSION;
        if (canAsk) sb.append("\n\nДОЗАПРОСИТЬ — одна SMS собеседнику: его ZX-SMS (3.8 и новее) сама дошлёт только недостающие части"
                + (peerSvc ? "." : ". Если у него версия старше или ZX-SMS на iPhone — дозапрос не сработает."));
        AlertDialog.Builder b = new ZxDialog(this).setTitle("ПРИШЛО НЕ ЦЕЛИКОМ").setMessage(sb.toString())
                .setNeutralButton("ЖДАТЬ", null);
        if (canAsk) b.setPositiveButton("ДОЗАПРОСИТЬ", (d, w) -> {
            if (!canSend()) return;
            boolean[] miss = new boolean[p0.total];
            for (int i = 0; i < p0.total; i++) miss[i] = !p0.have[i];
            Sender.sendNack(this, chat.phone, p0.mid >> 3, p0.total, miss);
            showReport("0 OK — ПОПРОСИЛ ДОСЛАТЬ " + (p0.total - p0.got) + " ЧАСТ.");
        });
        b.setNegativeButton("ОТБРОСИТЬ", (d, w) -> {
                    Db.get(this).dropPending(k);
                    refresh();
                    showReport("0 OK — НЕДОСОБРАННОЕ ОТБРОШЕНО");
                }).show();
    }

    private void updateStats() {
        String t = input.getText().toString();
        if (t.isEmpty()) {
            stats.setText("ZX: 0 SMS  │  ОБЫЧНАЯ: 0 SMS\nВ ОДНУ ZX-SMS ВЛЕЗАЕТ ~300-360 РУССКИХ БУКВ\nIMG картинка • f(x) формула • MIC голос • ВИЗ визитка");
            stats.setTextColor(Zx.B_YELLOW);
            sendBtn.setEnabled(false);
            return;
        }
        int bits;
        int[] kind = new int[1];
        try {
            // лучший способ для этого собеседника: обычный, со словарём слов (3.10+) или английский (3.8+)
            bits = Zx.codec(this).bestBitLength(t, peerCaps, kind);
        } catch (Exception e) {
            stats.setText("ОШИБКА КОДЕКА");
            return;
        }
        int parts = ZxCodec.partsFor(bits);
        int plain = ZxCodec.plainSmsCount(t);
        int fill = (int) (100L * (bits - (parts - 1) * ZxCodec.PAYLOAD_BITS) / ZxCodec.PAYLOAD_BITS);
        boolean tooLong = parts > ZxCodec.MAX_PARTS;
        int auto = tooLong ? 0 : Sender.plainIfCheaper(this, t.trim(), parts);
        if (auto > 0) {
            stats.setText("УЙДЁТ ОБЫЧНОЙ SMS: " + auto + " (ZX: " + parts + ") — НЕ ДОРОЖЕ\n"
                    + "ЕЁ ПРОЧТЁТ ЛЮБОЙ ТЕЛЕФОН");
            stats.setTextColor(Zx.B_CYAN);
            sendBtn.setEnabled(true);
            return;
        }
        stats.setText((tooLong ? "СЛИШКОМ ДЛИННО! МАКС " + ZxCodec.MAX_PARTS + " SMS" : "ZX: " + parts + " SMS")
                + "  │  ОБЫЧНАЯ: " + plain + " SMS\n"
                + t.length() + " СИМВ • " + bits + " БИТ • " + (kind[0] == 2 ? "АНГЛ. СЛОВАРЬ • " : kind[0] == 1 ? "СЛОВАРЬ • " : "") + "ПОСЛЕДНЯЯ SMS ЗАПОЛНЕНА НА " + fill + "%");
        stats.setTextColor(tooLong ? Zx.B_RED : (parts < plain ? Zx.B_GREEN : Zx.B_YELLOW));
        sendBtn.setEnabled(!tooLong);
    }

    /** IMG: загрузить картинку (растр или вектор на выбор) или нарисовать пальцем (вектор). */
    private void imageMenu() {
        new ZxDialog(this).setTitle("КАРТИНКА")
                .setItems(new String[]{"ЗАГР — ФОТО ИЛИ КАРТИНКА ИЗ ГАЛЕРЕИ", "РИС — НАРИСОВАТЬ ПАЛЬЦЕМ (ВЕКТОР)"}, (d, w) -> {
                    if (w == 0) pickImage();
                    else DrawDialog.show(this, peerNew ? 1 : 0, (stream, parts) -> {
                        if (!canSend()) return;
                        ZxImage.Fit f = new ZxImage.Fit();
                        f.stream = stream;
                        f.bits = stream.n;
                        ZxCodec.Content ct = Zx.codec(this).decodeStream(stream.b, stream.n);
                        f.preview = ct.picture;
                        f.w = ct.picture.w;
                        f.h = ct.picture.h;
                        Sender.sendPicture(this, k, chat.phone, f);
                        showReport("0 OK, 0:1");
                        refresh();
                    });
                })
                .setNegativeButton("ОТМЕНА", null).show();
    }

    private void tool(int which) {
        if (which == 0) imageMenu();
        else if (which == 1) FormulaDialog.show(this, f -> {
            if (!canSend()) return;
            Sender.sendFormula(this, k, chat.phone, f);
            showReport("0 OK, 0:1");
            refresh();
        });
        else if (which == 2) {
            if (!Codec2.OK) {
                Toast.makeText(this, "Голосовой кодек не загрузился на этом телефоне", Toast.LENGTH_LONG).show();
                return;
            }
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
                return;
            }
            openVoice();
        } else if (which == 3) smiles();
        else if (which == 4) where();
        else beacon();
    }

    /** «ГДЕ Я»: координаты в поле ввода или SOS-маяк (координаты обычной SMS каждые N минут). */
    private void where() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_GEO);
            return;
        }
        boolean sosHere = SosService.activeFor(this, k);
        final Db.Msg peerGeo = lastPeerGeo();
        java.util.List<String> items = new java.util.ArrayList<>();
        items.add("КООРДИНАТЫ В СООБЩЕНИЕ");
        items.add(sosHere ? "ОСТАНОВИТЬ SOS-МАЯК" : "SOS-МАЯК: КООРДИНАТЫ ПО РАСПИСАНИЮ");
        if (peerGeo != null) items.add("КОМПАС К ТОЧКЕ " + chat.title().toUpperCase(Locale.ROOT) + " (" + Zx.time(peerGeo.ts) + ")");
        new ZxDialog(this).setTitle("ГДЕ Я").setItems(items.toArray(new String[0]), (d, w) -> {
            if (w == 0) whereInsert();
            else if (w == 2) compassTo(peerGeo);
            else if (sosHere) {
                SosService.stop(this);
                showReport("0 OK — SOS-МАЯК ОСТАНОВЛЕН");
            } else sosDialog();
        }).setNegativeButton("ОТМЕНА", null).show();
    }

    /** Последнее сообщение собеседника с координатами («Я здесь: …», «SOS! …») или null. */
    private Db.Msg lastPeerGeo() {
        for (int i = msgs.size() - 1; i >= 0; i--) {
            Db.Msg m = msgs.get(i);
            if (!m.out && (m.kind == Db.KIND_TEXT || m.kind == Db.KIND_SMS) && Locator.find(m.text) != null) return m;
        }
        return null;
    }

    /** 3D-компас к точке из сообщения. */
    private void compassTo(Db.Msg m) {
        double[] g = m == null ? null : Locator.find(m.text);
        if (g == null) return;
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_GEO);
            return;
        }
        boolean sos = m.text.trim().toUpperCase(Locale.ROOT).startsWith("SOS");
        String who = m.out ? "МОЯ ТОЧКА" : chat.title().toUpperCase(Locale.ROOT);
        CompassActivity.open(this, g[0], g[1], (sos ? "SOS • " : "") + who + " • " + Zx.time(m.ts));
    }

    private void sosDialog() {
        final int[] mins = {5, 15, 30, 60};
        String[] items = {"КАЖДЫЕ 5 МИНУТ", "КАЖДЫЕ 15 МИНУТ", "КАЖДЫЕ 30 МИНУТ", "КАЖДЫЙ ЧАС"};
        new ZxDialog(this).setTitle("SOS-МАЯК: КАК ЧАСТО?")
                .setItems(items, (d, w) -> new ZxDialog(this).setTitle("SOS-МАЯК → " + chat.title())
                        .setMessage("Через полминуты (поймать спутники) и потом " + items[w].toLowerCase(Locale.ROOT)
                                + " уходит обычная SMS «SOS! Я здесь: широта, долгота» — её поймёт любой телефон.\n\n"
                                + "Работает без интернета и с выключенным экраном, сам выключится через 12 часов. "
                                + "Остановить — СТОП в уведомлении или здесь же, в ГДЕ Я. Каждая отправка — 1 SMS.")
                        .setPositiveButton("ВКЛЮЧИТЬ", (d2, w2) -> {
                            if (!canSend()) return;
                            SosService.start(this, k, chat.phone, mins[w]);
                            showReport("0 OK — SOS-МАЯК ВКЛЮЧЁН");
                        })
                        .setNegativeButton("ОТМЕНА", null).show())
                .setNegativeButton("ОТМЕНА", null).show();
    }

    private void whereInsert() {
        Locator.get(this, l -> {
            insertText(Locator.format(l));
            int bits = Zx.codec(this).bitLength(input.getText().toString());
            showReport("0 OK — КООРДИНАТЫ: " + bits + " БИТ");
        });
    }

    /** Вставить текст в позицию курсора с пробелами по краям. */
    private void insertText(String t) {
        insertSmile(t);
    }

    /** Быстрые фразы: одно касание вместо набора. Список правится пользователем. */
    static final String DEFAULT_PHRASES = "Я в порядке, не волнуйся\nПерезвони, когда сможешь\nСвязи почти нет, пишу через ZX-SMS\n"
            + "Где ты?\nБуду через 15 минут\nДома, всё спокойно\nСвет дали\nСвета нет\nКупи хлеба";

    private String[] phrases() {
        String s = Zx.prefs(this).getString("phrases", DEFAULT_PHRASES);
        List<String> out = new ArrayList<>();
        for (String p : s.split("\n")) if (!p.trim().isEmpty()) out.add(p.trim());
        return out.toArray(new String[0]);
    }

    private void editPhrases() {
        final EditText e = new EditText(this);
        e.setText(Zx.prefs(this).getString("phrases", DEFAULT_PHRASES));
        e.setTextColor(Zx.B_WHITE);
        e.setBackgroundColor(Zx.BLACK);
        e.setMinLines(6);
        int p = Zx.dp(this, 12);
        e.setPadding(p, p, p, p);
        new ZxDialog(this).setTitle("БЫСТРЫЕ ФРАЗЫ (ПО ОДНОЙ НА СТРОКУ)").setView(e)
                .setPositiveButton("СОХРАНИТЬ", (d, w) -> Zx.prefs(this).edit().putString("phrases", e.getText().toString()).apply())
                .setNeutralButton("КАК БЫЛО", (d, w) -> Zx.prefs(this).edit().remove("phrases").apply())
                .setNegativeButton("ОТМЕНА", null).show();
    }

    /** Панель смайликов в стиле ICQ: по нажатию код вставляется в текст. */
    private void smiles() {
        final android.widget.GridLayout g = new android.widget.GridLayout(this);
        g.setColumnCount(4);
        g.setBackgroundColor(Zx.BLACK);
        int pad = Zx.dp(this, 10);
        g.setPadding(pad, pad, pad, pad);
        final AlertDialog[] dlg = new AlertDialog[1];
        int cell = Zx.dp(this, 62), icon = Zx.dp(this, 36);
        for (int i = 0; i < Zx.SMILES.length; i++) {
            final String code = Zx.SMILES[i][0];
            LinearLayout b = new LinearLayout(this);
            b.setOrientation(LinearLayout.VERTICAL);
            b.setGravity(Gravity.CENTER);
            ImageView iv = new ImageView(this);
            BitmapDrawable bd = new BitmapDrawable(getResources(), Zx.smileBitmap(this, i, icon));
            bd.setFilterBitmap(false);
            iv.setImageDrawable(bd);
            b.addView(iv, new LinearLayout.LayoutParams(icon, icon));
            TextView t = Zx.text(this, code, 7, Zx.CYAN);
            t.setPadding(0, Zx.dp(this, 4), 0, 0);
            b.addView(t);
            b.setBackground(Zx.solid(Zx.BLACK));
            b.setOnClickListener(v -> {
                insertSmile(code);
                if (dlg[0] != null) dlg[0].dismiss();
            });
            android.widget.GridLayout.LayoutParams gl = new android.widget.GridLayout.LayoutParams();
            gl.width = cell;
            gl.height = cell + Zx.dp(this, 10);
            g.addView(b, gl);
        }
        // быстрые фразы — под смайликами
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Zx.BLACK);
        box.addView(g);
        TextView ph = Zx.text(this, "БЫСТРЫЕ ФРАЗЫ", 8, Zx.B_YELLOW);
        ph.setPadding(pad, pad, pad, pad / 2);
        box.addView(ph);
        for (final String phrase : phrases()) {
            TextView t = Zx.text(this, phrase, 9, Zx.B_WHITE);
            t.setPadding(pad, pad * 3 / 4, pad, pad * 3 / 4);
            t.setBackground(Zx.solid(Zx.BLACK));
            t.setOnClickListener(v -> {
                insertSmile(phrase);
                if (dlg[0] != null) dlg[0].dismiss();
            });
            box.addView(t);
        }
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(box);
        dlg[0] = new ZxDialog(this).setTitle("СМАЙЛИКИ И ФРАЗЫ").setView(sv)
                .setNeutralButton("ИЗМЕНИТЬ ФРАЗЫ", (d, w) -> editPhrases())
                .setNegativeButton("ОТМЕНА", null).show();
    }

    private void insertSmile(String code) {
        Editable e = input.getText();
        int a = Math.max(0, input.getSelectionStart()), b = Math.max(0, input.getSelectionEnd());
        int s = Math.min(a, b), en = Math.max(a, b);
        String pre = s > 0 && !Character.isWhitespace(e.charAt(s - 1)) ? " " : "";
        String post = en < e.length() && !Character.isWhitespace(e.charAt(en)) ? " " : "";
        e.replace(s, en, pre + code + post);
        input.setSelection(Math.min(e.length(), s + pre.length() + code.length() + post.length()));
        input.requestFocus();
    }

    private void openVoice() {
        VoiceDialog.show(this, (stream, sec) -> {
            if (!canSend()) return;
            Sender.sendVoice(this, k, chat.phone, stream, sec);
            showReport("0 OK, 0:1");
            refresh();
        });
    }

    /** Визитка: сообщает собеседнику, что у вас ZX-SMS, и ваше имя — он добавит вас в записную книжку. */
    private void beacon() {
        String my = Zx.prefs(this).getString("myName", "");
        final EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setText(my);
        e.setHint("Как вас подписать");
        new ZxDialog(this).setTitle("ВИЗИТКА ZX (1 SMS)")
                .setMessage("Собеседник получит ваше имя и отметку, что у вас установлен ZX-SMS — вы появитесь в его записной книжке.")
                .setView(e)
                .setPositiveButton("ПУСК", (d, w) -> {
                    String n = e.getText().toString().trim();
                    if (n.isEmpty() || !canSend()) return;
                    Zx.prefs(this).edit().putString("myName", n).apply();
                    Sender.sendBeacon(this, k, chat.phone, n);
                    showReport("0 OK, 0:1");
                    refresh();
                }).setNegativeButton("ОТМЕНА", null).show();
    }

    @Override
    public void onRequestPermissionsResult(int rc, String[] p, int[] r) {
        boolean ok = r.length > 0 && r[0] == PackageManager.PERMISSION_GRANTED;
        if (rc == REQ_MIC) {
            if (ok) openVoice();
            else Toast.makeText(this, "Без микрофона голосовые не записать", Toast.LENGTH_LONG).show();
        } else if (rc == REQ_GEO) {
            if (ok) where();
            else Toast.makeText(this, "Без доступа к геопозиции координаты не узнать", Toast.LENGTH_LONG).show();
        } else if (rc == REQ_PHONE) {
            if (ok) SimDialog.show(this, null);
            else Toast.makeText(this, "Без доступа к SIM выбрать её нельзя — выберите SIM для SMS в настройках телефона", Toast.LENGTH_LONG).show();
        }
    }

    private boolean canSend() {
        if (checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Нет доступа к SMS — дайте разрешение на главном экране", Toast.LENGTH_LONG).show();
            showReport("4 Out of memory: нет разрешения SEND_SMS");
            return false;
        }
        if (Sender.needsSimChoice(this)) {
            Toast.makeText(this, "Телефон не знает, с какой SIM слать SMS — выберите SIM", Toast.LENGTH_LONG).show();
            if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED)
                requestPermissions(new String[]{Manifest.permission.READ_PHONE_STATE}, REQ_PHONE);
            else SimDialog.show(this, null);
            return false;
        }
        firmwareTip();
        return true;
    }

    /** Один раз на Xiaomi/OPPO/vivo: как убрать окно «приложение отправит SMS» перед каждой SMS. */
    private void firmwareTip() {
        String fw = Zx.askingFirmware();
        if (fw == null || Zx.prefs(this).getBoolean("fwTip", false)) return;
        Zx.prefs(this).edit().putBoolean("fwTip", true).apply();
        new ZxDialog(this).setTitle("СИСТЕМА БУДЕТ СПРАШИВАТЬ?")
                .setMessage(Zx.smsAskHelp(fw) + "\n\nПока окно висит, SMS не уходит, а через несколько секунд оно само жмёт «Отмена» — "
                        + "длинные сообщения и картинки тогда застревают. Это сообщение уходит как обычно.")
                .setPositiveButton("НАСТРОЙКИ", (d, w) -> Zx.openSmsPermissions(this))
                .setNegativeButton("ПОТОМ", null).show();
    }

    private void send() {
        String t = input.getText().toString();
        if (t.trim().isEmpty() || !canSend()) return;
        try {
            boolean[] plain = new boolean[1];
            Sender.sendBest(this, k, chat.phone, t.trim(), plain);
            input.setText("");
            showReport(plain[0] ? "0 OK, 0:1 — ОБЫЧНОЙ SMS: ТАК ДЕШЕВЛЕ" : "0 OK, 0:1");
        } catch (IllegalArgumentException e) {
            showReport("B Integer out of range: " + e.getMessage());
        }
        refresh();
    }

    /** Долгое нажатие на ПУСК: другие способы отправки и приёма. */
    private void moreSendModes() {
        final String t = input.getText().toString().trim();
        final String[] items = {
                "⏰ ОТПРАВИТЬ ПОЗЖЕ...",
                "ОБЫЧНОЙ SMS (БЕЗ ZX)",
                "ВРУЧНУЮ: ПОКАЗАТЬ КАДРЫ (СПУТНИКОВЫЙ ТЕЛЕФОН)",
                "ВСТАВИТЬ ПРИНЯТЫЕ КАДРЫ ИЗ БУФЕРА"};
        new ZxDialog(this).setTitle("ДРУГИЕ РЕЖИМЫ").setItems(items, (d, w) -> {
            if (w == 3) {
                pasteFrames();
                return;
            }
            if (t.isEmpty()) {
                Toast.makeText(this, "Сначала напиши текст", Toast.LENGTH_SHORT).show();
                return;
            }
            if (w == 0) sendLaterDialog(t);
            else if (w == 1) sendPlainDialog(t);
            else manualSend(t);
        }).show();
    }

    /** Отложенная отправка: уйдёт сама в нужное время, даже если приложение закрыто. Без сети — ждёт сеть. */
    private void sendLaterDialog(final String t) {
        final java.util.Calendar now = java.util.Calendar.getInstance();
        final java.util.Calendar tm = (java.util.Calendar) now.clone();
        tm.add(java.util.Calendar.DAY_OF_MONTH, 1);
        tm.set(java.util.Calendar.HOUR_OF_DAY, 9);
        tm.set(java.util.Calendar.MINUTE, 0);
        tm.set(java.util.Calendar.SECOND, 0);
        final long[] at = {now.getTimeInMillis() + 30 * 60_000L, now.getTimeInMillis() + 3600_000L,
                now.getTimeInMillis() + 3 * 3600_000L, tm.getTimeInMillis()};
        String[] items = {"ЧЕРЕЗ 30 МИНУТ", "ЧЕРЕЗ 1 ЧАС", "ЧЕРЕЗ 3 ЧАСА", "ЗАВТРА В 9:00", "ВЫБРАТЬ ВРЕМЯ..."};
        new ZxDialog(this).setTitle("⏰ ОТПРАВИТЬ ПОЗЖЕ").setItems(items, (d, w) -> {
            if (w < 4) {
                sendAt(t, at[w]);
                return;
            }
            new android.app.TimePickerDialog(this, (tp, hh, mm) -> {
                java.util.Calendar c = java.util.Calendar.getInstance();
                c.set(java.util.Calendar.HOUR_OF_DAY, hh);
                c.set(java.util.Calendar.MINUTE, mm);
                c.set(java.util.Calendar.SECOND, 0);
                if (c.getTimeInMillis() <= System.currentTimeMillis()) c.add(java.util.Calendar.DAY_OF_MONTH, 1);
                sendAt(t, c.getTimeInMillis());
            }, now.get(java.util.Calendar.HOUR_OF_DAY), now.get(java.util.Calendar.MINUTE), true).show();
        }).setNegativeButton("ОТМЕНА", null).show();
    }

    private void sendAt(String t, long at) {
        if (!canSend()) return;
        try {
            Sender.sendBest(this, k, chat.phone, t, null, at);
            input.setText("");
            showReport("0 OK — УЙДЁТ " + new java.text.SimpleDateFormat("dd.MM В HH:mm", Locale.US).format(new java.util.Date(at)));
        } catch (IllegalArgumentException e) {
            showReport("B Integer out of range: " + e.getMessage());
        }
        refresh();
    }

    /** Обычная SMS без сжатия: прочитает любой телефон. Длинную можно отправить отдельными SMS (без MMS). */
    private void sendPlainDialog(final String t) {
        int plain = ZxCodec.plainSmsCount(t), zx = ZxCodec.partsFor(Zx.codec(this).bitLength(t));
        AlertDialog.Builder b = new ZxDialog(this).setTitle("ОТПРАВИТЬ ОБЫЧНОЙ SMS?")
                .setNegativeButton("ОТМЕНА", null);
        if (plain <= 1) {
            b.setMessage("Без сжатия ZX — прочитает любой телефон.\nОбычных SMS: 1 (через ZX: " + zx + ")")
                    .setPositiveButton("ОТПРАВИТЬ", (d, w) -> plainGo(t, false));
        } else {
            final int split = Sender.splitPlain(t).size();
            b.setMessage("Без сжатия ZX — прочитает любой телефон. Через ZX было бы: " + zx + " SMS.\n\n"
                    + "СОСТАВНАЯ — " + plain + " SMS склеиваются у получателя в одно сообщение. Некоторые телефоны "
                    + "и операторы превращают длинную SMS в MMS или теряют её.\n\n"
                    + "ОТДЕЛЬНЫМИ — " + split + " самостоятельных SMS с пометкой «1/" + split + "». Дойдут везде, MMS не будет.")
                    .setPositiveButton("СОСТАВНАЯ (" + plain + ")", (d, w) -> plainGo(t, false))
                    .setNeutralButton("ОТДЕЛЬНЫМИ (" + split + ")", (d, w) -> plainGo(t, true));
        }
        b.show();
    }

    private void plainGo(String t, boolean split) {
        if (!canSend()) return;
        if (split) Sender.sendPlainSplit(this, k, chat.phone, t);
        else Sender.sendPlain(this, k, chat.phone, t);
        input.setText("");
        showReport("0 OK, 0:1 — ОБЫЧНАЯ SMS");
        refresh();
    }

    /** Ручной режим: показать кадры, чтобы отправить их любым способом (спутниковый телефон и т.п.). */
    private void manualSend(final String t) {
        final ZxCodec.Encoded e;
        try {
            e = Zx.codec(this).encode(t);
        } catch (IllegalArgumentException ex) {
            showReport("B Integer out of range: " + ex.getMessage());
            return;
        }
        framesDialog(e.frames, () -> {
            Db.get(this).insertMsg(k, true, ZxCodec.normalize(t), System.currentTimeMillis(), Db.ST_SENT,
                    e.frames.size(), ZxCodec.plainSmsCount(t));
            input.setText("");
            showReport("0 OK, 0:1 — ВРУЧНУЮ");
            refresh();
        });
    }

    /**
     * Окно с кадрами: каждую часть — отдельной SMS, порядок неважен.
     * @param done вызывается по кнопке «ОТПРАВИЛ» (null — кнопки нет)
     */
    private void framesDialog(final List<String> frames, final Runnable done) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Zx.BLACK);
        int p = Zx.dp(this, 12);
        box.setPadding(p, p, p, p);
        TextView how = Zx.text(this, "Отправьте каждую часть ОТДЕЛЬНОЙ SMS любым способом: со спутникового телефона, "
                + "с другого телефона, из приложения Iridium или Thuraya. Порядок неважен.\n\n"
                + "Получатель: долгое нажатие на ПУСК → ВСТАВИТЬ ПРИНЯТЫЕ КАДРЫ (или они придут сами, если у него ZX-SMS).", 8, Zx.B_YELLOW);
        box.addView(how);
        final ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        for (int i = 0; i < frames.size(); i++) {
            final String fr = frames.get(i);
            final int n = i + 1;
            TextView head = Zx.text(this, "ЧАСТЬ " + n + " ИЗ " + frames.size() + " · " + fr.length() + " ЗНАКОВ", 8, Zx.CYAN);
            head.setPadding(0, p, 0, p / 3);
            box.addView(head);
            TextView body = new TextView(this);
            body.setText(fr);
            body.setTypeface(Typeface.MONOSPACE);
            body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            body.setTextColor(Zx.BLACK);
            body.setBackgroundColor(Zx.B_WHITE);
            body.setPadding(p / 2, p / 2, p / 2, p / 2);
            body.setTextIsSelectable(true);
            box.addView(body);
            TextView copy = Zx.button(this, "КОПИРОВАТЬ ЧАСТЬ " + n, Zx.GREEN, Zx.BLACK);
            copy.setOnClickListener(v -> {
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("zx", fr));
                Toast.makeText(this, "Часть " + n + " скопирована", Toast.LENGTH_SHORT).show();
            });
            LinearLayout.LayoutParams cl = Zx.lp(-1, -2, 0);
            cl.topMargin = p / 3;
            box.addView(copy, cl);
        }
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(box);
        AlertDialog.Builder b = new ZxDialog(this).setTitle("ZX-КАДРЫ: " + frames.size() + " SMS").setView(sv)
                .setNeutralButton("КОПИРОВАТЬ ВСЕ", (d, w) -> {
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("zx", android.text.TextUtils.join("\n", frames)));
                    Toast.makeText(this, "Все части скопированы (по строке на часть)", Toast.LENGTH_LONG).show();
                    if (done != null) done.run();
                });
        if (done != null) b.setPositiveButton("ОТПРАВИЛ", (d, w) -> done.run()).setNegativeButton("ОТМЕНА", null);
        else b.setPositiveButton("ЗАКРЫТЬ", null);
        b.show();
    }

    /** Принять кадры, пришедшие мимо телефона (спутниковый, другой телефон): вставить из буфера обмена. */
    private void pasteFrames() {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        CharSequence clip = null;
        if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0)
            clip = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
        final String text = clip == null ? "" : clip.toString();
        if (ZxCodec.findFrames(text).isEmpty()) {
            new ZxDialog(this).setTitle("КАДРОВ НЕТ")
                    .setMessage("В буфере обмена нет ZX-кадров. Скопируйте SMS целиком (начинается с «ZX») и повторите. "
                            + "Можно вставлять несколько частей сразу — каждую с новой строки.")
                    .setPositiveButton("OK", null).show();
            return;
        }
        final Context app = getApplicationContext();
        new Thread(() -> {
            final int n = SmsReceiver.handlePasted(app, chat.phone, text);
            h.post(() -> {
                showReport("0 OK — ПРИНЯТО КАДРОВ: " + n);
                refresh();
            });
        }).start();
    }

    private void showReport(String s) {
        if (s.startsWith("0 OK, 0:1")) Snd.ui(this, Snd.SEND);
        else if (s.startsWith("0 OK — ПРИНЯТО")) Snd.ui(this, Snd.RECV);
        else if (s.matches("^[1-9A-Z] [A-Z].*")) Snd.ui(this, Snd.ERROR); // коды ошибок Spectrum: «B Integer out of range»
        report.setText(s);
        report.setVisibility(View.VISIBLE);
        h.removeCallbacks(hideReport);
        h.postDelayed(hideReport, 2500);
    }

    private final Runnable hideReport = () -> report.setVisibility(View.GONE);

    private void msgMenu(final Db.Msg m) {
        final List<String> items = new ArrayList<>();
        if (m.kind == Db.KIND_TEXT || m.kind == Db.KIND_FORMULA || m.kind == Db.KIND_BEACON || m.kind == Db.KIND_SMS) items.add("КОПИРОВАТЬ");
        if (m.kind == Db.KIND_IMAGE) items.add("ОТКРЫТЬ КАРТИНКУ");
        if (m.kind == Db.KIND_VOICE) items.add("ПРОСЛУШАТЬ");
        if (m.scheduled()) {
            items.add("ОТПРАВИТЬ СЕЙЧАС");
            items.add("ОТМЕНИТЬ ОТПРАВКУ");
        }
        if (m.out && m.status == Db.ST_ERROR) items.add("ОТПРАВИТЬ ЕЩЁ РАЗ");
        if (m.out && m.kind != Db.KIND_SMS) items.add("КАДРЫ ДЛЯ РУЧНОЙ ОТПРАВКИ");
        final double[] geo = m.kind == Db.KIND_TEXT || m.kind == Db.KIND_SMS ? Locator.find(m.text) : null;
        if (geo != null) {
            items.add("ОТКРЫТЬ НА КАРТЕ");
            items.add("КОМПАС: СКОЛЬКО ДО НЕЁ И КУДА");
        }
        if (m.out && m.err != null) items.add("ПОДРОБНЕЕ ОБ ОШИБКЕ");
        items.add("УДАЛИТЬ");
        new ZxDialog(this).setItems(items.toArray(new String[0]), (d, w) -> {
            String it = items.get(w);
            if (it.startsWith("КОП")) {
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("zx", m.text));
                Toast.makeText(this, "Скопировано", Toast.LENGTH_SHORT).show();
            } else if (it.startsWith("ОТКРЫТЬ НА")) {
                Locator.openMap(this, geo[0], geo[1]);
            } else if (it.startsWith("КОМПАС")) {
                compassTo(m);
            } else if (it.equals("ОТПРАВИТЬ СЕЙЧАС")) {
                Db.get(this).schedule(m.id, 0);
                Db.get(this).setStatus(m.id, Db.ST_SENDING, null);
                Sender.kick(this);
                refresh();
            } else if (it.startsWith("ОТМЕНИТЬ")) {
                Db.get(this).deleteMsg(m.id);
                showReport("0 OK — ОТПРАВКА ОТМЕНЕНА");
                refresh();
            } else if (it.startsWith("КАДР")) {
                List<String> fr = null;
                try {
                    fr = Zx.framesOf(this, m);
                } catch (Exception ignored) {
                }
                if (fr == null) Toast.makeText(this, "Это сообщение старого формата — заново не упаковать", Toast.LENGTH_LONG).show();
                else framesDialog(fr, null);
            } else if (it.startsWith("ОТКР")) {
                ZxImage.Picture p = Zx.picture(this, m);
                if (p != null) viewer(m, p, m.parts);
            } else if (it.startsWith("ПРОС")) {
                play(m);
            } else if (it.startsWith("ОТПР")) {
                if (!canSend()) return;
                Sender.retry(this, m.id);
                refresh();
            } else if (it.startsWith("ПОДР")) {
                new ZxDialog(this).setTitle("ОШИБКА ОТПРАВКИ")
                        .setMessage(m.err + "\n\nУшло частей: " + m.sent + " из " + m.parts
                                + "\n\nПолный журнал: главный экран → МЕНЮ → ЖУРНАЛ ОТПРАВКИ.\nСоветы для OPPO/Xiaomi: МЕНЮ → ЕСЛИ SMS НЕ УХОДЯТ.")
                        .setPositiveButton("OK", null).show();
            } else {
                Db.get(this).deleteMsg(m.id);
                refresh();
            }
        }).show();
    }

    private void play(Db.Msg m) {
        ZxVoice.Voice v = Zx.voice(this, m);
        if (v == null || !Codec2.OK) {
            Toast.makeText(this, "Не удалось воспроизвести", Toast.LENGTH_SHORT).show();
            return;
        }
        new Thread(() -> VoiceIO.play(v)).start();
        showReport("▶ " + String.format(Locale.US, "%.1f", v.seconds()) + " с");
    }

    // ---------------- картинки: выбор и автоуменьшатор ----------------
    private void pickImage() {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("image/*");
        i.addCategory(Intent.CATEGORY_OPENABLE);
        try {
            startActivityForResult(Intent.createChooser(i, "Картинка для ZX-SMS"), REQ_IMG);
        } catch (Exception e) {
            Toast.makeText(this, "Нет приложения галереи", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int rc, int res, Intent data) {
        super.onActivityResult(rc, res, data);
        if (Avatar.onResult(this, rc, res, data)) return;
        if (rc != REQ_IMG || res != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        showReport("LOADING \"картинка\"...");
        new Thread(() -> {
            try {
                final Bitmap b = loadScaled(uri, 512);
                h.post(() -> imageDialog(b));
            } catch (final Exception e) {
                h.post(() -> showReport("R Tape loading error: " + e.getMessage()));
            }
        }).start();
    }

    /** Открыть картинку, уменьшить до max по длинной стороне и повернуть по EXIF. */
    private Bitmap loadScaled(Uri u, int max) throws Exception {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        try (InputStream in = getContentResolver().openInputStream(u)) {
            BitmapFactory.decodeStream(in, null, o);
        }
        if (o.outWidth <= 0 || o.outHeight <= 0) throw new Exception("не картинка");
        int s = 1;
        while (Math.max(o.outWidth, o.outHeight) / (s * 2) >= max) s *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = s;
        Bitmap b;
        try (InputStream in = getContentResolver().openInputStream(u)) {
            b = BitmapFactory.decodeStream(in, null, o2);
        }
        if (b == null) throw new Exception("не удалось открыть");
        int rot = 0;
        if (Build.VERSION.SDK_INT >= 24) {
            try (InputStream in = getContentResolver().openInputStream(u)) {
                ExifInterface ex = new ExifInterface(in);
                int or = ex.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
                if (or == ExifInterface.ORIENTATION_ROTATE_90) rot = 90;
                else if (or == ExifInterface.ORIENTATION_ROTATE_180) rot = 180;
                else if (or == ExifInterface.ORIENTATION_ROTATE_270) rot = 270;
            } catch (Exception ignored) {
            }
        }
        int w = b.getWidth(), hh = b.getHeight();
        float sc = Math.min(1f, (float) max / Math.max(w, hh));
        if (rot != 0 || sc < 1f) {
            Matrix m = new Matrix();
            m.postScale(sc, sc);
            m.postRotate(rot);
            b = Bitmap.createBitmap(b, 0, 0, w, hh, m, true);
        }
        return b;
    }

    private int dlgParts = 1;
    private boolean dlgColor = true, dlgZx = false, dlgVector = false, dlgFormatChosen = false;
    private ZxImage.Fit dlgFit;
    private int dlgGen = 0;

    /** Подбор с кешем: один и тот же вариант не считается дважды, пока открыт диалог. */
    private static final class FitCache {
        final java.util.HashMap<String, ZxImage.Fit> fits = new java.util.HashMap<>();
        final java.util.HashMap<String, Double> sims = new java.util.HashMap<>();
    }

    private void imageDialog(final Bitmap src) {
        final int vfmt = peerNew ? 1 : 0; // рисунок fmt 1 — только тому, кто его прочтёт
        final int sw = src.getWidth(), sh = src.getHeight();
        final int[] px = new int[sw * sh];
        src.getPixels(px, 0, sw, 0, 0, sw, sh);
        dlgFit = null;
        dlgFormatChosen = false;
        final FitCache cache = new FitCache();

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Zx.BLUE);
        int p = Zx.dp(this, 10);
        box.setPadding(p, p, p, p);

        box.addView(Zx.text(this, "КАРТИНКА В ZX-SMS", 11, Zx.B_WHITE));
        final ImageView iv = new ImageView(this);
        iv.setBackgroundColor(Zx.BLACK);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams ivl = Zx.lp(-1, Zx.dp(this, 230), 0);
        ivl.topMargin = p;
        box.addView(iv, ivl);
        final TextView info = Zx.text(this, "", 8, Zx.B_YELLOW);
        info.setBackgroundColor(Zx.BLACK);
        info.setPadding(p, p, p, p);
        box.addView(info, Zx.lp(-1, -2, 0));

        // формат: СЖАТОЕ (растровый кодек) или ВЕКТОР (фигуры); подсказка — у какого сходство с оригиналом выше
        box.addView(Zx.text(this, "\nФОРМАТ:", 9, Zx.B_WHITE));
        LinearLayout fmtRow = new LinearLayout(this);
        fmtRow.setOrientation(LinearLayout.HORIZONTAL);
        final TextView rasterBtn = toggle("СЖАТОЕ", true), vectorBtn = toggle("ВЕКТОР", false);
        fmtRow.addView(rasterBtn, Zx.lp(0, -2, 1));
        LinearLayout.LayoutParams vl = Zx.lp(0, -2, 1);
        vl.leftMargin = Zx.dp(this, 6);
        fmtRow.addView(vectorBtn, vl);
        LinearLayout.LayoutParams frl = Zx.lp(-1, -2, 0);
        frl.topMargin = Zx.dp(this, 6);
        box.addView(fmtRow, frl);
        final TextView fmtHint = Zx.text(this, "СЖАТОЕ — для фото. ВЕКТОР — для рисунков, схем, логотипов: чётко и дёшево. "
                + "% — сходство с оригиналом, ★ — что лучше для этой картинки.", 7, Zx.B_WHITE);
        fmtHint.setPadding(0, Zx.dp(this, 6), 0, 0);
        box.addView(fmtHint);

        box.addView(Zx.text(this, "\nСКОЛЬКО SMS (НЕ БОЛЬШЕ):", 9, Zx.B_WHITE));
        LinearLayout partsRow = new LinearLayout(this);
        partsRow.setOrientation(LinearLayout.HORIZONTAL);
        final TextView[] pb = new TextView[PART_CHOICES.length];
        LinearLayout.LayoutParams prl = Zx.lp(-1, -2, 0);
        prl.topMargin = Zx.dp(this, 6);
        box.addView(partsRow, prl);

        final LinearLayout optRow = new LinearLayout(this);
        optRow.setOrientation(LinearLayout.HORIZONTAL);
        final TextView colorBtn = toggle("ЦВЕТ", true), zxBtn = toggle("ZX-ВИД", false);
        optRow.addView(colorBtn, Zx.lp(0, -2, 1));
        LinearLayout.LayoutParams zl = Zx.lp(0, -2, 1);
        zl.leftMargin = Zx.dp(this, 6);
        optRow.addView(zxBtn, zl);
        LinearLayout.LayoutParams orl = Zx.lp(-1, -2, 0);
        orl.topMargin = Zx.dp(this, 6);
        box.addView(optRow, orl);

        LinearLayout actRow = new LinearLayout(this);
        actRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView cancel = Zx.button(this, "ОТМЕНА", Zx.MAGENTA, Zx.B_WHITE);
        final TextView go = Zx.button(this, "ПУСК", Zx.RED, Zx.B_WHITE);
        actRow.addView(cancel, Zx.lp(0, -2, 1));
        LinearLayout.LayoutParams gl = Zx.lp(0, -2, 1);
        gl.leftMargin = Zx.dp(this, 6);
        actRow.addView(go, gl);
        Zx.fitRow(actRow);
        LinearLayout.LayoutParams arl = Zx.lp(-1, -2, 0);
        arl.topMargin = Zx.dp(this, 10);
        box.addView(actRow, arl);

        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(box);
        final AlertDialog dlg = new ZxDialog(this).setView(sv).show();

        final Runnable[] recompute = new Runnable[1];
        // подписи кнопок формата: сходство с оригиналом и звёздочка у лучшего
        final Runnable labels = () -> {
            String kr = dlgParts + "/r/" + dlgColor, kv = dlgParts + "/v";
            Double sr = cache.sims.get(kr), svv = cache.sims.get(kv);
            boolean vBetter = sr != null && svv != null && svv > sr + 0.02;
            boolean rBetter = sr != null && svv != null && sr > svv + 0.02;
            // две строки: название и сходство (★ — лучший), чтобы звёздочка не переносилась отдельно
            rasterBtn.setText("СЖАТОЕ\n" + (sr != null ? pct(sr) : "...") + (rBetter ? " ★" : ""));
            vectorBtn.setText("ВЕКТОР\n" + (svv != null ? pct(svv) : cache.fits.containsKey(kv) ? "НЕ ВЛЕЗ" : "...") + (vBetter ? " ★" : ""));
            setToggle(rasterBtn, !dlgVector);
            setToggle(vectorBtn, dlgVector);
        };
        recompute[0] = () -> {
            for (int i = 0; i < pb.length; i++) setToggle(pb[i], PART_CHOICES[i] == dlgParts);
            setToggle(colorBtn, dlgColor);
            colorBtn.setText(dlgColor ? "ЦВЕТ" : "Ч-Б");
            setToggle(zxBtn, dlgZx);
            optRow.setVisibility(dlgVector ? View.GONE : View.VISIBLE);
            labels.run();
            go.setEnabled(false);
            info.setText(dlgVector ? "LOADING... ПЕРЕРИСОВЫВАЮ В ВЕКТОР" : "LOADING... ПОДБИРАЮ РАЗМЕР И КАЧЕСТВО");
            final int gen = ++dlgGen;
            final int parts = dlgParts;
            final boolean color = dlgColor, vec = dlgVector, zxView = dlgZx;
            new Thread(() -> {
                // сначала выбранный формат — его показать сразу, потом второй — для сравнения
                boolean[] order = {vec, !vec};
                for (int o = 0; o < 2; o++) {
                    final boolean v = order[o];
                    final boolean shownNow = o == 0;
                    final String key = v ? parts + "/v" : parts + "/r/" + color;
                    ZxImage.Fit f;
                    synchronized (cache) {
                        f = cache.fits.get(key);
                    }
                    if (f == null && !cache.fits.containsKey(key)) {
                        f = v ? ZxVector.fit(px, sw, sh, parts, vfmt, fr -> {
                            if (shownNow) h.post(() -> {
                                if (gen == dlgGen) info.setText("LOADING... ПЕРЕРИСОВЫВАЮ В ВЕКТОР " + (int) (fr * 100) + "%");
                            });
                        }) : ZxCodec.fitImage(px, sw, sh, parts, color);
                        double sim = f == null ? -1 : ZxVector.ssim(px, sw, sh, f.preview.argb, f.preview.w, f.preview.h);
                        synchronized (cache) {
                            cache.fits.put(key, f);
                            if (f != null) cache.sims.put(key, sim);
                        }
                    }
                    final ZxImage.Fit ff = f;
                    final boolean first = o == 0;
                    final Bitmap shown = first && ff != null ? (!v && zxView ? Zx.zxBitmap(ff.preview) : Zx.bitmap(ff.preview)) : null;
                    h.post(() -> {
                        if (gen != dlgGen || !dlg.isShowing()) return;
                        labels.run();
                        if (!first) {
                            // оба посчитаны: при первом показе выбрать лучший формат за человека
                            if (!dlgFormatChosen) {
                                dlgFormatChosen = true;
                                Double sr = cache.sims.get(parts + "/r/" + color), svv = cache.sims.get(parts + "/v");
                                boolean better = sr != null && svv != null && svv > sr + 0.02;
                                if (better != dlgVector) {
                                    dlgVector = better;
                                    recompute[0].run();
                                }
                            }
                            return;
                        }
                        dlgFit = ff;
                        if (ff == null) {
                            info.setText("НЕ ВЛЕЗАЕТ — ВЫБЕРИ БОЛЬШЕ SMS");
                            iv.setImageDrawable(null);
                            return;
                        }
                        BitmapDrawable bd = new BitmapDrawable(getResources(), shown);
                        bd.setFilterBitmap(v || !zxView);
                        iv.setImageDrawable(bd);
                        int used = ZxCodec.partsFor(ff.bits);
                        Double sim = cache.sims.get(key);
                        info.setText("ТАК УВИДИТ ПОЛУЧАТЕЛЬ:\n"
                                + (v ? "РИСУНОК: " + ff.q + " ФИГУР" : ff.w + "x" + ff.h + " ТОЧЕК") + " • " + ff.bits + " БИТ • " + used + " SMS"
                                + (used < parts ? " (ХВАТИЛО " + used + ")" : "")
                                + "\nСХОДСТВО С ОРИГИНАЛОМ: " + (sim == null ? "?" : pct(sim)));
                        go.setEnabled(true);
                    });
                }
            }).start();
        };

        for (int i = 0; i < PART_CHOICES.length; i++) {
            final int n = PART_CHOICES[i];
            pb[i] = toggle(String.valueOf(n), n == dlgParts);
            pb[i].setOnClickListener(v -> {
                dlgParts = n;
                recompute[0].run();
            });
            LinearLayout.LayoutParams l = Zx.lp(0, -2, 1);
            if (i > 0) l.leftMargin = Zx.dp(this, 6);
            partsRow.addView(pb[i], l);
        }
        rasterBtn.setOnClickListener(v -> {
            dlgFormatChosen = true;
            if (!dlgVector) return;
            dlgVector = false;
            recompute[0].run();
        });
        vectorBtn.setOnClickListener(v -> {
            dlgFormatChosen = true;
            if (dlgVector) return;
            dlgVector = true;
            recompute[0].run();
        });
        colorBtn.setOnClickListener(v -> {
            dlgColor = !dlgColor;
            recompute[0].run();
        });
        zxBtn.setOnClickListener(v -> {
            dlgZx = !dlgZx;
            recompute[0].run();
        });
        cancel.setOnClickListener(v -> dlg.dismiss());
        go.setOnClickListener(v -> {
            if (dlgFit == null || !canSend()) return;
            Sender.sendPicture(this, k, chat.phone, dlgFit);
            dlg.dismiss();
            showReport("0 OK, 0:1");
            refresh();
        });
        dlg.setOnDismissListener(d -> dlgGen++); // остановить подписи от недосчитанного
        recompute[0].run();
    }

    /** Сходство (SSIM) в процентах для подписи. */
    private static String pct(double ssim) {
        return Math.max(0, Math.min(100, (int) Math.round(ssim * 100))) + "%";
    }

    private static String quality(double psnr) {
        if (psnr >= 27) return "ХОРОШЕЕ";
        if (psnr >= 22) return "СРЕДНЕЕ";
        if (psnr >= 17) return "ЭСКИЗ";
        return "СИЛУЭТ";
    }

    private TextView toggle(String label, boolean on) {
        TextView t = Zx.text(this, label, 12, Zx.B_WHITE);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(Zx.dp(this, 52));
        int p = Zx.dp(this, 10);
        t.setPadding(p, p, p, p);
        t.setClickable(true);
        setToggle(t, on);
        return t;
    }

    private void setToggle(TextView t, boolean on) {
        t.setBackground(Zx.block(this, on ? Zx.B_YELLOW : Zx.BLACK, true));
        t.setTextColor(on ? Zx.BLACK : Zx.B_WHITE);
    }

    // ---------------- полноэкранный просмотр ----------------
    /** Просмотр картинки из сообщения: вектор перерисовывается крупно (линии остаются чёткими). */
    private void viewer(Db.Msg m, ZxImage.Picture pic, int parts) {
        if (pic.vector) {
            ZxCodec.Content ct = Zx.content(this, m);
            if (ct != null && ct.drawing != null) pic = ZxVector.render(ct.drawing, 720);
        }
        viewer(pic, parts);
    }

    private void viewer(final ZxImage.Picture p, final int parts) {
        final Dialog d = new Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Zx.BLACK);
        final ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        root.addView(iv, Zx.lp(-1, 0, 1));
        final TextView cap = Zx.text(this, "", 8, Zx.B_YELLOW);
        int pad = Zx.dp(this, 10);
        cap.setPadding(pad, pad, pad, pad);
        root.addView(cap);
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(pad, 0, pad, pad);
        TextView close = Zx.button(this, "<", Zx.YELLOW, Zx.BLACK);
        final TextView mode = Zx.button(this, "ZX-ЭКРАН", Zx.CYAN, Zx.BLACK);
        TextView save = Zx.button(this, "СОХР", Zx.GREEN, Zx.BLACK);
        bar.addView(close, Zx.lp(-2, -2, 0));
        LinearLayout.LayoutParams ml = Zx.lp(0, -2, 1);
        ml.leftMargin = pad;
        bar.addView(mode, ml);
        if (Build.VERSION.SDK_INT >= 29) {
            LinearLayout.LayoutParams svl = Zx.lp(-2, -2, 0);
            svl.leftMargin = pad;
            bar.addView(save, svl);
        }
        Zx.fitRow(bar);
        root.addView(bar);
        final boolean[] zx = {false};
        final Runnable show = () -> {
            Bitmap b = zx[0] ? Zx.zxBitmap(p) : Zx.bitmap(p);
            BitmapDrawable bd = new BitmapDrawable(getResources(), b);
            bd.setFilterBitmap(!zx[0]);
            iv.setImageDrawable(bd);
            mode.setText(zx[0] ? "ОБЫЧНЫЙ" : "ZX-ЭКРАН");
            cap.setText((p.vector ? "РИСУНОК (ВЕКТОР)" : p.w + "x" + p.h + " ТОЧЕК") + " • " + parts + " SMS" + (zx[0] ? " • 2 ЦВЕТА НА КЛЕТКУ 8x8" : ""));
        };
        mode.setOnClickListener(v -> {
            zx[0] = !zx[0];
            show.run();
        });
        iv.setOnClickListener(v -> {
            zx[0] = !zx[0];
            show.run();
        });
        close.setOnClickListener(v -> d.dismiss());
        save.setOnClickListener(v -> savePicture(p, zx[0]));
        show.run();
        d.setContentView(root);
        d.show();
    }

    private void savePicture(ZxImage.Picture p, boolean zx) {
        if (Build.VERSION.SDK_INT < 29) return;
        try {
            Bitmap b;
            if (zx) {
                Bitmap z = Zx.zxBitmap(p);
                b = Bitmap.createScaledBitmap(z, z.getWidth() * 4, z.getHeight() * 4, false);
            } else {
                int s = Math.max(1, 1024 / Math.max(p.w, p.h));
                b = Bitmap.createBitmap(ZxImage.upscale(p, p.w * s, p.h * s), p.w * s, p.h * s, Bitmap.Config.ARGB_8888);
            }
            ContentValues v = new ContentValues();
            v.put(MediaStore.Images.Media.DISPLAY_NAME, "zxsms_" + System.currentTimeMillis() + ".png");
            v.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
            v.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ZX-SMS");
            Uri u = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
            if (u == null) throw new Exception("нет доступа");
            try (OutputStream os = getContentResolver().openOutputStream(u)) {
                b.compress(Bitmap.CompressFormat.PNG, 100, os);
            }
            Toast.makeText(this, "0 OK: сохранено в Pictures/ZX-SMS", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "Не сохранилось: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    // ---------------- пузыри ----------------
    private final class MsgAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return msgs.size();
        }

        @Override
        public Object getItem(int i) {
            return msgs.get(i);
        }

        @Override
        public long getItemId(int i) {
            return msgs.get(i).id;
        }

        @Override
        public View getView(int i, View cv, ViewGroup parent) {
            H hh;
            if (cv == null) {
                hh = new H();
                LinearLayout outer = new LinearLayout(ChatActivity.this);
                outer.setOrientation(LinearLayout.VERTICAL);
                int v = Zx.dp(ChatActivity.this, 5);
                outer.setPadding(0, v, 0, v);
                hh.bubble = new LinearLayout(ChatActivity.this);
                hh.bubble.setOrientation(LinearLayout.VERTICAL);
                int p = Zx.dp(ChatActivity.this, 12);
                hh.bubble.setPadding(p, p, p + Zx.dp(ChatActivity.this, 4), p + Zx.dp(ChatActivity.this, 4));
                hh.img = new ImageView(ChatActivity.this);
                hh.img.setScaleType(ImageView.ScaleType.FIT_XY);
                hh.img.setBackgroundColor(Zx.BLACK);
                hh.text = new TextView(ChatActivity.this);
                hh.text.setTextColor(Zx.BUB_TEXT);
                hh.meta = Zx.text(ChatActivity.this, "", 7, Zx.BUB_META);
                hh.meta.setPadding(0, Zx.dp(ChatActivity.this, 8), 0, 0);
                hh.bubble.addView(hh.img);
                hh.bubble.addView(hh.text);
                hh.bubble.addView(hh.meta);
                hh.lp = new LinearLayout.LayoutParams(-2, -2);
                outer.addView(hh.bubble, hh.lp);
                outer.setTag(hh);
                cv = outer;
            } else hh = (H) cv.getTag();
            final Db.Msg m = msgs.get(i);
            int width = parent.getWidth();
            int maxW = width > 0 ? (int) (width * 0.78f) : Zx.dp(ChatActivity.this, 260);
            hh.img.setOnClickListener(null);
            hh.img.setOnLongClickListener(v -> {
                msgMenu(m);
                return true;
            });
            hh.text.setOnClickListener(null);
            hh.text.setClickable(false);
            String extra = "";
            ZxImage.Picture pic = m.kind == Db.KIND_IMAGE ? Zx.picture(ChatActivity.this, m) : null;
            if (pic != null) {
                hh.text.setVisibility(View.GONE);
                hh.img.setVisibility(View.VISIBLE);
                hh.img.setBackgroundColor(Zx.BLACK);
                BitmapDrawable bd = new BitmapDrawable(getResources(), Zx.bitmap(pic));
                bd.setFilterBitmap(true);
                hh.img.setImageDrawable(bd);
                hh.img.setScaleType(ImageView.ScaleType.FIT_XY);
                int iw = Math.min(maxW, Zx.dp(ChatActivity.this, 240));
                hh.img.setLayoutParams(new LinearLayout.LayoutParams(iw, iw * pic.h / pic.w));
                final int parts = m.parts;
                hh.img.setOnClickListener(v -> viewer(m, pic, parts));
                extra = pic.vector ? " • РИСУНОК (ВЕКТОР)" : " • КАРТИНКА " + pic.w + "x" + pic.h;
            } else if (m.kind == Db.KIND_FORMULA) {
                hh.text.setVisibility(View.GONE);
                hh.img.setVisibility(View.VISIBLE);
                hh.img.setBackgroundColor(0);
                Bitmap fb = fcache.get(m.id);
                if (fb == null) {
                    fb = Zx.formulaBitmap(ChatActivity.this, m.text, 20, Zx.BUB_TEXT);
                    fcache.put(m.id, fb);
                }
                hh.img.setImageBitmap(fb);
                hh.img.setScaleType(ImageView.ScaleType.FIT_START);
                int fw = Math.min(maxW, fb.getWidth());
                hh.img.setLayoutParams(new LinearLayout.LayoutParams(fw, fb.getHeight() * fw / fb.getWidth()));
                extra = " • ФОРМУЛА";
            } else {
                hh.img.setVisibility(View.GONE);
                hh.img.setImageDrawable(null);
                hh.text.setVisibility(View.VISIBLE);
                boolean px = Zx.pixelMessages(ChatActivity.this);
                hh.text.setTypeface(px ? Zx.font(ChatActivity.this) : Typeface.DEFAULT);
                hh.text.setTextSize(TypedValue.COMPLEX_UNIT_SP, px ? 11 : 16);
                hh.text.setLineSpacing(0, px ? 1.45f : 1.15f);
                hh.text.setMaxWidth(maxW);
                if (m.kind == Db.KIND_VOICE) {
                    ZxVoice.Voice vv = Zx.voice(ChatActivity.this, m);
                    String mode = vv == null ? "" : vv.mode == ZxVoice.MODE_700C ? " • ЭКОНОМ" : " • ЧЁТКО";
                    hh.text.setText("▶  ГОЛОС  " + m.text + mode);
                    hh.text.setTypeface(Zx.font(ChatActivity.this));
                    hh.text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                    hh.text.setOnClickListener(v -> play(m));
                    hh.text.setOnLongClickListener(v -> {
                        msgMenu(m);
                        return true;
                    });
                    extra = " • ГОЛОС";
                } else if (m.kind == Db.KIND_SMS) {
                    hh.text.setText(Zx.smileText(ChatActivity.this, m.text, hh.text.getTextSize()));
                    extra = " • ОБЫЧНАЯ SMS";
                } else if (m.kind == Db.KIND_BEACON) {
                    hh.text.setText(m.out ? "ВИЗИТКА ОТПРАВЛЕНА:\n" + m.text : "ВИЗИТКА: " + m.text + "\nДОБАВЛЕН В ЗАПИСНУЮ КНИЖКУ ZX");
                } else hh.text.setText(Zx.smileText(ChatActivity.this, m.text, hh.text.getTextSize()));
                // координаты в сообщении — по нажатию открываются в картах (подойдут и офлайн-карты)
                if (m.kind != Db.KIND_VOICE) {
                    final double[] geo = m.kind == Db.KIND_TEXT || m.kind == Db.KIND_SMS ? Locator.find(m.text) : null;
                    if (geo != null) {
                        hh.text.setOnClickListener(v -> Locator.openMap(ChatActivity.this, geo[0], geo[1]));
                        extra = " • НАЖМИ — КАРТА";
                    } else {
                        hh.text.setOnClickListener(null);
                        hh.text.setClickable(false);
                    }
                }
            }
            int bg;
            String st;
            if (m.out) {
                switch (m.status) {
                    case Db.ST_SENDING:
                        st = m.scheduled() ? m.err + " • ДЕРЖИ — МЕНЮ"
                                : "ОТПРАВКА " + m.sent + "/" + m.parts + (m.err != null ? " • " + m.err : "...");
                        bg = Zx.BUB_OUT;
                        break;
                    case Db.ST_SENT: st = "ОТПРАВЛЕНО"; bg = Zx.BUB_OUT; break;
                    case Db.ST_DELIVERED: st = "ДОСТАВЛЕНО"; bg = Zx.BUB_OUT_OK; break;
                    case Db.ST_READ: st = "ПРОЧИТАНО"; bg = Zx.BUB_OUT_OK; break;
                    default:
                        st = "ОШИБКА: " + (m.err == null ? "?" : m.err) + "\nДЕРЖИ ДЛЯ ПОВТОРА";
                        bg = Zx.BUB_ERR;
                        break;
                }
                hh.lp.gravity = Gravity.END;
            } else {
                st = "";
                bg = m.kind == Db.KIND_BEACON ? Zx.BUB_BEACON : m.kind == Db.KIND_SMS ? Zx.BUB_SMS : Zx.BUB_IN;
                hh.lp.gravity = Gravity.START;
            }
            hh.bubble.setBackground(Zx.block(ChatActivity.this, bg, true));
            String saved = m.kind != Db.KIND_SMS && m.plain > m.parts ? " • ЭКОНОМИЯ " + (m.plain - m.parts) : "";
            // подпись — не шире содержимого пузыря, иначе в узком пузыре (картинка, формула) вторая строка обрезается
            ViewGroup.LayoutParams ip = hh.img.getLayoutParams();
            hh.meta.setMaxWidth(hh.img.getVisibility() == View.VISIBLE && ip != null && ip.width > 0
                    ? Math.max(ip.width, Zx.dp(ChatActivity.this, 200)) : maxW);
            hh.meta.setText(Zx.metaLine(Zx.time(m.ts), m.parts + " SMS", extra.replaceFirst("^ • ", ""), saved.replaceFirst("^ • ", ""))
                    + (st.isEmpty() ? "" : "\n" + st));
            hh.bubble.setLayoutParams(hh.lp);
            return cv;
        }
    }

    private static final class H {
        LinearLayout bubble;
        ImageView img;
        TextView text, meta;
        LinearLayout.LayoutParams lp;
    }
}
