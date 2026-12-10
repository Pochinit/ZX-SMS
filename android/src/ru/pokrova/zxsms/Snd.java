package ru.pokrova.zxsms;

import android.app.NotificationManager;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.media.SoundPool;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Звуки ZX-SMS: короткие звуки интерфейса (свои у каждой темы) и звук оповещения о новом сообщении.
 * Все встроенные звуки синтезированы tools/gen_sounds.py и лежат в assets/snd.
 *
 * Звук оповещения играет само приложение, а канал уведомлений — беззвучный: так можно выбрать
 * встроенный звук, системный или свой файл, не пересоздавая канал. Беззвучный режим и «Не беспокоить» соблюдаются.
 */
public final class Snd {
    private Snd() {}

    public static final int CLICK = 0, KEY = 1, SEND = 2, RECV = 3, ERROR = 4;
    private static final String[] EVENTS = {"click", "key", "send", "recv", "error"};
    /** Звуки темы: префикс файлов в assets/snd, по порядку тем Zx.THEME_*. */
    public static final String[] THEME_SND = {"zx", "lcd", "pip", "mod", "tg"};

    /** Значения настроек звука сообщения (notifySnd) и загрузки (bootSnd) кроме имён тем. */
    public static final String AUTO = "auto", SYSTEM = "system", CUSTOM = "custom", OFF = "off";

    private static final long MAX_CUSTOM_BYTES = 3L << 20;
    private static final int MAX_PLAY_MS = 10_000;
    private static final Handler H = new Handler(Looper.getMainLooper());

    private static SoundPool pool;
    private static int poolTheme = -1;
    private static final int[] ids = new int[EVENTS.length];
    private static MediaPlayer player;
    private static Ringtone ringtone;
    private static final Runnable STOP = Snd::stop;

    // ---------------------------------------------------------------- настройки

    public static boolean uiOn(Context c) {
        return Zx.prefs(c).getBoolean("uiSnd", true);
    }

    public static boolean keysOn(Context c) {
        return Zx.prefs(c).getBoolean("keySnd", false);
    }

    public static boolean notifyOn(Context c) {
        return Zx.prefs(c).getBoolean("notifySndOn", true);
    }

    /** Звук нового сообщения: auto (по теме), zx/lcd/pip/mod/tg, system, custom. Старые значения 3.5 переводятся. */
    public static String notifyChoice(Context c) {
        String v = Zx.prefs(c).getString("notifySnd", AUTO);
        if (v.equals("theme")) return AUTO;
        if (v.startsWith("n_")) { // 3.5: n_zx_beeper, n_term_bell, n_mod_drop...
            if (v.startsWith("n_zx")) return "zx";
            if (v.startsWith("n_lcd")) return "lcd";
            if (v.startsWith("n_term")) return "pip";
            return "mod";
        }
        return v;
    }

    /** Звук загрузки приложения: auto, имя темы или off. */
    public static String bootChoice(Context c) {
        return Zx.prefs(c).getString("bootSnd", AUTO);
    }

    /** Подпись значения для меню: АВТО, имя темы, СИСТЕМНЫЙ, СВОЙ ФАЙЛ, ВЫКЛ. */
    public static String label(String v) {
        if (AUTO.equals(v)) return "АВТО";
        if (CUSTOM.equals(v)) return "СВОЙ ФАЙЛ";
        if (SYSTEM.equals(v)) return "СИСТЕМНЫЙ";
        if (OFF.equals(v)) return "ВЫКЛ";
        for (int i = 0; i < THEME_SND.length; i++) if (THEME_SND[i].equals(v)) return Zx.THEME_NAMES[i];
        return "АВТО";
    }

    /** Файл звука по выбору: auto → тема сейчас. */
    private static String themeKey(Context c, String v) {
        if (AUTO.equals(v)) return THEME_SND[Zx.theme(c)];
        for (String t : THEME_SND) if (t.equals(v)) return v;
        return THEME_SND[Zx.theme(c)];
    }

    public static File customFile(Context c) {
        return new File(c.getFilesDir(), "notify_custom");
    }

    // ---------------------------------------------------------------- звуки интерфейса

    /** Загрузить звуки текущей темы (вызывается при открытии экрана; повторно — без работы). */
    public static synchronized void prepare(Context c) {
        int th = Zx.theme(c);
        if (pool != null && poolTheme == th) return;
        if (pool != null) pool.release();
        pool = new SoundPool.Builder().setMaxStreams(4).setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build();
        poolTheme = th;
        for (int i = 0; i < EVENTS.length; i++) {
            try (AssetFileDescriptor fd = c.getAssets().openFd("snd/" + THEME_SND[th] + "_" + EVENTS[i] + ".wav")) {
                ids[i] = pool.load(fd, 1);
            } catch (Exception e) {
                ids[i] = 0;
            }
        }
    }

