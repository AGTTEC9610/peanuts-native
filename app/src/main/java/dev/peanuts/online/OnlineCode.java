package dev.peanuts.online;

import java.security.SecureRandom;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.peanuts.local.RoomCode;

/**
 * Peanuts Online's room code (SPEC 2, 4): 16 symbols of Crockford base32, made by the app for each start (DM_COOP_ROOM) as the module's coop_room_new makes
 * one, shown as 7KQ2-M9XD-4TBA-WP3R. And the Join with code field (R1): one field for both codes, 5 to 12 symbols a Local code (RoomCode), 16 an online
 * one; case, hyphens and spaces ignored, O read as 0 and I and L as 1; a pasted message is searched for a code. Plain Java: OnlineCodeJvmTest.
 */
public final class OnlineCode {
    private OnlineCode() {}

    public static final int LEN = 16;
    private static final String B32 = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";   // coop_auth.c's alphabet
    private static final Pattern SHOWN = Pattern.compile("(?<![0-9A-Za-z])[0-9A-Za-z]{4}-[0-9A-Za-z]{4}-[0-9A-Za-z]{4}-[0-9A-Za-z]{4}(?![0-9A-Za-z])");
    private static final Pattern ADDRESS = Pattern.compile("(?<![0-9.])\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}(:\\d{1,5})?(?![0-9.])");

    /** A new code: 80 bits from r (SecureRandom), one byte per symbol, 256 a multiple of 32 so no symbol is likelier (coop_room_new) */
    public static String make(SecureRandom r) {
        byte[] b = new byte[LEN];
        r.nextBytes(b);
        char[] out = new char[LEN];
        for (int i = 0; i < LEN; i++) out[i] = B32.charAt(b[i] & 31);
        String c = new String(out);
        return digitsOnly(c) ? make(r) : c;   // never all digits (odds 1 in 10^8): a card or phone number in a message is then never read as a code
    }

    /** All 16 symbols digits: no code this app makes */
    static boolean digitsOnly(String c) { return c.chars().allMatch(Character::isDigit); }

    /** As players see it: four groups of four, joined by hyphens; anything that is not a code as it is */
    public static String shown(String code) {
        if (code == null || code.length() != LEN) return code;
        return code.substring(0, 4) + "-" + code.substring(4, 8) + "-" + code.substring(8, 12) + "-" + code.substring(12);
    }

    /** The code as the module normalises it (coop_room_normalize): upper case, no spaces or hyphens, O as 0, I and L as 1; null when it is not 16 symbols */
    public static String normalize(String in) {
        if (in == null) return null;
        StringBuilder s = new StringBuilder();
        for (char c : in.toUpperCase(Locale.ROOT).toCharArray()) {
            if (c == '-' || c == ' ') continue;
            if (c == 'O') c = '0';
            else if (c == 'I' || c == 'L') c = '1';
            if (B32.indexOf(c) < 0) return null;
            s.append(c);
        }
        return s.length() == LEN ? s.toString() : null;
    }

    /** What the Join with code field holds: an online code, a Local room (RoomCode.Endpoint), or the sentence under the field */
    public static final class Typed {
        public final String online;              // 16 symbols, normalised
        public final RoomCode.Endpoint local;    // a Local code or address
        public final String error;               // neither: why
        Typed(String online, RoomCode.Endpoint local, String error) { this.online = online; this.local = local; this.error = error; }
    }

    /**
     * Reads the field. Typed as a code: 16 symbols are an online code, anything else goes to Local's rules (RoomCode.joinError). Otherwise (a pasted
     * message) the first code in it: one written as players see it (four groups of four), a 16-symbol word, a LAN address, a Local code word
     */
    public static Typed read(String input) {
        String t = input == null ? "" : input.trim();
        String online = normalize(t);
        if (online != null && !digitsOnly(online)) return new Typed(online, null, null);
        String error = RoomCode.joinError(t);
        if (error == null) return new Typed(null, RoomCode.join(t), null);
        if (t.length() <= 21 && (t.matches("[0-9A-Za-z-]*") || t.matches("[0-9.:]+"))) {   // one word: a code or an address typed wrong, not a message
            return new Typed(null, null, t.isEmpty() || t.indexOf('.') >= 0 ? error : OnlineText.NO_ROOM);   // Local's words for an address, else R1's
        }
        Matcher m = SHOWN.matcher(t);
        while (m.find()) { String c = normalize(m.group()); if (c != null && !digitsOnly(c)) return new Typed(c, null, null); }
        for (String w : t.split("[^0-9A-Za-z-]+")) { String c = normalize(w); if (c != null && !digitsOnly(c)) return new Typed(c, null, null); }
        m = ADDRESS.matcher(t);
        while (m.find()) if (RoomCode.joinError(m.group()) == null) return new Typed(null, RoomCode.join(m.group()), null);
        for (String w : t.split("[^0-9A-Za-z]+")) {
            if (w.length() < 5 || w.length() > 12 || "ABCDabcd".indexOf(w.charAt(0)) < 0) continue;   // a Local code starts with A to D (RoomCode)
            if (RoomCode.joinError(w) == null) return new Typed(null, RoomCode.join(w), null);
        }
        return new Typed(null, null, OnlineText.NO_ROOM);
    }
}
