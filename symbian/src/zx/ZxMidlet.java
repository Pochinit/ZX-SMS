package zx;

import java.util.Vector;

import javax.microedition.io.Connector;
import javax.microedition.lcdui.Alert;
import javax.microedition.lcdui.AlertType;
import javax.microedition.lcdui.Canvas;
import javax.microedition.lcdui.Choice;
import javax.microedition.lcdui.Command;
import javax.microedition.lcdui.CommandListener;
import javax.microedition.lcdui.Display;
import javax.microedition.lcdui.Displayable;
import javax.microedition.lcdui.Font;
import javax.microedition.lcdui.Form;
import javax.microedition.lcdui.Gauge;
import javax.microedition.lcdui.Graphics;
import javax.microedition.lcdui.Item;
import javax.microedition.lcdui.ItemStateListener;
import javax.microedition.lcdui.List;
import javax.microedition.lcdui.StringItem;
import javax.microedition.lcdui.TextBox;
import javax.microedition.lcdui.TextField;
import javax.microedition.midlet.MIDlet;
import javax.microedition.rms.RecordStore;
import javax.wireless.messaging.MessageConnection;
import javax.wireless.messaging.TextMessage;

/**
 * ZX-SMS для Symbian и кнопочных телефонов с Java (MIDP 2.0 + WMA): пишет сжатые SMS и читает
 * присланные кадры. Входящие SMS Java-программе недоступны (так устроена Java ME), поэтому кадры
 * копируются из «Сообщений» и вставляются сюда — программа найдёт их в любом тексте и склеит части.
 */
public class ZxMidlet extends MIDlet implements CommandListener, ItemStateListener {
    private Display display;
    private ZxCore core;
    private List menu;
    private Form compose;
    private TextField to, body;
    private StringItem stats;
    private TextBox paste;
    private final Command cBack = new Command("Назад", Command.BACK, 1), cExit = new Command("Выход", Command.EXIT, 1),
            cSend = new Command("ПУСК", Command.OK, 1), cRead = new Command("Прочитать", Command.OK, 1),
            cOk = new Command("OK", Command.OK, 1);

    protected void startApp() {
        if (display != null) return;
        display = Display.getDisplay(this);
        final Splash sp = new Splash();
        display.setCurrent(sp);
        new Thread() {
            public void run() {
                long t0 = System.currentTimeMillis();
                core = new ZxCore(ZxCore.readResource("/corpus.txt"), ZxCore.readResource("/formulas.txt"));
                long left = 1500 - (System.currentTimeMillis() - t0);
                if (left > 0) try {
                    Thread.sleep(left);
                } catch (InterruptedException ignored) {
                }
                display.callSerially(new Runnable() {
                    public void run() {
                        showMenu();
                    }
                });
            }
        }.start();
    }

    protected void pauseApp() {
    }

    protected void destroyApp(boolean u) {
    }

    // ---------------- экраны ----------------
    private void showMenu() {
        if (menu == null) {
            menu = new List("ZX-SMS", Choice.IMPLICIT, new String[]{"Написать", "Прочитать кадры", "Как это работает"}, null);
            menu.addCommand(cExit);
            menu.setCommandListener(this);
        }
        display.setCurrent(menu);
    }

    private void showCompose() {
        if (compose == null) {
            compose = new Form("Написать");
            to = new TextField("Кому (номер)", load("to"), 20, TextField.PHONENUMBER);
            body = new TextField("Текст", "", 1000, TextField.ANY);
            stats = new StringItem(null, "");
            compose.append(to);
            compose.append(body);
            compose.append(stats);
            compose.addCommand(cSend);
            compose.addCommand(cBack);
            compose.setCommandListener(this);
            compose.setItemStateListener(this);
        }
        updateStats();
        display.setCurrent(compose);
    }

    public void itemStateChanged(Item item) {
        if (item == body) updateStats();
    }

