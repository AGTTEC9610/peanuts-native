// a test of the fork's own classes (Peanuts Online: the game page's tile, Check connection's ping)
package dev.peanuts.online;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

/** OnlineTile and Ping on the JVM (no argument; prints "ok" or throws): the tile's state per case, the area's sentence, the ping's answers and rounds */
public final class OnlinePagesJvmTest {
    private static void eq(Object got, Object want, String what) {
        if (got == null ? want != null : !got.equals(want)) throw new AssertionError(what + ": got " + got + ", want " + want);
    }

    public static void main(String[] args) throws Exception {
        // the tile per case (SPEC 3.4's table): the game's local play first, then consent, then the switch, then tested
        eq(OnlineTile.state(true, "tested", true, true), OnlineTile.State.ON, "tested and on");
        eq(OnlineTile.state(true, "tested Wireless Play|Battle|name", true, true), OnlineTile.State.ON, "tested with the game's words");
        eq(OnlineTile.state(true, "", true, true), OnlineTile.State.UNTESTED, "no local_play row: not tested yet");
        eq(OnlineTile.state(true, null, true, true), OnlineTile.State.UNTESTED, "no profile");
        eq(OnlineTile.state(true, "testedx", true, true), OnlineTile.State.UNTESTED, "only the word tested counts");
        eq(OnlineTile.state(true, "tested", true, false), OnlineTile.State.OFF, "switched off");
        eq(OnlineTile.state(true, "tested", false, false), OnlineTile.State.NO_CONSENT, "no consent comes before the switch");
        eq(OnlineTile.state(false, "", false, true), OnlineTile.State.NO_LOCAL, "no local play");
        eq(OnlineTile.state(false, "0", true, true), OnlineTile.State.BROKEN, "local_play 0");
        eq(OnlineTile.state(false, " 0 ", false, true), OnlineTile.State.BROKEN, "local_play 0 before consent");
        eq(OnlineTile.State.ON.line, "Play together over the internet", "line on");
        eq(OnlineTile.State.UNTESTED.line, "Not tested yet, may work", "line untested");
        eq(OnlineTile.State.OFF.line, "Off for this game", "line off");
        eq(OnlineTile.State.NO_CONSENT.line, "Turn on to play online", "line no consent");
        eq(OnlineTile.State.NO_LOCAL.line, "This game has no local play", "line no local play");
        eq(OnlineTile.State.BROKEN.line, "Not available for this game", "line broken");
        for (OnlineTile.State s : OnlineTile.State.values()) {
            eq(s.greyed(), s == OnlineTile.State.NO_LOCAL, s + " greyed");
            eq(s.asksFirst(), s == OnlineTile.State.NO_CONSENT, s + " asks first");
        }
        eq(OnlineTile.sentence(OnlineTile.State.UNTESTED, false), "The game's local play over the internet: friends join your room from anywhere, the same way "
                + "devices on one Wi-Fi do. Nobody has checked this game online yet, it may work.", "A2's sentence");
        eq(OnlineTile.sentence(OnlineTile.State.ON, true), OnlineText.AREA_INTRO, "a tested game: the intro alone");
        eq(OnlineTile.sentence(OnlineTile.State.BROKEN, false), OnlineText.AREA_BROKEN, "a broken game says why");
        eq(OnlineText.blockedCount(0), "No one", "none blocked");
        eq(OnlineText.blockedCount(1), "1 player", "one");
        eq(OnlineText.blockedCount(200), "200 players", "many");
        eq(OnlineText.blockedSentence("Kai"), "Kai, blocked. Unblock", "a blocked row read as one sentence");
        eq(OnlineText.checked(false, -1, false), "Today: no internet", "no internet");
        eq(OnlineText.checked(true, -1, false), "Today: internet ok, room server not reachable", "server down");

        // the room server's host as a test build names it
        eq(Ping.host(" 203.0.113.20 \n"), "203.0.113.20", "an address (TEST-NET-3)");
        eq(Ping.host("Lobby.Example.org"), "lobby.example.org", "a name");
        eq(Ping.host("host:47620"), null, "no port");
        eq(Ping.host("http://x"), null, "no URL");
        eq(Ping.host("a b"), null, "no space");
        eq(Ping.host("-x.org"), null, "no leading hyphen");
        eq(Ping.host(""), null, "empty");
        eq(Ping.host(null), null, "none");

        // one answer: a 2xx, then whether the connection takes the next round
        eq(answer("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok"), 0, "a length: again");
        eq(answer("HTTP/1.1 204 No Content\r\n\r\n"), 0, "204: no body, again");
        eq(answer("HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Length: 2\r\n\r\nok"), -1, "close");
        eq(answer("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n2\r\nok\r\n0\r\n\r\n"), -1, "chunked: one round");
        eq(answer("HTTP/1.1 200 OK\r\n\r\n"), -1, "no length: one round");
        eq(answer("HTTP/1.0 200 OK\r\nContent-Length: 0\r\n\r\n"), -1, "HTTP/1.0 closes");
        for (String bad : new String[] {"HTTP/1.1 503 Busy\r\nContent-Length: 0\r\n\r\n", "SSH-2.0-x\r\n\r\n", "HTTP/1.1 200 OK\r\nContent-Length: 9\r\n\r\nok",
                "HTTP/1.1 200 OK\r\nContent-Length: x\r\n\r\n", "HTTP/1.1 200", "HTTP/1.1 200 OK\r\nX: " + "y".repeat(Ping.MAX_HEAD) + "\r\n\r\n"})
            try { answer(bad); throw new AssertionError("refused: " + bad.substring(0, Math.min(20, bad.length()))); } catch (IOException expected) { }

        // against a server of its own: three rounds on one connection, the best of them; a 404, a closed port and a placeholder name give -1
        AtomicInteger rounds = new AtomicInteger();
        try (ServerSocket ss = new ServerSocket(0, 4, InetAddress.getLoopbackAddress())) {
            Thread t = new Thread(() -> serve(ss, rounds, "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 11\r\n\r\n{\"ok\":true}"));
            t.setDaemon(true);
            t.start();
            int ms = Ping.ms("http://127.0.0.1:" + ss.getLocalPort());
            if (ms < 1 || ms > 2000) throw new AssertionError("a loopback round trip: " + ms);
            t.join(5000);
            eq(rounds.get(), Ping.ROUNDS, "three rounds on one connection");
        }
        try (ServerSocket ss = new ServerSocket(0, 4, InetAddress.getLoopbackAddress())) {
            Thread t = new Thread(() -> serve(ss, new AtomicInteger(), "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n"));
            t.setDaemon(true);
            t.start();
            eq(Ping.ms("http://127.0.0.1:" + ss.getLocalPort()), -1, "a 404 is no answer");
        }
        // a server that answers once and then closes without saying so: the answered round counts
        AtomicInteger once = new AtomicInteger();
        try (ServerSocket ss = new ServerSocket(0, 4, InetAddress.getLoopbackAddress())) {
            Thread t = new Thread(() -> serveOnce(ss, once));
            t.setDaemon(true);
            t.start();
            int ms = Ping.ms("http://127.0.0.1:" + ss.getLocalPort());
            if (ms < 1) throw new AssertionError("one answered round is a time: " + ms);
            t.join(5000);
            eq(once.get(), 1, "one round answered");
        }
        int closed;
        try (ServerSocket ss = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) { closed = ss.getLocalPort(); }
        eq(Ping.ms("http://127.0.0.1:" + closed), -1, "nothing listens");
        eq(Ping.ms("https://rooms.peanuts.invalid"), -1, "the placeholder never resolves");
        eq(Ping.ms("ftp://127.0.0.1"), -1, "only http and https");
        eq(Ping.ms("not a url"), -1, "not a URL");
        // a room's ms: this device's RTT to the relay, timed TCP connects (no byte sent), never a lookup
        try (ServerSocket ss = new ServerSocket(0, 8, InetAddress.getLoopbackAddress())) {
            int ms = Ping.relayMs("127.0.0.1:" + ss.getLocalPort());
            if (ms < 1 || ms > 1500) throw new AssertionError("a relay that takes the connect has a time: " + ms);
        }
        eq(Ping.relayMs("127.0.0.1:" + closed), -1, "no relay listens");
        eq(Ping.relayMs("rooms.peanuts.invalid:47610"), -1, "a name is never looked up here");
        eq(Ping.relayMs("127.0.0.1:0"), -1, "port 0");
        eq(Ping.relayMs(null), -1, "no relay this start");
        System.out.println("ok");
    }

