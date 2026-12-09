package ru.pokrova.zxsms;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/** Запись голосового: микрофон -> без пауз -> Codec2 (700C или 1300) -> ZX-SMS. */
public final class VoiceDialog {
    private VoiceDialog() {}

    public interface OnSend {
        void send(ZxCodec.BitOut stream, double seconds);
    }

    public static void show(final Activity a, final OnSend cb) {
        final Handler h = new Handler(Looper.getMainLooper());
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Zx.BLUE);
        int p = Zx.dp(a, 12);
        box.setPadding(p, p, p, p);
        box.addView(Zx.text(a, "ГОЛОСОВОЕ В ZX-SMS", 11, Zx.B_WHITE));

        final TextView screen = Zx.text(a, "НАЖМИ ЗАПИСЬ\nИ ГОВОРИ", 14, Zx.B_GREEN);
        screen.setGravity(Gravity.CENTER);
        screen.setBackgroundColor(Zx.BLACK);
        screen.setMinHeight(Zx.dp(a, 120));
        screen.setPadding(p, p, p, p);
        LinearLayout.LayoutParams sl = Zx.lp(-1, -2, 0);
        sl.topMargin = p;
        box.addView(screen, sl);

        final TextView info = Zx.text(a, "", 8, Zx.B_YELLOW);
        info.setBackgroundColor(Zx.BLACK);
        info.setPadding(p, p / 2, p, p);
        box.addView(info, Zx.lp(-1, -2, 0));

        final TextView rec = Zx.button(a, "● ЗАПИСЬ", Zx.RED, Zx.B_WHITE);
        LinearLayout.LayoutParams rl = Zx.lp(-1, -2, 0);
        rl.topMargin = Zx.dp(a, 8);
        box.addView(rec, rl);

        LinearLayout modes = new LinearLayout(a);
        modes.setOrientation(LinearLayout.HORIZONTAL);
        final TextView eco = tgl(a, "ЭКОНОМ\n700 бит/с"), clear = tgl(a, "ЧЁТКО\n1300 бит/с");
        modes.addView(eco, Zx.lp(0, -2, 1));
        LinearLayout.LayoutParams cl = Zx.lp(0, -2, 1);
        cl.leftMargin = Zx.dp(a, 6);
        modes.addView(clear, cl);
        LinearLayout.LayoutParams ml = Zx.lp(-1, -2, 0);
        ml.topMargin = Zx.dp(a, 8);
        box.addView(modes, ml);

        final TextView listen = Zx.button(a, "▶ ПРОСЛУШАТЬ (КАК У ПОЛУЧАТЕЛЯ)", Zx.CYAN, Zx.BLACK);
        LinearLayout.LayoutParams ll = Zx.lp(-1, -2, 0);
        ll.topMargin = Zx.dp(a, 8);
        box.addView(listen, ll);

        LinearLayout act = new LinearLayout(a);
        act.setOrientation(LinearLayout.HORIZONTAL);
        TextView cancel = Zx.button(a, "ОТМЕНА", Zx.MAGENTA, Zx.B_WHITE);
        final TextView go = Zx.button(a, "ПУСК", Zx.RED, Zx.B_WHITE);
        act.addView(cancel, Zx.lp(0, -2, 1));
        LinearLayout.LayoutParams gl = Zx.lp(0, -2, 1);
        gl.leftMargin = Zx.dp(a, 6);
        act.addView(go, gl);
        Zx.fitRow(act);
        LinearLayout.LayoutParams al = Zx.lp(-1, -2, 0);
        al.topMargin = Zx.dp(a, 10);
        box.addView(act, al);

        final AlertDialog dlg = new ZxDialog(a).setView(box).setCancelable(false).show();

        final int[] mode = {Zx.prefs(a).getInt("voiceMode", ZxVoice.MODE_1300)};
        final short[][] pcm = {null};
        final VoiceIO.Prepared[] prep = {null};
        final VoiceIO.Recorder[] recorder = {null};
        listen.setEnabled(false);
        go.setEnabled(false);

