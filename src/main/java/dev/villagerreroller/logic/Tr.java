package dev.villagerreroller.logic;

/**
 * Translated text from the mod's language files (assets/villagerreroller/lang). Plain Java: the client plugs in
 * Minecraft's own lookup at start-up ({@link #use}); until then (or without the game) keys come back unchanged.
 */
public final class Tr {

    /** Looks a key up in the current language and fills in %s / %1$s with the arguments. */
    public interface Source {
        String get(String key, Object... args);
    }

    private static volatile Source source;

    private Tr() {
    }

    public static void use(Source s) {
        source = s;
    }

    public static String t(String key, Object... args) {
        Source s = source;
        if (s == null) {
            return key;
        }
        try {
            return s.get(key, args);
        } catch (RuntimeException e) {
            return key;
        }
    }

    /**
     * A count with the right word form: {@code key.one}, {@code key.few} or {@code key.many}, each getting the count
     * as %s. The language file says which rule to use (villagerreroller.plural: "en" or "ru").
     */
    public static String n(String key, long count) {
        return t(key + "." + pluralForm(t("villagerreroller.plural"), count), count);
    }

    static String pluralForm(String rule, long count) {
        long n = Math.abs(count);
        if ("ru".equals(rule)) {
            if (n % 10 == 1 && n % 100 != 11) {
                return "one";
            }
            if (n % 10 >= 2 && n % 10 <= 4 && (n % 100 < 12 || n % 100 > 14)) {
                return "few";
            }
            return "many";
        }
        return n == 1 ? "one" : "many";
    }
}
