package ru.pokrova.zxsms;

import java.math.BigInteger;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * ZX-SMS протокол v3 (читает и v2).
 *
 * Кириллическая SMS уходит в UCS-2 и вмещает 70 символов, SMS из латиницы (GSM-7) — 160.
 *   1) содержимое сжимается арифметическим кодером (текст/формулы — модель ZxModel, картинки — ZxWave,
 *      голос — Codec2 + ZxVoice, маяк записной книжки — имя через модель текста);
 *   2) биты режутся на кадры по 990 бит;
 *   3) кадр = "ZX" + 158 символов из 77 безопасных GSM-7 знаков = ровно 160 символов.
 *
 * Кадр v3 (990 бит): [версия 3][id 12][часть 5][всего-1 5][данные 957][CRC-8 8]   — до 32 SMS
 * Кадр v2 (990 бит): [версия 3][id 12][часть 4][всего-1 4][данные 959][CRC-8 8]   — до 16 SMS
 * Поток v3: [тип 3 бита: 0 текст, 1 картинка, 2 формула, 3 голос, 4 маяк, 5 рисунок, 6 служебное][...]
 * Служебное (6): [вид 3 бита: 0 «прочитано», 1 «дошли не все части», 2 текст по-английски,
 *                3 текст по-русски со словарём слов][...]
 * Метка возможностей (3.8+): последние 16 бит последнего кадра = 0xC5A и маска 4 бита, если поток
 * туда не дошёл. Старые версии её не видят (арифметический декодер не читает хвост после конца потока).
 * Поток v2: [тип 1 бит: 0 текст, 1 картинка DCT][...]
 *
 * Не зависит от Android — тестируется на обычной JVM.
 * Приложение создал GeX, г. Севастополь, 2026.
 */
public final class ZxCodec {

    public static final int VERSION = 3;
    public static final String PREFIX = "ZX";
    public static final String DIGITS =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789!#%()*+,-./:;=?";
    public static final int RADIX = 77;
    public static final int FRAME_CHARS = 158;
    public static final int FRAME_LEN = 160;
    public static final int FRAME_BITS = 990;
    public static final int CRC_BITS = 8;
    public static final int HDR_BITS = 3 + 12 + 5 + 5;
    public static final int PAYLOAD_BITS = FRAME_BITS - HDR_BITS - CRC_BITS; // 957
    public static final int MAX_PARTS = 32;
    private static final int V2_HDR = 3 + 12 + 4 + 4, V2_PAYLOAD = FRAME_BITS - V2_HDR - CRC_BITS; // 959

    public static final int TYPE_BITS = 3;
    public static final int TYPE_TEXT = 0, TYPE_IMAGE = 1, TYPE_FORMULA = 2, TYPE_VOICE = 3, TYPE_BEACON = 4, TYPE_VECTOR = 5, TYPE_SERVICE = 6;
    public static final int SVC_READ = 0, SVC_NACK = 1, SVC_EN = 2, SVC_DICT = 3;
    /** Возможности (битовая маска): 1 — читает рисунки fmt 1 и английский словарь, 2 — отвечает на «прочитано» и дозапрос. */
    public static final int CAP_NEW = 1, CAP_SVC = 2, CAP_DICT = 4, CAPS = CAP_NEW | CAP_SVC | CAP_DICT;
    /** Модель для текста со словарём: та же, что у обычного текста, но порядок 4 (с 3.10). */
    static final int DICT_ORDER = 4;
    private static final int CAPS_MAGIC = 0xC5A, CAPS_BITS = 16;
    public static final int PLATFORM_ANDROID = 0, PLATFORM_IPHONE = 1, PLATFORM_WEB = 2;

    private static final String GSM_BASIC =
            "@£$¥èéùìòÇ\nØø\rÅåΔ_ΦΓΛΩΠΨΣΘΞÆæßÉ !\"#¤%&'()*+,-./0123456789:;<=>?"
                    + "¡ABCDEFGHIJKLMNOPQRSTUVWXYZÄÖÑÜ§¿abcdefghijklmnopqrstuvwxyzäöñüà";
    private static final String GSM_EXT = "^{}\\[~]|€\f";

    private final ZxModel text;
    private final ZxModel formula;
    private final String enCorpus;
    private ZxModel english;
    private final String corpusText, dictText;
    private ZxModel text4;
    private ZxModel.Dict dict;
    private final SecureRandom rnd = new SecureRandom();

    public ZxCodec(String corpus, String formulaCorpus) {
        this(corpus, formulaCorpus, null);
    }

