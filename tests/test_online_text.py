"""Peanuts Online: the words of online rooms (dev.peanuts.online.OnlineText, SPEC 3), the block list's lines (BlockList) and the access values the node takes
(OnlinePrefs, Bridge.onlineSet). OnlineTextJvmTest checks the words, the bars and the UI rules on every string; this file runs it and checks that the access
values follow Who's order. The JVM part is skipped without a JDK."""
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
ONLINE = REPO / 'app/src/main/java/dev/peanuts/online'
JVM = REPO / 'app/src/jvmtest/java/dev/peanuts/online'


class Access(unittest.TestCase):
    def test_access_follows_who(self):
        prefs = (ONLINE / 'OnlinePrefs.java').read_text(encoding='utf-8')
        self.assertIn('ACCESS_WIFI = 0, ACCESS_FRIENDS = 1, ACCESS_EVERYONE = 2', prefs)
        text = (ONLINE / 'OnlineText.java').read_text(encoding='utf-8')
        order = re.findall(r'^\s+(WIFI|FRIENDS|EVERYONE)\("', text, re.M)
        self.assertEqual(order, ['WIFI', 'FRIENDS', 'EVERYONE'])
        self.assertIn('return allowed(c, titleId) ? who(c, titleId).ordinal() : ACCESS_WIFI;', prefs)   # This Wi-Fi only until consent


@unittest.skipUnless(shutil.which('javac') and shutil.which('java'), 'no JDK')
class Jvm(unittest.TestCase):
    def test_online_text(self):
        srcs = [ONLINE / 'OnlineText.java', ONLINE / 'BlockList.java', JVM / 'OnlineTextJvmTest.java']
        with tempfile.TemporaryDirectory() as t:
            r = subprocess.run(['javac', '-Xlint:all', '-Werror', '-encoding', 'UTF-8', '-d', t, *map(str, srcs)], capture_output=True, text=True)
            self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
            r = subprocess.run(['java', '-cp', t, 'dev.peanuts.online.OnlineTextJvmTest'], capture_output=True, text=True)
            self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
            self.assertEqual(r.stdout.strip(), 'ok')


if __name__ == '__main__':
    unittest.main()
