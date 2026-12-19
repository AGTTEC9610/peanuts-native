"""Chain files: the committed chain version header (engine/gfx/nvn/dmsh_chain.h) holds the version the source tree gives, and the tools that make the c1 / uniform extent
tables read only the shader build's outputs (an exFAT drive's AppleDouble `._<name>` beside each, PR #555); no game files or Xcode needed (temporary files only in a temporary folder)."""
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import unittest

REPO = Path(__file__).resolve().parents[2]


class Header(unittest.TestCase):
    def test_committed_current(self):   # a chain change committed without dmsh_chain.py --header
        env = {k: v for k, v in os.environ.items() if k != 'DM_GAME'}   # the version needs no game
        r = subprocess.run([sys.executable, str(REPO / 'packer/dmsh_chain.py')], env=env, capture_output=True, text=True, check=True)
        m = re.search(r'#define DMSH_CHAIN "(.*)"', (REPO / 'engine/gfx/nvn/dmsh_chain.h').read_text())
        self.assertEqual(m and m.group(1), r.stdout.split()[-1], 'engine/gfx/nvn/dmsh_chain.h is stale: run packer/dmsh_chain.py --header and commit it')


class TableTools(unittest.TestCase):
    def test_appledouble_files_are_not_shaders(self):   # macOS writes a binary ._<name> beside each file on an exFAT / FAT drive; c1_guard.py read ._<key>_b.metal as UTF-8 and stopped
        lib = Path(tempfile.mkdtemp()) / 'b-0123456789ab'; lib.mkdir(); self.addCleanup(shutil.rmtree, lib.parent)
        key = '00112233aabbccdd'
        (lib / f'{key}_b.metal').write_text('fragment float4 main0(constant cb& fp_c1) { int _5 = in.v; return (fp_c1)._m0[_5]; }\n')
        (lib / f'{key}_b.json').write_text(json.dumps({'bindings': [{'kind': 'cbuf', 'reg': 0, 'msl_name': 'fp_c1'}]}))
        for n in (f'{key}_b.metal', f'{key}_b.json', 'inputs.tsv'): (lib / ('._' + n)).write_bytes(b'\0\x05\x16\x07\0\x02\0\0' + b'\xa0' * 4088)   # not UTF-8, not JSON
        for tool, table in (('c1_guard.py', 'c1_full.tsv'), ('cb_extent.py', 'cb_extent.tsv')):
            with self.subTest(tool=tool):
                r = subprocess.run([sys.executable, REPO / 'packer' / tool, lib, lib.parent / table], capture_output=True, text=True)
                self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual((lib.parent / 'c1_full.tsv').read_text().splitlines()[1:], [key])   # the shader itself is still checked


if __name__ == '__main__':
    unittest.main()
