"""Peanuts Online's guide to online rooms (peanuts-docs/multiplayer/online/ROOMS.md) and its room server's page (SERVER.md): the credit line at its end, its bold labels being the app's own
words (dev.peanuts.online, Local's texts and the quick menu), no address written out, and links that lead somewhere."""
import re
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
ROOMS = REPO / 'peanuts-docs/multiplayer/online/ROOMS.md'
SERVER = ROOMS.parent / 'SERVER.md'
JAVA = REPO / 'app/src/main/java/dev/peanuts'


def read(p): return p.read_text(encoding='utf-8')


class Docs(unittest.TestCase):
    def test_ends_with_the_credit(self):
        for doc in (ROOMS, SERVER):
            self.assertTrue(read(doc).rstrip().endswith('Peanuts Online was designed and built by [davdxpx](https://github.com/davdxpx).'), doc.name)

    def test_labels_are_the_apps(self):
        app = ''.join(read(p) for d in ('online', 'local', 'ingame') for p in sorted((JAVA / d).glob('*.java')))
        for label in re.findall(r'\*\*([^*]+)\*\*', read(ROOMS)):   # the server's page is for its operator: its bold is its own
            self.assertNotIn('\n', label, f'"{label}" is broken over two lines')
            self.assertIn(label.rstrip('.'), app, f'"{label}" is not a label of the app')

    def test_no_address_written_out(self):
        for doc in (ROOMS, SERVER):
            self.assertIsNone(re.search(r'(^|[^0-9.])(\d{1,3}\.){3}\d{1,3}([^0-9.]|$)', read(doc).replace('127.0.0.1', 'loopback')), doc.name)   # loopback names no one

    def test_links_lead_somewhere(self):
        for doc in (ROOMS, SERVER):
            for target in re.findall(r'\]\((?!https?://)([^)#]+)', read(doc)):
                self.assertTrue((doc.parent / target).resolve().exists(), f'{doc.name}: {target} does not exist')

    def test_server_page_states_the_limits(self):
        s = read(SERVER)
        self.assertIn('rooms.peanuts.invalid', s, 'the placeholder name, until the server has a home')
        self.assertIn('public static final String PLACEHOLDER = "rooms.peanuts.invalid";', read(JAVA / 'online/OnlinePrefs.java'), 'the page and the app agree')
        self.assertIn('**An active operator who knows an open room\'s code can put itself in the middle.**', s)
        self.assertIn('`host_key`', s, 'the lobby lists the host\'s key')
        self.assertNotIn('peanuts-web', s, 'no pointer to a private repository')
        for value in ('NX_ROOMS_RELAY', 'NX_ROOMS_LOBBY', '-PnxRooms=true'):
            self.assertIn(value, s, 'the two build values and the switch')
        for port in ('47610', '47620'):   # the relay, and a test build's own lobby (OnlinePrefs.RELAY_PORT, LOBBY_PORT)
            self.assertIn(port, s)


if __name__ == '__main__':
    unittest.main()