    private static int answer(String s) throws IOException { return Ping.answer(new ByteArrayInputStream(s.getBytes(StandardCharsets.ISO_8859_1))); }

    /** One connection: answers the first GET /v1/ping with a keep-alive 200, then closes */
    private static void serveOnce(ServerSocket ss, AtomicInteger rounds) {
        try (Socket s = ss.accept()) {
            s.setSoTimeout(5000);
            InputStream in = s.getInputStream();
            StringBuilder b = new StringBuilder();
            int c;
            while ((c = in.read()) >= 0) {
                b.append((char) c);
                if (b.toString().endsWith("\r\n\r\n")) break;
            }
            rounds.incrementAndGet();
            s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok".getBytes(StandardCharsets.US_ASCII));
            s.getOutputStream().flush();
        } catch (IOException ignored) { /* closed */ }
    }

    /** One connection: answers every GET /v1/ping with reply, counting them, until the client closes */
    private static void serve(ServerSocket ss, AtomicInteger rounds, String reply) {
        try (Socket s = ss.accept()) {
            s.setSoTimeout(5000);
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            StringBuilder b = new StringBuilder();
            int c;
            while ((c = in.read()) >= 0) {
                b.append((char) c);
                if (b.toString().endsWith("\r\n\r\n")) {
                    if (!b.toString().startsWith("GET /v1/ping HTTP/1.1\r\nHost: 127.0.0.1:")) throw new AssertionError("the request: " + b);
                    b.setLength(0);
                    rounds.incrementAndGet();
                    out.write(reply.getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                }
            }
        } catch (IOException ignored) { /* the client closed */ }
    }
}
