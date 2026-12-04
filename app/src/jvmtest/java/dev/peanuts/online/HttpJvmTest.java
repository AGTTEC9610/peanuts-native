// PEANUTS: a test of the fork's own classes (Peanuts Online: the lobby's requests and answers)
package dev.peanuts.online;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Http's request and answer on the JVM, no network (no argument; prints "ok" or throws) */
public final class HttpJvmTest {
    private static void eq(Object got, Object want, String what) {
        if (got == null ? want != null : !got.equals(want)) throw new AssertionError(what + ": got " + got + ", want " + want);
    }

    private static byte[] b(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    private static String fails(String raw) {
        try {
            Http.answer(b(raw));
        } catch (IOException e) {
            return e.getMessage();
        }
        throw new AssertionError("no failure: " + raw);
    }

    public static void main(String[] args) throws IOException {
        // the request: Host with a port that is not the scheme's, JSON, the secret as a bearer token, Connection: close
        String put = new String(Http.request("PUT", "lobby.example", 47620, false, "/v1/rooms/r1", "{\"a\":\"ü\"}", "s3cr3t"), StandardCharsets.UTF_8);
        eq(put, "PUT /v1/rooms/r1 HTTP/1.1\r\nHost: lobby.example:47620\r\nAccept: application/json\r\nConnection: close\r\nUser-Agent: Peanuts\r\n"
                + "Authorization: Bearer s3cr3t\r\nContent-Type: application/json\r\nContent-Length: 10\r\n\r\n{\"a\":\"ü\"}", "PUT with a body (length in bytes)");
        String get = new String(Http.request("GET", "lobby.example", 443, true, "/v1/ping", null, null), StandardCharsets.UTF_8);
        eq(get, "GET /v1/ping HTTP/1.1\r\nHost: lobby.example\r\nAccept: application/json\r\nConnection: close\r\nUser-Agent: Peanuts\r\n\r\n", "GET on 443");

        // answers: with a length, without one (to the end), chunked, 204
        eq(Http.answer(b("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 11\r\n\r\n{\"rooms\":[]}")), "{\"rooms\":[]", "Content-Length cuts");
        eq(Http.answer(b("HTTP/1.1 201 Created\r\n\r\n{\"id\":\"r1\"}")), "{\"id\":\"r1\"}", "to the end");
        eq(Http.answer(b("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\n{\"roo\r\n8;x=y\r\nms\":[]}\n\r\n0\r\n\r\n")), "{\"rooms\":[]}\n", "chunked, with an extension");
        eq(Http.answer(b("HTTP/1.1 204 No Content\r\nDate: x\r\n\r\n")), "", "204");
        eq(Http.answer(b("HTTP/1.1 200 OK\r\nContent-Length: 6\r\n\r\n\"Lüx\"")), "\"Lüx\"", "UTF-8 body");

        // failures: a status that is not 2xx, no answer, cut short, a bad chunk
        eq(fails("HTTP/1.1 503 Service Unavailable\r\n\r\n"), "lobby: 503", "503");
        eq(fails("HTTP/1.1 429 Too Many Requests\r\nRetry-After: 30\r\n\r\n"), "lobby: 429", "429");
        eq(fails("HTTP/1.1 301 Moved\r\nLocation: http://elsewhere\r\n\r\n"), "lobby: 301", "a redirect is not followed");
        eq(fails(""), "lobby: no answer", "nothing");
        eq(fails("SSH-2.0-OpenSSH\r\n\r\n"), "lobby: no answer", "not HTTP");
        eq(fails("HTTP/1.1 abc\r\n\r\n"), "lobby: -1", "no status");
        eq(fails("HTTP/1.1 200 OK\r\nContent-Length: 50\r\n\r\nshort"), "lobby: answer cut short", "shorter than its length");
        eq(fails("HTTP/1.1 200 OK\r\nContent-Length: x\r\n\r\n"), "lobby: bad length", "a length that is no number");
        eq(fails("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\nzz\r\n"), "lobby: bad chunk", "a chunk size that is no number");
        eq(fails("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\nffffffff\r\n"), "lobby: bad chunk", "a chunk far too big");
        eq(fails("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n10\r\nshort"), "lobby: answer cut short", "a chunk cut short");
        eq(fails("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n"), "lobby: answer cut short", "no last chunk");
        System.out.println("ok");
    }
}
