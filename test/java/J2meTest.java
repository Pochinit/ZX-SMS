import java.nio.file.*;
import java.util.*;

/** Ядро Java ME (symbian/src/zx/ZxCore.java) и Android-кодек понимают друг друга бит в бит. */
public class J2meTest {
    public static void main(String[] a) throws Exception {
        String dir = System.getProperty("zx.assets", "android/assets");
        String r = new String(Files.readAllBytes(Paths.get(dir, "corpus.txt")), "UTF-8");
        String f = new String(Files.readAllBytes(Paths.get(dir, "formulas.txt")), "UTF-8");
        zx.ZxCore core = new zx.ZxCore(r, f);
        ru.pokrova.zxsms.ZxCodec cd = new ru.pokrova.zxsms.ZxCodec(r, f);
        String[] msgs = {"Привет! Как ты? Я сегодня задержусь на работе, ужин в холодильнике.", "ok", "",
                "Связь плохая, сообщение может прийти не сразу. Как получишь — ответь одним словом. 12:30, ул. Ленина 5 :) <3 ₽ €",
                "Очень длинное: " + "Света нет уже третий час, связь пропадает. ".repeat(20), "эмодзи 😀 и \\\\ и\nновая строка"};
        int ok = 0;
        for (String t : msgs) {
            String back = cd.decodeFrames(Arrays.asList(core.encode(t))).text;
            String back2 = core.decodeAll(String.join("\n", cd.encode(t).frames));
            boolean good = t.equals(back) && t.equals(back2) && core.bitLength(t) == cd.bitLength(t);
            System.out.println((good ? "  ok    " : "  FAIL  ") + (t.length() > 40 ? t.substring(0, 40) + "…" : t));
            if (good) ok++;
        }
        System.out.println("ИТОГО: " + ok + " прошло, " + (msgs.length - ok) + " с ошибкой");
        if (ok != msgs.length) System.exit(1);
    }
}
