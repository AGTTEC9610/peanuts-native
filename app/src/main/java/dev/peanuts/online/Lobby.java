package dev.peanuts.online;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Peanuts' room list (the lobby, CONTRACTS A1) over HTTP JSON (Http): the public rooms of a game, and a public room of this
 * device's, published and kept fresh. Blocking calls: OnlineGame runs them on its own thread, only with consent, and only while the Players tab shows or
 * the game looks for rooms (publishing while this device hosts a room everyone can join). Everything the lobby answers is untrusted: a room whose fields
 * do not fit is left out (OnlineRooms.room). Nothing is logged that names a room, a code, a secret or an address.
 */
public final class Lobby {
    private Lobby() {}

    static final String TAG = "peanuts-online";
    static final int MAX_ROOMS = 200;

    /**
     * GET /v1/rooms?title=. IOException when the lobby cannot be reached or answers what is not a list. Not timed: a fresh HTTPS call is DNS, TCP, TLS
     * and the request (3 to 4 round trips, to a proxy that may sit far from the relay), which hid rooms under 150 ms; a room's ms is this device's RTT
     * to the relay (Ping.relayMs) plus the host's (host_ms)
     */
    public static List<OnlineRooms.Room> rooms(String base, String titleId) throws IOException {
        if (titleId == null || !titleId.matches("[0-9A-Fa-f]{16}")) throw new IOException("lobby: not a title ID");   // the request line takes nothing else
        String body = Http.call(base + "/v1/rooms?title=" + titleId.toUpperCase(Locale.ROOT), "GET", null, null);
        try {
            return parse(new JSONObject(body), titleId);
        } catch (JSONException | StackOverflowError e) {   // org.json recurses: a deeply nested answer must not end the game's process
            throw new IOException("lobby: not a room list");
        }
    }

    /** The rooms of a GET /v1/rooms answer that fit, for titleId only */
    static List<OnlineRooms.Room> parse(JSONObject o, String titleId) {
        List<OnlineRooms.Room> out = new ArrayList<>();
        JSONArray a = o.optJSONArray("rooms");
        if (a == null) return out;
        for (int i = 0; i < a.length() && out.size() < MAX_ROOMS; i++) {
            JSONObject r = a.optJSONObject(i);
            OnlineRooms.Room room = r == null ? null : OnlineRooms.room(r.optString("title", null), r.optString("build", null), r.optString("mods", null),
                    r.optString("peanuts", null), r.optString("name", null), r.optInt("count", -1), r.optInt("max", -1), r.optBoolean("closed", false),
                    r.optString("code", null), r.optString("info", null), r.isNull("host_ms") ? -1 : r.optInt("host_ms", -1),
                    r.isNull("host_key") ? null : r.optString("host_key", null), titleId);
            if (room != null) out.add(room);
        }
        return out;
    }

    /** The body of POST and PUT /v1/rooms: this device's public room (hostMs below 0: not known, left out) */
    public static JSONObject body(String titleId, String build, String mods, String name, int count, int max, boolean closed, String code, String info, int hostMs) {
        return body(titleId, build, mods, name, count, max, closed, code, info, hostMs, null);
    }

    /** The same with the host's X25519 public key (64 hex, RoomState.hostKey; null: left out), which guests check when they join */
    public static JSONObject body(String titleId, String build, String mods, String name, int count, int max, boolean closed, String code, String info, int hostMs,
                                  String hostKey) {
        JSONObject o = new JSONObject();
        try {
            o.put("title", titleId.toUpperCase(Locale.ROOT)).put("build", build).put("mods", mods).put("peanuts", String.valueOf(OnlineRooms.PEANUTS)).put("name", name)
                    .put("count", count).put("max", max).put("closed", closed).put("code", code).put("info", info);
            if (hostMs >= 0) o.put("host_ms", Math.min(hostMs, 60000));
            if (hostKey != null) o.put("host_key", hostKey);
        } catch (JSONException e) {
            throw new IllegalStateException(e);   // only for a NaN or a null key, which never come here
        }
        return o;
    }

    /** POST /v1/rooms: {id, secret}, or IOException */
    public static String[] publish(String base, JSONObject body) throws IOException {
        try {
            JSONObject o = new JSONObject(Http.call(base + "/v1/rooms", "POST", body.toString(), null));
            String id = o.optString("id", ""), secret = o.optString("secret", "");
            if (!id.matches("[0-9A-Za-z_-]{1,64}") || !secret.matches("[\\x21-\\x7e]{1,256}")) throw new IOException("lobby: no room id");
            return new String[] {id, secret};
        } catch (JSONException | StackOverflowError e) {
            throw new IOException("lobby: no room id");
        }
    }

    /** PUT /v1/rooms/{id}: the room kept fresh; IOException when it is gone (the lobby forgot it: publish again) or not reached */
    public static void update(String base, String id, String secret, JSONObject body) throws IOException { Http.call(base + "/v1/rooms/" + id, "PUT", body.toString(), secret); }

    /** DELETE /v1/rooms/{id}; the lobby also forgets it 30 s after the last PUT */
    public static void delete(String base, String id, String secret) throws IOException { Http.call(base + "/v1/rooms/" + id, "DELETE", null, secret); }

    /** One line for a failed call: Http's own reasons ("lobby: 503"), else only the kind (a socket's message can name the server's address) */
    static void log(String what, Exception e) {
        String m = e.getMessage();
        Log.i(TAG, "lobby: " + what + ": " + (m != null && m.startsWith("lobby: ") ? m.substring(7) : e.getClass().getSimpleName()));
    }
}
