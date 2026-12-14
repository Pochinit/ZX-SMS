package ru.pokrova.zxsms;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.ContactsContract;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * Записная книжка ZX: у кого установлен ZX-SMS.
 * Абонент попадает сюда сам, как только от него пришла любая ZX-SMS или визитка (кнопка ВИЗ в чате).
 */
public class ContactsActivity extends Activity {
    private static final int REQ_PICK = 3;
    private final List<Db.Contact> items = new ArrayList<>();
    private Adapter adapter;
    private EditText dlgPhone, dlgName;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Zx.window(this);
        LinearLayout root = Zx.paper(this, Zx.BLUE);
        TextView back = Zx.button(this, "<", Zx.YELLOW, Zx.BLACK);
        back.setOnClickListener(v -> finish());
        root.addView(Zx.header(this, back, "КНИГА ZX", "У КОГО СТОИТ ZX-SMS"));

        FrameLayout box = new FrameLayout(this);
        box.setBackgroundColor(Zx.BLACK);
        LinearLayout.LayoutParams bl = Zx.lp(-1, 0, 1);
        bl.topMargin = Zx.dp(this, 6);
        root.addView(box, bl);
        ListView list = new ListView(this);
        list.setDivider(Zx.solid(Zx.BLUE));
        list.setDividerHeight(Zx.dp(this, 2));
        adapter = new Adapter();
        list.setAdapter(adapter);
        box.addView(list, new FrameLayout.LayoutParams(-1, -1));
        TextView empty = Zx.text(this, "КНИГА ПУСТА\n\nКОНТАКТ ПОЯВИТСЯ САМ, КОГДА\nОТ НЕГО ПРИДЁТ ZX-SMS\nИЛИ ВИЗИТКА (КНОПКА ВИЗ В ЧАТЕ)\n\nИЛИ ДОБАВЬ ВРУЧНУЮ", 10, Zx.WHITE);
        empty.setGravity(Gravity.CENTER);
        box.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        list.setEmptyView(empty);
        list.setOnItemClickListener((p, v, pos, id) -> open(items.get(pos)));
        list.setOnItemLongClickListener((p, v, pos, id) -> {
            menu(items.get(pos));
            return true;
        });

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams barl = Zx.lp(-1, -2, 0);
        barl.topMargin = Zx.dp(this, 6);
        root.addView(bar, barl);
        TextView add = Zx.button(this, "+ ДОБАВИТЬ", Zx.GREEN, Zx.BLACK);
        add.setOnClickListener(v -> addDialog());
        bar.addView(add, Zx.lp(0, -2, 1));
        TextView inv = Zx.button(this, "ПРИГЛАСИТЬ", Zx.MAGENTA, Zx.B_WHITE);
        inv.setOnClickListener(v -> invite(null));
        LinearLayout.LayoutParams il = Zx.lp(0, -2, 1);
        il.leftMargin = Zx.dp(this, 6);
        bar.addView(inv, il);
        Zx.fitRow(bar);
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        items.clear();
        items.addAll(Db.get(this).contacts());
        adapter.notifyDataSetChanged();
    }

    private void open(Db.Contact c) {
        Db.get(this).ensureChat(c.k, c.phone, c.name);
        startActivity(new Intent(this, ChatActivity.class).putExtra("k", c.k));
    }

    private void menu(final Db.Contact c) {
        new ZxDialog(this).setTitle(c.title())
                .setItems(new String[]{"НАПИСАТЬ", "ПЕРЕИМЕНОВАТЬ", "КАРТИНКА", "ПРИГЛАСИТЬ (ОБЫЧНАЯ SMS)", "УДАЛИТЬ ИЗ КНИГИ"}, (d, w) -> {
                    if (w == 0) open(c);
                    else if (w == 1) {
                        final EditText e = new EditText(this);
                        e.setText(c.name == null ? "" : c.name);
                        new ZxDialog(this).setTitle("Имя").setView(e).setPositiveButton("OK", (d2, w2) -> {
                            Db.get(this).rename(c.k, e.getText().toString().trim());
                            onResume();
                        }).setNegativeButton("ОТМЕНА", null).show();
                    } else if (w == 2) Avatar.menu(this, c.k, c.title(), this::onResume);
                    else if (w == 3) invite(c.phone);
                    else {
                        Db.get(this).deleteContact(c.k);
                        onResume();
                    }
                }).show();
    }

    /** Приглашение — обычная SMS через ваше SMS-приложение (вы сами нажмёте «Отправить»). */
    private void invite(String phone) {
        final String text = "Привет! Я пользуюсь ZX-SMS — чат через SMS без интернета, в одной SMS до 360 букв, картинки и голос. "
                + "Скачать: покрова.рф/zxsms";
        if (SmsStore.isDefault(this) && phone != null) { // мы и есть SMS-приложение — шлём сами обычной SMS
            new ZxDialog(this).setTitle("ПРИГЛАШЕНИЕ (ОБЫЧНАЯ SMS)").setMessage(text)
                    .setPositiveButton("ОТПРАВИТЬ", (d, w) -> {
                        String k = Zx.keyOf(phone);
                        Db.get(this).ensureChat(k, phone, null);
                        Sender.sendPlain(this, k, phone, text);
                        Toast.makeText(this, "0 OK, 0:1", Toast.LENGTH_SHORT).show();
                    }).setNegativeButton("ОТМЕНА", null).show();
            return;
        }
        Intent i = new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + (phone == null ? "" : phone)));
        i.putExtra("sms_body", text);
        try {
            startActivity(i);
        } catch (Exception e) {
            Toast.makeText(this, "Нет SMS-приложения", Toast.LENGTH_SHORT).show();
        }
    }

    private void addDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Zx.BLUE);
        int p = Zx.dp(this, 14);
        box.setPadding(p, p, p, p);
        box.addView(Zx.text(this, "ИМЯ:", 10, Zx.B_WHITE));
        dlgName = new EditText(this);
        dlgName.setTextColor(Zx.B_YELLOW);
        dlgName.setBackground(Zx.block(this, Zx.BLACK, false));
        dlgName.setPadding(p, p, p, p);
        box.addView(dlgName);
        TextView l2 = Zx.text(this, "НОМЕР:", 10, Zx.B_WHITE);
        l2.setPadding(0, p, 0, 0);
        box.addView(l2);
        dlgPhone = new EditText(this);
        dlgPhone.setInputType(InputType.TYPE_CLASS_PHONE);
        dlgPhone.setTextColor(Zx.B_YELLOW);
        dlgPhone.setBackground(Zx.block(this, Zx.BLACK, false));
        dlgPhone.setPadding(p, p, p, p);
        box.addView(dlgPhone);
        TextView pick = Zx.button(this, "ИЗ КОНТАКТОВ ТЕЛЕФОНА", Zx.CYAN, Zx.BLACK);
        LinearLayout.LayoutParams pl = Zx.lp(-1, -2, 0);
        pl.topMargin = Zx.dp(this, 10);
        box.addView(pick, pl);
        pick.setOnClickListener(v -> {
            try {
                startActivityForResult(new Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI), REQ_PICK);
            } catch (Exception e) {
                Toast.makeText(this, "Нет приложения контактов", Toast.LENGTH_SHORT).show();
            }
        });
        new ZxDialog(this).setView(box).setPositiveButton("СОХРАНИТЬ", (d, w) -> {
            String ph = dlgPhone.getText().toString().trim();
            if (Zx.keyOf(ph).length() < 3) {
                Toast.makeText(this, "Введите номер", Toast.LENGTH_SHORT).show();
                return;
            }
            Db.get(this).addContact(Zx.keyOf(ph), ph, dlgName.getText().toString().trim());
            onResume();
        }).setNegativeButton("ОТМЕНА", null).show();
    }

    @Override
    protected void onActivityResult(int rc, int res, Intent data) {
        super.onActivityResult(rc, res, data);
        if (Avatar.onResult(this, rc, res, data)) return;
        if (rc == REQ_PICK && res == RESULT_OK && data != null && data.getData() != null && dlgPhone != null) {
            try (Cursor c = getContentResolver().query(data.getData(), new String[]{
                    ContactsContract.CommonDataKinds.Phone.NUMBER, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    dlgPhone.setText(c.getString(0));
                    dlgName.setText(c.getString(1));
                }
            } catch (Exception ignored) {
            }
        }
    }

    private final class Adapter extends BaseAdapter {
        public int getCount() {
            return items.size();
        }

        public Object getItem(int i) {
            return items.get(i);
        }

        public long getItemId(int i) {
            return i;
        }

        public View getView(int i, View cv, ViewGroup parent) {
            LinearLayout row;
            TextView name, sub, tag;
            if (cv == null) {
                row = new LinearLayout(ContactsActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                int p = Zx.dp(ContactsActivity.this, 12);
                row.setPadding(p, p, p, p);
                row.setMinimumHeight(Zx.dp(ContactsActivity.this, 68));
                Avatar.AvatarView av = Avatar.view(ContactsActivity.this, null, null, 44);
                LinearLayout.LayoutParams al = Zx.lp(Zx.dp(ContactsActivity.this, 44), Zx.dp(ContactsActivity.this, 44), 0);
                al.rightMargin = Zx.dp(ContactsActivity.this, 12);
                row.addView(av, al);
                LinearLayout col = new LinearLayout(ContactsActivity.this);
                col.setOrientation(LinearLayout.VERTICAL);
                name = Zx.text(ContactsActivity.this, "", 12, Zx.B_WHITE);
                name.setSingleLine(true);
                name.setEllipsize(TextUtils.TruncateAt.END);
                sub = Zx.text(ContactsActivity.this, "", 8, Zx.CYAN);
                sub.setPadding(0, Zx.dp(ContactsActivity.this, 8), 0, 0);
                col.addView(name);
                col.addView(sub);
                row.addView(col, Zx.lp(0, -2, 1));
                tag = Zx.text(ContactsActivity.this, "", 9, Zx.BLACK);
                int tp = Zx.dp(ContactsActivity.this, 6);
                tag.setPadding(tp, tp, tp, tp);
                row.addView(tag);
                row.setTag(new TextView[]{name, sub, tag});
            } else {
                row = (LinearLayout) cv;
                TextView[] t = (TextView[]) row.getTag();
                name = t[0];
                sub = t[1];
                tag = t[2];
            }
            Db.Contact c = items.get(i);
            name.setText(c.title());
            ((Avatar.AvatarView) row.getChildAt(0)).bind(c.k, c.title());
            String plat = c.platform == ZxCodec.PLATFORM_ANDROID ? "ANDROID" : c.platform == ZxCodec.PLATFORM_IPHONE ? "IPHONE" : c.platform == ZxCodec.PLATFORM_WEB ? "WEB" : "";
            sub.setText(c.phone + (c.lastSeen > 0 ? " • НА СВЯЗИ " + Zx.time(c.lastSeen) : "") + (plat.isEmpty() ? "" : " • " + plat)
                    + (c.ver > 0 ? " • v" + c.ver : ""));
            tag.setText(c.zx ? "ZX ✓" : "?");
            tag.setBackgroundColor(c.zx ? Zx.B_GREEN : Zx.WHITE);
            return row;
        }
    }
}
