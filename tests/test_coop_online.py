"""Peanuts Online: the co-op module's internet play. Builds and runs engine/host/tests t_coop_online.c (ChaCha20-Poly1305 against RFC 8439's vectors, then
nodes on 127.0.0.1 with a relay of the test's own: protocol 4 beside the LAN's protocol 2, online rooms, the direct path, the resume and what races it,
access switched while a room is open, 8 players, hostile input) and t_peanuts_local.c (the room lines, v=2) with the system's C compiler; checks the
wiring: the APK builds the module with COOP_INTERNET_PLAY, the four JNI calls the app declares, the room lines' keys. The C part needs a POSIX system."""
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
TESTS = REPO / 'engine/host/tests'
COOP = REPO / 'engine/peanuts/coop'
SRC = [COOP / f'coop_{p}.c' for p in ('ldn', 'vnet', 'mpnet', 'plat', 'auth', 'disc')]
CC = shutil.which('cc') or shutil.which('gcc') or shutil.which('clang')


def read(p): return p.read_text(encoding='utf-8')


class Wiring(unittest.TestCase):
    def test_the_apk_plays_online(self):
        self.assertIn('set_source_files_properties(${COOP_C} PROPERTIES COMPILE_DEFINITIONS COOP_INTERNET_PLAY)', read(REPO / 'app/host/CMakeLists.txt'))

    def test_the_four_calls_reach_the_host(self):
        jni = read(REPO / 'engine/peanuts/peanuts_jni.c')
        bridge = read(REPO / 'app/src/main/java/dev/peanuts/Bridge.java')
        for name, java in (('nxhost_peanuts_online', 'int onlineSet(int access, int flags);'), ('nxhost_peanuts_block', 'int onlineBlock(String uids);'),
                           ('nxhost_peanuts_rooms', 'int onlineRooms(String spec);'), ('nxhost_peanuts_netinfo', 'String onlineNetinfo();')):
            self.assertIn(f'#pragma weak {name}', jni)
            self.assertIn(f'public static native {java}', bridge)
        for fn in ('Java_dev_peanuts_Bridge_onlineSet', 'Java_dev_peanuts_Bridge_onlineBlock', 'Java_dev_peanuts_Bridge_onlineRooms', 'Java_dev_peanuts_Bridge_onlineNetinfo'):
            self.assertIn(fn, jni)
        local = read(REPO / 'engine/peanuts/peanuts_local.c')
        for entry in ('nxhost_peanuts_online(int access, int flags) { return coop_online_set(dm_coop_node_made()',
                      'nxhost_peanuts_block(const char *uids) { return online_block(dm_coop_node_made()',
                      'nxhost_peanuts_rooms(const char *spec) { return online_rooms(dm_coop_node_made()',
                      'nxhost_peanuts_netinfo(char *out, size_t cap) { return online_netinfo(dm_coop_node_made()'):
            self.assertIn(entry, local)

    def test_a_stop_tells_the_room(self):
        # every user stop calls ExitWatch.stopped() right before its kill; the kill itself tells the room nothing
        self.assertIn('dev.peanuts.local.LocalGame.ended();', read(REPO / 'app/src/main/java/dev/peanuts/app/ExitWatch.java'))
        self.assertIn('Bridge.localEndSafe() == 1', read(REPO / 'app/src/main/java/dev/peanuts/local/LocalGame.java'))
        self.assertIn('public static native int localEnd();', read(REPO / 'app/src/main/java/dev/peanuts/Bridge.java'))
        jni = read(REPO / 'engine/peanuts/peanuts_jni.c')
        self.assertIn('#pragma weak nxhost_peanuts_local_end', jni)
        self.assertIn('Java_dev_peanuts_Bridge_localEnd', jni)
        self.assertIn('int nxhost_peanuts_local_end(void) { return local_end(dm_coop_node_made()); }', read(REPO / 'engine/peanuts/peanuts_local.c'))

    def test_the_room_lines(self):
        local = read(REPO / 'engine/peanuts/peanuts_local.c')
        for key in ('"v=2"', '"code=%s"', '"access=%s"', '"relay=%s"', '"closed=1"', '"link=%d\\t%d\\t%s\\t%d"', 'node=%d\\t%u.%u.%u.%u\\t%s\\t%s\\t%d\\t%d\\t%s\\t%lld\\t%lld'):
            self.assertIn(key, local)

    def test_no_code_in_the_log(self):
        self.assertIn('pn_local_code_at(line, p)', read(REPO / 'engine/host/hle_coop.c'))
        ldn = read(COOP / 'coop_ldn.c')
        self.assertNotIn('room code is %s', ldn)
        self.assertNotIn('room code %s', ldn)


@unittest.skipUnless(CC and os.name == 'posix', 'no C compiler or not a POSIX system')
class Native(unittest.TestCase):
    def build_run(self, test, extra, timeout):
        libs = ['-ldns_sd'] if sys.platform == 'darwin' else []
        with tempfile.TemporaryDirectory() as d:
            exe = os.path.join(d, test)
            r = subprocess.run([CC, '-std=gnu11', '-O1', '-Wall', '-Wno-unused-function', '-D_GNU_SOURCE', '-DNX_COOP_VENDOR=1'] + extra +
                               ['-I' + str(REPO / 'engine/host'), '-I' + str(COOP), '-o', exe, str(TESTS / f'{test}.c')] + [str(s) for s in SRC] + ['-lpthread'] + libs,
                               capture_output=True, text=True)
            self.assertEqual(r.returncode, 0, r.stderr)
            r = subprocess.run([exe], capture_output=True, text=True, timeout=timeout)
            self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
            return r.stdout

    def test_online(self):
        self.assertIn('0 failed', self.build_run('t_coop_online', ['-DCOOP_INTERNET_PLAY', '-DCOOP_TEST_HOOKS'], 400))

    def test_local_room(self):
        self.assertIn('0 failed', self.build_run('t_peanuts_local', [], 120))


if __name__ == '__main__':
    unittest.main()
