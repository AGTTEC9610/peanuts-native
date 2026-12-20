"""Peanuts Online's pages (SPEC 3.4, 3.5, 6; boards A1 to A5, P5): the consent page, Settings › Console › Online, the game page's tile and area, Who can
join's cards, Blocked players and Check connection. OnlinePagesJvmTest checks the tile's state per case, the area's sentence and the ping against a server
of its own; this file runs it and checks the wiring against the sources: consent only through Turn on and never at a game start, no request before
consent or off the player's press, the tile beside Peanuts Local, the controller and TalkBack on every page, and the UI rules on every word. The JVM part
is skipped without a JDK."""
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
APP = REPO / 'app/src'
ONLINE = APP / 'main/java/dev/peanuts/online'
UI = APP / 'main/java/dev/peanuts/ui'
JVM = APP / 'jvmtest/java/dev/peanuts/online'
PAGES = ('ConsentPage.java', 'RoomsArea.java', 'OnlineSettings.java', 'WhoCards.java', 'BlockedPage.java', 'ConnectionCheck.java')


def src(name, where=ONLINE):
    return (where / name).read_text(encoding='utf-8')


def body(text, head, end='\n    }\n'):
    i = text.index(head)
    return text[i:text.index(end, i)]


def strings(text):
    """The string literals of a Java source, adjacent "a" + "b" joined"""
    text = re.sub(r'"\s*\+?\s*\n\s*\+?\s*"', '', text)
    return re.findall(r'"((?:[^"\\]|\\.)*)"', text)


@unittest.skipUnless(shutil.which('javac') and shutil.which('java'), 'no JDK')
class Jvm(unittest.TestCase):
    def test_tile_and_ping(self):
        srcs = [ONLINE / 'OnlineText.java', ONLINE / 'BlockList.java', ONLINE / 'OnlineTile.java', ONLINE / 'Ping.java', JVM / 'OnlinePagesJvmTest.java']
        with tempfile.TemporaryDirectory() as t:
            r = subprocess.run(['javac', '-Xlint:all', '-Werror', '-encoding', 'UTF-8', '-d', t, *map(str, srcs)], capture_output=True, text=True)
            self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
            r = subprocess.run(['java', '-cp', t, 'dev.peanuts.online.OnlinePagesJvmTest'], capture_output=True, text=True, timeout=120)
            self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
            self.assertEqual(r.stdout.strip(), 'ok')


class Consent(unittest.TestCase):
    def test_only_through_turn_on(self):
        c = src('ConsentPage.java')
        self.assertIn('OnlinePrefs.setConsent(a, true);', c)
        self.assertEqual(len(re.findall(r'setConsent\(', ''.join(src(f) for f in PAGES))), 1, 'consent is stored in one place: Turn on')
        self.assertIn('p.button(p.keys, "A", OnlineText.TURN_ON, PUi.Kind.PRIMARY,', c)
        self.assertIn('p.button(p.keys, "B", OnlineText.NOT_NOW, PUi.Kind.TONAL, Feel.button(v -> p.close()));', c, 'Not now changes nothing')
        self.assertIn('if (OnlinePrefs.consent(a)) { if (after != null) after.run(); return; }', c, 'asked once per device')
        self.assertIn('new LocalPage(a, OnlineText.CONSENT_TITLE, OnlineText.CONSENT_SUB, true)', c, 'two panes on a wide landscape screen')
        self.assertIn('show(p, on);', c, 'Turn on has the first focus: A presses it')
        self.assertIn('if (first != null) first.setFocusedByDefault(true);', c, 'the first press out of touch mode takes the main button, not Back')
        self.assertIn('r.setFocusable(true);', c, 'the D-pad reaches the rows under the fold')

    def test_never_at_a_game_start(self):
        # the page opens only from a press: the tile, the area's switch and Check connection, Settings' switch (and the quick menu's row, online-ingame's)
        callers = {}
        for f in sorted((APP / 'main/java').rglob('*.java')):
            n = f.read_text(encoding='utf-8').count('ConsentPage.open(')
            if n and f.name != 'ConsentPage.java':
                callers[f.relative_to(APP / 'main/java/dev/peanuts').as_posix()] = n
        ingame = {k for k in callers if k.startswith('ingame/')}   # the quick menu's Play online too (online-ingame's), a press in the open menu
        self.assertEqual({k: v for k, v in callers.items() if k not in ingame}, {'online/RoomsArea.java': 2, 'online/OnlineSettings.java': 1})
        for start in ('local/LocalStart.java', 'local/LocalGame.java'):
            self.assertNotIn(start, callers, 'never at a game start')

    def test_the_words_and_the_rows(self):
        t = src('OnlineText.java')
        for w in ('CONSENT_TITLE = "Play online", CONSENT_SUB = "Asked once on this device"', 'TURN_ON = "Turn on online rooms", NOT_NOW = "Not now"',
                  'CONSENT_FOOT = "Turn it off again on a game\'s page, or for every game in Settings."', 'WHO_SEES = "WHO SEES WHAT"'):
            self.assertIn(w, t)
        self.assertIn('private static final String[] ICONS = {"server", "users", "lock"};', src('ConsentPage.java'))


