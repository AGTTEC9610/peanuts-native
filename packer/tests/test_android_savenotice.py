"""The launcher's notice for a save not written (app/README.md, In-game notices; SaveNotice.java with app/src/jvmtest's SaveNoticeJvmTest): the text per errno,
the wiring from hle_fs.c's front_save_failed to GameActivity.saveFailed, and the host side's front_save_failed (front_android.c, compiled as it is): it fires once a
run, from any thread, and the launcher's callback only starts a detached thread (the host calls it with its save lock held). The JVM part is skipped without a JDK."""
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
SRC = REPO / 'app/src/main/java/dev/peanuts/app/SaveNotice.java'
TEST = REPO / 'app/src/jvmtest/java/dev/peanuts/app/SaveNoticeJvmTest.java'
FRONT = REPO / 'engine/host/plat/front_android.c'
LAUNCH = REPO / 'app/src/main/cpp/nxlaunch.c'


class Wiring(unittest.TestCase):
    def test_host_to_screen(self):
        h = (REPO / 'engine/host/android/input_android.h').read_text(encoding='utf-8')
        self.assertIn('NXHOST_API void nxhost_save_failed_callback(nxhost_save_failed_fn fn, void *ctx);', h)
        self.assertIn('nxhost_save_failed_callback(save_failed, NULL);', LAUNCH.read_text(encoding='utf-8'))
        self.assertIn('"saveFailed", "(I)V"', LAUNCH.read_text(encoding='utf-8'))
        g = (REPO / 'app/src/main/java/dev/peanuts/app/GameActivity.java').read_text(encoding='utf-8')
        self.assertIn('static void saveFailed(int err)', g)
        self.assertIn('bottomNotice(SaveNotice.text(err))', g)

    def test_launcher_callback_never_waits(self):
        s = LAUNCH.read_text(encoding='utf-8')
        body = s[s.index('static void save_failed(void *ctx, int err) {'):s.index('static void save_failed_setup(')]
        self.assertIn('pthread_detach(t);', body)
        self.assertNotIn('pthread_join', body)
        self.assertNotIn('AttachCurrentThread', body)   # the VM is entered on the new thread only


HARNESS = r'''
#include <pthread.h>
#include <stdio.h>
#include <stdatomic.h>
#define LOG(...) (printf(__VA_ARGS__), printf("\n"))
typedef void (*nxhost_save_failed_fn)(void *ctx, int err);
#include "excerpt.c"
static atomic_int calls, last;
static void cb(void *ctx, int err) { atomic_fetch_add(&calls, 1); atomic_store(&last, err + *(int *)ctx); }
static void *hammer(void *p) { (void)p; for (int i = 0; i < 1000; i++) front_save_failed(5); return NULL; }
int main(void) {
    static int zero = 0;
    nxhost_save_failed_callback(cb, &zero);
    front_save_failed(28);
    pthread_t t[4]; for (int i = 0; i < 4; i++) pthread_create(&t[i], NULL, hammer, NULL);
    for (int i = 0; i < 4; i++) pthread_join(t[i], NULL);
    printf("calls=%d last=%d\n", atomic_load(&calls), atomic_load(&last));
    return 0;
}
'''


def excerpt():
    s = FRONT.read_text(encoding='utf-8')
    a = s.index('static nxhost_save_failed_fn _Atomic g_sf_fn;')
    b = s.index('\n}\n', s.index('void front_save_failed(int err) {', a)) + 3
    return s[a:b]


@unittest.skipUnless(shutil.which('cc'), 'needs a C compiler')
class HostOnce(unittest.TestCase):
    def test_fires_once_a_run(self):
        with tempfile.TemporaryDirectory() as d:
            Path(d, 'excerpt.c').write_text(excerpt())
            Path(d, 'h.c').write_text(HARNESS)
            exe = Path(d, 'h')
            subprocess.run(['cc', '-std=gnu11', '-O1', '-Wall', '-Werror', '-pthread', '-o', str(exe), str(Path(d, 'h.c'))], check=True)
            r = subprocess.run([str(exe)], capture_output=True, text=True, timeout=30)
            self.assertEqual(r.returncode, 0, r.stderr)
            self.assertEqual(r.stdout.count('save not written'), 1, r.stdout)
            self.assertIn('[RED] save not written (errno=28)', r.stdout)
            self.assertTrue(r.stdout.rstrip().endswith('calls=1 last=28'), r.stdout)


@unittest.skipUnless(shutil.which('javac') and shutil.which('java'), 'no JDK')
class Notice(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = Path(tempfile.mkdtemp(prefix='savenotice_'))
        subprocess.run(['javac', '-Xlint:all', '-Werror', '-encoding', 'UTF-8', '-d', str(cls.tmp / 'classes'), str(SRC), str(TEST)], check=True, capture_output=True, text=True)

    @classmethod
    def tearDownClass(cls): shutil.rmtree(cls.tmp, ignore_errors=True)

    def java(self, err):
        r = subprocess.run(['java', '-Dstdout.encoding=UTF-8', '-cp', str(self.tmp / 'classes'), 'dev.peanuts.app.SaveNoticeJvmTest', 'text', str(err)],
                           capture_output=True, text=True, encoding='utf-8')
        self.assertEqual(r.returncode, 0, r.stderr)
        return r.stdout.rstrip('\n')

    def test_full_storage(self):
        t = "Peanuts could not save: the phone's storage is full. Free some storage space; your last save is kept."
        self.assertEqual(self.java(28), t)   # ENOSPC
        self.assertEqual(self.java(122), t)  # EDQUOT

    def test_other_reasons(self):
        self.assertEqual(self.java(13), 'Peanuts could not save: it may not write to the save folder. Your last save is kept.')
        self.assertEqual(self.java(30), 'Peanuts could not save: the storage is read-only. Your last save is kept.')
        self.assertEqual(self.java(5), 'Peanuts could not save: a storage error (errno 5). Your last save is kept.')

    def test_plain_text(self):
        for e in (1, 5, 13, 28, 30, 122, 999):
            t = self.java(e)
            self.assertIsNone(re.search('[' + chr(0x2014) + chr(0x2013) + ']', t), t)   # no dashes of the long kind
            self.assertTrue(t.endswith('Your last save is kept.') or t.endswith('your last save is kept.'), t)


if __name__ == '__main__':
    unittest.main()
