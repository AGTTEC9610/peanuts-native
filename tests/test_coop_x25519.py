"""Peanuts Co-op's X25519 (engine/peanuts/coop/coop_auth.c cx25519, adapted from TweetNaCl) against independent implementations: RFC 7748's
own ladder in Python's integers (section 5, below; always), and pyca/cryptography, OpenSSL's X25519 (where it is installed). On random secrets and
points and on the edge points: u = 0, 1, the low-order points, p - 1, p, p + 1 and values with the top bit set (masked, then taken mod p). The same
32 bytes must come out each time, all zero where pyca refuses a result of zero. Also the public key of a secret (cx25519_base). Skipped without a
C compiler."""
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
int cplat_random_weak(void) { return 0; }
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


def x25519_rfc7748(k, u):
    """RFC 7748 section 5 as written: decodeScalar25519, decodeUCoordinate, the Montgomery ladder with cswap, a24 = 121665, then x2 / z2"""
    kk = bytearray(k); kk[0] &= 248; kk[31] &= 127; kk[31] |= 64
    scalar = int.from_bytes(kk, 'little')
    uu = bytearray(u); uu[31] &= 127
    x1 = int.from_bytes(uu, 'little') % P
    x2, z2, x3, z3, swap = 1, 0, x1, 1, 0
    for t in reversed(range(255)):
        k_t = (scalar >> t) & 1
        swap ^= k_t
        if swap:
            x2, x3, z2, z3 = x3, x2, z3, z2
        swap = k_t
        a = (x2 + z2) % P; aa = a * a % P; b = (x2 - z2) % P; bb = b * b % P; e = (aa - bb) % P
        c = (x3 + z3) % P; d = (x3 - z3) % P; da = d * a % P; cb = c * b % P
        x3 = (da + cb) ** 2 % P; z3 = x1 * (da - cb) ** 2 % P
        x2 = aa * bb % P; z2 = e * (aa + 121665 * e) % P
    if swap:
        x2, x3, z2, z3 = x3, x2, z3, z2
    return (x2 * pow(z2, P - 2, P) % P).to_bytes(32, 'little')


@unittest.skipUnless(CC, 'needs a C compiler')
class X25519(unittest.TestCase):
    def test_against_independent_implementations(self):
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
        nine = (9).to_bytes(32, 'little')
        for (k, u), got in zip(cases, out):
            ref = x25519_rfc7748(k, nine if u is None else u).hex()
            self.assertEqual(got, ref, f'RFC 7748 ladder: secret {k.hex()} point {u.hex() if u else "base"}')
            if not HAVE_PYCA:
                continue
            sk = X25519PrivateKey.from_private_bytes(k)
            if u is None:
                want = sk.public_key().public_bytes_raw().hex()
            else:
                try:
                    want = sk.exchange(X25519PublicKey.from_public_bytes(u)).hex()
                except ValueError:   # pyca refuses an all-zero shared secret (a low-order point)
                    want = zero
            self.assertEqual(got, want, f'pyca: secret {k.hex()} point {u.hex() if u else "base"}')



class Reference(unittest.TestCase):   # needs nothing installed
    def test_reference_against_rfc_vectors(self):   # the Python ladder itself is RFC 7748's: its 5.2 vectors
        self.assertEqual(x25519_rfc7748(bytes.fromhex('a546e36bf0527c9d3b16154b82465edd62144c0ac1fc5a18506a2244ba449ac4'),
                                        bytes.fromhex('e6db6867583030db3594c1a424b15f7c726624ec26b3353b10a903a6d0ab1c4c')).hex(),
                         'c3da55379de9c6908e94ea4df28d084f32eccf03491c71f754b4075577a28552')
        self.assertEqual(x25519_rfc7748(bytes.fromhex('4b66e9d4d1b4673c5ad22691957d6af5c11b6421e0ea01d42ca4169e7918ba0d'),
                                        bytes.fromhex('e5210f12786811d3f4b7959d0538ae2c31dbe7106fc03c3efc4cd549c715a493')).hex(),
                         '95cbde9476e8907d7aade45cb4b873f88b595a68799fa152e6f8f7647aac7957')


if __name__ == '__main__':
    unittest.main()