class Settings(unittest.TestCase):
    def test_console_online(self):
        s = src('OnlineSettings.java')
        self.assertIn('new PUi.Setting(a, "", "Online rooms", null)', s)
        self.assertIn('new PUi.Setting(a, "", "Hide my internet address", null)', s)
        self.assertIn('if (!OnlinePrefs.consent(a)) {', s, 'before consent the switch opens the consent page')
        self.assertIn('OnlinePrefs.setAll(a, on);', s)
        for w in ('Online rooms', 'Hide my internet address'):
            self.assertIn(w, strings(src('OnlineText.java')), 'the same words as OnlineText.ONLINE_ROOMS and HIDE')
        self.assertIn('new Group("Online", r("Online rooms", "globe"), r("Hide my internet address", "shield"))', src('SettingsSections.java', UI))
        self.assertIn('dev.peanuts.online.OnlineSettings.rows(a, card);', src('LibrarySettings.java', UI))

    def test_a_file_of_their_own(self):
        # the game's process writes consent, Who can join and the block list: in "peanuts" the launcher's next write would undo that (LocalStart.playerId)
        p = src('OnlinePrefs.java')
        self.assertIn('return c.getSharedPreferences(FILE, Context.MODE_MULTI_PROCESS);', p)
        self.assertIn('public static final String FILE = "peanuts_online";', p)
        for f in (APP / 'main/java').rglob('*.java'):
            self.assertNotIn('getSharedPreferences("peanuts_online"', f.read_text(encoding='utf-8'), f'{f.name}: through OnlinePrefs only')

    def test_every_game_and_a_game_of_its_own(self):
        p = src('OnlinePrefs.java')
        self.assertIn('for (String k : p.getAll().keySet()) if (k.startsWith(OFF_PREFIX)) e.remove(k);', p, "Settings sets every game")
        self.assertIn('return p.contains(OFF_PREFIX + titleId) ? !p.getBoolean(OFF_PREFIX + titleId, false) : p.getBoolean(ALL, true);', p)
        self.assertIn('public static boolean allowed(Context c, String titleId) { return available() && consent(c) && gameOn(c, titleId); }', p)