    private void updateStats() {
        String t = body.getString();
        if (t.length() == 0) {
            stats.setText("ZX: 1 SMS вмещает ~360 русских букв (обычная — 70)");
            return;
        }
        int bits = core.bitLength(t), zx = ZxCore.partsFor(bits), plain = ZxCore.plainSms(t);
        stats.setText("ZX: " + zx + " SMS | обычной: " + plain + " SMS\n" + t.length() + " симв, " + bits + " бит"
                + (plain <= zx ? "\nУйдёт обычной SMS: так не дороже" : ""));
    }

    private void showPaste() {
        if (paste == null) {
            paste = new TextBox("Вставьте кадры ZX", "", 5200, TextField.ANY);
            paste.addCommand(cRead);
            paste.addCommand(cBack);
            paste.setCommandListener(this);
        }
        paste.setString("");
        display.setCurrent(paste);
    }

    private void showText(String title, String text) {
        Form f = new Form(title);
        f.append(new StringItem(null, text));
        f.addCommand(cBack);
        f.setCommandListener(this);
        display.setCurrent(f);
    }

    private void help() {
        showText("Как это работает", "ZX-SMS сжимает текст примерно в 5 раз: в одну SMS входит ~360 русских букв "
                + "вместо 70. Сообщение уходит обычными SMS вида ZX..., которые прочитает ZX-SMS на Android, iPhone "
                + "(покрова.рф/zxsms/app) или здесь.\n\n"
                + "ОТПРАВИТЬ: Написать, номер, текст, ПУСК. Короткий текст уйдёт обычной SMS, если так не дороже.\n\n"
                + "ПРОЧИТАТЬ: Java-программы не видят входящие SMS. Откройте SMS с кадром ZX... в «Сообщениях», "
                + "скопируйте текст (можно несколько SMS подряд) и вставьте в «Прочитать кадры».\n\n"
                + "Картинки и голос здесь не показываются — только текст и формулы.\n\n"
                + "Интернет не нужен. Автор: GeX, Севастополь.");
    }

    public void commandAction(Command c, Displayable d) {
        if (c == cExit) {
            notifyDestroyed();
        } else if (c == cBack) {
            showMenu();
        } else if (d == menu && c == List.SELECT_COMMAND) {
            int i = menu.getSelectedIndex();
            if (i == 0) showCompose();
            else if (i == 1) showPaste();
            else help();
        } else if (c == cSend) {
            send();
        } else if (c == cRead) {
            String out = core.decodeAll(paste.getString());
            showText("Сообщение", out == null ? "Кадров ZX... не найдено. Скопируйте SMS целиком, начиная с ZX." : out);
        } else if (c == cOk) {
            showMenu();
        }
    }

    // ---------------- отправка ----------------
    private void send() {
        final String num = to.getString().trim(), t = body.getString();
        if (num.length() < 3 || t.trim().length() == 0) {
            alert("Укажите номер и текст");
            return;
        }
        save("to", num);
        final String[] parts;
        try {
            String[] zx = core.encode(t);
            parts = ZxCore.plainSms(t) <= zx.length ? new String[]{t} : zx;
        } catch (IllegalArgumentException e) {
            alert(e.getMessage());
            return;
        }
        final Form f = new Form("Отправка");
        final Gauge g = new Gauge("SMS 0 из " + parts.length, false, parts.length, 0);
        f.append(g);
        display.setCurrent(f);
        new Thread() {
            public void run() {
                MessageConnection mc = null;
                String err = null;
                try {
                    mc = (MessageConnection) Connector.open("sms://" + num);
                    for (int i = 0; i < parts.length; i++) {
                        TextMessage m = (TextMessage) mc.newMessage(MessageConnection.TEXT_MESSAGE);
                        m.setPayloadText(parts[i]);
                        mc.send(m);
                        final int done = i + 1;
                        display.callSerially(new Runnable() {
                            public void run() {
                                g.setValue(done);
                                g.setLabel("SMS " + done + " из " + parts.length);
                            }
                        });
                        // пауза между SMS: операторы режут «пачки» как спам
                        if (i + 1 < parts.length) Thread.sleep(i < 3 ? 2000 : 5000);
                    }
                } catch (Throwable e) {
                    err = e.getMessage() == null ? e.toString() : e.getMessage();
                } finally {
                    try {
                        if (mc != null) mc.close();
                    } catch (Exception ignored) {
                    }
                }
                final String e2 = err;
                display.callSerially(new Runnable() {
                    public void run() {
                        if (e2 == null) {
                            body.setString("");
                            Alert a = new Alert("0 OK, 0:1", "Ушло SMS: " + parts.length, null, AlertType.CONFIRMATION);
                            a.setTimeout(2000);
                            display.setCurrent(a, menu);
                        } else {
                            Alert a = new Alert("Ошибка", "SMS не ушла: " + e2, null, AlertType.ERROR);
                            a.setTimeout(Alert.FOREVER);
                            display.setCurrent(a, compose);
                        }
                    }
                });
            }
        }.start();
    }