    public ZxCodec(String corpus, String formulaCorpus, String englishCorpus) {
        this(corpus, formulaCorpus, englishCorpus, null);
    }

    public ZxCodec(String corpus, String formulaCorpus, String englishCorpus, String dictWords) {
        text = new ZxModel(corpus);
        formula = new ZxModel(formulaCorpus);
        enCorpus = englishCorpus;
        corpusText = corpus;
        dictText = dictWords;
    }

    public boolean hasDict() {
        return dictText != null;
    }

    /** Модель порядка 4 и словарь строятся при первой надобности. */
    private synchronized ZxModel text4() {
        if (text4 == null) {
            if (dictText == null) throw new IllegalStateException("нет словаря");
            dict = new ZxModel.Dict(dictText);
            text4 = new ZxModel(corpusText, DICT_ORDER, 2);
        }
        return text4;
    }

    public int dictBitLength(String t) {
        Enc e = start(TYPE_SERVICE);
        e.bits(SVC_DICT, 3);
        text4().compress(e, normalize(t), dict);
        e.finish();
        return e.out.n;
    }

    /** Текст по-русски со словарём слов: обычно на 10–13 % короче (только собеседнику 3.10+). */
    public Encoded encodeDict(String t) {
        Enc e = start(TYPE_SERVICE);
        e.bits(SVC_DICT, 3);
        text4().compress(e, normalize(t), dict);
        e.finish();
        return pack(e.out);
    }

    /** Английская модель строится при первой надобности (экономим время запуска). */
    private synchronized ZxModel english() {
        if (english == null) {
            if (enCorpus == null) throw new IllegalStateException("нет английского словаря");
            english = new ZxModel(enCorpus);
        }
        return english;
    }

    // ---------------- арифметический кодер (32 бит), общий для всех типов ----------------
    private static final long TOP = 0xFFFFFFFFL, HALF = 0x80000000L, Q1 = 0x40000000L, Q3 = 0xC0000000L;

    public static final class BitOut {
        public boolean[] b = new boolean[1024];
        public int n;

        void put(boolean v) {
            if (n == b.length) b = Arrays.copyOf(b, n * 2);
            b[n++] = v;
        }
    }

    public static final class Enc {
        long low = 0, high = TOP;
        int pending = 0;
        public final BitOut out = new BitOut();

        private void emit(boolean bit) {
            out.put(bit);
            for (; pending > 0; pending--) out.put(!bit);
        }

        public void encode(int lo, int hi, int tot) {
            long range = high - low + 1;
            high = low + range * hi / tot - 1;
            low = low + range * lo / tot;
            while (true) {
                if (high < HALF) {
                    emit(false);
                } else if (low >= HALF) {
                    emit(true);
                    low -= HALF;
                    high -= HALF;
                } else if (low >= Q1 && high < Q3) {
                    pending++;
                    low -= Q1;
                    high -= Q1;
                } else break;
                low = low << 1;
                high = (high << 1) | 1;
            }
        }

        public void bits(int v, int n) {
            for (int i = n - 1; i >= 0; i--) {
                int b = (v >> i) & 1;
                encode(b, b + 1, 2);
            }
        }

        public void finish() {
            pending++;
            emit(low >= Q1);
        }

        /** Сколько бит займёт поток, если закончить прямо сейчас. */
        public int size() {
            return out.n + pending + 2;
        }
    }

    public static final class Dec {
        long low = 0, high = TOP, value = 0;
        final boolean[] in;
        final int n;
        int pos = 0;

        public Dec(boolean[] in, int n) {
            this.in = in;
            this.n = n;
            for (int i = 0; i < 32; i++) value = (value << 1) | next();
        }

        private int next() {
            int v = (pos < n && in[pos]) ? 1 : 0;
            pos++;
            return v;
        }

        public int target(int tot) {
            long range = high - low + 1;
            return (int) (((value - low + 1) * tot - 1) / range);
        }

        public void consume(int lo, int hi, int tot) {
            long range = high - low + 1;
            high = low + range * hi / tot - 1;
            low = low + range * lo / tot;
            while (true) {
                if (high < HALF) {
                    // ничего
                } else if (low >= HALF) {
                    low -= HALF;
                    high -= HALF;
                    value -= HALF;
                } else if (low >= Q1 && high < Q3) {
                    low -= Q1;
                    high -= Q1;
                    value -= Q1;
                } else break;
                low = low << 1;
                high = (high << 1) | 1;
                value = (value << 1) | next();
            }
        }

