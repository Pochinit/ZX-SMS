import ru.pokrova.zxsms.ZxCodec;
import ru.pokrova.zxsms.ZxImage;
import ru.pokrova.zxsms.ZxVector;
import ru.pokrova.zxsms.ZxVoice;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * Тесты кодека ZX-SMS без зависимостей (JUnit не нужен — проект собирается без Gradle).
 *
 * <pre>
 *   java CodecTest                     — все проверки, код возврата 1 при ошибке
 *   java CodecTest --emit файл.tsv     — плюс записать кадры для перекрёстной проверки JavaScript
 *   java CodecTest --verify файл.tsv   — расшифровать кадры, которые закодировал JavaScript
 * </pre>
 *
 * Формат файла: по строке на сообщение, поля через TAB:
 * {@code тип  ожидаемое(base64 UTF-8)  кадр1|кадр2|...}.
 * Для картинок и голоса «ожидаемое» — отпечаток результата (см. {@link #fingerprint}).
 */
public final class CodecTest {
    private static final Path ASSETS = Paths.get(System.getProperty("zx.assets", "android/assets"));
    private static int passed, failed;

    private static final String[] TEXTS = {
            "",
            "Да",
            "Привет! Я уже на месте, жду тебя возле магазина. Перезвони, когда освободишься, связи почти нет.",
            "Мы с детьми гуляли по набережной, потом зашли в музей. Погода отличная, но ветер сильный.",
            "Hello from ZX-SMS 😀 эмодзи тоже проходят! Цена 1500₽, тел. +7 978 000-11-22",
            "Строка один\nСтрока два\n\nи «кавычки» — тире… №5 {скобки} [и] ~ ^ | \\",
            "спасибо:) <3 (y) XD :'( >:(",
    };

    private CodecTest() {
    }

    public static void main(String[] args) throws Exception {
        ZxCodec c = new ZxCodec(read("corpus.txt"), read("formulas.txt"), read("corpus_en.txt"), read("dict_ru.txt"));
        if (args.length == 2 && args[0].equals("--verify")) {
            verify(c, Paths.get(args[1]));
        } else {
            unit(c);
            if (args.length == 2 && args[0].equals("--emit")) emit(c, Paths.get(args[1]));
        }
        System.out.printf("%nИТОГО: %d прошло, %d с ошибкой%n", passed, failed);
        System.exit(failed == 0 ? 0 : 1);
    }

    // ---------------------------------------------------------------- проверки

    private static void unit(ZxCodec c) throws IOException {
        section("Текст: туда и обратно, части в любом порядке");
        for (String s : TEXTS) {
            ZxCodec.Encoded e = c.encode(s);
            List<String> rev = new ArrayList<>(e.frames);
            Collections.reverse(rev);
            check(c.decode(e.frames).equals(ZxCodec.normalize(s)) && c.decode(rev).equals(ZxCodec.normalize(s)),
                    "«" + preview(s) + "» → " + e.frames.size() + " SMS");
            for (String f : e.frames) check(f.length() == 160 && f.startsWith("ZX"), "кадр 160 знаков и начинается с ZX");
        }

        section("Ёмкость");
        String narrative = "Сегодня был длинный день, мы ездили в город за продуктами, потом чинили забор и красили калитку. "
                + "Вечером пришли соседи, пили чай и разговаривали о жизни, о детях и о том, что зима будет холодной. ";
        StringBuilder sb = new StringBuilder();
        while (sb.length() < 3000) sb.append(narrative);
        int lo = 0, hi = 3000;
        while (lo < hi) {
            int m = (lo + hi + 1) / 2;
            if (c.encode(sb.substring(0, m)).frames.size() == 1) lo = m;
            else hi = m - 1;
        }
        check(lo >= 300, "в одну SMS помещается " + lo + " русских букв (нужно ≥ 300)");
        String big = sb.substring(0, 2500);
        ZxCodec.Encoded e = c.encode(big);
        check(c.decode(e.frames).equals(big) && e.frames.size() < ZxCodec.plainSmsCount(big) / 3,
                "2500 знаков: " + e.frames.size() + " ZX-SMS вместо " + ZxCodec.plainSmsCount(big));

        section("Целостность кадра (CRC-8)");
        String f = e.frames.get(0);
        int broken = 0;
        for (int i = 2; i < f.length(); i++) {
            char ch = f.charAt(i), repl = ch == 'A' ? 'B' : 'A';
            if (ZxCodec.parseFrame(f.substring(0, i) + repl + f.substring(i + 1)) == null) broken++;
        }
        // CRC-8 пропускает случайную порчу с вероятностью 1/256 — требуем ≥ 98 %
        check(broken * 100 >= (f.length() - 2) * 98, "замена одного знака обнаружена в " + broken + " из " + (f.length() - 2) + " позиций");
        check(ZxCodec.parseFrame("ZX" + f.substring(3)) == null, "укороченный кадр отвергнут");

        section("Поиск кадров в склеенном тексте (iPhone, буфер обмена)");
        ZxCodec.Encoded many = c.encode(wordSalad(c, 4));
        String glued = "мусор " + String.join("", many.frames.subList(0, 3)) + "\nещё мусор\n" + many.frames.get(3);
        check(ZxCodec.findFrames(glued).size() == 4, "4 кадра найдены среди постороннего текста");
        List<String> shuffled = new ArrayList<>(many.frames);
        Collections.shuffle(shuffled, new Random(7));
        check(c.decode(shuffled).equals(c.decode(many.frames)), "части в случайном порядке: " + many.frames.size() + " SMS");

        section("Формулы: все строки formulas.txt");
        int ok = 0, total = 0;
        for (String line : read("formulas.txt").split("\n")) {
            String s = line.trim();
            if (s.isEmpty()) continue;
            total++;
            ZxCodec.Content ct = c.decodeFrames(c.encodeFormula(s).frames);
            if (ct.type == ZxCodec.TYPE_FORMULA && s.equals(ct.text)) ok++;
        }
        check(ok == total, ok + " из " + total + " формул");

        section("Визитка");
        ZxCodec.Content b = c.decodeFrames(c.encodeBeacon("GeX, Севастополь", ZxCodec.PLATFORM_IPHONE).frames);
        check(b.type == ZxCodec.TYPE_BEACON && "GeX, Севастополь".equals(b.text) && b.platform == ZxCodec.PLATFORM_IPHONE, "имя и платформа");

        section("Картинки");
        for (int parts = 1; parts <= 3; parts++) {
            for (boolean color : new boolean[]{true, false}) {
                ZxImage.Fit fit = ZxCodec.fitImage(testImage(), 160, 120, parts, color);
                ZxCodec.Encoded pe = c.pack(fit.stream);
                ZxCodec.Content pc = c.decodeFrames(pe.frames);
                check(pe.frames.size() <= parts && pc.type == ZxCodec.TYPE_IMAGE && pc.picture.w == fit.w && pc.picture.h == fit.h,
                        (color ? "цвет" : "ч/б") + ", бюджет " + parts + " SMS → " + fit.w + "x" + fit.h + ", " + pe.frames.size() + " SMS");
            }
        }

        section("Вектор (тип 5)");
        for (int parts = 1; parts <= 2; parts++) {
            ZxImage.Fit vf = ZxVector.fit(testImage(), 160, 120, parts, null);
            ZxCodec.Encoded ve = c.pack(vf.stream);
            ZxCodec.Content vc = c.decodeFrames(ve.frames);
            check(ve.frames.size() <= parts && vc.type == ZxCodec.TYPE_VECTOR && Arrays.equals(vc.picture.argb, vf.preview.argb),
                    "картинка → вектор в " + parts + " SMS: " + vf.q + " фигур, " + vf.bits + " бит, получатель видит то же, что превью");
        }
        ZxVector.Drawing hand = handDrawing();
        ZxCodec.Content hc = c.decodeFrames(c.pack(ZxVector.stream(hand)).frames);
        check(sameDrawing(hand, hc.drawing), "рисунок пальцем: линии, точка, заливка, сглаживание — фигуры совпали");
        // обрезанный и мусорный поток: декодер должен быстро закончить (ошибкой или чем угодно), а не зависнуть
        boolean[] cut = Arrays.copyOf(ZxVector.stream(hand).b, 40);
        boolean[] junk = new boolean[400];
        Random jr = new Random(5);
        for (int i = 3; i < junk.length; i++) junk[i] = jr.nextBoolean();
        junk[0] = true; // тип 5 = 101
        junk[2] = true;
        long t0 = System.nanoTime();
        for (boolean[] bad : new boolean[][]{cut, junk}) {
            try {
                c.decodeStream(bad, bad.length);
            } catch (RuntimeException ignored) {
                // так и надо
            }
        }
        check((System.nanoTime() - t0) / 1_000_000 < 3000, "обрезанный и мусорный поток — декодер не зависает");

        section("3.8: метка возможностей, служебные, английский, рисунки fmt 1");
        check(c.decodeFrames(c.encode("Привет").frames).caps == ZxCodec.CAPS, "короткое сообщение несёт метку 3.8");
        boolean[] old = new boolean[ZxCodec.PAYLOAD_BITS];
        check(ZxCodec.capsOf(old) == 0, "старый кадр (нули в хвосте) — метки нет");
        ZxCodec.Content rd = c.decodeFrames(c.encodeRead(new int[]{5, 6}).frames);
        check(rd.type == ZxCodec.TYPE_SERVICE && rd.svc == ZxCodec.SVC_READ && rd.mids.length == 2 && rd.mids[1] == 6, "«прочитано»: два номера");
        ZxCodec.Content nk = c.decodeFrames(c.encodeNack(4000, 32, new boolean[32]).frames);
        check(nk.svc == ZxCodec.SVC_NACK && nk.mid == 4000 && nk.total == 32, "«дошли не все»: 32 части");
        for (String s : EN) {
            ZxCodec.Content en = c.decodeFrames(c.encodeEnglish(s).frames);
            check(en.svc == ZxCodec.SVC_EN && s.equals(en.text), "английский «" + preview(s) + "»");
        }
        String lng = "Hey John, I'm stuck at the station, the train is cancelled. Could you pick me up around 7 pm? My phone battery is almost dead.";
        check(c.englishBitLength(lng) * 2 < c.bitLength(lng), "английский словарь вдвое плотнее русского на английском тексте");
        check(c.encodeBest("Привет, как дела?", true).frames.size() == 1 && c.decodeFrames(c.encodeBest("Привет, как дела?", true).frames).svc == -1,
                "русский текст по-прежнему русским словарём");
        ZxVector.Drawing h1 = handDrawing();
        h1.fmt = 1;
        ZxCodec.Content hv = c.decodeFrames(c.pack(ZxVector.stream(h1)).frames);
        check(hv.drawing.fmt == 1 && hv.drawing.shapes.size() == h1.shapes.size(), "рисунок fmt 1 туда-обратно");
        check(ZxVector.stream(h1).n <= ZxVector.stream(handDrawing()).n + 8, "fmt 1 не длиннее fmt 0 на ручном рисунке");

        section("3.10: словарь слов");
        long b0 = 0, b1 = 0;
        for (String s : DICT) {
            ZxCodec.Content dc = c.decodeFrames(c.encodeDict(s).frames);
            check(dc.svc == ZxCodec.SVC_DICT && ZxCodec.normalize(s).equals(dc.text), "словарь «" + preview(s) + "»");
            b0 += c.bitLength(s);
            b1 += c.dictBitLength(s);
        }
        check(b1 * 100 < b0 * 95, "со словарём короче хотя бы на 5 % (" + b0 + " → " + b1 + " бит)");
        check(c.decodeFrames(c.encodeBest(DICT[2], ZxCodec.CAPS).frames).svc == ZxCodec.SVC_DICT,
                "собеседнику 3.10 русский текст уходит со словарём");
        check(c.decodeFrames(c.encodeBest(DICT[2], ZxCodec.CAP_NEW | ZxCodec.CAP_SVC).frames).svc == -1,
                "собеседнику 3.8 — без словаря");

        section("Голос (контейнер Codec2, без самого кодека)");
        for (int mode = 0; mode <= 1; mode++) {
            ZxVoice.Voice v = testVoice(mode, 60);
            ZxCodec.Content vc = c.decodeFrames(c.pack(c.voiceStream(v)).frames);
            boolean same = vc.type == ZxCodec.TYPE_VOICE && vc.voice.mode == mode && vc.voice.frames.length == v.frames.length;
            for (int i = 0; same && i < v.frames.length; i++) same = Arrays.equals(v.frames[i], vc.voice.frames[i]);
            check(same, "режим " + (mode == 0 ? "700C" : "1300") + ", " + v.frames.length + " кадров по 40 мс");
        }
    }

    // ------------------------------------------------- перекрёстная проверка с JavaScript

    /** Записать кадры всех типов, чтобы их расшифровал zxcodec.js. */
    private static void emit(ZxCodec c, Path out) throws IOException {
        List<String> lines = new ArrayList<>();
        for (String s : TEXTS) lines.add(row("text", ZxCodec.normalize(s), c.encode(s).frames));
        lines.add(row("formula", "x = (-b ± sqrt(b^2 - 4ac))/(2a)", c.encodeFormula("x = (-b ± sqrt(b^2 - 4ac))/(2a)").frames));
        lines.add(row("beacon", "0:GeX", c.encodeBeacon("GeX", ZxCodec.PLATFORM_ANDROID).frames));
        ZxCodec.Encoded pe = c.pack(ZxCodec.fitImage(testImage(), 160, 120, 2, true).stream);
        lines.add(row("image", fingerprint(c.decodeFrames(pe.frames)), pe.frames));
        ZxCodec.Encoded vec = c.pack(ZxVector.fit(testImage(), 160, 120, 2, null).stream);
        lines.add(row("vector", fingerprint(c.decodeFrames(vec.frames)), vec.frames));
        ZxCodec.Encoded vh = c.pack(ZxVector.stream(handDrawing()));
        lines.add(row("vector", fingerprint(c.decodeFrames(vh.frames)), vh.frames));
        ZxCodec.Encoded v1 = c.pack(ZxVector.fit(testImage(), 160, 120, 2, 1, null).stream);
        lines.add(row("vector", fingerprint(c.decodeFrames(v1.frames)), v1.frames));
        ZxVector.Drawing hd1 = handDrawing();
        hd1.fmt = 1;
        ZxCodec.Encoded vh1 = c.pack(ZxVector.stream(hd1));
        lines.add(row("vector", fingerprint(c.decodeFrames(vh1.frames)), vh1.frames));
        for (String s : EN) lines.add(row("english", ZxCodec.normalize(s), c.encodeEnglish(s).frames));
        for (String s : DICT) lines.add(row("dict", ZxCodec.normalize(s), c.encodeDict(s).frames));
        lines.add(row("read", "1,4095,77", c.encodeRead(new int[]{1, 4095, 77}).frames));
        lines.add(row("nack", "123:5:01001", c.encodeNack(123, 5, new boolean[]{false, true, false, false, true}).frames));
        ZxCodec.Encoded ve = c.pack(c.voiceStream(testVoice(1, 40)));
        lines.add(row("voice", fingerprint(c.decodeFrames(ve.frames)), ve.frames));
        Files.createDirectories(out.toAbsolutePath().getParent());
        Files.write(out, lines, StandardCharsets.UTF_8);
        System.out.println("\nКадры для JavaScript: " + out + " (" + lines.size() + " сообщений)");
    }

    /** Расшифровать кадры, закодированные в JavaScript, и сравнить с ожидаемым. */
    private static void verify(ZxCodec c, Path in) throws IOException {
        section("Java расшифровывает кадры JavaScript");
        for (String line : Files.readAllLines(in, StandardCharsets.UTF_8)) {
            if (line.isEmpty()) continue;
            String[] p = line.split("\t", -1);
            String expected = new String(Base64.getDecoder().decode(p[1]), StandardCharsets.UTF_8);
            List<String> frames = Arrays.asList(p[2].split("\\|"));
            ZxCodec.Content ct = c.decodeFrames(frames);
            String got;
            switch (p[0]) {
                case "beacon":
                    got = ct.platform + ":" + ct.text;
                    break;
                case "image":
                case "vector":
                case "voice":
                    got = fingerprint(ct);
                    break;
                case "read":
                case "nack":
                    got = service(ct);
                    break;
                default:
                    got = ct.text;
            }
            check(expected.equals(got), p[0] + " «" + preview(expected) + "»");
        }
    }

    static final String[] DICT = {
            "Привет! Как ты? Я сегодня задержусь на работе, ужин в холодильнике.",
            "Купи, пожалуйста, хлеба, молока и десяток яиц. ЕЩЁ стиральный порошок закончился!",
            "Света нет уже третий час, связь пропадает. Если не отвечаю — значит, телефон сел. СРОЧНО позвони Андрею.",
            "Мама: «Приезжайте в субботу». 12:30, ул. Ленина 5, кв 42 :) <3",
            "ok"};

    static final String[] EN = {
            "Hey John, I'm stuck at the station, the train is cancelled. Could you pick me up around 7 pm?",
            "ok",
            "Mixed: привет and hello, 12:30 — see you!"};

    /** Служебное сообщение строкой: «прочитано» — номера через запятую, «дошли не все» — mid:total:маска. */
    static String service(ZxCodec.Content ct) {
        StringBuilder sb = new StringBuilder();
        if (ct.svc == ZxCodec.SVC_READ) {
            for (int m : ct.mids) sb.append(sb.length() > 0 ? "," : "").append(m);
        } else {
            sb.append(ct.mid).append(':').append(ct.total).append(':');
            for (boolean b : ct.missing) sb.append(b ? '1' : '0');
        }
        return sb.toString();
    }

    /** Рисунок «пальцем»: две линии разной толщины, точка и сглаженная заливка. */
    static ZxVector.Drawing handDrawing() {
        ZxVector.Drawing d = new ZxVector.Drawing();
        d.grid = 256;
        d.w = 192;
        d.h = 256;
        d.smooth = true;
        d.palette = new int[]{0xFFFFFF, 0x000000, 0xDD0000};
        ZxVector.Shape fill = new ZxVector.Shape();
        fill.color = 2;
        fill.paths.add(new int[]{40, 40, 150, 50, 120, 160, 30, 120});
        ZxVector.Shape lines = new ZxVector.Shape();
        lines.line = true;
        lines.color = 1;
        lines.width = 3;
        lines.paths.add(new int[]{10, 200, 60, 180, 120, 230, 180, 190});
        lines.paths.add(new int[]{96, 128}); // точка
        ZxVector.Shape thin = new ZxVector.Shape();
        thin.line = true;
        thin.color = 1;
        thin.width = 0;
        thin.paths.add(new int[]{0, 0, 191, 255});
        d.shapes.add(fill);
        d.shapes.add(lines);
        d.shapes.add(thin);
        return d;
    }

    static boolean sameDrawing(ZxVector.Drawing a, ZxVector.Drawing b) {
        if (a.w != b.w || a.h != b.h || a.smooth != b.smooth || a.bg != b.bg || !Arrays.equals(a.palette, b.palette) || a.shapes.size() != b.shapes.size())
            return false;
        for (int i = 0; i < a.shapes.size(); i++) {
            ZxVector.Shape x = a.shapes.get(i), y = b.shapes.get(i);
            if (x.line != y.line || x.color != y.color || (x.line && x.width != y.width) || x.paths.size() != y.paths.size()) return false;
            for (int j = 0; j < x.paths.size(); j++) if (!Arrays.equals(x.paths.get(j), y.paths.get(j))) return false;
        }
        return true;
    }

    private static String row(String type, String expected, List<String> frames) {
        return type + "\t" + Base64.getEncoder().encodeToString(expected.getBytes(StandardCharsets.UTF_8)) + "\t" + String.join("|", frames);
    }

    /** Отпечаток картинки или голоса: размеры и FNV-1a по пикселям / байтам кадров. */
    static String fingerprint(ZxCodec.Content ct) {
        long h = 0xcbf29ce484222325L;
        if (ct.type == ZxCodec.TYPE_IMAGE || ct.type == ZxCodec.TYPE_VECTOR) {
            for (int px : ct.picture.argb) h = (h ^ (px & 0xFFFFFFFFL)) * 0x100000001b3L;
            return (ct.type == ZxCodec.TYPE_VECTOR ? "vector:" : "image:") + ct.picture.w + "x" + ct.picture.h + ":" + Long.toHexString(h);
        }
        for (byte[] fr : ct.voice.frames) for (byte x : fr) h = (h ^ (x & 0xFF)) * 0x100000001b3L;
        return "voice:" + ct.voice.mode + ":" + ct.voice.frames.length + ":" + Long.toHexString(h);
    }

    // ---------------------------------------------------------------- данные

    /** Разнородный текст из слов корпуса (плохо сжимается): не меньше parts кадров. */
    static String wordSalad(ZxCodec c, int parts) throws IOException {
        String[] words = read("corpus.txt").split("\\s+");
        Random rnd = new Random(3);
        StringBuilder sb = new StringBuilder();
        while (c.encode(sb.toString()).frames.size() < parts) {
            for (int i = 0; i < 20; i++) sb.append(words[rnd.nextInt(words.length)]).append(' ');
        }
        return sb.toString().trim();
    }

    /** Детерминированная тестовая картинка 160x120: градиенты, круг и надпись-полосы. */
    static int[] testImage() {
        int w = 160, h = 120;
        int[] px = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int r = x * 255 / w, g = y * 255 / h, bl = 128;
                int dx = x - 100, dy = y - 60;
                if (dx * dx + dy * dy < 900) {
                    r = 255;
                    g = 220;
                    bl = 0;
                }
                if (y > 90 && y < 100 && (x / 6) % 2 == 0) r = g = bl = 0;
                px[y * w + x] = 0xFF000000 | (r << 16) | (g << 8) | bl;
            }
        }
        return px;
    }

    /** Псевдоголос: кадры, похожие на соседние (как у настоящей речи). */
    static ZxVoice.Voice testVoice(int mode, int n) {
        Random rnd = new Random(42 + mode);
        ZxVoice.Voice v = new ZxVoice.Voice();
        v.mode = mode;
        v.frames = new byte[n][ZxVoice.BYTES[mode]];
        for (int k = 0; k < n; k++) {
            for (int i = 0; i < v.frames[k].length; i++) {
                v.frames[k][i] = k > 0 && rnd.nextInt(4) > 0 ? v.frames[k - 1][i] : (byte) rnd.nextInt(256);
            }
            if (ZxVoice.BITS[mode] % 8 != 0) { // хвостовые биты последнего байта не используются
                int last = v.frames[k].length - 1, keep = ZxVoice.BITS[mode] % 8;
                v.frames[k][last] &= (byte) (0xFF << (8 - keep));
            }
        }
        return v;
    }

    // ---------------------------------------------------------------- мелочи

    private static String read(String name) throws IOException {
        return new String(Files.readAllBytes(ASSETS.resolve(name)), StandardCharsets.UTF_8);
    }

    private static void section(String title) {
        System.out.println("\n== " + title);
    }

    private static void check(boolean ok, String what) {
        if (ok) passed++;
        else failed++;
        System.out.println((ok ? "  ok    " : "  FAIL  ") + what);
    }

    private static String preview(String s) {
        String t = s.replace('\n', '⏎');
        return t.length() > 40 ? t.substring(0, 40) + "…" : t;
    }
}
