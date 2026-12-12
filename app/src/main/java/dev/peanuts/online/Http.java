package dev.peanuts.online;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * One HTTP/1.1 request to Peanuts' lobby on a socket of its own (Lobby): https as the room server speaks it, with the server's name checked as
 * HttpsURLConnection checks it, and plain http only for a test build's own server (OnlinePrefs.lobby), which the app's network security rules would refuse
 * to HttpURLConnection (Ping does the same). Connection: close, so the answer is everything up to the end; at most MAX_BYTES, within DEADLINE_MS in all.
 * The answer's parsing is plain Java: HttpJvmTest.
 */
public final class Http {
    private Http() {}

    static final int TIMEOUT_MS = 5000, DEADLINE_MS = 10000, MAX_BYTES = 512 * 1024;

    /** The answer's body for a 2xx status; IOException for any other status ("lobby: 404"), a broken answer, a timeout or no connection */
    public static String call(String url, String method, String body, String bearer) throws IOException {
        URI u;
        try { u = new URI(url); } catch (URISyntaxException e) { throw new IOException("lobby: not an address"); }
        boolean tls = "https".equals(u.getScheme());
        if (!tls && !"http".equals(u.getScheme()) || u.getHost() == null) throw new IOException("lobby: not an address");
        String host = u.getHost(), path = u.getRawPath() == null || u.getRawPath().isEmpty() ? "/" : u.getRawPath();
        if (u.getRawQuery() != null) path += "?" + u.getRawQuery();
        if (host.toLowerCase(java.util.Locale.ROOT).endsWith(".invalid")) throw new IOException("lobby: no room server yet");   // never looked up (Ping.placeholder)
        int port = u.getPort() > 0 ? u.getPort() : tls ? 443 : 80;
        long end = System.nanoTime() + DEADLINE_MS * 1_000_000L;
        try (Socket raw = new Socket()) {
            raw.connect(new InetSocketAddress(host, port), TIMEOUT_MS);
            raw.setSoTimeout(TIMEOUT_MS);
            Socket s = raw;
            if (tls) {
                SSLSocket ssl = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(raw, host, port, true);
                SSLParameters p = ssl.getSSLParameters();
                p.setEndpointIdentificationAlgorithm("HTTPS");   // the certificate must name this host
                ssl.setSSLParameters(p);
                ssl.startHandshake();
                s = ssl;
            }
            OutputStream o = s.getOutputStream();
            o.write(request(method, host, port, tls, path, body, bearer));
            o.flush();
            InputStream in = s.getInputStream();
            ByteArrayOutputStream got = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            for (int n; (n = in.read(b)) > 0; ) {
                got.write(b, 0, n);
                if (got.size() > MAX_BYTES) throw new IOException("lobby: answer too long");
                if (System.nanoTime() > end) throw new IOException("lobby: too slow");
            }
            return answer(got.toByteArray());
        }
    }

    /** The request's bytes: the method, the path, Host, JSON both ways, the room's secret as a bearer token, Connection: close */
    static byte[] request(String method, String host, int port, boolean tls, String path, String body, String bearer) {
        byte[] b = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
        StringBuilder h = new StringBuilder().append(method).append(' ').append(path).append(" HTTP/1.1\r\n")
                .append("Host: ").append(host).append(port == (tls ? 443 : 80) ? "" : ":" + port).append("\r\n")
                .append("Accept: application/json\r\nConnection: close\r\nUser-Agent: Peanuts\r\n");
        if (bearer != null) h.append("Authorization: Bearer ").append(bearer).append("\r\n");
        if (body != null) h.append("Content-Type: application/json\r\nContent-Length: ").append(b.length).append("\r\n");
        h.append("\r\n");
        byte[] head = h.toString().getBytes(StandardCharsets.UTF_8), out = new byte[head.length + b.length];
        System.arraycopy(head, 0, out, 0, head.length);
        System.arraycopy(b, 0, out, head.length, b.length);
        return out;
    }

    /** A whole answer (status line, headers, body; chunked or not) to its body for a 2xx status; IOException otherwise */
    static String answer(byte[] raw) throws IOException {
        String all = new String(raw, StandardCharsets.ISO_8859_1);   // byte for byte; the body is decoded as UTF-8 below
        int split = all.indexOf("\r\n\r\n");
        if (split < 0 || !all.startsWith("HTTP/1.")) throw new IOException("lobby: no answer");
        String[] head = all.substring(0, split).split("\r\n");
        String[] status = head[0].split(" ", 3);
        int code;
        try { code = status.length > 1 ? Integer.parseInt(status[1]) : -1; } catch (NumberFormatException e) { code = -1; }
        if (code < 200 || code > 299) throw new IOException("lobby: " + code);
        boolean chunked = false;
        int length = -1;
        for (int i = 1; i < head.length; i++) {
            int colon = head[i].indexOf(':');
            if (colon <= 0) continue;
            String k = head[i].substring(0, colon).trim().toLowerCase(Locale.ROOT), v = head[i].substring(colon + 1).trim().toLowerCase(Locale.ROOT);
            if (k.equals("transfer-encoding")) chunked = v.contains("chunked");
            else if (k.equals("content-length")) { try { length = Integer.parseInt(v); } catch (NumberFormatException e) { throw new IOException("lobby: bad length"); } }
        }
        int at = split + 4;
        if (!chunked) {
            int n = raw.length - at;
            if (length >= 0) { if (length > n) throw new IOException("lobby: answer cut short"); n = length; }
            return new String(raw, at, n, StandardCharsets.UTF_8);
        }
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        while (true) {
            int eol = all.indexOf("\r\n", at);
            if (eol < 0) throw new IOException("lobby: answer cut short");
            String size = all.substring(at, eol);
            int semi = size.indexOf(';');
            int n;
            try { n = Integer.parseInt((semi < 0 ? size : size.substring(0, semi)).trim(), 16); } catch (NumberFormatException e) { throw new IOException("lobby: bad chunk"); }
            if (n < 0 || n > MAX_BYTES) throw new IOException("lobby: bad chunk");
            at = eol + 2;
            if (n == 0) return new String(body.toByteArray(), StandardCharsets.UTF_8);
            if (at + n + 2 > raw.length) throw new IOException("lobby: answer cut short");
            body.write(raw, at, n);
            at += n + 2;
        }
    }
}
