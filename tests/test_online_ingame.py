"""Peanuts Online in the game (online rooms, SPEC 3.1, 3.2, 3.7, 4): the room code and the Join with code field (dev.peanuts.online.OnlineCode), the public
room list and what the game's own list gets (OnlineRooms), which pop-up comes when (OnlineAlerts). Their JVM tests run here; skipped without a JDK."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
MAIN = REPO / 'app/src/main/java/dev/peanuts'
JVM = REPO / 'app/src/jvmtest/java/dev/peanuts/online'
PLAIN = [MAIN / 'online' / f for f in ('OnlineText.java', 'OnlineCode.java', 'OnlineRooms.java', 'OnlineAlerts.java', 'Http.java')] + \
        [MAIN / 'local' / f for f in ('RoomCode.java', 'RoomCompat.java', 'RoomState.java', 'RoomTxt.java', 'LocalText.java')]


@unittest.skipUnless(shutil.which('javac') and shutil.which('java'), 'no JDK')
class Jvm(unittest.TestCase):
    def run_test(self, name):
        with tempfile.TemporaryDirectory() as t:
            r = subprocess.run(['javac', '-Xlint:all', '-Werror', '-encoding', 'UTF-8', '-d', t, *map(str, PLAIN), str(JVM / (name + '.java'))],
                               capture_output=True, text=True)
            self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
            r = subprocess.run(['java', '-cp', t, 'dev.peanuts.online.' + name], capture_output=True, text=True)
            self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
            self.assertEqual(r.stdout.strip(), 'ok')

    def test_code(self):
        self.run_test('OnlineCodeJvmTest')

    def test_rooms(self):
        self.run_test('OnlineRoomsJvmTest')

    def test_alerts(self):
        self.run_test('OnlineAlertsJvmTest')

    def test_http(self):
        self.run_test('HttpJvmTest')


def src(p):
    return p.read_text(encoding='utf-8')


def body(s, head):
    """The method that starts with head, to its closing brace at the same indent"""
    i = s.index(head)
    indent = head[:len(head) - len(head.lstrip())]
    return s[i:s.index('\n' + indent + '}', i) + len(indent) + 2]


class Wiring(unittest.TestCase):
    def test_no_internet_without_consent(self):
        hold = body(src(MAIN / 'local/LocalStart.java'), '    public static boolean hold(Activity a, String titleId, TextView note, Runnable again) {')
        self.assertIn('boolean online = ready && dev.peanuts.online.OnlinePrefs.allowed(a, titleId);', hold, 'consent and the game\'s switch first')
        self.assertIn('String code = online && read != null ? dev.peanuts.online.OnlineCode.make(new SecureRandom()) : null;', hold, 'a new code each start')
        self.assertIn('String relay = code != null ? relayAddress(dev.peanuts.online.OnlinePrefs.relay(a)) : null;', hold, 'no DNS lookup without it')
        self.assertLess(hold.index('new Thread('), hold.index('relayAddress('), 'the name resolved off the main thread')
        lines = body(src(MAIN / 'local/LocalStart.java'), '    public static List<String> lines(Activity a, String titleId, List<String> linkPlay) {')
        self.assertIn('ready && onlineCode != null ? ArmedStart.online(', lines, 'only a ready start goes online')
        self.assertNotRegex(src(MAIN / 'local/LocalStart.java'), r'Log\.[a-z]\(TAG, [^;]*onlineCode\b[^;]*\+', 'the code is never logged')

    def test_the_relay_answer(self):
        r = body(src(MAIN / 'local/LocalStart.java'), '    private static String relayAddress(String nameAndPort) {')
        self.assertIn('if (dev.peanuts.online.OnlinePrefs.placeholder(name)) return null;', r, 'the placeholder is never looked up')
        self.assertIn('(loopbackAsked || !i.isLoopbackAddress()) && !i.isAnyLocalAddress() && !i.isLinkLocalAddress() && !i.isMulticastAddress()', r,
                      "a resolver's rewritten answer is no relay")
        self.assertIn('boolean loopbackAsked = name.equals("localhost") || name.matches(', r, "only a name that is this machine (a test build's server file) may answer loopback")

    def test_a_stopped_game_leaves_the_lobby_and_shows_its_whole_code(self):
        e = body(src(MAIN / 'local/LocalGame.java'), '    public static void ended() {')
        self.assertLess(e.index('Thread off = first == null ? null : first.get();'), e.index('localEndSafe()'), 'the delete starts first, the node ends meanwhile')
        self.assertIn('LocalGame.stopping = OnlineGame::unpublish;', src(MAIN / 'online/OnlineGame.java'), "Online hands Local its step: Local's classes know none of Online's")
        self.assertIn('off.join(400)', e, 'a moment for it before the kill, never long')
        self.assertIn('Lobby.delete(OnlinePrefs.lobby(app), id, secret)', body(src(MAIN / 'online/OnlineGame.java'), '    public static Thread unpublish() {'))
        card = body(src(MAIN / 'ingame/PlayersTab.java'), '    private View onlineCodeCard(Context c, String code) {')
        self.assertIn('t.setAutoSizeTextTypeUniformWithConfiguration(12, 24, 1, TypedValue.COMPLEX_UNIT_SP);', card, 'smaller where the panel is narrow')
        self.assertNotIn('setEllipsize', card, 'never cut off')

    def test_the_lobby_only_while_the_tab_shows_or_the_game_looks(self):
        g = src(MAIN / 'online/OnlineGame.java')
        self.assertIn('static final long LOBBY_MS = 30000, PUT_MS = 10000;', g)
        tick = body(g, '    public static void tick(RoomState r) {')
        self.assertIn('if (!on()) return;', tick, 'a run that did not start with internet play asks nothing')
        self.assertIn('if (!r.inRoom() && (LocalGame.tabShows() || r.looking()) && !fetching && now >= fetchAt) fetch(now);', tick)
        self.assertIn('fetchAt = now + LOBBY_MS;', body(g, '    private static void fetch(long now) {'), 'at most every 30 s, also after a failure')
        for m in ('    private static void fetch(long now) {', '    private static void publish(RoomState r, long now) {'):
            self.assertIn('net.execute(', body(g, m), 'the network on its own thread')
        self.assertIn('if (!present) return;', body(g, '    private static void push() {'), 'the node gets who can join once it is made')

    def test_the_lobby_is_untrusted(self):
        lobby, http = src(MAIN / 'online/Lobby.java'), src(MAIN / 'online/Http.java')
        self.assertIn('p.setEndpointIdentificationAlgorithm("HTTPS");', http, 'the certificate must name the server')
        self.assertIn('if (got.size() > MAX_BYTES) throw new IOException', http)
        self.assertIn('raw.setSoTimeout(TIMEOUT_MS);', http)
        self.assertIn('if (System.nanoTime() > end) throw new IOException', http, 'a deadline for the whole answer')
        self.assertNotIn('Location', http, 'a redirect is never followed')
        self.assertIn('OnlineRooms.room(', lobby, 'every room checked')
        self.assertNotRegex(lobby, r'Log\.[a-z]\([^;]*(secret|code|url|base)\b', 'no secret, code or address in the log')
        self.assertNotIn('Log.', http)

    def test_the_game_screen_and_the_panel(self):
        panel = src(MAIN.parent.parent / 'dev/peanuts/app/InGamePanel.java')
        self.assertIn('dev.peanuts.online.OnlineGame.screen(a, () -> { SidePanel p = panel(a); return one() != null || p != null && p.isOpen() || menu != null && menu.isOpen(); });',
                      panel, 'pop-ups know when a menu is open')
        mods = src(MAIN.parent.parent / 'dev/peanuts/app/ModsPanel.java')
        self.assertIn('if (dev.peanuts.ingame.PlayersTab.padKey(k, confirm)) return true;', mods, 'X shares the code')
        self.assertIn('LocalGame.listen(OnlineGame::tick);', src(MAIN / 'online/OnlineGame.java'), 'on Local\'s tick, one reading of the room')
        self.assertNotIn('OnlineGame', src(MAIN / 'local/LocalGame.java').replace('OnlineGame:', ''), 'LocalGame stays plain for its JVM test')

    def test_the_hosting_notification(self):
        hold = src(MAIN / 'GameHold.java')
        self.assertIn('android.app.PendingIntent.FLAG_IMMUTABLE', hold)
        self.assertIn('dev.peanuts.online.OnlineGame.copy(this, code);', hold, 'Copy code')
        self.assertIn('if (!Objects.equals(line, hosting)) {   // only when the text changes', hold)

    def test_share_targets_are_visible(self):
        m = src(REPO / 'app/src/main/AndroidManifest.xml')
        self.assertRegex(m, r'<queries>\s*<intent>\s*<action android:name="android.intent.action.SEND" />\s*<data android:mimeType="text/plain" />')
        share = body(src(MAIN / 'ingame/PlayersTab.java'), '    private void share() {')
        self.assertIn('dev.peanuts.screens.Screens.onTv(a)', share, 'on a TV the code is copied')
        self.assertIn('OnlineGame.copy(a, code)', share)

    def test_details_and_block(self):
        t = src(MAIN / 'ingame/PlayersTab.java')
        rm = body(t, '    private void remove(PlayersList.Row w, boolean block) {')
        self.assertLess(rm.index('OnlineGame.apply();'), rm.index('Bridge.localKick('), 'blocked before removed: the node refuses a quick rejoin')
        self.assertIn('if (r.version >= 2) row.setOnClickListener(v -> details(c, w));', t, 'R1: A on a player row opens the details')


class PlainJava(unittest.TestCase):
    def test_no_android_in_the_rules(self):
        # the rules run on the JVM: no Android class in them
        for f in PLAIN[1:4]:
            self.assertNotIn('import android.', f.read_text(encoding='utf-8'), f.name)

    def test_codes_come_from_secure_random(self):
        s = (MAIN / 'online/OnlineCode.java').read_text(encoding='utf-8')
        self.assertIn('public static String make(SecureRandom r)', s)
        self.assertNotIn('new Random(', s)


if __name__ == '__main__':
    unittest.main()
