package ru.pokrova.zxsms;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.ContactsContract;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

public class MainActivity extends Activity {

    private static final int REQ_PERMS = 1, REQ_CONTACT = 2, REQ_SOUND = 3;

    private final List<Db.Chat> chats = new ArrayList<>();
    private ChatAdapter adapter;
    private TextView permBar, emptyView;
    /** Текущая папка списка; СПАМ открывается из МЕНЮ. */
    private String box = Folders.MAIN;
    private LinearLayout tabs;
    private android.widget.HorizontalScrollView tabScroll;
    private static final int REQ_BOOK = 9;
    private EditText dlgPhone;
    private String dlgName;
    private AlertDialog newDlg;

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

        FrameLayout frame = new FrameLayout(this);
        LinearLayout root = Zx.paper(this, Zx.BLUE);
        frame.addView(root);

        root.addView(Zx.header(this, null, "ZX-SMS", "ЧАТ БЕЗ ИНТЕРНЕТА • v" + Updater.myVersionName(this) + " • GeX"));

        permBar = Zx.button(this, "! ДАТЬ ДОСТУП К SMS", Zx.RED, Zx.B_YELLOW);
        LinearLayout.LayoutParams pl = Zx.lp(-1, -2, 0);
        pl.topMargin = Zx.dp(this, 6);
        root.addView(permBar, pl);
        permBar.setOnClickListener(v -> askPerms());

        // папки: ОБЩИЕ | БАНКИ | ГОС | АКЦИИ | СЕРВИСЫ (видны, когда есть что раскладывать)
        tabScroll = new android.widget.HorizontalScrollView(this);
        tabScroll.setHorizontalScrollBarEnabled(false);
        tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabScroll.addView(tabs);
        LinearLayout.LayoutParams tl = Zx.lp(-1, -2, 0);
        tl.topMargin = Zx.dp(this, 6);
        root.addView(tabScroll, tl);

        FrameLayout listBox = new FrameLayout(this);
        listBox.setBackgroundColor(Zx.BLACK);
        LinearLayout.LayoutParams ll = Zx.lp(-1, 0, 1);
        ll.topMargin = Zx.dp(this, 6);
        root.addView(listBox, ll);

        ListView list = new ListView(this);
        list.setDivider(Zx.solid(Zx.BLUE));
        list.setDividerHeight(Zx.dp(this, 2));
        list.setSelector(Zx.solid(0x330000FF));
        adapter = new ChatAdapter();
        list.setAdapter(adapter);
        listBox.addView(list, new FrameLayout.LayoutParams(-1, -1));

        emptyView = Zx.text(this, "НЕТ ЧАТОВ\n\nНАЖМИ «НОВЫЙ ЧАТ»,\nВВЕДИ НОМЕР ДРУГА\nС УСТАНОВЛЕННЫМ ZX-SMS\n\nПРИЛОЖЕНИЕ СОЗДАЛ GeX\nг. СЕВАСТОПОЛЬ, 2026", 10, Zx.WHITE);
        emptyView.setGravity(Gravity.CENTER);
        listBox.addView(emptyView, new FrameLayout.LayoutParams(-1, -1));
        list.setEmptyView(emptyView);

        list.setOnItemClickListener((p, v, pos, id) -> openChat(chats.get(pos).k));
        list.setOnItemLongClickListener((p, v, pos, id) -> {
            chatMenu(chats.get(pos));
            return true;
        });

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bl = Zx.lp(-1, -2, 0);
        bl.topMargin = Zx.dp(this, 6);
        root.addView(bar, bl);
        TextView bNew = Zx.button(this, "+ НОВЫЙ ЧАТ", Zx.GREEN, Zx.BLACK);
        bNew.setOnClickListener(v -> newChat());
        bar.addView(bNew, Zx.lp(0, -2, 1));
        TextView bBook = Zx.button(this, "КНИГА", Zx.CYAN, Zx.BLACK);
        bBook.setOnClickListener(v -> startActivity(new Intent(this, ContactsActivity.class)));
        LinearLayout.LayoutParams bkl = Zx.lp(-2, -2, 0);
        bkl.leftMargin = Zx.dp(this, 6);
        bar.addView(bBook, bkl);
        TextView bMenu = Zx.button(this, "МЕНЮ", Zx.MAGENTA, Zx.B_WHITE);
        bMenu.setOnClickListener(v -> menu());
        LinearLayout.LayoutParams ml = Zx.lp(-2, -2, 0);
        ml.leftMargin = Zx.dp(this, 6);
        bar.addView(bMenu, ml);
        Zx.fitRow(bar);

        if (saved == null) {
            final Loader ld = new Loader(this);
            frame.addView(ld, new FrameLayout.LayoutParams(-1, -1));
            Snd.boot(this); // звук загрузки (МЕНЮ → ЗВУК → ЗВУК ЗАГРУЗКИ)
        }
        setContentView(frame);