        public int bits(int nb) {
            int v = 0;
            for (int i = 0; i < nb; i++) {
                int b = target(2);
                consume(b, b + 1, 2);
                v = (v << 1) | b;
            }
            return v;
        }

        public boolean overrun() {
            return pos > n + 64;
        }
    }

    // ---------------- модели данных ----------------
    public static final class Encoded {
        public final List<String> frames;
        public final int bits;
        public final boolean[] stream;
        public int mid; // номер сообщения (12 бит) — по нему приходят «прочитано» и «дошли не все»

        Encoded(List<String> frames, int bits, boolean[] stream) {
            this.frames = frames;
            this.bits = bits;
            this.stream = stream;
        }
    }

    public static final class Frame {
        public final int version, msgId, index, total;
        public final boolean[] payload; // null для неизвестных версий

        Frame(int version, int msgId, int index, int total, boolean[] payload) {
            this.version = version;
            this.msgId = msgId;
            this.index = index;
            this.total = total;
            this.payload = payload;
        }
    }

    /** Расшифрованное содержимое. */
    public static final class Content {
        public int type;
        public String text;                 // текст, формула (в линейной записи), имя в маяке
        public ZxImage.Picture picture;
        public ZxVoice.Voice voice;
        public ZxVector.Drawing drawing;    // вектор: исходные фигуры (picture — они же, нарисованные)
        public int platform;                // для маяка
        public int svc = -1;                // вид служебного
        public int[] mids;                  // «прочитано»: номера сообщений
        public int mid, total;              // «дошли не все»: номер и сколько частей
        public boolean[] missing;           // какие части не пришли
        public int caps;                    // метка возможностей отправителя (0 — нет/старая версия)
    }

    public static String normalize(String t) {
        return t.replace("\r\n", "\n").replace('\r', '\n');
    }

    public static int partsFor(int bits) {
        return Math.max(1, (bits + PAYLOAD_BITS - 1) / PAYLOAD_BITS);
    }

    // ---------------- кодирование ----------------
    private Enc start(int type) {
        Enc e = new Enc();
        e.bits(type, TYPE_BITS);
        return e;
    }

    public int bitLength(String t) {
        Enc e = start(TYPE_TEXT);
        text.compress(e, normalize(t));
        e.finish();
        return e.out.n;
    }

    public Encoded encode(String t) {
        Enc e = start(TYPE_TEXT);
        text.compress(e, normalize(t));
        e.finish();
        return pack(e.out);
    }

    public int formulaBitLength(String f) {
        Enc e = start(TYPE_FORMULA);
        formula.compress(e, f);
        e.finish();
        return e.out.n;
    }

    public Encoded encodeFormula(String f) {
        Enc e = start(TYPE_FORMULA);
        formula.compress(e, f);
        e.finish();
        return pack(e.out);
    }

    // ---------------- служебные (тип 6) ----------------
    /** «Прочитано»: до 16 номеров сообщений одним кадром. */
    public Encoded encodeRead(int[] mids) {
        Enc e = start(TYPE_SERVICE);
        e.bits(SVC_READ, 3);
        int n = Math.min(16, mids.length);
        e.bits(n - 1, 4);
        for (int i = 0; i < n; i++) e.bits(mids[i] & 4095, 12);
        e.finish();
        return pack(e.out);
    }

    /** «Дошли не все части»: какие части сообщения mid прислать ещё раз. */
    public Encoded encodeNack(int mid, int total, boolean[] missing) {
        Enc e = start(TYPE_SERVICE);
        e.bits(SVC_NACK, 3);
        e.bits(mid & 4095, 12);
        e.bits(total - 1, 5);
        for (int i = 0; i < total; i++) e.bits(missing[i] ? 1 : 0, 1);
        e.finish();
        return pack(e.out);
    }

    public boolean hasEnglish() {
        return enCorpus != null;
    }

    public int englishBitLength(String t) {
        Enc e = start(TYPE_SERVICE);
        e.bits(SVC_EN, 3);
        english().compress(e, normalize(t));
        e.finish();
        return e.out.n;
    }

    /** Текст английской моделью (для латиницы плотнее русской). */
    public Encoded encodeEnglish(String t) {
        Enc e = start(TYPE_SERVICE);
        e.bits(SVC_EN, 3);
        english().compress(e, normalize(t));
        e.finish();
        return pack(e.out);
    }