        final Runnable showModes = () -> {
            setT(a, eco, mode[0] == ZxVoice.MODE_700C);
            setT(a, clear, mode[0] == ZxVoice.MODE_1300);
            info.setText(mode[0] == ZxVoice.MODE_700C
                    ? "ЭКОНОМ: ~1,4 С РЕЧИ НА 1 SMS, ДО ~45 С. ГОЛОС РОБОТИЧНЕЕ"
                    : "ЧЁТКО: ~0,9 С РЕЧИ НА 1 SMS, ДО ~30 С. РАЗБОРЧИВЕЕ");
        };
        final Runnable encode = () -> {
            if (pcm[0] == null) return;
            go.setEnabled(false);
            listen.setEnabled(false);
            screen.setText("СЖИМАЮ...");
            final int m = mode[0];
            new Thread(() -> {
                final VoiceIO.Prepared r = VoiceIO.prepare(Zx.codec(a), pcm[0], m);
                h.post(() -> {
                    if (!dlg.isShowing()) return;
                    prep[0] = r;
                    double perSms = r.seconds / Math.max(1e-9, r.bits / (double) ZxCodec.PAYLOAD_BITS);
                    screen.setText(String.format(Locale.US, "%.1f С РЕЧИ\n%d SMS", r.seconds, r.parts));
                    info.setText(String.format(Locale.US, "БЕЗ ПАУЗ • %d БИТ • %.2f С НА SMS%s", r.bits, perSms,
                            r.truncated ? "\nОБРЕЗАНО ДО 32 SMS — ГОВОРИ КОРОЧЕ" : ""));
                    listen.setEnabled(true);
                    go.setEnabled(r.seconds > 0.1);
                });
            }).start();
        };
        final Runnable[] tick = new Runnable[1];
        tick[0] = () -> {
            VoiceIO.Recorder r = recorder[0];
            if (r == null || !dlg.isShowing()) return;
            if (!r.isRunning()) { // упёрлись в лимит
                rec.performClick();
                return;
            }
            StringBuilder bar = new StringBuilder();
            for (int i = 0; i < 12; i++) bar.append(i < r.level / 8 ? '█' : '░');
            screen.setText(String.format(Locale.US, "● ЗАПИСЬ %.1f С\n%s", r.seconds(), bar));
            h.postDelayed(tick[0], 100);
        };

        eco.setOnClickListener(v -> {
            mode[0] = ZxVoice.MODE_700C;
            Zx.prefs(a).edit().putInt("voiceMode", mode[0]).apply();
            showModes.run();
            encode.run();
        });
        clear.setOnClickListener(v -> {
            mode[0] = ZxVoice.MODE_1300;
            Zx.prefs(a).edit().putInt("voiceMode", mode[0]).apply();
            showModes.run();
            encode.run();
        });
        rec.setOnClickListener(v -> {
            if (recorder[0] == null) {
                VoiceIO.stopPlay();
                VoiceIO.Recorder r = new VoiceIO.Recorder();
                if (!r.start()) {
                    Toast.makeText(a, "Микрофон недоступен", Toast.LENGTH_LONG).show();
                    return;
                }
                recorder[0] = r;
                rec.setText("■ СТОП");
                go.setEnabled(false);
                listen.setEnabled(false);
                h.post(tick[0]);
            } else {
                VoiceIO.Recorder r = recorder[0];
                recorder[0] = null;
                rec.setText("● ЗАПИСАТЬ ЗАНОВО");
                pcm[0] = r.stop();
                encode.run();
            }
        });
        listen.setOnClickListener(v -> {
            if (prep[0] != null) new Thread(() -> VoiceIO.play(prep[0].voice)).start();
        });
        cancel.setOnClickListener(v -> {
            if (recorder[0] != null) recorder[0].stop();
            VoiceIO.stopPlay();
            dlg.dismiss();
        });
        go.setOnClickListener(v -> {
            if (prep[0] == null) return;
            VoiceIO.stopPlay();
            dlg.dismiss();
            cb.send(prep[0].stream, prep[0].seconds);
        });
        showModes.run();
    }

    private static TextView tgl(Activity a, String s) {
        TextView t = Zx.text(a, s, 10, Zx.B_WHITE);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(Zx.dp(a, 56));
        int p = Zx.dp(a, 8);
        t.setPadding(p, p, p, p);
        t.setClickable(true);
        return t;
    }

    private static void setT(Activity a, TextView t, boolean on) {
        t.setBackground(Zx.block(a, on ? Zx.B_YELLOW : Zx.BLACK, true));
        t.setTextColor(on ? Zx.BLACK : Zx.B_WHITE);
    }
}
