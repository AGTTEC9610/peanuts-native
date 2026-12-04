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
PLAIN = [MAIN / 'online' / f for f in ('OnlineText.java', 'OnlineCode.java', 'OnlineRooms.java', 'OnlineAlerts.java')] + \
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