class GamePage(unittest.TestCase):
    def test_a_provider_of_peanuts_online(self):
        o = src('OnlineArea.java')
        self.assertIn('Arrays.asList(RoomsArea.PROVIDER, NEXTENDO)', o, "online rooms first: the game's local wireless menu, then Nextendo's online menu")
        a = src('RoomsArea.java')
        self.assertIn('@Override public boolean available() { return OnlinePrefs.available(); }', a)
        prefs = src('OnlinePrefs.java')
        self.assertIn('public static boolean available() { return built() && (testBuild() || named(RELAY, LOBBY)); }', prefs,
                      'only a build with online rooms compiled in, and a release only with both addresses')
        self.assertIn('return available() && consent(c) && gameOn(c, titleId);', prefs, 'and no start goes online without them, whatever was stored')
        self.assertNotIn('.apply();', prefs[:prefs.index('// ---- Check connection')], "the game's process reads them at its start: commit")
        self.assertIn('if (placeholder(host)) return -1;', src('Ping.java'), 'no lookup of the placeholder')
        self.assertIn('Boolean on = dev.peanuts.local.PlayTogether.offered(g.titleId, g.packDir, () -> { });', a,
                      'a game with local play; the page lays again through Local\'s tile once the pack is read')
        self.assertIn('return Boolean.TRUE.equals(on) || on == null && withLocalPlay.contains(g.titleId);', a, 'the area stays while the pack is read again')
        self.assertIn('@Override public CharSequence tileLine(Activity a, Game g) { return state(a, g.titleId, true).line; }', a)

    def test_area_in_its_place(self):
        p = src('GamePage.java', UI)
        self.assertIn('dev.peanuts.online.OnlineArea.area(a, body, onlineGame(f), wide);', p)
        self.assertIn('if (!wide && f.play != null) { Button b = playButton(a, f); play = b; dock(a, p, b); }', p, 'a phone: the Play dock (A3)')
        self.assertIn('if (v.getOnFocusChangeListener() != null) return true;', body(p, 'if (onlineBody != null && isIn(now, onlineBody))'), 'its rows explain themselves')
        a = src('RoomsArea.java')
        for section in ('SECTION_ROOMS', 'SECTION_CONNECTION', 'SECTION_IN_ROOMS'):
            self.assertIn(f'PUi.section(a, OnlineText.{section})', a)
        self.assertIn('TextView chip = chip(a, s, titleId);', a, 'Tested or Not tested yet at the top of its section')
        self.assertIn('if (on) { b.setChecked(false); ConsentPage.open(a, () -> { OnlinePrefs.setGameOn(a, titleId, true); again.run(); }); }', a,
                      'the switch before consent: Turn on first')

    def test_reads_local_play_as_ldngames_does(self):
        a = body(src('RoomsArea.java'), 'static String localPlay(String titleId) {')
        self.assertIn('of.setAccessible(true);', a, 'Profile.of is package-private: without it every game reads as without a local_play row')
        self.assertIn('f.setAccessible(true);', a)
        self.assertIn('static java.util.function.Function<String, String> profile = LdnGames::localPlayOf;', src('LdnGames.java', APP / 'main/java/dev/peanuts/local'))

    def test_no_request_before_consent_or_in_the_background(self):
        c = src('ConnectionCheck.java')
        self.assertIn('if (running || !OnlinePrefs.consent(c)) return;', c)
        self.assertIn('new Thread(', c, 'off the main thread')
        self.assertIn('int ms = net > 0 ? Ping.ms(OnlinePrefs.lobby(app)) : -1;', c, 'no request without a network that has the internet')
        a = src('RoomsArea.java')
        self.assertIn('if (OnlinePrefs.consent(a)) { ConnectionCheck.start(a); return; }', a)
        callers = [f.name for f in (APP / 'main/java').rglob('*.java') if 'ConnectionCheck.start(' in f.read_text(encoding='utf-8') and f.name != 'ConnectionCheck.java']
        self.assertEqual(callers, ['RoomsArea.java'], 'only the area\'s Check connection, on the player\'s A')
        callers = [f.name for f in (APP / 'main/java').rglob('*.java') if 'Ping.ms(' in f.read_text(encoding='utf-8') and f.name != 'Ping.java']
        self.assertEqual(callers, ['ConnectionCheck.java'])

    def test_room_server_address(self):
        p = src('OnlinePrefs.java')
        self.assertIn('public static final String PLACEHOLDER = "rooms.peanuts.invalid";', p, 'a placeholder that never resolves')
        self.assertIn('public static final String RELAY = dev.peanuts.app.BuildConfig.ROOMS_RELAY, LOBBY = dev.peanuts.app.BuildConfig.ROOMS_LOBBY;', p,
                      'two build values, not one name in the source')
        self.assertIn('public static boolean available() { return built() && (testBuild() || named(RELAY, LOBBY)); }', p, 'off unless compiled in')
        self.assertIn('if (!testBuild()) return null;', p, 'the override only in a test build')
        self.assertIn('return d != null ? "http://" + d + ":" + LOBBY_PORT : !LOBBY.isEmpty() ? LOBBY : "https://" + PLACEHOLDER;', p)
        self.assertIn('return d != null ? d + ":" + RELAY_PORT : !RELAY.isEmpty() ? RELAY : PLACEHOLDER + ":" + RELAY_PORT;', p)
        g = (APP.parent / 'build.gradle').read_text(encoding='utf-8')
        self.assertIn("def nxRooms = providers.gradleProperty('nxRooms').getOrElse('false').toBoolean()", g, 'online rooms are off by default')
        self.assertIn("def nxRoomsRelay = roomsValue('nxRoomsRelay', 'NX_ROOMS_RELAY', 'rooms.peanuts-native.dev:47610')", g)
        self.assertIn("def nxRoomsLobby = roomsValue('nxRoomsLobby', 'NX_ROOMS_LOBBY', 'https://lobby.peanuts-native.dev')", g)
        self.assertIn("nxRooms ? providers.gradleProperty(prop).getOrElse(System.getenv(env) ?: dflt).trim() : ''", g, 'no address in a build without rooms')


