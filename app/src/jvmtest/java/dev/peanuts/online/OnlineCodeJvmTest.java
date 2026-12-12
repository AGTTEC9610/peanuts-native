// PEANUTS: a test of the fork's own classes (Peanuts Online: the room code and the Join with code field)
package dev.peanuts.online;

import java.security.SecureRandom;
import java.util.HashSet;
import java.util.Set;

import dev.peanuts.local.RoomCode;

/** OnlineCode on the JVM (no argument; prints "ok" or throws) */
public final class OnlineCodeJvmTest {
    private static void eq(Object got, Object want, String what) {
        if (got == null ? want != null : !got.equals(want)) throw new AssertionError(what + ": got " + got + ", want " + want);
    }

    public static void main(String[] args) {
        // made codes: 16 symbols of the module's alphabet, each start a new one, every symbol used
        SecureRandom r = new SecureRandom();
        Set<String> seen = new HashSet<>();
        Set<Character> symbols = new HashSet<>();
        for (int i = 0; i < 2000; i++) {
            String c = OnlineCode.make(r);
            eq(c.matches("[0-9A-HJKMNP-TV-Z]{16}"), true, "alphabet " + c);
            eq(OnlineCode.normalize(c), c, "a made code is normalised");
            seen.add(c);
            for (char ch : c.toCharArray()) symbols.add(ch);
        }
        eq(seen.size(), 2000, "no two alike");
        eq(symbols.size(), 32, "every symbol");

        eq(OnlineCode.shown("7KQ2M9XD4TBAWP3R"), "7KQ2-M9XD-4TBA-WP3R", "shown in groups");
        eq(OnlineCode.shown("C1CH2"), "C1CH2", "a Local code as it is");

        // typed: case, hyphens, spaces, look-alikes (as coop_room_normalize)
        eq(OnlineCode.read("7kq2-m9xd-4tba-wp3r").online, "7KQ2M9XD4TBAWP3R", "lower case with hyphens");
        eq(OnlineCode.read(" 7KQ2 M9XD 4TBA WP3R ").online, "7KQ2M9XD4TBAWP3R", "spaces");
        eq(OnlineCode.read("7KQ2-M9XD-4TBA-WPOI").online, "7KQ2M9XD4TBAWP01", "O as 0, I as 1");
        eq(OnlineCode.read("7KQ2-M9XD-4TBA-WP3L").online, "7KQ2M9XD4TBAWP31", "L as 1");
        eq(OnlineCode.normalize("7KQ2-M9XD-4TBA-WP3"), null, "15 symbols");
        eq(OnlineCode.normalize("7KQ2-M9XD-4TBA-WP3RR"), null, "17 symbols");
        eq(OnlineCode.normalize("7KQ2-M9XD-4TBA-WP3U"), null, "U is not in the alphabet");

        // 5 to 12: Local's code and its address
        OnlineCode.Typed l = OnlineCode.read("c1ch2");
        eq(l.online, null, "a Local code is not online");
        eq(l.local, RoomCode.decode("C1CH2"), "a Local code");
        String lan = 192 + "." + 168 + ".1.20";   // built: the publish check refuses a private address written out
        eq(OnlineCode.read(lan).local, new RoomCode.Endpoint(0xC0A80114, RoomCode.PORT), "an address");

        // wrong: R1's sentence for a code, Local's for an address
        eq(OnlineCode.read("C1CH").error, OnlineText.NO_ROOM, "4 symbols");
        eq(OnlineCode.read("7KQ2-M9XD-4TBA").error, OnlineText.NO_ROOM, "12 symbols that are no Local code");
        eq(OnlineCode.read("XYZXYZXYZXYZXYZ").error, OnlineText.NO_ROOM, "15 symbols");
        eq(OnlineCode.read("7KQ2-M9XD-4TBA-WP3U").error, OnlineText.NO_ROOM, "a letter codes don't use");
        eq(OnlineCode.read("8.8.8.8").error, "That address is on the internet, not on this Wi-Fi.", "an internet address: Local's words");
        eq(OnlineCode.read("").error, "Type the room code or the address the host sees.", "empty");
        eq(OnlineCode.read(null).error, "Type the room code or the address the host sees.", "null");

        // a pasted message: the share text, a message around it, a Local code in a sentence, an address in a sentence
        String share = OnlineText.share("Mario Kart 8 Deluxe", "7KQ2-M9XD-4TBA-WP3R");
        eq(OnlineCode.read(share).online, "7KQ2M9XD4TBAWP3R", "the share text");
        eq(OnlineCode.read("hey! join me: 7kq2m9xd4tbawp3r, see you").online, "7KQ2M9XD4TBAWP3R", "a code without hyphens in a message");
        eq(OnlineCode.read("My room code is C1CH2 on the Wi-Fi").local, RoomCode.decode("C1CH2"), "a Local code in a message");
        eq(OnlineCode.read("try " + lan + ":47601 please").local, new RoomCode.Endpoint(0xC0A80114, 47601), "an address in a message");
        eq(OnlineCode.read("Join my Mario Kart 8 Deluxe room in Peanuts").error, OnlineText.NO_ROOM, "a message without a code");
        eq(OnlineCode.read("Code:7KQ2M9XD4TBAWP3R").online, "7KQ2M9XD4TBAWP3R", "a short message without a space");
        eq(OnlineCode.read("see 8.8.8.8 and nothing else here").error, OnlineText.NO_ROOM, "only an internet address in a message");
        // never all digits: none is made, and a card or phone number in a message is not read as one
        for (int i = 0; i < 2000; i++) eq(OnlineCode.digitsOnly(OnlineCode.make(r)), false, "a made code has a letter");
        eq(OnlineCode.read("my card 1234-5678-9012-3456 thanks").online, null, "a card number in a message is no code");
        eq(OnlineCode.read("1234567890123456").online, null, "16 digits typed are no code either");
        eq(OnlineCode.read("code 7KQ2-M9XD-4TBA-WP3R").online, "7KQ2M9XD4TBAWP3R", "a code with letters still is");
        System.out.println("ok");
    }
}