    /** Текст тем словарём, что короче: русским или (если собеседник умеет) английским. */
    public Encoded encodeBest(String t, boolean peerEnglish) {
        return encodeBest(t, peerEnglish ? CAP_NEW : 0);
    }

    /** Самый короткий способ для собеседника с маской возможностей caps: обычный, со словарём слов, английский. */
    public Encoded encodeBest(String t, int caps) {
        Encoded best = encode(t);
        if ((caps & CAP_DICT) != 0 && hasDict() && dictBitLength(t) < best.bits) {
            Encoded d = encodeDict(t);
            if (d.frames.size() <= best.frames.size()) best = d;
        }
        if ((caps & CAP_NEW) != 0 && hasEnglish() && englishBitLength(t) < best.bits) {
            Encoded en = encodeEnglish(t);
            if (en.frames.size() <= best.frames.size()) best = en;
        }
        return best;
    }

    /** Сколько бит займёт текст лучшим способом для этого собеседника; kind[0] — 0 обычный, 1 словарь, 2 английский. */
    public int bestBitLength(String t, int caps, int[] kind) {
        int b = bitLength(t), k = 0;
        if ((caps & CAP_DICT) != 0 && hasDict()) {
            int d = dictBitLength(t);
            if (d < b) {
                b = d;
                k = 1;
            }
        }
        if ((caps & CAP_NEW) != 0 && hasEnglish() && t.length() >= 8) {
            int en = englishBitLength(t);
            if (en < b) {
                b = en;
                k = 2;
            }
        }
        if (kind != null && kind.length > 0) kind[0] = k;
        return b;
    }

    /** Маяк записной книжки: "у меня ZX-SMS, меня зовут ...". */
    public Encoded encodeBeacon(String name, int platform) {
        Enc e = start(TYPE_BEACON);
        e.bits(platform, 2);
        text.compress(e, normalize(name));
        e.finish();
        return pack(e.out);
    }

    public BitOut voiceStream(ZxVoice.Voice v) {
        Enc e = start(TYPE_VOICE);
        ZxVoice.encode(e, v);
        e.finish();
        return e.out;
    }

    /**
     * Автоуменьшатор картинки: пробует вейвлет-кодек (без "квадратиков") и DCT, берёт лучший по качеству.
     * При близком результате предпочитает вейвлет — он приятнее глазу.
     */
    public static ZxImage.Fit fitImage(int[] src, int sw, int sh, int parts, boolean color) {
        ZxImage.Fit w = ZxWave.fit(src, sw, sh, parts, color, () -> {
            Enc e = new Enc();
            e.bits(TYPE_IMAGE, TYPE_BITS);
            e.bits(1, 1); // кодек: 1 = вейвлет
            return e;
        });
        ZxImage.Fit d = ZxImage.fit(src, sw, sh, parts, color);
        if (w == null) return d;
        if (d == null) return w;
        return d.psnr > w.psnr + 0.3 ? d : w;
    }

    /** Нарезать готовый битовый поток на SMS-кадры. */
    public Encoded pack(BitOut bo) {
        int parts = partsFor(bo.n);
        if (parts > MAX_PARTS) throw new IllegalArgumentException("Слишком длинно: больше " + MAX_PARTS + " SMS");
        int mid = rnd.nextInt(1 << 12);
        List<String> frames = new ArrayList<>();
        for (int p = 0; p < parts; p++) {
            boolean[] f = new boolean[FRAME_BITS];
            int k = 0;
            k = putBits(f, k, VERSION, 3);
            k = putBits(f, k, mid, 12);
            k = putBits(f, k, p, 5);
            k = putBits(f, k, parts - 1, 5);
            for (int i = 0; i < PAYLOAD_BITS; i++) {
                int src = p * PAYLOAD_BITS + i;
                f[k++] = src < bo.n && bo.b[src];
            }
            if (p == parts - 1 && bo.n <= parts * PAYLOAD_BITS - CAPS_BITS) // метка возможностей в хвосте
                putBits(f, k - CAPS_BITS, CAPS_MAGIC << 4 | CAPS, CAPS_BITS);
            putBits(f, k, crc8(f, k), 8);
            frames.add(PREFIX + toDigits(f));
        }
        Encoded en = new Encoded(frames, bo.n, Arrays.copyOf(bo.b, bo.n));
        en.mid = mid;
        return en;
    }