        if (!Zx.prefs(this).getBoolean("privacyOk", false)) frame.postDelayed(() -> {
            if (!isFinishing()) privacy(true);
        }, saved == null ? 3200 : 300);
        handleShareIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleShareIntent(intent);
    }

    /** Ссылки вида sms:/smsto: и "Поделиться текстом" открывают новый чат. */
    private void handleShareIntent(Intent i) {
        if (i == null) return;
        if ((Intent.ACTION_SENDTO.equals(i.getAction()) || Intent.ACTION_VIEW.equals(i.getAction())) && i.getData() != null) {
            String num = i.getData().getSchemeSpecificPart();
            String body = i.getStringExtra("sms_body");
            if (num != null) {
                int q = num.indexOf('?');
                if (q >= 0) {
                    String qs = num.substring(q + 1);
                    num = num.substring(0, q);
                    if (body == null && qs.startsWith("body=")) body = Uri.decode(qs.substring(5));
                }
                num = num.split(",")[0].trim();
            }
            if (num != null && !num.isEmpty()) {
                String k = Zx.keyOf(num);
                Db.get(this).ensureChat(k, num, null);
                Intent ci = new Intent(this, ChatActivity.class).putExtra("k", k);
                if (body != null) ci.putExtra("body", body);
                startActivity(ci);
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        IntentFilter f = new IntentFilter(Zx.ACTION_UPDATE);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(upd, f, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(upd, f);
        Sender.kick(this);
        Folders.sortExistingOnce(this); // после обновления — разложить старые чаты
        Folders.cleanup(this, false); // хранение SMS и срок СПАМА (не чаще раза в 12 ч)
        Phonebook.syncSoon(this, this::refresh); // имена из телефонной книги (если включено)
        refresh();
        permBar.setVisibility(hasPerms() ? View.GONE : View.VISIBLE);
    }

    @Override
    protected void onPause() {
        super.onPause();
        try {
            unregisterReceiver(upd);
        } catch (Exception ignored) {
        }
    }

    private void refresh() {
        List<Db.Chat> all = Db.get(this).chats();
        boolean on = Folders.on(this);
        java.util.Map<String, int[]> cnt = new java.util.HashMap<>(); // папка → {чатов, непрочитанных}
        for (Db.Chat ch : all) {
            String f = on || Folders.SPAM.equals(Folders.of(ch)) ? Folders.of(ch) : Folders.MAIN;
            int[] n = cnt.get(f);
            if (n == null) cnt.put(f, n = new int[2]);
            n[0]++;
            n[1] += ch.unread;
        }
        if (!Folders.SPAM.equals(box) && (!on || !cnt.containsKey(box))) box = Folders.MAIN;
        chats.clear();
        for (Db.Chat ch : all) {
            String f = Folders.of(ch);
            if (!on && !Folders.SPAM.equals(f)) f = Folders.MAIN;
            if (f.equals(box)) chats.add(ch); // ORDER BY last_ts DESC — последнее сверху
        }
        adapter.notifyDataSetChanged();
        buildTabs(on, cnt);
        emptyView.setText(Folders.MAIN.equals(box)
                ? "НЕТ ЧАТОВ\n\nНАЖМИ «НОВЫЙ ЧАТ»,\nВВЕДИ НОМЕР ДРУГА\nС УСТАНОВЛЕННЫМ ZX-SMS\n\nПРИЛОЖЕНИЕ СОЗДАЛ GeX\nг. СЕВАСТОПОЛЬ, 2026"
                : "В ПАПКЕ «" + Folders.name(box) + "» ПУСТО");
    }

    /** Вкладки папок: только непустые; если всё в ОБЩИХ и не открыт СПАМ — строки нет. */
    private void buildTabs(boolean on, java.util.Map<String, int[]> cnt) {
        tabs.removeAllViews();
        List<String> show = new ArrayList<>();
        if (on) for (String f : Folders.TABS) if (Folders.MAIN.equals(f) || cnt.containsKey(f)) show.add(f);
        if (Folders.SPAM.equals(box)) {
            if (!show.contains(Folders.MAIN)) show.add(0, Folders.MAIN);
            show.add(Folders.SPAM);
        }
        tabScroll.setVisibility(show.size() > 1 ? View.VISIBLE : View.GONE);
        for (final String f : show) {
            int[] n = cnt.get(f);
            String label = Folders.name(f) + (n != null && n[1] > 0 && !Folders.SPAM.equals(f) ? " " + n[1] : "");
            boolean sel = f.equals(box);
            TextView t = Zx.text(this, label, 8, sel ? Zx.BLACK : Zx.B_WHITE);
            t.setBackgroundColor(sel ? Zx.B_YELLOW : Folders.SPAM.equals(f) ? Zx.RED : Zx.BLUE);
            int ph = Zx.dp(this, 10), pv = Zx.dp(this, 7);
            t.setPadding(ph, pv, ph, pv);
            t.setOnClickListener(v -> {
                if (f.equals(box)) return;
                box = f;
                Snd.ui(this, Snd.KEY);
                refresh();
            });
            LinearLayout.LayoutParams l = Zx.lp(-2, -2, 0);
            if (tabs.getChildCount() > 0) l.leftMargin = Zx.dp(this, 4);
            tabs.addView(t, l);
            if (sel) tabScroll.post(() -> tabScroll.smoothScrollTo(Math.max(0, t.getLeft() - Zx.dp(this, 24)), 0)); // выбранная — в зоне видимости
        }
    }

    private void openChat(String k) {
        startActivity(new Intent(this, ChatActivity.class).putExtra("k", k));
    }

    // ---------------- разрешения ----------------
    private String[] neededPerms() {
        List<String> p = new ArrayList<>();
        p.add(Manifest.permission.SEND_SMS);
        p.add(Manifest.permission.RECEIVE_SMS);
        if (Build.VERSION.SDK_INT >= 33) p.add(Manifest.permission.POST_NOTIFICATIONS);
        return p.toArray(new String[0]);
    }

    private boolean hasPerms() {
        return checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED;
    }

    private void askPerms() {
        if (Zx.prefs(this).getBoolean("askedOnce", false)
                && !shouldShowRequestPermissionRationale(Manifest.permission.SEND_SMS)
                && checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            new ZxDialog(this)
                    .setTitle("Доступ к SMS")
                    .setMessage("Система больше не показывает запрос. Откройте «О приложении» → Разрешения → SMS → Разрешить.\n\n"
                            + "Если пункт серый (Android 13+): в «О приложении» нажмите ⋮ вверху справа → «Разрешить ограниченные настройки», затем включите SMS.")
                    .setPositiveButton("ОТКРЫТЬ", (d, w) -> startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:" + getPackageName()))))
                    .setNegativeButton("ОТМЕНА", null).show();
            return;
        }
        Zx.prefs(this).edit().putBoolean("askedOnce", true).apply();
        requestPermissions(neededPerms(), REQ_PERMS);
    }

    @Override
    public void onRequestPermissionsResult(int rc, String[] p, int[] r) {
        if (rc == REQ_BOOK) {
            if (r.length > 0 && r[0] == PackageManager.PERMISSION_GRANTED) phonebookNow();
            else {
                Zx.prefs(this).edit().putBoolean("phonebook", false).apply();
                Toast.makeText(this, "Без доступа к контактам имена не подставляются", Toast.LENGTH_LONG).show();
            }
            return;
        }
        if (rc == 8) {
            if (r.length > 0 && r[0] == PackageManager.PERMISSION_GRANTED) SimDialog.show(this, null);
            return;
        }
        permBar.setVisibility(hasPerms() ? View.GONE : View.VISIBLE);
        if (!hasPerms()) Toast.makeText(this, "Без доступа к SMS чат работать не сможет", Toast.LENGTH_LONG).show();
    }

    // ---------------- новый чат ----------------
    private void newChat() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Zx.BLUE);
        int p = Zx.dp(this, 14);
        box.setPadding(p, p, p, p);
        box.addView(Zx.text(this, "НОМЕР ТЕЛЕФОНА:", 10, Zx.B_WHITE));
        dlgPhone = new EditText(this);
        dlgPhone.setInputType(InputType.TYPE_CLASS_PHONE);
        dlgPhone.setTypeface(Zx.font(this));
        dlgPhone.setTextSize(16);
        dlgPhone.setTextColor(Zx.B_YELLOW);
        dlgPhone.setHintTextColor(Zx.HINT);
        dlgPhone.setHint("+7 978 ...");
        dlgPhone.setBackground(Zx.block(this, Zx.BLACK, false));
        dlgPhone.setPadding(p, p, p, p);
        dlgName = null;
        LinearLayout.LayoutParams el = Zx.lp(-1, -2, 0);
        el.topMargin = Zx.dp(this, 10);
        box.addView(dlgPhone, el);
        TextView bContact = Zx.button(this, "ИЗ КОНТАКТОВ", Zx.CYAN, Zx.BLACK);
        bContact.setOnClickListener(v -> {
            try {
                startActivityForResult(new Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI), REQ_CONTACT);
            } catch (Exception e) {
                Toast.makeText(this, "Нет приложения контактов", Toast.LENGTH_SHORT).show();
            }
        });
        box.addView(bContact, el);
        TextView bOpen = Zx.button(this, "ОТКРЫТЬ ЧАТ", Zx.GREEN, Zx.BLACK);
        bOpen.setOnClickListener(v -> {
            String ph = dlgPhone.getText().toString().trim();
            if (Zx.keyOf(ph).length() < 3) {
                Toast.makeText(this, "Введите номер", Toast.LENGTH_SHORT).show();
                return;
            }
            String k = Zx.keyOf(ph);
            Db.get(this).ensureChat(k, ph, dlgName);
            if (newDlg != null) newDlg.dismiss();
            openChat(k);
        });
        box.addView(bOpen, el);
        newDlg = new ZxDialog(this).setView(box).show();
    }

    @Override
    protected void onActivityResult(int rc, int res, Intent data) {
        super.onActivityResult(rc, res, data);
        if (Avatar.onResult(this, rc, res, data)) return;
        if (rc == SmsStore.REQ_ROLE) {
            Toast.makeText(this, SmsStore.isDefault(this) ? "0 OK: ZX-SMS — основное SMS-приложение" : "Оставлено прежнее SMS-приложение", Toast.LENGTH_LONG).show();
            return;
        }
        if (rc == REQ_SOUND) {
            if (res == RESULT_OK && data != null && data.getData() != null) {
                String err = Snd.importCustom(this, data.getData());
                if (err == null) {
                    Snd.preview(this, Snd.CUSTOM);
                    Toast.makeText(this, "0 OK — свой звук сохранён (играет не дольше 10 секунд)", Toast.LENGTH_LONG).show();
                } else Toast.makeText(this, "Звук не подошёл: " + err, Toast.LENGTH_LONG).show();
            }
            return;
        }
        if (rc == REQ_CONTACT && res == RESULT_OK && data != null && data.getData() != null && dlgPhone != null) {
            try (Cursor c = getContentResolver().query(data.getData(), new String[]{
                    ContactsContract.CommonDataKinds.Phone.NUMBER, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    dlgPhone.setText(c.getString(0));
                    dlgName = c.getString(1);
                }
            } catch (Exception e) {
                Toast.makeText(this, "Не удалось прочитать контакт", Toast.LENGTH_SHORT).show();
            }
        }
    }

    // ---------------- меню чата ----------------
    private void chatMenu(final Db.Chat ch) {
        new ZxDialog(this)
                .setTitle(ch.title())
                .setItems(new String[]{"ПЕРЕИМЕНОВАТЬ", "КАРТИНКА", "ПАПКА: " + Folders.name(Folders.of(ch)) + (ch.folder == null ? " (АВТО)" : ""),
                        Folders.SPAM.equals(ch.folder) ? "УБРАТЬ ИЗ СПАМА" : "В СПАМ", "УДАЛИТЬ ЧАТ"}, (d, w) -> {
                    if (w == 0) rename(ch);
                    else if (w == 1) Avatar.menu(this, ch.k, ch.title(), this::refresh);
                    else if (w == 2) folderDialog(ch);
                    else if (w == 3) toggleSpam(ch);
                    else new ZxDialog(this).setMessage("Удалить переписку с " + ch.title() + "?")
                            .setPositiveButton("УДАЛИТЬ", (d2, w2) -> {
                                Db.get(this).deleteChat(ch.k);
                                refresh();
                            }).setNegativeButton("НЕТ", null).show();
                }).show();
    }

    /** Ручной выбор папки; «АВТОМАТИЧЕСКИ» — снова по отправителю и тексту. */
    private void folderDialog(final Db.Chat ch) {
        String[] items = new String[Folders.TABS.length + 1];
        items[0] = "АВТОМАТИЧЕСКИ" + (ch.auto != null ? " (" + Folders.name(ch.auto) + ")" : " (ОБЩИЕ)");
        for (int i = 0; i < Folders.TABS.length; i++) items[i + 1] = Folders.name(Folders.TABS[i]);
        int sel = 0;
        for (int i = 0; i < Folders.TABS.length; i++) if (Folders.TABS[i].equals(ch.folder)) sel = i + 1;
        new ZxDialog(this).setTitle("ПАПКА: " + ch.title()).setSingleChoiceItems(items, sel, (d, w) -> {
            d.dismiss();
            Db.get(this).setFolder(ch.k, w == 0 ? null : Folders.TABS[w - 1]);
            if (w > 0 && !Folders.on(this)) Zx.prefs(this).edit().putBoolean("folders", true).apply();
            refresh();
        }).setNegativeButton("ОТМЕНА", null).show();
    }

    private void toggleSpam(final Db.Chat ch) {
        if (Folders.SPAM.equals(ch.folder)) {
            Db.get(this).setFolder(ch.k, null);
            Toast.makeText(this, ch.title() + " — снова в обычных сообщениях", Toast.LENGTH_SHORT).show();
            refresh();
            return;
        }
        int days = Folders.spamDays(this);
        new ZxDialog(this).setTitle("В СПАМ: " + ch.title())
                .setMessage("Сообщения от этого номера будут приходить молча — без уведомлений и звука — и лежать в МЕНЮ › СПАМ.\n\n"
                        + (days == 0 ? "Сейчас настроено: удалять сразу — новые сообщения сохраняться не будут."
                        : days < 0 ? "Хранятся, пока не удалите сами." : "Удаляются сами через " + Folders.daysName(Folders.SPAM_DAYS, Folders.SPAM_NAMES, days).toLowerCase() + ".")
                        + "\n\nСрок — МЕНЮ › СОРТИРОВКА SMS.")
                .setPositiveButton("В СПАМ", (d, w) -> {
                    Db.get(this).setFolder(ch.k, Folders.SPAM);
                    Notifier.cancel(this, ch.k);
                    refresh();
                }).setNegativeButton("ОТМЕНА", null).show();
    }

    /** МЕНЮ › СПАМ: список СПАМА на главном экране (вкладка СПАМ). */
    private void openSpam() {
        box = Folders.SPAM;
        refresh();
        if (chats.isEmpty()) Toast.makeText(this, "В спаме пусто. Номер в спам — долгое нажатие на чат › В СПАМ", Toast.LENGTH_LONG).show();
    }

    /** НАЗАД из папки или СПАМА — сначала в ОБЩИЕ, а уже потом выход. */
    @Override
    public void onBackPressed() {
        if (!Folders.MAIN.equals(box)) {
            box = Folders.MAIN;
            refresh();
            return;
        }
        super.onBackPressed();
    }

    private int spamCount() {
        int n = 0;
        for (Db.Chat ch : Db.get(this).chats()) if (Folders.SPAM.equals(ch.folder)) n++;
        return n;
    }

    private void rename(final Db.Chat ch) {
        final EditText e = new EditText(this);
        e.setText(ch.name == null ? "" : ch.name);
        e.setSingleLine(true);
        new ZxDialog(this).setTitle("Имя для " + ch.sub()).setView(e)
                .setPositiveButton("OK", (d, w) -> {
                    Db.get(this).rename(ch.k, e.getText().toString().trim());
                    refresh();
                }).setNegativeButton("ОТМЕНА", null).show();
    }

    // ---------------- МЕНЮ ----------------
    // Дерево: корень → ТЕМА / ЗВУК / НАСТРОЙКИ / ПОМОЩЬ. Переключатели сразу показывают новое состояние
    // (подменю открывается заново), НАЗАД возвращает на уровень выше.

    private static final String SUB = "\u00A0\u00A0>"; // неразрывные: «>» не уезжает на отдельную строку

    private static String onOff(boolean v) {
        return v ? "ВКЛ" : "ВЫКЛ";
    }

    /** Список-подменю с кнопкой НАЗАД (back == null — корень, кнопка ЗАКРЫТЬ). */
    private void submenu(String title, String[] items, android.content.DialogInterface.OnClickListener click, Runnable back) {
        ZxDialog b = new ZxDialog(this);
        b.setTitle(title).setItems(items, click);
        if (back != null) b.setNegativeButton("< НАЗАД", (d, w) -> back.run());
        else b.setNegativeButton("ЗАКРЫТЬ", null);
        b.show();
    }

    private void menu() {
        String[] items = {
                "ОБНОВЛЕНИЕ (ОТКРЫТЬ САЙТ)",
                "ТЕМА: " + Zx.THEME_NAMES[Zx.theme(this)] + SUB,
                "ЗВУК" + SUB,
                "НАСТРОЙКИ" + SUB,
                "СОРТИРОВКА SMS" + SUB,
                "ПОМОЩЬ" + SUB,
                "♥ ПОДДЕРЖАТЬ АВТОРА"};
        submenu("ZX-SMS v" + Updater.myVersionName(this), items, (d, w) -> {
            switch (w) {
                case 0: Updater.check(this); break;
                case 1: menuTheme(); break;
                case 2: menuSound(); break;
                case 3: menuSettings(); break;
                case 4: menuSort(); break;
                case 5: menuHelp(); break;
                case 6: donate(); break;
            }
        }, null);
    }

    private static final String[] THEME_HINTS = {
            "как в 1982-м", "тёмные чернила на оливковом стекле", "зелёный люминофор терминала",
            "спокойные цвета, обычный шрифт", "ночные цвета мессенджера"};

    /** ТЕМА: выбор сразу пересоздаёт экран. */
    private void menuTheme() {
        String[] names = new String[Zx.THEMES];
        for (int i = 0; i < Zx.THEMES; i++) names[i] = Zx.THEME_NAMES[i] + " — " + THEME_HINTS[i];
        new ZxDialog(this).setTitle("ТЕМА")
                .setSingleChoiceItems(names, Zx.theme(this), (d, w) -> {
                    d.dismiss();
                    if (w == Zx.theme(this)) return;
                    Zx.setTheme(this, w);
                    Snd.ui(this, Snd.SEND);
                    recreate();
                })
                .setNegativeButton("< НАЗАД", (d, w) -> menu()).show();
    }

    /** ЗВУК: переключатели и выбор звуков сообщения и загрузки. */
    private void menuSound() {
        String[] items = {
                "АВТОПЛЕЙ ГОЛОСОВЫХ: " + onOff(Zx.prefs(this).getBoolean("autoPlay", false)),
                "ЗВУКИ ИНТЕРФЕЙСА: " + onOff(Snd.uiOn(this)),
                "ЩЕЛЧОК ПРИ НАБОРЕ: " + onOff(Snd.keysOn(this)),
                "ЗВУК НОВОГО СООБЩЕНИЯ: " + onOff(Snd.notifyOn(this)),
                "ЗВУК СООБЩЕНИЯ ПО ТЕМЕ: " + Snd.label(Snd.notifyChoice(this)) + SUB,
                "ЗВУК ЗАГРУЗКИ ПРИЛОЖЕНИЯ: " + Snd.label(Snd.bootChoice(this)) + SUB};
        submenu("ЗВУК", items, (d, w) -> {
            android.content.SharedPreferences.Editor e = Zx.prefs(this).edit();
            switch (w) {
                case 0: {
                    boolean on = !Zx.prefs(this).getBoolean("autoPlay", false);
                    e.putBoolean("autoPlay", on).apply();
                    Toast.makeText(this, on ? "Голосовые (до 8 с) играют сразу при получении" : "Голосовые — по кнопке ▶", Toast.LENGTH_SHORT).show();
                    break;
                }
                case 1:
                    e.putBoolean("uiSnd", !Snd.uiOn(this)).apply();
                    Snd.ui(this, Snd.SEND);
                    break;
                case 2:
                    e.putBoolean("keySnd", !Snd.keysOn(this)).apply();
                    if (Snd.keysOn(this) && !Snd.uiOn(this)) Zx.prefs(this).edit().putBoolean("uiSnd", true).apply();
                    Snd.ui(this, Snd.KEY);
                    break;
                case 3:
                    e.putBoolean("notifySndOn", !Snd.notifyOn(this)).apply();
                    if (Snd.notifyOn(this)) Snd.preview(this, Snd.notifyChoice(this));
                    break;
                case 4:
                    menuMsgSound();
                    return;
                case 5:
                    menuBootSound();
                    return;
            }
            menuSound();
        }, this::menu);
    }

    /** Звук сообщения: АВТО (по теме), звук любой темы, системный или свой файл. Выбор сразу звучит. */
    private void menuMsgSound() {
        final List<String> keys = new ArrayList<>(), names = new ArrayList<>();
        keys.add(Snd.AUTO);
        names.add("АВТО (СЕЙЧАС " + Zx.THEME_NAMES[Zx.theme(this)] + ")");
        for (int i = 0; i < Zx.THEMES; i++) {
            keys.add(Snd.THEME_SND[i]);
            names.add(Zx.THEME_NAMES[i]);
        }
        keys.add(Snd.SYSTEM);
        names.add("СИСТЕМНЫЙ ЗВУК ТЕЛЕФОНА");
        keys.add(Snd.CUSTOM);
        names.add(Snd.customFile(this).isFile() ? "СВОЙ ФАЙЛ (ЗАГРУЖЕН)" : "СВОЙ ФАЙЛ...");
        int sel = Math.max(0, keys.indexOf(Snd.notifyChoice(this)));
        new ZxDialog(this).setTitle("ЗВУК СООБЩЕНИЯ")
                .setSingleChoiceItems(names.toArray(new String[0]), sel, (d, w) -> {
                    String key = keys.get(w);
                    if (Snd.CUSTOM.equals(key) && !Snd.customFile(this).isFile()) {
                        d.dismiss();
                        pickCustomSound();
                        return;
                    }
                    Zx.prefs(this).edit().putString("notifySnd", key).putBoolean("notifySndOn", true).apply();
                    Snd.preview(this, key);
                })
                .setNeutralButton("СВОЙ ФАЙЛ", (d, w) -> pickCustomSound())
                .setNegativeButton("< НАЗАД", (d, w) -> {
                    Snd.stopAll();
                    menuSound();
                }).show();
    }

    /** Звук загрузки (заставки): АВТО, звук любой темы или выключен. */
    private void menuBootSound() {
        final List<String> keys = new ArrayList<>(), names = new ArrayList<>();
        keys.add(Snd.AUTO);
        names.add("АВТО (СЕЙЧАС " + Zx.THEME_NAMES[Zx.theme(this)] + ")");
        for (int i = 0; i < Zx.THEMES; i++) {
            keys.add(Snd.THEME_SND[i]);
            names.add(Zx.THEME_NAMES[i]);
        }
        keys.add(Snd.OFF);
        names.add("ВЫКЛ");
        int sel = Math.max(0, keys.indexOf(Snd.bootChoice(this)));
        new ZxDialog(this).setTitle("ЗВУК ЗАГРУЗКИ")
                .setSingleChoiceItems(names.toArray(new String[0]), sel, (d, w) -> {
                    Zx.prefs(this).edit().putString("bootSnd", keys.get(w)).apply();
                    Snd.previewBoot(this, keys.get(w));
                })
                .setNegativeButton("< НАЗАД", (d, w) -> {
                    Snd.stopAll();
                    menuSound();
                }).show();
    }

    /** НАСТРОЙКИ. */
    private void menuSettings() {
        final boolean px = Zx.pixelMessages(this);
        String[] items = {
                "МОЁ ИМЯ ДЛЯ ВИЗИТКИ",
                "СДЕЛАТЬ ОСНОВНЫМ: " + onOff(SmsStore.isDefault(this)),
                "ОБЫЧНОЙ SMS, ЕСЛИ ДЕШЕВЛЕ: " + onOff(Sender.autoPlain(this)),
                "SIM ДЛЯ ОТПРАВКИ",
                "ТОЛЬКО ЭТА SIM: " + onOff(Sender.onlySim(this)),
                "ШРИФТ СООБЩЕНИЙ: " + (Zx.modern(this) ? "ОБЫЧНЫЙ (ТЕМА)" : px ? "ZX (ПИКСЕЛЬ)" : "ОБЫЧНЫЙ"),
                "ОТЧЁТ О ПРОЧТЕНИИ: " + onOff(ChatActivity.readReceipts(this)),
                "ПАУЗА МЕЖДУ SMS: " + pauseName(Sender.pauseSetting(this))};
        submenu("НАСТРОЙКИ", items, (d, w) -> {
            switch (w) {
                case 0: myName(); return;
                case 1: defaultSmsDialog(); return;
                case 2: {
                    boolean on = !Sender.autoPlain(this);
                    Zx.prefs(this).edit().putBoolean("autoPlain", on).apply();
                    Toast.makeText(this, on
                            ? "Если обычная SMS выходит не дороже ZX, текст уйдёт обычной — её прочтёт любой телефон"
                            : "Текст всегда уходит через ZX (обычной SMS — долгим нажатием на ПУСК)", Toast.LENGTH_LONG).show();
                    break;
                }
                case 3: SimDialog.show(this, null); return;
                case 4: onlySimDialog(); return;
                case 5:
                    if (Zx.modern(this)) {
                        Toast.makeText(this, "В темах MODERN и TELEGRAM — всегда обычный шрифт", Toast.LENGTH_LONG).show();
                        return;
                    }
                    Zx.prefs(this).edit().putBoolean("pixelMsgs", !px).apply();
                    break;
                case 6: {
                    boolean on = !ChatActivity.readReceipts(this);
                    Zx.prefs(this).edit().putBoolean("readReceipts", on).apply();
                    if (on) textDialog("ОТЧЁТ О ПРОЧТЕНИИ",
                            "Когда вы открываете чат с новыми сообщениями, собеседник увидит у себя «ПРОЧИТАНО».\n\n"
                                    + "Это 1 SMS за пачку прочитанного (до 16 сообщений, через 15 секунд после последнего) — "
                                    + "по цене вашего тарифа. Уходит только тем, у кого ZX-SMS 3.8 и новее.\n\n"
                                    + "Ваши «ПРОЧИТАНО» приходят независимо от этой настройки — если её включил собеседник.", Zx.B_WHITE);
                    else Toast.makeText(this, "Отчёты о прочтении не отправляются", Toast.LENGTH_SHORT).show();
                    break;
                }
                case 7:
                    pauseDialog();
                    return;
            }
            menuSettings();
        }, this::menu);
    }

    /** СОРТИРОВКА SMS: папки, спам, хранение, имена из телефонной книги — всё в одном месте. */
    private void menuSort() {
        int keep = Folders.keepDays(this);
        String[] items = {
                "ПАПКИ (БАНКИ, ГОС, АКЦИИ, СЕРВИСЫ): " + onOff(Folders.on(this)),
                "ОТКРЫТЬ СПАМ (" + spamCount() + ")",
                "СКОЛЬКО ХРАНИТЬ СПАМ: " + Folders.daysName(Folders.SPAM_DAYS, Folders.SPAM_NAMES, Folders.spamDays(this)) + SUB,
                "ОЧИСТКА СТАРЫХ SMS: " + (keep == 0 ? "ВЫКЛ" : Folders.daysName(Folders.KEEP_DAYS, Folders.KEEP_NAMES, keep)
                        + (Folders.keepMainToo(this) ? ", ВСЁ" : ", РАССЫЛКИ")) + SUB,
                "ИМЕНА ИЗ ТЕЛЕФОННОЙ КНИГИ: " + onOff(Phonebook.active(this)),
                "КАК ЭТО РАБОТАЕТ"};
        submenu("СОРТИРОВКА SMS", items, (d, w) -> {
            switch (w) {
                case 0: {
                    boolean on = !Folders.on(this);
                    Zx.prefs(this).edit().putBoolean("folders", on).apply();
                    Toast.makeText(this, on ? "Обычные SMS раскладываются по папкам. Знакомые — всегда в ОБЩИХ"
                            : "Все чаты в одном списке", Toast.LENGTH_LONG).show();
                    refresh();
                    break;
                }
                case 1: openSpam(); return;
                case 2: spamDialog(); return;
                case 3: keepDialog(); return;
                case 4: phonebookToggle(); return;
                case 5:
                    textDialog("СОРТИРОВКА SMS",
                            "Работает, когда ZX-SMS — основное SMS-приложение. Всё считается на телефоне.\n\n"
                                    + "ОБЩИЕ — люди: личные номера, книга ZX-SMS, телефонная книга, те, кому вы писали.\n"
                                    + "ГОС — МЧС, Госуслуги, тревоги и оповещения.\nБАНКИ — 900, банки, покупки и переводы.\n"
                                    + "АКЦИИ — скидки и промокоды.\nСЕРВИСЫ — коды, доставка, операторы связи.\n\n"
                                    + "Не туда попало? Долгое нажатие на чат › ПАПКА.\n"
                                    + "Надоедают? Долгое нажатие › В СПАМ: сообщения придут молча и удалятся сами.\n\n"
                                    + "Уведомления о новых SMS приходят из любой папки, кроме СПАМА.", Zx.B_WHITE);
                    return;
            }
            menuSort();
        }, this::menu);
    }

    /** Имена из телефонной книги: включение спрашивает разрешение «Контакты». */
    private void phonebookToggle() {
        if (Phonebook.active(this)) {
            Zx.prefs(this).edit().putBoolean("phonebook", false).apply();
            Toast.makeText(this, "Имена из телефонной книги больше не подставляются (уже записанные остаются)", Toast.LENGTH_LONG).show();
            menuSort();
            return;
        }
        new ZxDialog(this).setTitle("ИМЕНА ИЗ ТЕЛЕФОННОЙ КНИГИ")
                .setMessage("ZX-SMS будет брать имена из книги телефона:\n\n"
                        + "• у чатов без имени появится имя, как в книге телефона;\n"
                        + "• собеседники с ZX-SMS сами попадут в КНИГУ ZX-SMS под этим именем;\n"
                        + "• знакомые всегда остаются в папке ОБЩИЕ.\n\n"
                        + "Книга только читается и никуда не отправляется. Ваши переименования не меняются.")
                .setPositiveButton("ВКЛЮЧИТЬ", (d, w) -> {
                    Zx.prefs(this).edit().putBoolean("phonebook", true).remove("pbSyncAt").apply();
                    if (Phonebook.allowed(this)) phonebookNow();
                    else requestPermissions(new String[]{Manifest.permission.READ_CONTACTS}, REQ_BOOK);
                }).setNegativeButton("ОТМЕНА", (d, w) -> menuSort()).show();
    }

    private void phonebookNow() {
        Zx.prefs(this).edit().remove("pbSyncAt").apply();
        Phonebook.syncSoon(this, this::refresh);
        Toast.makeText(this, "Имена из телефонной книги подставлены", Toast.LENGTH_SHORT).show();
    }

    /** ХРАНЕНИЕ SMS: срок и что чистить. По умолчанию выключено. */
    private void keepDialog() {
        int cur = 0;
        for (int i = 0; i < Folders.KEEP_DAYS.length; i++) if (Folders.KEEP_DAYS[i] == Folders.keepDays(this)) cur = i;
        new ZxDialog(this).setTitle("ХРАНИТЬ SMS").setSingleChoiceItems(Folders.KEEP_NAMES, cur, (d, w) -> {
            d.dismiss();
            final int days = Folders.KEEP_DAYS[w];
            if (days == 0) {
                Zx.prefs(this).edit().putInt("keepDays", 0).apply();
                Toast.makeText(this, "Очистка выключена — все SMS хранятся", Toast.LENGTH_SHORT).show();
                menuSort();
                return;
            }
            new ZxDialog(this).setTitle("ЧТО ЧИСТИТЬ? (" + Folders.KEEP_NAMES[w] + ")")
                    .setItems(new String[]{"ТОЛЬКО РАССЫЛКИ: БАНКИ, ГОС, АКЦИИ, СЕРВИСЫ", "ВСЁ, ВКЛЮЧАЯ ЛИЧНЫЕ ПЕРЕПИСКИ (ОБЩИЕ)"}, (d2, w2) ->
                            new ZxDialog(this).setTitle("ВКЛЮЧИТЬ ОЧИСТКУ?")
                                    .setMessage("SMS старше «" + Folders.KEEP_NAMES[w].toLowerCase() + "» будут удаляться из ZX-SMS "
                                            + (w2 == 0 ? "в папках БАНКИ, ГОС, АКЦИИ и СЕРВИСЫ. Личные переписки не трогаются." : "во всех папках, включая личные переписки.")
                                            + "\n\nУдалённое не вернуть. Неотправленные и отложенные сообщения не удаляются. Сообщения автора не удаляются."
                                            + "\nВ общей памяти SMS Android копии остаются (их видно в другом SMS-приложении).")
                                    .setPositiveButton("ВКЛЮЧИТЬ", (d3, w3) -> {
                                        Zx.prefs(this).edit().putInt("keepDays", days).putBoolean("keepMain", w2 == 1).apply();
                                        Folders.cleanup(this, true);
                                        refresh();
                                        Toast.makeText(this, "Очистка включена", Toast.LENGTH_SHORT).show();
                                    }).setNegativeButton("ОТМЕНА", null).show()).show();
        }).setNegativeButton("< НАЗАД", (d, w) -> menuSort()).show();
    }

    /** СПАМ: сколько хранить. По умолчанию 3 месяца. */
    private void spamDialog() {
        int cur = 3;
        for (int i = 0; i < Folders.SPAM_DAYS.length; i++) if (Folders.SPAM_DAYS[i] == Folders.spamDays(this)) cur = i;
        new ZxDialog(this).setTitle("СКОЛЬКО ХРАНИТЬ СПАМ").setSingleChoiceItems(Folders.SPAM_NAMES, cur, (d, w) -> {
            d.dismiss();
            Zx.prefs(this).edit().putInt("spamDays", Folders.SPAM_DAYS[w]).apply();
            Folders.cleanup(this, true);
            refresh();
            Toast.makeText(this, w == 0 ? "Сообщения от номеров в спаме не сохраняются" : "Спам: " + Folders.SPAM_NAMES[w].toLowerCase(), Toast.LENGTH_SHORT).show();
            menuSort();
        }).setNegativeButton("< НАЗАД", (d, w) -> menuSort()).show();
    }

    /** ПОМОЩЬ. */
    private void menuHelp() {
        String[] items = {
                "ЖУРНАЛ ОТПРАВКИ",
                "ТЕСТ СЖАТИЯ",
                "БЕЗОПАСНОСТЬ",
                "КАК ЭТО РАБОТАЕТ",
                "ЕСЛИ SMS НЕ УХОДЯТ / НЕ ПРИХОДЯТ",
                "ЧТО ПОМОГАЕТ: ЭКОНОМИЯ И СВЯЗЬ",
                "СЧЁТЧИК SMS",
                "НАПИСАТЬ АВТОРУ"};
        submenu("ПОМОЩЬ", items, (d, w) -> {
            switch (w) {
                case 0: sendLog(); break;
                case 1: compressionTest(); break;
                case 2: privacy(false); break;
                case 3: about(); break;
                case 4: sendHelp(); break;
                case 5: tips(); break;
                case 6: counter(); break;
                case 7: writeAuthor(); break;
            }
        }, this::menu);
    }

    /**
     * Написать автору: чат с GeX (номер в интерфейсе не показывается). Только когда ZX-SMS — основное
     * SMS-приложение: иначе ответ автора уйдёт в другое приложение и переписка разорвётся.
     */
    private void writeAuthor() {
        if (!SmsStore.isDefault(this)) {
            new ZxDialog(this).setTitle("НАПИСАТЬ АВТОРУ")
                    .setMessage("Написать автору (GeX) можно, когда ZX-SMS — основное приложение для SMS: "
                            + "так ответ придёт прямо сюда, в этот же чат.\n\n"
                            + "Сообщение уйдёт обычной SMS-ценой вашего тарифа. Вопросы, идеи, найденные ошибки — всё пригодится.")
                    .setPositiveButton("СДЕЛАТЬ ОСНОВНЫМ", (d, w) -> SmsStore.request(this))
                    .setNegativeButton("< НАЗАД", (d, w) -> menuHelp()).show();
            return;
        }
        String k = Zx.keyOf(Zx.AUTHOR_PHONE);
        Db.get(this).ensureChat(k, Zx.AUTHOR_PHONE, Zx.AUTHOR_NAME);
        openChat(k);
    }

    private void pickCustomSound() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*");
        try {
            startActivityForResult(i, REQ_SOUND);
        } catch (Exception e) {
            Toast.makeText(this, "Нет приложения для выбора файлов", Toast.LENGTH_LONG).show();
        }
    }

    /** Поддержать автора: объяснение и переход на ЮMoney в браузере. */
    private void donate() {
        TextView tv = Zx.text(this, "ZX-SMS бесплатное, без рекламы и регистрации — и таким останется.\n\n"
                + "Если приложение выручило вас без интернета — можно поддержать автора: "
                + "это время на новые функции, тесты на разных телефонах и оплату сайта.\n\n"
                + "Откроется страница ЮMoney в браузере (у самого приложения доступа к интернету нет). "
                + "Сумму выбираете сами, данные карты вводятся только на сайте ЮMoney.\n\n"
                + "Спасибо! GeX, г. Севастополь", 9, Zx.B_WHITE);
        int p = Zx.dp(this, 16);
        tv.setPadding(p, p, p, p);
        tv.setBackgroundColor(Zx.MAGENTA);
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(tv);
        new ZxDialog(this).setTitle("♥ ПОДДЕРЖАТЬ АВТОРА").setView(sv)
                .setPositiveButton("ОТКРЫТЬ ЮMONEY", (d, w) -> Updater.open(this, Updater.DONATE))
                .setNegativeButton("ПОЗЖЕ", null).show();
    }

    /** Работать только с одной SIM: принимать ZX-кадры только с неё и отправлять только с неё. */
    private void onlySimDialog() {
        if (Sender.onlySim(this)) {
            Zx.prefs(this).edit().putBoolean("onlySim", false).apply();
            Toast.makeText(this, "ZX-SMS снова работает со всеми SIM", Toast.LENGTH_LONG).show();
            return;
        }
        new ZxDialog(this).setTitle("ТОЛЬКО ОДНА SIM")
                .setMessage("ZX-SMS будет отправлять и принимать ZX-сообщения только через выбранную SIM. "
                        + "ZX-кадры, пришедшие на другую SIM, приложение пропустит — их покажет обычное SMS-приложение.\n\n"
                        + "Учтите: Android не умеет давать доступ к SMS «на одну SIM» — разрешение одно на весь телефон. "
                        + "Этот режим ограничивает, что ZX-SMS обрабатывает, а не что система ему разрешает.")
                .setPositiveButton("ВЫБРАТЬ SIM", (d, w) -> SimDialog.show(this, () -> {
                    if (Sender.simId(this) >= 0) {
                        Zx.prefs(this).edit().putBoolean("onlySim", true).apply();
                        Toast.makeText(this, "0 OK — ZX-SMS работает только с этой SIM", Toast.LENGTH_LONG).show();
                    } else Toast.makeText(this, "Нужно выбрать конкретную SIM", Toast.LENGTH_LONG).show();
                }))
                .setNegativeButton("ОТМЕНА", null).show();
    }

    /** Экран «что видит приложение». first — показ при первом запуске. */
    private void privacy(final boolean first) {
        String msg = "ЧТО ДЕЛАЕТ ZX-SMS С ВАШИМИ SMS\n\n"
                + "• Читает только SMS, которые начинаются с «ZX». Остальные (банк, Госуслуги, коды) приложение "
                + "отбрасывает сразу, не сохраняя и не разбирая.\n\n"
                + "• Исключение — если вы сами сделаете ZX-SMS основным SMS-приложением (МЕНЮ). Тогда Android обязывает "
                + "его хранить всю переписку — как любое SMS-приложение. Это необязательно.\n\n"
                + "• У приложения НЕТ доступа к интернету. Проверьте: Настройки → Приложения → ZX-SMS → Разрешения — "
                + "пункта «Интернет» там нет. В интернет оно ничего передать не может; SMS уходят только тому, кому вы сами нажали ПУСК.\n\n"
                + "• Переписка хранится только в телефоне. Серверов нет.\n\n"
                + "• Геопозицию приложение узнаёт только когда вы нажали ГДЕ, и только вставляет её в поле ввода — "
                + "отправить или стереть решаете вы.\n\n"
                + "• SMS не шифруются. ZX — это сжатие, как в архиваторе. Оператор видит, кто, кому и когда пишет.\n\n"
                + "• Исходный код открыт: github.com/Pochinit/ZX-SMS\n\n"
                + "ПОДПИСЬ ЭТОЙ КОПИИ (SHA-256)\n" + Updater.certSha256(this) + "\n"
                + "Должна совпадать с подписью на сайте — иначе это подделка, удалите её.";
        TextView tv = Zx.text(this, msg, 8, Zx.B_WHITE);
        tv.setTextIsSelectable(true);
        int p = Zx.dp(this, 14);
        tv.setPadding(p, p, p, p);
        tv.setBackgroundColor(Zx.BLACK);
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(tv);
        AlertDialog.Builder b = new ZxDialog(this).setTitle(first ? "ДОБРО ПОЖАЛОВАТЬ В ZX-SMS" : "БЕЗОПАСНОСТЬ").setView(sv)
                .setCancelable(!first)
                .setPositiveButton("ПОНЯТНО", (d, w) -> Zx.prefs(this).edit().putBoolean("privacyOk", true).apply());
        if (first) b.setNeutralButton("ОФОРМЛЕНИЕ", (d, w) -> {
            Zx.prefs(this).edit().putBoolean("privacyOk", true).apply();
            menuTheme();
        });
        b.show();
    }

    private void defaultSmsDialog() {
        boolean on = SmsStore.isDefault(this);
        new ZxDialog(this).setTitle("ОСНОВНОЕ SMS-ПРИЛОЖЕНИЕ")
                .setMessage(on
                        ? "ZX-SMS сейчас основное SMS-приложение: ZX-кадры в общей переписке отмечаются прочитанными, как только вы читаете их здесь, "
                        + "обычные SMS тоже приходят сюда.\n\nВернуть прежнее приложение: Настройки → Приложения по умолчанию → SMS."
                        : "Android разрешает отмечать SMS прочитанными только основному SMS-приложению. Если сделать основным ZX-SMS:\n\n"
                        + "• ZX-кадры в общей переписке станут прочитанными, как только вы прочтёте сообщение здесь;\n"
                        + "• обычные SMS тоже будут приходить в ZX-SMS (ответить обычной SMS — долгое нажатие на ПУСК);\n"
                        + "• MMS ZX-SMS не поддерживает — придёт уведомление, на время MMS включите прежнее приложение.\n\n"
                        + "Вернуть всё назад можно в любой момент.")
                .setPositiveButton(on ? "ВЕРНУТЬ ПРЕЖНЕЕ" : "СДЕЛАТЬ ОСНОВНЫМ", (d, w) -> {
                    if (on) SmsStore.openDefaultApps(this);
                    else SmsStore.request(this);
                }).setNegativeButton("ОТМЕНА", null).show();
    }

    private void textDialog(String title, String msg, int color) {
        TextView tv = Zx.text(this, msg, 8, color);
        tv.setTextIsSelectable(true);
        int p = Zx.dp(this, 14);
        tv.setPadding(p, p, p, p);
        tv.setBackgroundColor(Zx.BLACK);
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(tv);
        new ZxDialog(this).setTitle(title).setView(sv).setPositiveButton("OK", null).show();
    }

    private void sendHelp() {
        String fw = Zx.askingFirmware();
        String text = "ZX-SMS шлёт части по одной, ждёт подтверждения от оператора и делает паузу между SMS "
                        + "(НАСТРОЙКИ › ПАУЗА МЕЖДУ SMS), при ошибке повторяет до 5 раз и сам замедляется. "
                        + "Если всё равно не уходит — проверьте по порядку:\n\n"
                        + "1. ОКНО «ПРИЛОЖЕНИЕ ОТПРАВИТ SMS» ПЕРЕД КАЖДОЙ SMS.\n" + Zx.smsAskHelp(fw) + "\n\n"
                        + "2. ОПЕРАТОР РЕЖЕТ ПАЧКИ.\nКартинка на 10–16 SMS может упереться в антиспам оператора. "
                        + "НАСТРОЙКИ › ПАУЗА МЕЖДУ SMS › 15 или 30 С — дольше, зато доходит.\n\n"
                        + "3. ЭКОНОМИЯ БАТАРЕИ.\nZX-SMS → Батарея → «Разрешить фоновую активность» / «Без ограничений».\n\n"
                        + "4. ДВЕ SIM.\nЕсли в телефоне «Спрашивать каждый раз» — выберите SIM здесь: МЕНЮ → SIM ДЛЯ ОТПРАВКИ.\n\n"
                        + "5. КОДИРОВКА SMS.\nСообщения → Настройки → «Кодировка» → «GSM-алфавит» или «Авто». В режиме «Юникод» каждая ZX-SMS стоит 3 SMS.\n\n"
                        + "6. ЛИМИТ ANDROID.\nAndroid просит подтверждение, если приложение шлёт больше 30 SMS за 30 минут — нажмите «Разрешить всегда».\n\n"
                        + "7. ZX-SMS ПРИХОДЯТ В ОБЫЧНЫЕ «СООБЩЕНИЯ», А ЗДЕСЬ ИХ НЕТ.\nПока ZX-SMS не основное приложение, каждую SMS видят оба — "
                        + "в «Сообщениях» кадр выглядит абракадаброй, в ZX-SMS — расшифровкой. Если в ZX-SMS пусто, прошивка не будит его при новой SMS: "
                        + "включите «Автозапуск» (Xiaomi: Настройки › Приложения › ZX-SMS › Автозапуск; OPPO/vivo: «Автозапуск» или "
                        + "«Разрешить фоновую активность») и проверьте, что доступ к SMS выдан. Проще всего — МЕНЮ › СДЕЛАТЬ ОСНОВНЫМ.\n\n"
                        + "Точную причину видно в МЕНЮ → ЖУРНАЛ ОТПРАВКИ (коды ошибок оператора).";
        TextView tv = Zx.text(this, text, 8, Zx.B_WHITE);
        tv.setTextIsSelectable(true);
        int p = Zx.dp(this, 14);
        tv.setPadding(p, p, p, p);
        tv.setBackgroundColor(Zx.BLACK);
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(tv);
        new ZxDialog(this).setTitle("ЕСЛИ SMS НЕ УХОДЯТ / НЕ ПРИХОДЯТ").setView(sv)
                .setPositiveButton("НАСТРОЙКИ ZX-SMS", (d, w) -> Zx.openSmsPermissions(this))
                .setNegativeButton("OK", null).show();
    }

    private static final int[] PAUSES = {-1, 1, 5, 15, 30, 60};

    private static String pauseName(int p) {
        return p < 0 ? "АВТО" : p + " С";
    }

    /** Пауза между SMS одной пачки: оператор или прошивка режут частые SMS как спам. */
    private void pauseDialog() {
        String[] items = new String[PAUSES.length];
        for (int i = 0; i < PAUSES.length; i++)
            items[i] = PAUSES[i] < 0 ? "АВТО (1,5 С › 5 › 10 С, ПОСЛЕ ОШИБКИ — ДОЛЬШЕ)" : PAUSES[i] + " С";
        new ZxDialog(this).setTitle("ПАУЗА МЕЖДУ SMS")
                .setItems(items, (d, w) -> {
                    Zx.prefs(this).edit().putInt("smsPause", PAUSES[w]).apply();
                    Toast.makeText(this, "Пауза: " + pauseName(PAUSES[w]), Toast.LENGTH_SHORT).show();
                    menuSettings();
                })
                .setNegativeButton("ОТМЕНА", (d, w) -> menuSettings()).show();
    }

    /** Что помогает: как платить меньше и как связаться, когда связь плохая. */
    private void tips() {
        textDialog("ЧТО ПОМОГАЕТ",
                "ЭКОНОМИЯ\n\n"
                        + "• ПАКЕТ SMS У ОПЕРАТОРА. Посмотрите в приложении оператора: часто SMS-пакет или безлимит на SMS стоит дешевле поштучных. "
                        + "У Т2 в «Центре обмена» неизрасходованные минуты и гигабайты можно обменять, в том числе на безлимит SMS; "
                        + "на «Маркете Т2» SMS можно купить у других абонентов.\n\n"
                        + "• «ОБЫЧНОЙ SMS, ЕСЛИ ДЕШЕВЛЕ» (НАСТРОЙКИ). Короткое уйдёт обычной SMS, длинное — через ZX: всегда минимум.\n\n"
                        + "• ДЛИННОЕ ВЫГОДНЕЕ. Одна ZX-SMS вмещает ~300–360 русских букв против 70 у обычной.\n\n"
                        + "• ЛАТИНИЦА. Если у собеседника ZX-SMS 3.8+, английский текст сжимается своим словарём: ~350 букв в одной SMS.\n\n"
                        + "• КАРТИНКИ: РИСУНОК (ВЕКТОР) обычно в разы дешевле фото — схема, план, подпись.\n\n"
                        + "СВЯЗЬ\n\n"
                        + "• НЕТ СЕТИ — НЕ БЕДА. ZX-SMS не теряет сообщение: ждёт сеть до суток и отправит сам (в пузыре — «ЖДУ СЕТЬ»).\n\n"
                        + "• ДОШЛО НЕ ВСЁ. Нажмите жёлтую строку «ПРИНЯТО 2 ИЗ 3» › ДОЗАПРОСИТЬ: ZX-SMS собеседника (3.8+) дошлёт только недостающие части.\n\n"
                        + "• ОТПРАВИТЬ ПОЗЖЕ. Долгое нажатие на ПУСК › ОТПРАВИТЬ ПОЗЖЕ. Удобно, если сеть появляется в определённое время или ночью SMS дешевле.\n\n"
                        + "• ГДЕ Я и SOS. Кнопка ГДЕ Я: координаты по спутникам без интернета или SOS-маяк — координаты обычной SMS каждые N минут.\n\n"
                        + "• СВОЁ ШИФРОВАНИЕ. Встроенного шифрования нет (это лицензируемая деятельность), но можно зашифровать текст "
                        + "в отдельной программе и вставить его в строку ввода — ZX-SMS передаст как есть.\n\n"
                        + "• СПУТНИКОВЫЙ ИЛИ ЧУЖОЙ ТЕЛЕФОН. Долгое нажатие на ПУСК › ВРУЧНУЮ: кадры можно отправить любым способом.", Zx.B_WHITE);
    }

    /** Счётчик: сколько SMS ушло за месяц и всего, и сколько сэкономило сжатие. */
    private void counter() {
        java.util.Calendar m = java.util.Calendar.getInstance();
        m.set(java.util.Calendar.DAY_OF_MONTH, 1);
        m.set(java.util.Calendar.HOUR_OF_DAY, 0);
        m.set(java.util.Calendar.MINUTE, 0);
        m.set(java.util.Calendar.SECOND, 0);
        long[] mon = Db.get(this).stats(m.getTimeInMillis()), all = Db.get(this).stats(0);
        int svc = Zx.prefs(this).getInt("svc" + new java.text.SimpleDateFormat("yyyyMM", java.util.Locale.US).format(new java.util.Date()), 0);
        textDialog("СЧЁТЧИК SMS", counterBlock("ЭТОТ МЕСЯЦ", mon) + "  служебных (прочитано, дозапрос): " + svc + "\n\n"
                + counterBlock("ВСЁ ВРЕМЯ", all)
                + "\nСчитаются SMS, которые ушли из ZX-SMS (с повторами и досылкой). «Сэкономлено» — только для текста и формул: "
                + "сколько обычных SMS понадобилось бы без сжатия. Цена SMS — по вашему тарифу.", Zx.B_GREEN);
    }

    private static String counterBlock(String title, long[] s) {
        return title + "\n  отправлено SMS: " + s[0] + "\n  из них ZX: " + s[1] + " (сообщений: " + s[2] + ")\n  сэкономлено SMS: " + s[3]
                + "\n  принято ZX-SMS: " + s[4] + "\n";
    }

    private void sendLog() {
        String log = Zx.prefs(this).getString("sendLog", "");
        int q = Db.get(this).queued();
        textDialog("ЖУРНАЛ ОТПРАВКИ", "В ОЧЕРЕДИ: " + q + " SMS\nSIM: " + (Sender.simId(this) < 0 ? "как в телефоне" : "id " + Sender.simId(this))
                + "\nUNICODE: " + (Zx.prefs(this).getBoolean("unicodeWarn", false) ? "ДА (дороже)" : "нет") + "\n\n"
                + (log.isEmpty() ? "пусто" : log), Zx.B_GREEN);
        if (q > 0) Sender.kick(this);
    }

    private void myName() {
        final EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setText(Zx.prefs(this).getString("myName", ""));
        new ZxDialog(this).setTitle("ИМЯ ДЛЯ ВИЗИТКИ ZX").setView(e)
                .setPositiveButton("OK", (d, w) -> Zx.prefs(this).edit().putString("myName", e.getText().toString().trim()).apply())
                .setNegativeButton("ОТМЕНА", null).show();
    }

    private void compressionTest() {
        String s = "Привет! Связи почти нет, пишу через ZX-SMS. Мы дома, у нас всё спокойно, свет дали час назад. "
                + "Завтра в 10:00 встречаемся у собора, возьми документы и зарядку для телефона. Перезвони, когда сможешь.";
        long t = SystemClock.elapsedRealtime();
        ZxCodec.Encoded e = Zx.codec(this).encode(s);
        String back = Zx.codec(this).decode(e.frames);
        long ms = SystemClock.elapsedRealtime() - t;
        int plain = ZxCodec.plainSmsCount(s);
        String msg = "ТЕКСТ: " + s.length() + " символов\n"
                + "СЖАТО: " + e.bits + " бит (" + String.format(java.util.Locale.US, "%.2f", e.bits / (double) s.length()) + " бит/символ)\n\n"
                + "ZX-SMS: " + e.frames.size() + " SMS\n"
                + "ОБЫЧНАЯ SMS: " + plain + " SMS\n\n"
                + "ПРОВЕРКА РАСШИФРОВКИ: " + (back.equals(s) ? "0 OK" : "ОШИБКА") + " (" + ms + " мс)\n\n"
                + "КАДР ДЛЯ ОПЕРАТОРА:\n" + e.frames.get(0);
        TextView tv = Zx.text(this, msg, 9, Zx.B_GREEN);
        tv.setTextIsSelectable(true);
        int p = Zx.dp(this, 16);
        tv.setPadding(p, p, p, p);
        tv.setBackgroundColor(Zx.BLACK);
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(tv);
        new ZxDialog(this).setView(sv).setPositiveButton("OK", null).show();
    }

    private void about() {
        String msg = "Кириллическая SMS вмещает всего 70 символов (кодировка UCS-2), латинская — 160 (GSM-7).\n\n"
                + "ZX-SMS сжимает текст арифметическим кодером с моделью русского языка (~3 бита на букву вместо 16) "
                + "и упаковывает биты в 158 латинских символов + метка «ZX». Получается одна обычная SMS на 160 символов, "
                + "в которой лежит 300–360 русских букв.\n\n"
                + "КАРТИНКИ (IMG → ЗАГР): два формата на выбор. СЖАТОЕ — вейвлет-кодек как в JPEG 2000, для фото. "
                + "ВЕКТОР — картинка перерисовывается фигурами: рисунки, схемы и логотипы выходят чётче и в разы дешевле. "
                + "Приложение считает оба и само ставит ★ на тот, что ближе к оригиналу; число SMS — потолок, часто хватает меньше.\n\n"
                + "РИСУНОК (IMG → РИС): рисуй пальцем — уходят линии, а не точки. Схема «как пройти» — 1–2 SMS, "
                + "у получателя она чёткая при любом увеличении. Получателю нужна версия 3.6 или новее.\n\n"
                + "ФОРМУЛЫ (f(x)): своя модель сжатия (~3 бита на символ), дроби, корни, степени, интегралы рисуются как в учебнике.\n\n"
                + "ГОЛОС (MIC): речевой кодек Codec2 (700 или 1300 бит/с) + арифметическое сжатие и вырезание пауз: ~1 с речи на SMS.\n\n"
                + "КНИГА: кто пользуется ZX-SMS — появляется сам по первой ZX-SMS или визитке (ВИЗ).\n\n"
                + "Длинные сообщения режутся на части (до 32), получатель собирает их в любом порядке. Каждая часть защищена CRC. "
                + "Части уходят по одной с подтверждением и повтором.\n\n"
                + "Интернет не нужен — только сотовая связь. У получателя тоже должен стоять ZX-SMS.\n\n"
                + "IPHONE: версия для iPhone — на сайте покрова.рф/zxsms (открыть в Safari → «На экран Домой»). "
                + "Android и iPhone понимают друг друга.\n\n"
                + "СМАЙЛИКИ (:) ): текстовые коды как в ICQ, ~9 букв каждый. Кто без поддержки — увидит просто «:)».\n\n"
                + "ГДЕ: координаты со спутников GPS — работает без интернета и без связи, нужно только видеть небо. "
                + "Уходят текстом (~¼ SMS), у получателя открываются в картах: годятся и офлайн-карты (OsmAnd, Organic Maps).\n\n"
                + "БЫСТРЫЕ ФРАЗЫ: кнопка :) → под смайликами. Список можно изменить.\n\n"
                + "ОБЫЧНОЙ SMS, ЕСЛИ ДЕШЕВЛЕ: короткий текст латиницей сжимается хуже, чем обычная SMS. "
                + "Если обычных SMS выходит не больше, чем ZX, приложение само отправит обычной — её прочтёт любой телефон. "
                + "Выключается в МЕНЮ.\n\n"
                + "ТЕМЫ (МЕНЮ → ТЕМА): ZX SPECTRUM, ЖК-ЭКРАН, PIPBOY, MODERN, TELEGRAM.\n\n"
                + "ЗВУКИ (МЕНЮ → ЗВУК): у каждой темы свои звуки кнопок, нового сообщения и загрузки. Звук сообщения — "
                + "любой темы, системный или свой файл. Беззвучный режим и «Не беспокоить» приложение соблюдает.\n\n"
                + "НЕДОСОБРАННОЕ: если пришли не все части, под перепиской видно «ПРИНЯТО 2 ИЗ 8». Остальное можно подождать "
                + "или отбросить; само исчезнет через 2 суток после последней части.\n\n"
                + "ЧАСТЫЕ ВОПРОСЫ\n"
                + "• В обычном SMS-приложении дублируются «кракозябры»? Это нормально: Android отдаёт каждую SMS всем "
                + "приложениям с доступом к SMS, а скрыть её у другого приложения нельзя. Решение — сделать ZX-SMS основным "
                + "(МЕНЮ): тогда дублей нет, а в общую переписку пишется уже расшифрованный текст.\n"
                + "• Обычные SMS от друзей? Видны в ZX-SMS, только если оно основное SMS-приложение.\n"
                + "• Спутниковый телефон или другой телефон? Долгое нажатие на ПУСК → ВРУЧНУЮ: кадры можно скопировать "
                + "и отправить откуда угодно. Принять — там же: ВСТАВИТЬ ПРИНЯТЫЕ КАДРЫ.\n"
                + "• Длинная SMS превращается в MMS? ZX-кадр — всегда ровно одна SMS (160 знаков), в MMS не превращается. "
                + "Для обычной длинной SMS есть вариант «ОТДЕЛЬНЫМИ» — несколько самостоятельных SMS с пометкой 1/3, 2/3…\n\n"
                + "ОФОРМЛЕНИЕ: ZX Spectrum, ЖК-экран, терминал или современная тема — МЕНЮ → ОФОРМЛЕНИЕ.\n\n"
                + "Внимание: SMS не шифруются, оператор технически может их прочитать. "
                + "Обычное SMS-приложение тоже покажет кадры как набор символов. Доступа к интернету у приложения нет.\n\n"
                + "СТОРОННИЕ КОМПОНЕНТЫ\n"
                + "• Codec2 — речевой кодек, © David Rowe и авторы, лицензия GNU LGPL 2.1. Исходный код Codec2 и сборка — "
                + "в исходниках ZX-SMS (github.com/Pochinit/ZX-SMS), библиотеку libzxc2.so можно заменить своей.\n"
                + "• Шрифт Press Start 2P — © The Press Start 2P Project Authors, лицензия SIL Open Font License 1.1.\n\n"
                + "Приложение создал GeX, г. Севастополь, 2026\n"
                + "Поддержать автора: МЕНЮ → ♥ ПОДДЕРЖАТЬ АВТОРА";
        TextView tv = Zx.text(this, msg, 9, Zx.B_WHITE);
        int p = Zx.dp(this, 16);
        tv.setPadding(p, p, p, p);
        tv.setBackgroundColor(Zx.BLUE);
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(tv);
        new ZxDialog(this).setView(sv).setPositiveButton("OK", null).show();
    }

    // ---------------- список ----------------
    private final class ChatAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return chats.size();
        }

        @Override
        public Object getItem(int i) {
            return chats.get(i);
        }

        @Override
        public long getItemId(int i) {
            return i;
        }

        @Override
        public View getView(int i, View cv, ViewGroup parent) {
            Holder h;
            if (cv == null) {
                h = new Holder();
                LinearLayout row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                int p = Zx.dp(MainActivity.this, 12);
                row.setPadding(p, p, p, p);
                row.setMinimumHeight(Zx.dp(MainActivity.this, 72));
                h.av = Avatar.view(MainActivity.this, null, null, 44);
                LinearLayout.LayoutParams al = Zx.lp(Zx.dp(MainActivity.this, 44), Zx.dp(MainActivity.this, 44), 0);
                al.rightMargin = Zx.dp(MainActivity.this, 12);
                row.addView(h.av, al);
                LinearLayout col = new LinearLayout(MainActivity.this);
                col.setOrientation(LinearLayout.VERTICAL);
                h.name = Zx.text(MainActivity.this, "", 12, Zx.B_WHITE);
                h.name.setSingleLine(true);
                h.name.setEllipsize(TextUtils.TruncateAt.END);
                h.last = Zx.text(MainActivity.this, "", 9, Zx.CYAN);
                h.last.setSingleLine(true);
                h.last.setEllipsize(TextUtils.TruncateAt.END);
                h.last.setPadding(0, Zx.dp(MainActivity.this, 8), 0, 0);
                col.addView(h.name);
                col.addView(h.last);
                row.addView(col, Zx.lp(0, -2, 1));
                LinearLayout right = new LinearLayout(MainActivity.this);
                right.setOrientation(LinearLayout.VERTICAL);
                right.setGravity(Gravity.END);
                h.time = Zx.text(MainActivity.this, "", 8, Zx.YELLOW);
                h.time.setSingleLine(true); // время не переносится и не обрезается рядом со счётчиком
                h.time.setMinWidth((int) Math.ceil(h.time.getPaint().measureText("00.00 00:00")) + 2);
                h.badge = Zx.text(MainActivity.this, "", 10, Zx.B_YELLOW);
                h.badge.setBackgroundColor(Zx.RED);
                int bp = Zx.dp(MainActivity.this, 5);
                h.badge.setPadding(bp, bp, bp, bp);
                right.addView(h.time);
                LinearLayout.LayoutParams bl = Zx.lp(-2, -2, 0);
                bl.topMargin = Zx.dp(MainActivity.this, 6);
                bl.gravity = Gravity.END;
                right.addView(h.badge, bl);
                LinearLayout.LayoutParams rl = Zx.lp(-2, -2, 0);
                rl.leftMargin = Zx.dp(MainActivity.this, 8);
                row.addView(right, rl);
                row.setTag(h);
                cv = row;
            } else h = (Holder) cv.getTag();
            Db.Chat ch = chats.get(i);
            h.name.setText(ch.title());
            h.av.bind(ch.k, ch.title());
            String draft = ChatActivity.draft(MainActivity.this, ch.k);
            if (draft != null) h.last.setText("ЧЕРНОВИК: " + Zx.toEmoji(draft.replace('\n', ' ')));
            else h.last.setText(ch.lastText == null || ch.lastText.isEmpty() ? ch.sub() : Zx.toEmoji(ch.lastText.replace('\n', ' ')));
            h.time.setText(Zx.time(ch.lastTs));
            h.badge.setVisibility(ch.unread > 0 ? View.VISIBLE : View.GONE);
            h.badge.setText(String.valueOf(ch.unread));
            return cv;
        }
    }

    private static final class Holder {
        TextView name, last, time, badge;
        Avatar.AvatarView av;
    }

    /** Экран "загрузки с магнитофона": пилот-тон, полосы бордюра, затем исчезает. Тап — пропустить. */
    private static final class Loader extends View {
        private final long start = SystemClock.uptimeMillis();
        private final Paint p = new Paint();
        private final Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Random r = new Random();
        private boolean gone;

        Loader(Context c) {
            super(c);
            tp.setTypeface(Zx.font(c));
            tp.setTextSize(Zx.dp(c, 11));
            tp.setTextAlign(Paint.Align.CENTER);
            setClickable(true);
            setOnClickListener(v -> {
                Snd.stopAll(); // пропустили заставку — и звук не нужен
                finishLoad();
            });
        }

        private void finishLoad() {
            if (gone) return;
            gone = true;
            animate().alpha(0f).setDuration(180).withEndAction(() -> setVisibility(GONE)).start();
        }

        @Override
        protected void onDraw(Canvas cv) {
            long t = SystemClock.uptimeMillis() - start;
            int w = getWidth(), h = getHeight();
            int band = Zx.dp(getContext(), 3);
            if (t < 700) { // пилот-тон: красный/голубой
                int ph = (int) (t / 40) % 2;
                for (int y = 0, k = 0; y < h; y += band * 4, k++) {
                    p.setColor(((k + ph) % 2 == 0) ? Zx.RED : Zx.CYAN);
                    cv.drawRect(0, y, w, y + band * 4, p);
                }
            } else { // данные: синий/жёлтый вперемешку
                for (int y = 0; y < h; ) {
                    int bh = band * (1 + r.nextInt(3));
                    p.setColor(r.nextBoolean() ? Zx.BLUE : Zx.YELLOW);
                    cv.drawRect(0, y, w, y + bh, p);
                    y += bh;
                }
            }
            int m = Zx.dp(getContext(), 28);
            p.setColor(Zx.WHITE);
            cv.drawRect(m, m * 2, w - m, h - m * 2, p);
            tp.setColor(Zx.BLACK);
            cv.drawText("Program: ZX-SMS", w / 2f, h / 2f - Zx.dp(getContext(), 20), tp);
            tp.setColor(Zx.BLUE);
            cv.drawText(t < 700 ? "LOADING..." : "Bytes: " + Math.min(99999, (t - 700) * 37), w / 2f, h / 2f + Zx.dp(getContext(), 10), tp);
            tp.setColor(Zx.BLACK);
            cv.drawText("Приложение создал GeX", w / 2f, h / 2f + Zx.dp(getContext(), 50), tp);
            cv.drawText("г. Севастополь, 2026", w / 2f, h / 2f + Zx.dp(getContext(), 72), tp);
            tp.setColor(Zx.mix(Zx.WHITE, Zx.BLACK, 0.55f));
            cv.drawText("тап — пропустить", w / 2f, h - m * 2 - Zx.dp(getContext(), 16), tp);
            if (t > 2200) finishLoad();
            else postInvalidateOnAnimation();
        }
    }
}
