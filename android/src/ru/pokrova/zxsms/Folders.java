package ru.pokrova.zxsms;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Папки для обычных SMS (когда ZX-SMS — основное SMS-приложение): ОБЩИЕ, БАНКИ, ГОС, АКЦИИ, СЕРВИСЫ и СПАМ.
 * Знакомые (книга ZX-SMS, телефонная книга, ZX-собеседники, те, кому писали сами) — всегда в ОБЩИХ.
 * Папку можно задать вручную; ручной выбор важнее автоматики. Всё считается только на телефоне.
 * Здесь же — хранение: очистка старых SMS (по умолчанию выключена) и срок жизни СПАМА (по умолчанию 3 месяца).
 */
public final class Folders {
    private Folders() {}

    public static final String MAIN = "main", BANK = "bank", GOV = "gov", PROMO = "promo", SERVICE = "service", SPAM = "spam";
    /** Вкладки на главном экране (СПАМ — отдельно, в МЕНЮ). */
    public static final String[] TABS = {MAIN, BANK, GOV, PROMO, SERVICE};

    public static String name(String f) {
        switch (f == null ? MAIN : f) {
            case BANK: return "БАНКИ";
            case GOV: return "ГОС";
            case PROMO: return "АКЦИИ";
            case SERVICE: return "СЕРВИСЫ";
            case SPAM: return "СПАМ";
            default: return "ОБЩИЕ";
        }
    }

    // ---------------- настройки ----------------

    /** Раскладывать по папкам (по умолчанию да). Выключено — все чаты в одном списке. */
    public static boolean on(Context c) {
        return Zx.prefs(c).getBoolean("folders", true);
    }

    /** Сколько дней хранить обычные SMS; 0 — очистка выключена (по умолчанию). */
    public static int keepDays(Context c) {
        return Zx.prefs(c).getInt("keepDays", 0);
    }

    /** Чистить ли и ОБЩИЕ (личные переписки). По умолчанию нет — только БАНКИ, ГОС, АКЦИИ, СЕРВИСЫ. */
    public static boolean keepMainToo(Context c) {
        return Zx.prefs(c).getBoolean("keepMain", false);
    }

    /** Сколько дней хранить СПАМ: 90 по умолчанию; 0 — удалять сразу; -1 — хранить всегда. */
    public static int spamDays(Context c) {
        return Zx.prefs(c).getInt("spamDays", 90);
    }

    public static final int[] KEEP_DAYS = {0, 30, 90, 180, 365};
    public static final String[] KEEP_NAMES = {"ВЫКЛЮЧЕНО (ХРАНИТЬ ВСЁ)", "1 МЕСЯЦ", "3 МЕСЯЦА", "6 МЕСЯЦЕВ", "1 ГОД"};
    public static final int[] SPAM_DAYS = {0, 7, 30, 90, 180, -1};
    public static final String[] SPAM_NAMES = {"УДАЛЯТЬ СРАЗУ", "1 НЕДЕЛЯ", "1 МЕСЯЦ", "3 МЕСЯЦА", "6 МЕСЯЦЕВ", "ХРАНИТЬ ВСЕГДА"};

    public static String daysName(int[] days, String[] names, int d) {
        for (int i = 0; i < days.length; i++) if (days[i] == d) return names[i];
        return d + " ДН.";
    }

    // ---------------- раскладка ----------------

    /** Папка чата: ручная, иначе автоматическая, иначе ОБЩИЕ. СПАМ — только вручную. */
    public static String of(Db.Chat ch) {
        if (ch.folder != null) return ch.folder;
        if (ch.auto != null) return ch.auto;
        return MAIN;
    }

    public static boolean isSpam(Context c, String k) {
        Db.Chat ch = Db.get(c).chat(k);
        return ch != null && SPAM.equals(ch.folder);
    }

    /** Пришла обычная SMS: разложить чат, если папка не задана вручную. */
    static void autoFile(Context c, String k, String sender, String text) {
        Db db = Db.get(c);
        Db.Chat ch = db.chat(k);
        if (ch == null || ch.folder != null) return;
        String f = db.known(k) ? MAIN : classify(sender, text);
        if (!f.equals(ch.auto)) db.setAuto(k, MAIN.equals(f) ? null : f);
    }

    /** Абонент стал знакомым (написали ему, добавили в книгу, нашли в телефонной книге) — в ОБЩИЕ. */
    static void known(Context c, String k) {
        Db db = Db.get(c);
        Db.Chat ch = db.chat(k);
        if (ch != null && ch.auto != null) db.setAuto(k, null);
    }