    // ---------------- кадры ----------------
    public static boolean looksLikeFrame(String sms) {
        if (sms == null) return false;
        sms = sms.trim();
        if (sms.length() != FRAME_LEN || !sms.startsWith(PREFIX)) return false;
        for (int i = PREFIX.length(); i < sms.length(); i++)
            if (DIGITS.indexOf(sms.charAt(i)) < 0) return false;
        return true;
    }

    /** null если это не наш кадр или он повреждён. */
    public static Frame parseFrame(String sms) {
        if (!looksLikeFrame(sms)) return null;
        sms = sms.trim();
        BigInteger v = BigInteger.ZERO;
        BigInteger R = BigInteger.valueOf(RADIX);
        for (int i = PREFIX.length(); i < sms.length(); i++)
            v = v.multiply(R).add(BigInteger.valueOf(DIGITS.indexOf(sms.charAt(i))));
        if (v.bitLength() > FRAME_BITS) return null;
        boolean[] f = new boolean[FRAME_BITS];
        for (int i = 0; i < FRAME_BITS; i++) f[i] = v.testBit(FRAME_BITS - 1 - i);
        int k = FRAME_BITS - CRC_BITS;
        if (crc8(f, k) != getBits(f, k, 8)) return null;
        int ver = getBits(f, 0, 3);
        int mid = getBits(f, 3, 12);
        if (ver == 2) {
            int idx = getBits(f, 15, 4), tot = getBits(f, 19, 4) + 1;
            if (idx >= tot) return null;
            return new Frame(ver, mid, idx, tot, Arrays.copyOfRange(f, V2_HDR, V2_HDR + V2_PAYLOAD));
        }
        if (ver == 3) {
            int idx = getBits(f, 15, 5), tot = getBits(f, 20, 5) + 1;
            if (idx >= tot) return null;
            return new Frame(ver, mid, idx, tot, Arrays.copyOfRange(f, HDR_BITS, HDR_BITS + PAYLOAD_BITS));
        }
        return new Frame(ver, mid, 0, 1, null); // другая (новая/старая) версия — сообщим пользователю
    }

    /** Найти все кадры ZX в тексте (склеенные SMS, вставка из буфера, пробелы/переносы). */
    public static List<Frame> findFrames(String t) {
        List<Frame> out = new ArrayList<>();
        if (t == null) return out;
        String s = t.replaceAll("\\s+", "");
        int i = 0;
        while (i + FRAME_LEN <= s.length()) {
            int j = s.indexOf(PREFIX, i);
            if (j < 0 || j + FRAME_LEN > s.length()) break;
            Frame fr = parseFrame(s.substring(j, j + FRAME_LEN));
            if (fr != null) {
                out.add(fr);
                i = j + FRAME_LEN;
            } else i = j + 1;
        }
        return out;
    }

    public static boolean[] joinPayloads(List<boolean[]> payloads) {
        int n = 0;
        for (boolean[] p : payloads) n += p.length;
        boolean[] all = new boolean[n];
        int k = 0;
        for (boolean[] p : payloads) {
            System.arraycopy(p, 0, all, k, p.length);
            k += p.length;
        }
        return all;
    }

    /** Метка возможностей из склеенных частей v3 (0 — нет метки: старая версия или поток до самого конца). */
    public static int capsOf(boolean[] all) {
        int n = all.length;
        if (n < CAPS_BITS) return 0;
        int v = getBits(all, n - CAPS_BITS, CAPS_BITS);
        return (v >> 4) == CAPS_MAGIC ? v & 15 : 0;
    }

    /** Расшифровать поток версии v3. */
    public Content decodeStream(boolean[] bits, int n) {
        return decodeStream(bits, n, VERSION);
    }

