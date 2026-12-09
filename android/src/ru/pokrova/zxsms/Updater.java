package ru.pokrova.zxsms;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.widget.Toast;

import java.security.MessageDigest;

/**
 * Обновление ZX-SMS.
 * С версии 3.2 у приложения НЕТ разрешения на интернет — это сделано специально: ZX-SMS физически не может
 * никуда отправить ваши SMS. Поэтому проверка обновлений просто открывает сайт в браузере, а новую версию
 * пользователь скачивает и ставит поверх (подпись та же — переписка сохраняется).
 */
public final class Updater {
    private Updater() {}

    /** покрова.рф/zxsms (punycode: xn--80adxpbdj.xn--p1ai) и зеркало. */
    public static final String SITE = "https://xn--80adxpbdj.xn--p1ai/zxsms/index.html";
    public static final String MIRROR = "https://gex-bbs.ru/zxsms/index.html";
    /** Поддержать автора (ЮMoney). Открывается в браузере — у приложения нет доступа к интернету. */
    public static final String DONATE = "https://yoomoney.ru/to/410013144940108/0";

    @SuppressWarnings("deprecation")
    public static long myVersion(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
        } catch (Exception e) {
            return 0;
        }
    }

    public static String myVersionName(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    /** SHA-256 сертификата подписи (как печатает apksigner verify --print-certs) — сверяется с сайтом. */
    @SuppressWarnings("deprecation")
    public static String certSha256(Context c) {
        try {
            Signature[] sigs;
            PackageManager pm = c.getPackageManager();
            if (Build.VERSION.SDK_INT >= 28) {
                PackageInfo pi = pm.getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
                sigs = pi.signingInfo.getApkContentsSigners();
            } else {
                sigs = pm.getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNATURES).signatures;
            }
            byte[] d = MessageDigest.getInstance("SHA-256").digest(sigs[0].toByteArray());
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < d.length; i++) {
                if (i > 0 && i % 8 == 0) sb.append('\n');
                else if (i > 0) sb.append(' ');
                sb.append(String.format("%02X", d[i] & 255));
            }
            return sb.toString();
        } catch (Exception e) {
            return "?";
        }
    }

    public static void open(Activity a, String url) {
        try {
            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            Toast.makeText(a, "Не найден браузер. Адрес: покрова.рф/zxsms", Toast.LENGTH_LONG).show();
        }
    }

    /** Пункт меню «ОБНОВЛЕНИЕ»: объяснить и открыть сайт в браузере. */
    public static void check(final Activity a) {
        new AlertDialog.Builder(a)
                .setTitle("ОБНОВЛЕНИЕ")
                .setMessage("У вас ZX-SMS " + myVersionName(a) + ".\n\n"
                        + "У приложения специально нет доступа к интернету — оно физически не может никуда отправить ваши SMS. "
                        + "Поэтому новая версия скачивается через браузер: откроется покрова.рф/zxsms, там номер последней версии, "
                        + "контрольная сумма APK. Исходный код: github.com/Pochinit/ZX-SMS\n\n"
                        + "Новую версию ставьте поверх старой — переписка сохранится.")
                .setPositiveButton("ОТКРЫТЬ САЙТ", (d, w) -> open(a, SITE))
                .setNeutralButton("ЗЕРКАЛО", (d, w) -> open(a, MIRROR))
                .setNegativeButton("ОТМЕНА", null)
                .show();
    }
}