class Pages(unittest.TestCase):
    def test_controller_and_talkback(self):
        w = src('WhoCards.java')
        self.assertIn('info.setClassName(android.widget.RadioButton.class.getName());', w, 'a card reads as a radio button')
        self.assertIn('r.setFocusable(true);', w)
        self.assertIn('ConsentPage.show(p, cards.findViewWithTag(WhoCards.CHOSEN));', src('RoomsArea.java'), 'the chosen card has the first focus')
        b = src('BlockedPage.java')
        self.assertIn('r.setContentDescription(OnlineText.blockedSentence(name));', b, 'a row is one sentence')
        self.assertIn('n.setEllipsize(TextUtils.TruncateAt.END);', b, 'a long name is cut, not wrapped')
        self.assertIn('if (next != null) next.requestFocus();', b, 'after Unblock the focus stays in the list')
        self.assertIn('p.backButton(p.keys);', b)
        a = src('RoomsArea.java')
        self.assertIn('row.setOnFocusChangeListener((v, has) -> { if (has) say[0].run(); });', a, 'each row explains itself on the second screen')
        self.assertIn("for (View v = now; v != null && v != onlineBody;", src('GamePage.java', UI))
        self.assertEqual(a.count('oneSwitch('), 3, "both switch rows read as one switch each (seen on the AYN Thor: the row had no words of its own)")
        self.assertNotIn('check.view.setEnabled(', a, 'Check connection keeps the focus while it runs')

    def test_reusable_who_cards(self):
        w = src('WhoCards.java')
        self.assertIn('public static LinearLayout view(Context c, OnlineText.Who chosen, Consumer<OnlineText.Who> pick) {', w)
        self.assertIn('private static final String[] ICONS = {"wifi", "lock", "globe"};', w)
        self.assertIn('PUi.add(col, note, 12);', w, 'the note under the cards')

    def test_ui_rules(self):
        for f in PAGES + ('OnlineText.java', 'OnlineTile.java'):
            for t in strings(src(f)):
                if ' ' not in t:
                    continue
                self.assertNotRegex(t, '[·•–—…!]| - ', f + ': ' + t)
                self.assertNotRegex(t, '[\U0001F300-\U0001FAFF✨]', f + ': ' + t)
                self.assertNotRegex(t, r'\b(env|JNI|hook|DM_|relay server|lobby)\b', f + ': ' + t)
                self.assertNotRegex(t, r'\bLoading\b', f + ': ' + t)


if __name__ == '__main__':
    unittest.main()
