"""Peanuts Co-op's X25519 (engine/peanuts/coop/coop_auth.c cx25519, adapted from TweetNaCl) against an independent implementation, pyca/cryptography
(OpenSSL's X25519), on random secrets and points and on the edge points: u = 0, 1, the low-order points, p - 1, p, p + 1 and values with the top
bit set (RFC 7748: masked, then taken mod p). The same 32 bytes must come out each time, all zero where pyca refuses a result of zero. Also the
public key of a secret (cx25519_base). Skipped without a C compiler or without pyca/cryptography."""
from pathlib import Path
import os
import random
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
COOP = ROOT / 'engine/peanuts/coop'
CC = shutil.which(os.environ.get('CC', 'cc'))
try:
    from cryptography.hazmat.primitives.asymmetric.x25519 import X25519PrivateKey, X25519PublicKey
    HAVE_PYCA = True
except ImportError:
    HAVE_PYCA = False

HARNESS = r'''
#include "coop_int.h"
#include <stdio.h>
void cplat_random(void *p, size_t n) { memset(p, 0x5A, n); }   /* coop_plat.c's; not reached by cx25519 */
static int hex(const char *h, uint8_t *o) { for (int i = 0; i < 32; i++) { unsigned v; if (sscanf(h + 2 * i, "%2x", &v) != 1) return 0; o[i] = (uint8_t)v; } return 1; }
int main(void) {
    char s[65], u[65];
    while (scanf("%64s %64s", s, u) == 2) {
        uint8_t k[32], p[32], out[32];
        if (!hex(s, k) || (u[0] != 'g' && !hex(u, p))) return 2;
        if (u[0] == 'g') cx25519_base(out, k); else cx25519(out, k, p);
        for (int i = 0; i < 32; i++) printf("%02x", out[i]);
        putchar('\n');
    }
    return 0;
}
'''

P = 2**255 - 19
LOW_ORDER = [0, 1, 325606250916557431795983626356110631294008115727848805560023387167927233504,
             39382357235489614581723060781553021112529911719440698176882885853963445705823, P - 1, P, P + 1]


def le(n):
    return (n % 2**256).to_bytes(32, 'little')


@unittest.skipUnless(CC and HAVE_PYCA, 'needs a C compiler and pyca/cryptography')
class X25519(unittest.TestCase):
    def test_against_pyca(self):
        rng = random.Random(7748)
        cases = []   # (secret, point or None for the base point)
        for _ in range(2000):
            cases.append((rng.randbytes(32), rng.randbytes(32)))
        for u in LOW_ORDER + [2**255 - 1, 2**256 - 1, P + 2**255, 2**255]:
            for _ in range(4):
                cases.append((rng.randbytes(32), le(u)))
        for _ in range(200):
            cases.append((rng.randbytes(32), None))
        with tempfile.TemporaryDirectory(prefix='x25519-') as td:
            src, exe = Path(td) / 'x.c', Path(td) / 'x'
            src.write_text(HARNESS, encoding='utf-8')
            subprocess.run([CC, '-std=gnu11', '-O1', '-w', '-fsanitize=undefined', '-fno-sanitize-recover=all', '-I', str(COOP), '-o', str(exe),
                            str(src), str(COOP / 'coop_auth.c')], check=True)
            lines = ''.join(f'{k.hex()} {"g" * 64 if u is None else u.hex()}\n' for k, u in cases)
            out = subprocess.run([str(exe)], input=lines, capture_output=True, text=True, check=True).stdout.split()
        self.assertEqual(len(out), len(cases))
        zero = bytes(32).hex()
        for (k, u), got in zip(cases, out):
            sk = X25519PrivateKey.from_private_bytes(k)
            if u is None:
                want = sk.public_key().public_bytes_raw().hex()
            else:
                try:
                    want = sk.exchange(X25519PublicKey.from_public_bytes(u)).hex()
                except ValueError:   # pyca refuses an all-zero shared secret (a low-order point)
                    want = zero
            self.assertEqual(got, want, f'secret {k.hex()} point {u.hex() if u else "base"}')


if __name__ == '__main__':
    unittest.main()