    private void alert(String s) {
        Alert a = new Alert("ZX-SMS", s, null, AlertType.WARNING);
        a.setTimeout(2500);
        display.setCurrent(a, display.getCurrent());
    }

    // ---------------- настройки (номер получателя) ----------------
    private static String load(String key) {
        try {
            RecordStore rs = RecordStore.openRecordStore("zx_" + key, true);
            String v = rs.getNumRecords() > 0 ? new String(rs.getRecord(1), "UTF-8") : "";
            rs.closeRecordStore();
            return v;
        } catch (Exception e) {
            return "";
        }
    }

    private static void save(String key, String v) {
        try {
            RecordStore rs = RecordStore.openRecordStore("zx_" + key, true);
            byte[] b = v.getBytes("UTF-8");
            if (rs.getNumRecords() > 0) rs.setRecord(1, b, 0, b.length);
            else rs.addRecord(b, 0, b.length);
            rs.closeRecordStore();
        } catch (Exception ignored) {
        }
    }

    /** Заставка в стиле ZX Spectrum: синий бордюр, чёрный экран, радуга, пока строится модель. */
    private static final class Splash extends Canvas {
        protected void paint(Graphics g) {
            int w = getWidth(), h = getHeight(), b = Math.max(4, w / 20);
            g.setColor(0x0000D7);
            g.fillRect(0, 0, w, h);
            g.setColor(0x000000);
            g.fillRect(b, b, w - 2 * b, h - 2 * b);
            int[] cols = {0xFF0000, 0xFFFF00, 0x00FF00, 0x00FFFF};
            int sw = Math.max(3, w / 14), hh = sw * 3, yb = h - b - sw, yt = yb - hh, x0 = w - b - sw * 8;
            for (int i = 0; i < 4; i++) { // косая радуга: параллелограммы под 45°
                g.setColor(cols[i]);
                int x = x0 + i * sw;
                g.fillTriangle(x, yb, x + sw, yb, x + sw + hh, yt);
                g.fillTriangle(x, yb, x + sw + hh, yt, x + hh, yt);
            }
            Font big = Font.getFont(Font.FACE_MONOSPACE, Font.STYLE_BOLD, Font.SIZE_LARGE);
            Font small = Font.getFont(Font.FACE_MONOSPACE, Font.STYLE_PLAIN, Font.SIZE_SMALL);
            g.setFont(big);
            g.setColor(0xFFFFFF);
            g.drawString("ZX-SMS", w / 2, h / 3, Graphics.HCENTER | Graphics.BASELINE);
            g.setFont(small);
            g.setColor(0x00D7D7);
            g.drawString("мессенджер без интернета", w / 2, h / 3 + small.getHeight() + 4, Graphics.HCENTER | Graphics.TOP);
            g.setColor(0xD7D7D7);
            g.drawString("(c) GeX, Севастополь", b + 4, h - b - 4, Graphics.LEFT | Graphics.BOTTOM);
        }
    }
}
