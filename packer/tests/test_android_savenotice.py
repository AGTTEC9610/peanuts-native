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


COMMIT_HARNESS = r'''
#include <dirent.h>
#include <errno.h>
#include <sys/stat.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
typedef int Result; enum { RES_OK = 0, RES_FAIL = 1, MAX_MOUNT = 4 };
#define LOG(...) (printf(__VA_ARGS__), printf("\n"))
typedef struct { char name[32], dir[256], commit[256]; int txn_root; _Atomic int poison; _Atomic uint64_t first_write_ns; } mount_t;
static mount_t g_mnt[MAX_MOUNT]; static int g_nmnt = 1;
static pthread_rwlock_t g_txn_lock[MAX_MOUNT]; static pthread_once_t g_txn_lock_once = PTHREAD_ONCE_INIT;
static void txn_locks_init(void) { for (int i = 0; i < MAX_MOUNT; i++) pthread_rwlock_init(&g_txn_lock[i], NULL); }
static void txn_unlock(pthread_rwlock_t **m) { if (*m) pthread_rwlock_unlock(*m); }
static _Atomic uint16_t g_ftxn[65536]; static _Atomic int g_save_writes, g_save_commits; static _Atomic uint64_t g_last_commit_ns;
static uint64_t plat_clock_ns(int c) { (void)c; return 0; }
static void save_poison_txn(int t, int e) { (void)t; (void)e; }
static void save_sync_committed(void) {}
static int fail_journal, fail_clone, fail_swap;   // which step fails, and with which errno
static int save_journal_pending(const char *d) { (void)d; return fail_journal; }
static int rm_tree(const char *p) { (void)p; return 0; }
static int dm_fs_test_fail(const char *pt) { (void)pt; return 0; }
static int plat_clone_tree(const char *a, const char *b) { (void)a; (void)b; return 0; }
static int plat_clone_changed(const char *a, const char *b, const char *c) { (void)a; (void)b; (void)c; if (fail_clone) { errno = fail_clone; return -1; } return 0; }
static int plat_rename_swap(const char *a, const char *b) { (void)a; (void)b; if (fail_swap) { errno = fail_swap; return -2; } return 0; }
#include "excerpt.c"
static void one(const char *what) { int ne = 0; Result r = commit_mount_locked(0, &ne); printf("%s r=%d notify=%d\n", what, r, ne); fail_journal = fail_clone = fail_swap = 0; }
int main(void) {
    strcpy(g_mnt[0].dir, "/nonexistent/work"); strcpy(g_mnt[0].commit, "/nonexistent/save");
    one("ok");
    fail_journal = 1; one("journal");
    fail_clone = 28; one("clone");
    fail_swap = 13; one("swap");
    atomic_store(&g_mnt[0].poison, 28); one("poison");
    return 0;
}
'''


def commit_excerpt():
    s = (REPO / 'engine/host/hle_fs.c').read_text(encoding='utf-8')
    a = s.index('static Result commit_mount_locked(int i, int *notify_error) {')
    return s[a:s.index('\n}\n', a) + 3]


@unittest.skipUnless(shutil.which('cc'), 'needs a C compiler')
class CommitPaths(unittest.TestCase):
    """hle_fs.c commit_mount_locked compiled as it is: every refused commit hands its errno on for the notice (h_fs_Commit and h_fs_CommitList call
    front_save_failed with it), not only a refused write. A full storage shows up in the commit's clone as often as in a write"""
    def test_every_refusal_notifies(self):
        with tempfile.TemporaryDirectory() as d:
            Path(d, 'excerpt.c').write_text(commit_excerpt())
            Path(d, 'h.c').write_text(COMMIT_HARNESS)
            exe = Path(d, 'h')
            subprocess.run(['cc', '-std=gnu11', '-O1', '-w', '-pthread', '-o', str(exe), str(Path(d, 'h.c'))], check=True)
            r = subprocess.run([str(exe)], capture_output=True, text=True, timeout=60)
            self.assertEqual(r.returncode, 0, r.stderr)
            got = [ln for ln in r.stdout.splitlines() if ' r=' in ln]
            self.assertEqual(got, ['ok r=0 notify=0', 'journal r=1 notify=5', 'clone r=1 notify=28', 'swap r=1 notify=13', 'poison r=1 notify=28'], r.stdout)

    def test_both_commits_pass_it_on(self):
        s = (REPO / 'engine/host/hle_fs.c').read_text(encoding='utf-8')
        self.assertEqual(s.count('if (notify_error) front_save_failed(notify_error);'), 2)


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
        self.assertEqual(self.java(13), 'Peanuts could not save: Peanuts is not allowed to write to the save folder. Your last save is kept.')
        self.assertEqual(self.java(30), 'Peanuts could not save: the storage is read-only. Your last save is kept.')
        self.assertEqual(self.java(5), 'Peanuts could not save: a storage error (errno 5). Your last save is kept.')

    def test_plain_text(self):
        for e in (1, 5, 13, 28, 30, 122, 999):
            t = self.java(e)
            self.assertIsNone(re.search('[' + chr(0x2014) + chr(0x2013) + ']', t), t)   # no dashes of the long kind
            self.assertTrue(t.endswith('Your last save is kept.') or t.endswith('your last save is kept.'), t)


if __name__ == '__main__':
    unittest.main()