    private static final String[] BANK_FROM = {"900", "sber", "сбер", "tinkoff", "tbank", "t-bank", "т-банк", "vtb", "втб",
            "alfa", "альфа", "gazprombank", "gpb", "газпромбанк", "raiffeisen", "райф", "rshb", "россельхоз", "sovcom", "совком",
            "pochtabank", "почта банк", "otkritie", "открытие", "mkb", "мкб", "rnkb", "рнкб", "genbank", "генбанк", "chbrr", "чбрр",
            "ozonbank", "ozon bank", "yoomoney", "юmoney", "qiwi", "psb", "псб", "uralsib", "уралсиб", "domrf", "дом.рф",
            "bank", "банк", "mirpay", "sbp", "сбп", "ubrr", "убрир", "akbars", "ак барс", "otp", "rosbank", "росбанк"};
    private static final String[] GOV_FROM = {"gosuslugi", "госуслуги", "mchs", "мчс", "emercom", "fns", "фнс", "nalog", "налог",
            "sfr", "сфр", "pfr", "пфр", "mvd", "мвд", "gibdd", "гибдд", "fssp", "фссп", "rosreestr", "росреестр", "izbirkom",
            "избирком", "cik", "цик", "sevastopol", "севастопол", "pravitelstvo", "правительств", "gov", "112", "mos.ru", "mosru",
            "rkn", "ркн", "minzdrav", "минздрав", "oms", "омс", "voenkomat", "военкомат"};
    /** Операторы связи: баланс и пополнение — это СЕРВИСЫ, а не банк. */
    private static final String[] OPER_FROM = {"volna", "волна", "win mobile", "winmobile", "k-telecom", "ktelecom", "к-телеком",
            "mts", "мтс", "megafon", "мегафон", "beeline", "билайн", "tele2", "теле2", "t2", "yota", "йота", "rostelecom", "ростелеком",
            "motiv", "мотив", "sber mobile", "сбермобайл", "tinkoff mobile", "t-mobile"};
    private static final Pattern GOV_TEXT = Pattern.compile(
            "госуслуг|мчс|эвакуац|воздушн\\S* тревог|ракетн\\S* опасн|опасност\\S* бпла|бпла|беспилотн|штормов|экстренн|оповещени|"
                    + "сирен|укрыти|налогов\\S* уведомл|судебн\\S* пристав|избирательн|военкомат|повестк");
    private static final Pattern BANK_TEXT = Pattern.compile(
            "(списани|зачислени|покупка|перевод|оплата|баланс|остаток|снятие|пополнени|поступлени|платёж|платеж)"
                    + "[^\\n]{0,80}(₽|руб|р\\.|rub|\\d)|(карт\\S*|счёт|счет|mir|visa|мир)\\s*[*•·]\\s*\\d{4}|\\*\\d{4}\\b");
    private static final Pattern PROMO_TEXT = Pattern.compile(
            "скидк|акци[яию]|распродаж|промокод|кешб[эе]к|кэшб[эе]к|выгодн|бонус|подар(ок|им|ки)|дарим|только сегодня|"
                    + "спецпредложени|отказ от рассылки|отписаться|отписк|розыгрыш|приглашаем|sale|\\d+\\s?%|черная пятница|чёрная пятница");

    /** Автоматическая папка по отправителю и тексту. Личные номера (полный телефон) — всегда ОБЩИЕ. */
    public static String classify(String sender, String text) {
        String s = sender == null ? "" : sender.toLowerCase(Locale.ROOT).trim();
        String t = text == null ? "" : text.toLowerCase(Locale.ROOT);
        boolean letters = false;
        int digits = 0;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (Character.isLetter(ch)) letters = true;
            else if (Character.isDigit(ch)) digits++;
        }
        boolean shortCode = !letters && digits > 0 && digits <= 6;
        if (!letters && !shortCode) return MAIN; // обычный номер телефона: человек, а не рассылка
        if (has(s, GOV_FROM)) return GOV;
        if (has(s, OPER_FROM)) return SERVICE;
        if (has(s, BANK_FROM)) return BANK;
        if (GOV_TEXT.matcher(t).find()) return GOV;
        if (BANK_TEXT.matcher(t).find()) return BANK;
        if (PROMO_TEXT.matcher(t).find()) return PROMO;
        return SERVICE; // коды, доставка, операторы связи, такси и прочие рассылки
    }

    private static boolean has(String s, String[] keys) {
        for (String k : keys) {
            if (k.length() <= 3) { // короткие (900, мчс, втб) — только целым словом
                if (s.equals(k) || s.matches(".*(^|[^\\p{L}\\d])" + Pattern.quote(k) + "($|[^\\p{L}\\d]).*")) return true;
            } else if (s.contains(k)) return true;
        }
        return false;
    }

    /** Один раз после обновления до 3.13: разложить уже существующие чаты по последнему сообщению. */
    static void sortExistingOnce(Context c) {
        SharedPreferences p = Zx.prefs(c);
        if (p.getBoolean("foldersInit", false)) return;
        p.edit().putBoolean("foldersInit", true).apply();
        Db db = Db.get(c);
        for (Db.Chat ch : db.chats()) {
            if (ch.folder != null || db.known(ch.k)) continue;
            String text = ch.lastText == null ? "" : ch.lastText.startsWith("SMS: ") ? ch.lastText.substring(5) : ch.lastText;
            String f = classify(ch.phone, text);
            if (!MAIN.equals(f)) db.setAuto(ch.k, f);
        }
    }

    // ---------------- очистка ----------------

    /** Не чаще раза в 12 часов (или сразу, если force): старые SMS по настройке и просроченный СПАМ. */
    public static void cleanup(Context c, boolean force) {
        SharedPreferences p = Zx.prefs(c);
        long now = System.currentTimeMillis();
        if (!force && now - p.getLong("cleanAt", 0) < 12 * 3600_000L) return;
        p.edit().putLong("cleanAt", now).apply();
        Db db = Db.get(c);
        int keep = keepDays(c);
        if (keep > 0) {
            String[] boxes = keepMainToo(c) ? new String[]{MAIN, BANK, GOV, PROMO, SERVICE} : new String[]{BANK, GOV, PROMO, SERVICE};
            db.deleteOlder(now - keep * 86400_000L, boxes);
        }
        int spam = spamDays(c);
        if (spam >= 0) db.deleteOlder(now - spam * 86400_000L, new String[]{SPAM});
    }
}
