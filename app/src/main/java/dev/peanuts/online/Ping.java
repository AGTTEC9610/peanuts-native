package dev.peanuts.online;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;

import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * The room server's own RTT for Check connection (SPEC 3.4): the lobby's GET /v1/ping, timed on an open connection, so DNS, TCP and TLS are not in it; and
 * this device's RTT to the relay for a room's ms (relayMs). A
 * plain socket rather than HttpURLConnection, so the time is one round trip and nothing else; https checks the server's name as HttpsURLConnection does. Plain
 * Java (blocking, call it off the main thread): OnlinePagesJvmTest runs it against a server of its own.
 */
public final class Ping {
    private Ping() {}

    static final int TIMEOUT_MS = 3000, ROUNDS = 3, MAX_HEAD = 4096, MAX_BODY = 4096;

    /** The smallest of up to ROUNDS round trips to base's /v1/ping, in ms (at least 1); -1 when the server did not answer with a 2xx */
    public static int ms(String base) {
        try {
            URI u = URI.create(base);
            boolean tls = "https".equals(u.getScheme());
            if (!tls && !"http".equals(u.getScheme()) || u.getHost() == null) return -1;
            String host = u.getHost();
            if (placeholder(host)) return -1;   // the room server has no home yet: no lookup
            int port = u.getPort() > 0 ? u.getPort() : tls ? 443 : 80;
            try (Socket raw = new Socket()) {
                raw.connect(new InetSocketAddress(host, port), TIMEOUT_MS);
                raw.setSoTimeout(TIMEOUT_MS);
                raw.setTcpNoDelay(true);
                Socket s = raw;
                if (tls) {
                    SSLSocket ssl = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(raw, host, port, true);
                    SSLParameters p = ssl.getSSLParameters();
                    p.setEndpointIdentificationAlgorithm("HTTPS");   // the certificate must name the host
                    ssl.setSSLParameters(p);
                    ssl.startHandshake();
                    s = ssl;
                }
                byte[] req = ("GET /v1/ping HTTP/1.1\r\nHost: " + (u.getPort() > 0 ? host + ":" + port : host) + "\r\nUser-Agent: Peanuts\r\nAccept: */*\r\n\r\n")
                        .getBytes(StandardCharsets.US_ASCII);
                OutputStream out = s.getOutputStream();
                InputStream in = new java.io.BufferedInputStream(s.getInputStream());
                long best = Long.MAX_VALUE;
                for (int i = 0; i < ROUNDS; i++) {
                    long t0 = System.nanoTime();
                    int again;
                    try {
                        out.write(req);
                        out.flush();
                        again = answer(in);
                    } catch (IOException e) {
                        if (i == 0) throw e;
                        break;   // a later round failed (the server closed an idle connection): the rounds that answered count
                    }
                    best = Math.min(best, System.nanoTime() - t0);
                    if (again < 0) break;   // the server closes, or the length is unknown: one round is all
                }
                return (int) Math.max(1, Math.min(best / 1_000_000L, 60_000));
            }
        } catch (IOException | IllegalArgumentException | SecurityException e) {
            return -1;
        }
    }

    static final int RELAY_TIMEOUT_MS = 1500;

    /**
     * This device's round trip to the relay ("a.b.c.d:port", as LocalStart resolved it), in ms (at least 1): the smallest of up to ROUNDS TCP connects,
     * each closed at once without a byte (the relay drops a link that never says hello). A connect is one round trip, so this is the same kind of number
     * as the host's (its PING to the relay), which the lobby lists as host_ms: their sum is a room's ms. -1 when the relay does not answer, or for
     * anything that is not an IPv4 address and a port (no name is looked up here)
     */
    public static int relayMs(String ipPort) {
        if (ipPort == null || !ipPort.matches("(\\d{1,3}\\.){3}\\d{1,3}:\\d{1,5}")) return -1;
        int colon = ipPort.lastIndexOf(':'), port = Integer.parseInt(ipPort.substring(colon + 1));
        if (port < 1 || port > 65535) return -1;
        long best = Long.MAX_VALUE;
        try {
            InetSocketAddress at = new InetSocketAddress(java.net.InetAddress.getByName(ipPort.substring(0, colon)), port);   // a literal: no lookup
            for (int i = 0; i < ROUNDS; i++) {
                try (Socket s = new Socket()) {
                    long t0 = System.nanoTime();
                    s.connect(at, RELAY_TIMEOUT_MS);
                    best = Math.min(best, System.nanoTime() - t0);
                    s.setSoLinger(true, 0);   // no FIN wait on either side: the relay sees a link that is gone at once
                } catch (IOException e) {
                    if (i == 0) return -1;
                }
            }
        } catch (IOException | IllegalArgumentException | SecurityException e) {
            return -1;
        }
        return best == Long.MAX_VALUE ? -1 : (int) Math.max(1, Math.min(best / 1_000_000L, 60_000));
    }

    /** Reads one answer: IOException unless it is a 2xx; then 0 when the connection may be used again, -1 when it may not */
    static int answer(InputStream in) throws IOException {
        String head = head(in);
        String[] lines = head.split("\r\n");
        String[] status = lines[0].split(" ", 3);
        if (status.length < 2 || !status[0].startsWith("HTTP/1.") || status[1].length() != 3 || status[1].charAt(0) != '2') throw new IOException("not a 2xx");
        long length = -1;
        boolean close = status[0].equals("HTTP/1.0");
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon <= 0) continue;
            String k = lines[i].substring(0, colon).trim(), v = lines[i].substring(colon + 1).trim();
            if (k.equalsIgnoreCase("Content-Length")) {
                try { length = Long.parseLong(v); } catch (NumberFormatException e) { throw new IOException("a bad length"); }
            } else if (k.equalsIgnoreCase("Transfer-Encoding")) close = true;
            else if (k.equalsIgnoreCase("Connection") && v.equalsIgnoreCase("close")) close = true;
        }
        if (status[1].equals("204")) length = 0;
        if (length < 0 || length > MAX_BODY) return -1;   // a body of no known length, or a big one: not read, so the connection is not used again
        for (long k = 0; k < length; k++) if (in.read() < 0) throw new IOException("the body ended early");
        return close ? -1 : 0;
    }

    /** The status line and the headers, up to the empty line, at most MAX_HEAD bytes */
    private static String head(InputStream in) throws IOException {
        StringBuilder s = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0) {
            s.append((char) c);
            int n = s.length();
            if (n >= 4 && s.charAt(n - 4) == '\r' && s.charAt(n - 3) == '\n' && s.charAt(n - 2) == '\r' && s.charAt(n - 1) == '\n') return s.substring(0, n - 4);
            if (n > MAX_HEAD) throw new IOException("the headers are too long");
        }
        throw new IOException("the answer ended early");
    }

    /** A room server's host as a test build may name it (OnlinePrefs.server): a name or an IPv4 address, trimmed; null when it is neither */
    /** A name that never resolves (".invalid", RFC 6761): no lookup is made for it */
    public static boolean placeholder(String host) { return host == null || host.toLowerCase(java.util.Locale.ROOT).endsWith(".invalid"); }

    public static String host(String s) {
        if (s == null) return null;
        String h = s.trim().toLowerCase(java.util.Locale.ROOT);
        if (h.isEmpty() || h.length() > 253 || !h.matches("[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*")) return null;
        return h;
    }
}
