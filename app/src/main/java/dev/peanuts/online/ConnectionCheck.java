package dev.peanuts.online;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;

import java.util.function.Consumer;

/**
 * Check connection (SPEC 3.4, the area's CONNECTION): whether the internet is reachable (Android's own check of the network, no request of ours), the room
 * server's RTT (Ping: the lobby's GET /v1/ping), and whether friends can reach this device directly. It runs only on the player's A, with consent, one at a
 * time, off the main thread: never from Home or in the background. The line is kept for the day (OnlinePrefs.checked) and goes to whichever row shows now.
 */
public final class ConnectionCheck {
    private ConnectionCheck() {}

    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static boolean running;
    private static Consumer<String> shown;   // the row that shows the line now (main thread)

    /** Whether a check runs now (the row shows its progress) */
    public static boolean running() { return running; }

    /** The row that shows the line (null: none); it gets null while a check runs and the line once it is done */
    public static void show(Consumer<String> row) { shown = row; }

    /** That row went (the page laid again or closed): it gets nothing more */
    public static void forget(Consumer<String> row) { if (shown == row) shown = null; }

    /** Starts a check, unless one runs or there is no consent (Check connection asks for it first). Main thread */
    public static void start(Context c) {
        if (running || !OnlinePrefs.consent(c)) return;
        running = true;
        Context app = c.getApplicationContext();
        if (shown != null) shown.accept(null);
        Thread t = new Thread(() -> {
            String line;
            try {
                int net = network(app);
                int ms = net > 0 ? Ping.ms(OnlinePrefs.lobby(app)) : -1;
                boolean internet = net == 2 || ms >= 0;   // a network Android could not check (its check host blocked) counts once the room server answers
                // shortcut: no direct-path probe yet (the relay's BIND, online-relay-protocol.md); until then friends reach you only through the relay
                line = OnlineText.checked(internet, ms, false);
            } catch (RuntimeException e) {
                line = OnlineText.checked(false, -1, false);
            }
            String done = line;
            UI.post(() -> {
                running = false;
                OnlinePrefs.setChecked(app, done);
                if (shown != null) shown.accept(done);
            });
        }, "pn-online-check");
        t.setDaemon(true);
        t.start();
    }

    /** The network Android uses now: 0 none with the internet, 1 one with the internet Android could not check, 2 one Android checked (validated) */
    static int network(Context c) {
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        Network n = cm == null ? null : cm.getActiveNetwork();
        NetworkCapabilities nc = n == null ? null : cm.getNetworkCapabilities(n);
        if (nc == null || !nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return 0;
        return nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ? 2 : 1;
    }
}