    public Content decodeStream(boolean[] bits, int n, int version) {
        Dec d = new Dec(bits, n);
        Content c = new Content();
        if (version == 2) {
            c.type = d.bits(1);
            if (c.type == TYPE_TEXT) c.text = text.decompress(d);
            else c.picture = ZxImage.decode(d);
            return c;
        }
        c.type = d.bits(TYPE_BITS);
        switch (c.type) {
            case TYPE_TEXT:
                c.text = text.decompress(d);
                break;
            case TYPE_IMAGE:
                c.picture = d.bits(1) == 1 ? ZxWave.decode(d) : ZxImage.decode(d);
                break;
            case TYPE_FORMULA:
                c.text = formula.decompress(d);
                break;
            case TYPE_VOICE:
                c.voice = ZxVoice.decode(d);
                break;
            case TYPE_BEACON:
                c.platform = d.bits(2);
                c.text = text.decompress(d);
                break;
            case TYPE_VECTOR:
                c.drawing = ZxVector.decode(d);
                c.picture = ZxVector.render(c.drawing, ZxVector.RENDER_SIDE);
                break;
            case TYPE_SERVICE:
                c.svc = d.bits(3);
                if (c.svc == SVC_READ) {
                    c.mids = new int[d.bits(4) + 1];
                    for (int i = 0; i < c.mids.length; i++) c.mids[i] = d.bits(12);
                } else if (c.svc == SVC_NACK) {
                    c.mid = d.bits(12);
                    c.total = d.bits(5) + 1;
                    c.missing = new boolean[c.total];
                    for (int i = 0; i < c.total; i++) c.missing[i] = d.bits(1) == 1;
                } else if (c.svc == SVC_EN) {
                    c.text = english().decompress(d);
                } else if (c.svc == SVC_DICT) {
                    c.text = text4().decompress(d, dict);
                } else throw new IllegalArgumentException("неизвестный тип 6." + c.svc);
                break;
            default:
                throw new IllegalArgumentException("неизвестный тип " + c.type);
        }
        return c;
    }

    public Content decodeFrames(List<String> smsFrames) {
        List<Frame> fs = new ArrayList<>();
        for (String s : smsFrames) {
            Frame fr = parseFrame(s);
            if (fr == null || fr.payload == null) throw new IllegalArgumentException("битый кадр");
            fs.add(fr);
        }
        return decodeFrameList(fs);
    }

    public Content decodeFrameList(List<Frame> fs) {
        Frame[] got = new Frame[fs.get(0).total];
        for (Frame f : fs) got[f.index] = f;
        List<boolean[]> p = new ArrayList<>();
        for (Frame f : got) {
            if (f == null) throw new IllegalArgumentException("не все части");
            p.add(f.payload);
        }
        boolean[] all = joinPayloads(p);
        Content c = decodeStream(all, all.length, fs.get(0).version);
        if (fs.get(0).version == VERSION) c.caps = capsOf(all);
        return c;
    }

    public String decode(List<String> smsFrames) {
        Content c = decodeFrames(smsFrames);
        return c.text;
    }

    // ---------------- утилиты ----------------
    public static String bitsToString(boolean[] b) {
        return bitsToString(b, b.length);
    }

    public static String bitsToString(boolean[] b, int n) {
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) sb.append(b[i] ? '1' : '0');
        return sb.toString();
    }

    public static boolean[] stringToBits(String s) {
        boolean[] b = new boolean[s.length()];
        for (int i = 0; i < b.length; i++) b[i] = s.charAt(i) == '1';
        return b;
    }

    private static int putBits(boolean[] f, int k, int v, int n) {
        for (int i = n - 1; i >= 0; i--) f[k++] = ((v >> i) & 1) == 1;
        return k;
    }

    private static int getBits(boolean[] f, int k, int n) {
        int v = 0;
        for (int i = 0; i < n; i++) v = (v << 1) | (f[k + i] ? 1 : 0);
        return v;
    }

    private static int crc8(boolean[] f, int n) {
        int crc = 0;
        for (int i = 0; i < n; i++) {
            int top = (crc >> 7) & 1;
            crc = (crc << 1) & 0xFF;
            if ((top ^ (f[i] ? 1 : 0)) == 1) crc ^= 0x07;
        }
        return crc;
    }

    private static String toDigits(boolean[] f) {
        BigInteger v = BigInteger.ZERO;
        for (boolean b : f) v = b ? v.shiftLeft(1).setBit(0) : v.shiftLeft(1);
        char[] out = new char[FRAME_CHARS];
        BigInteger R = BigInteger.valueOf(RADIX);
        for (int i = FRAME_CHARS - 1; i >= 0; i--) {
            BigInteger[] qr = v.divideAndRemainder(R);
            out[i] = DIGITS.charAt(qr[1].intValue());
            v = qr[0];
        }
        return new String(out);
    }

    /** Сколько обычных SMS ушло бы без ZX. */
    public static int plainSmsCount(String t) {
        t = normalize(t);
        if (t.isEmpty()) return 0;
        boolean gsm = true;
        int septets = 0;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (GSM_BASIC.indexOf(c) >= 0) septets++;
            else if (GSM_EXT.indexOf(c) >= 0) septets += 2;
            else {
                gsm = false;
                break;
            }
        }
        if (gsm) return septets <= 160 ? 1 : (septets + 152) / 153;
        int units = t.length();
        return units <= 70 ? 1 : (units + 66) / 67;
    }
}