    /** Звук интерфейса: нажатие, набор, отправка, приход в открытом чате, ошибка. */
    public static void ui(Context c, int event) {
        if (!uiOn(c) || (event == KEY && !keysOn(c)) || !audible(c, false)) return;
        synchronized (Snd.class) {
            prepare(c);
            if (ids[event] != 0) pool.play(ids[event], 1f, 1f, 1, 0, 1f);
        }
    }

    // ---------------------------------------------------------------- оповещение

    /** Звук нового сообщения (из приёмника SMS). */
    public static void notifyMessage(Context c) {
        if (notifyOn(c) && audible(c, true)) play(c.getApplicationContext(), "n_", notifyChoice(c), notifyAttrs());
    }

    /** Прослушать звук сообщения в меню — даже в беззвучном режиме: пользователь нажал сам. */
    public static void preview(Context c, String choice) {
        play(c.getApplicationContext(), "n_", choice, notifyAttrs());
    }

    /** Звук загрузки приложения (заставка). */
    public static void boot(Context c) {
        String v = bootChoice(c);
        if (!OFF.equals(v) && audible(c, false)) play(c.getApplicationContext(), "b_", v, uiAttrs());
    }

    public static void previewBoot(Context c, String choice) {
        if (!OFF.equals(choice)) play(c.getApplicationContext(), "b_", choice, uiAttrs());
    }

    /** Остановить играющий звук (заставку пропустили, вышли из меню). */
    public static void stopAll() {
        H.post(Snd::stop);
    }

    private static boolean audible(Context c, boolean notification) {
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        if (am != null && am.getRingerMode() != AudioManager.RINGER_MODE_NORMAL) return false;
        if (!notification) return true;
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return true;
        int f = nm.getCurrentInterruptionFilter();
        return f == NotificationManager.INTERRUPTION_FILTER_ALL || f == NotificationManager.INTERRUPTION_FILTER_UNKNOWN;
    }

    private static AudioAttributes uiAttrs() {
        return new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build();
    }

    private static AudioAttributes notifyAttrs() {
        return new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_COMMUNICATION_INSTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build();
    }

    private static void play(final Context c, final String prefix, final String choice, final AudioAttributes attrs) {
        H.post(() -> {
            stop();
            String s = choice;
            if (CUSTOM.equals(s) && !customFile(c).isFile()) s = AUTO;
            if (SYSTEM.equals(s)) {
                ringtone = RingtoneManager.getRingtone(c, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION));
                if (ringtone != null) {
                    ringtone.setAudioAttributes(attrs);
                    ringtone.play();
                }
                return;
            }
            MediaPlayer mp = new MediaPlayer();
            try {
                mp.setAudioAttributes(attrs);
                if (CUSTOM.equals(s)) {
                    mp.setDataSource(customFile(c).getAbsolutePath());
                } else {
                    try (AssetFileDescriptor fd = c.getAssets().openFd("snd/" + prefix + themeKey(c, s) + ".wav")) {
                        mp.setDataSource(fd.getFileDescriptor(), fd.getStartOffset(), fd.getLength());
                    }
                }
                mp.setOnCompletionListener(p -> stop());
                mp.prepare();
                mp.start();
                player = mp;
                H.postDelayed(STOP, MAX_PLAY_MS); // длинный свой файл — не больше 10 секунд
            } catch (Exception e) {
                mp.release();
            }
        });
    }

    private static void stop() {
        H.removeCallbacks(STOP);
        if (player != null) {
            try {
                player.stop();
            } catch (Exception ignored) {
            }
            player.release();
            player = null;
        }
        if (ringtone != null) {
            ringtone.stop();
            ringtone = null;
        }
    }

    /**
     * Скопировать выбранный пользователем звуковой файл к себе (системе не нужно давать доступ к чужому файлу).
     * @return null — успех, иначе причина отказа
     */
    public static String importCustom(Context c, Uri uri) {
        File tmp = new File(c.getFilesDir(), "notify_custom.tmp");
        try (InputStream in = c.getContentResolver().openInputStream(uri); OutputStream out = new FileOutputStream(tmp)) {
            if (in == null) return "файл не открывается";
            byte[] buf = new byte[16384];
            long total = 0;
            for (int n; (n = in.read(buf)) > 0; ) {
                total += n;
                if (total > MAX_CUSTOM_BYTES) return "файл больше 3 МБ — возьмите звук покороче";
                out.write(buf, 0, n);
            }
        } catch (Exception e) {
            tmp.delete();
            return "не удалось прочитать файл";
        }
        MediaPlayer probe = new MediaPlayer();
        try {
            probe.setDataSource(tmp.getAbsolutePath());
            probe.prepare();
        } catch (Exception e) {
            tmp.delete();
            return "Android не умеет играть этот файл (подойдут mp3, ogg, wav, m4a)";
        } finally {
            probe.release();
        }
        File dst = customFile(c);
        dst.delete();
        if (!tmp.renameTo(dst)) return "не удалось сохранить файл";
        Zx.prefs(c).edit().putString("notifySnd", CUSTOM).apply();
        return null;
    }
}
