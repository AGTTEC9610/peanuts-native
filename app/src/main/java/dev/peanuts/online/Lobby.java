package dev.peanuts.online;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Peanuts' room list (the lobby, CONTRACTS A1) over HTTP JSON: the public rooms of a game, this device's RTT to it, and a public room of this device's,
 * published and kept fresh. Blocking calls: OnlineGame runs them on its own thread, only with consent, and only while the Players tab shows or the game
 * looks for rooms (publishing while this device hosts a room everyone can join). Everything the lobby answers is untrusted: a room whose fields do not fit
 * is left out, an answer over MAX_BYTES is refused. Nothing is logged that names a room, a code or an address.
 */
public final class Lobby {
    private Lobby() {}

    static final String TAG = "peanuts-online";
    static final int TIMEOUT_MS = 5000, MAX_BYTES = 512 * 1024, MAX_ROOMS = 200;
    static final String SECRET = "X-Room-Secret";

    /** A list: the rooms, this device's RTT to the lobby (-1 not measured) */
    public static final class Found {
        public final List<OnlineRooms.Room> rooms;
        public final int ms;
        Found(List<OnlineRooms.Room> rooms, int ms) { this.rooms = rooms; this.ms = ms; }
    }

    /** GET /v1/ping, timed, then GET /v1/rooms?title=. IOException when the lobby cannot be reached or answers what is not a list */
    public static Found rooms(String base, String titleId) throws IOException {
        long t0 = System.nanoTime();
        call(base + "/v1/ping", "GET", null, null);
        int ms = (int) Math.min(60000, (System.nanoTime() - t0) / 1_000_000);
        String body = call(base + "/v1/rooms?title=" + titleId.toUpperCase(Locale.ROOT), "GET", null, null);
        try {
            return new Found(parse(new JSONObject(body), titleId), ms);
        } catch (JSONException e) {
            throw new IOException("not a room list");
        }
    }

    /** The rooms of a GET /v1/rooms answer that fit, for titleId only */
    static List<OnlineRooms.Room> parse(JSONObject o, String titleId) {
        List<OnlineRooms.Room> out = new ArrayList<>();
        JSONArray a = o.optJSONArray("rooms");
        if (a == null) return out;
        for (int i = 0; i < a.length() && out.size() < MAX_ROOMS; i++) {
            JSONObject r = a.optJSONObject(i);
            OnlineRooms.Room room = r == null ? null : OnlineRooms.room(r.optString("id", null), r.optString("title", null), r.optString("build", null),
                    r.optString("mods", null), r.optInt("peanuts", -1), r.optString("name", null), r.optInt("count", -1), r.optInt("max", -1),
                    r.optBoolean("closed", false), r.optString("code", null), r.optString("info", ""), r.optInt("host_ms", -1), titleId);
            if (room != null) out.add(room);
        }
        return out;
    }

    /** The body of POST and PUT /v1/rooms: this device's public room */
    public static JSONObject body(String titleId, String build, String mods, String name, int count, int max, boolean closed, String code, String info, int hostMs) {
        JSONObject o = new JSONObject();
        try {
            o.put("title", titleId.toUpperCase(Locale.ROOT)).put("build", build).put("mods", mods).put("peanuts", OnlineRooms.PEANUTS).put("name", name)
                    .put("count", count).put("max", max).put("closed", closed).put("code", code).put("info", info);
            if (hostMs >= 0) o.put("host_ms", hostMs);
        } catch (JSONException e) {
            throw new IllegalStateException(e);   // only for a NaN or a null key, which never come here
        }
        return o;
    }

    /** POST /v1/rooms: {id, secret}, or IOException */
    public static String[] publish(String base, JSONObject body) throws IOException {
        try {
            JSONObject o = new JSONObject(call(base + "/v1/rooms", "POST", body.toString(), null));
            String id = o.optString("id", ""), secret = o.optString("secret", "");
            if (!id.matches("[0-9A-Za-z_-]{1,64}") || secret.isEmpty() || secret.length() > 256) throw new IOException("no room id");
            return new String[] {id, secret};
        } catch (JSONException e) {
            throw new IOException("no room id");
        }
    }

    /** PUT /v1/rooms/{id}: the room kept fresh; IOException when it is gone (the lobby forgot it: publish again) or not reached */
    public static void update(String base, String id, String secret, JSONObject body) throws IOException { call(base + "/v1/rooms/" + id, "PUT", body.toString(), secret); }

    /** DELETE /v1/rooms/{id}; the lobby also forgets it 30 s after the last PUT */
    public static void delete(String base, String id, String secret) throws IOException { call(base + "/v1/rooms/" + id, "DELETE", null, secret); }

    /** One request: the answer's body for 2xx, else IOException (the status only) */
    private static String call(String url, String method, String body, String secret) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(TIMEOUT_MS);
            c.setReadTimeout(TIMEOUT_MS);
            c.setRequestMethod(method);
            c.setUseCaches(false);
            c.setInstanceFollowRedirects(false);   // the lobby never redirects; a redirect is not followed to somewhere else
            c.setRequestProperty("Accept", "application/json");
            if (secret != null) c.setRequestProperty(SECRET, secret);
            if (body != null) {
                byte[] b = body.getBytes(StandardCharsets.UTF_8);
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                c.setFixedLengthStreamingMode(b.length);
                try (OutputStream o = c.getOutputStream()) { o.write(b); }
            }
            int status = c.getResponseCode();
            if (status < 200 || status > 299) throw new IOException("lobby: " + status);
            try (InputStream in = c.getInputStream()) { return read(in); }
        } finally {
            c.disconnect();
        }
    }

    private static String read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        for (int n; (n = in.read(b)) > 0; ) {
            out.write(b, 0, n);
            if (out.size() > MAX_BYTES) throw new IOException("lobby: answer too long");
        }
        return out.toString("UTF-8");
    }

    static void log(String what, Exception e) { Log.i(TAG, "lobby: " + what + ": " + e.getClass().getSimpleName()); }
}
