"""The peanuts-native.dev device link and reports (BuildConfig.NX_SITE_LINK, off unless -PnxSiteLink=true).

The pure half runs on the JVM (app/src/jvmtest/java/dev/peanuts/app/SiteJvmTest.java: the signed text and its header against a real EC P-256
signature, the request target, the site's answers mapped to what the sender does, the device profile hash and RAM class, the report JSON, the log's
privacy pass, the outbox's atomic write, claim and cap of three); skipped without a JDK. The source checks hold the switch off by default, keep the sender
unexported and the link's files out of backups, and make every entry point ask SiteSend.can first."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
APP = REPO / 'app/src/main/java/dev/peanuts/app'
SRC = [APP / 'SiteRules.java', APP / 'SiteOutbox.java', APP / 'Json.java']
TEST = REPO / 'app/src/jvmtest/java/dev/peanuts/app/SiteJvmTest.java'


def read(p):
    return Path(p).read_text(encoding='utf-8')


@unittest.skipUnless(shutil.which('javac') and shutil.which('java'), 'no JDK')
class SiteJvm(unittest.TestCase):
    def test_rules(self):
        with tempfile.TemporaryDirectory() as d:
            c = subprocess.run(['javac', '-Xlint:all,-serial', '-Werror', '-encoding', 'UTF-8', '-d', d] + [str(s) for s in SRC] + [str(TEST)], capture_output=True, text=True)
            self.assertEqual(c.returncode, 0, c.stderr)
            r = subprocess.run(['java', '-cp', d, 'dev.peanuts.app.SiteJvmTest'], capture_output=True, text=True, timeout=120)
            self.assertEqual(r.returncode, 0, r.stderr)
            self.assertEqual(r.stdout.strip(), 'ok')


class Wiring(unittest.TestCase):
    def test_off_by_default(self):
        g = read(REPO / 'app/build.gradle')
        self.assertIn("def nxSiteLink = providers.gradleProperty('nxSiteLink').getOrElse('false').toBoolean()", g)
        self.assertIn("buildConfigField 'boolean', 'NX_SITE_LINK', \"$nxSiteLink\"", g)
        self.assertIn('static boolean on() { return BuildConfig.NX_SITE_LINK; }', read(APP / 'SiteLink.java'))
        self.assertIn('if (!on() || !user(uid) ||', read(APP / 'SiteLink.java'), 'linked() is false when the build has no site link')
        self.assertIn('ks.containsAlias(alias(uid))', read(APP / 'SiteLink.java'), 'a token without its key is no link')
        self.assertIn('if (!SiteLink.on()) return;', read(APP / 'SiteUpload.java'))
        self.assertIn('if (SiteLink.on()) {', read(APP / 'MainActivity.java'))

    def test_pure(self):
        for s in SRC[:2]:
            src = read(s)
            self.assertNotIn('import android', src, s.name)
            self.assertNotIn('org.json', src, s.name)

    def test_private(self):
        m = read(REPO / 'app/src/main/AndroidManifest.xml')
        self.assertIn('<service android:name="dev.peanuts.app.SiteUpload" android:permission="android.permission.BIND_JOB_SERVICE" android:exported="false" />', m)
        rules = read(REPO / 'app/src/main/res/xml/data_extraction_rules.xml')
        self.assertEqual(rules.count('<exclude domain="file" path="site" />'), 2, 'cloud backup and device transfer')
        link = read(APP / 'SiteLink.java')
        self.assertIn('.setAttestationChallenge(', link)
        self.assertNotIn('setIsStrongBoxBacked', link)
        self.assertNotIn('Log.', read(APP / 'SiteApi.java'), 'the API logs nothing (a token or signature could reach a line)')

    def test_entry_points_ask(self):
        self.assertIn('dev.peanuts.app.SiteSend.can(a, uid)', read(REPO / 'app/src/main/java/dev/peanuts/ingame/PeanutsTab.java'))
        self.assertIn('SiteSend.can(a, siteUid)', read(APP / 'ExitWatch.java'))
        self.assertIn('dev.peanuts.app.SiteSend.can(this, dev.peanuts.app.SiteSend.uidFor(this, titleId))', read(REPO / 'app/src/main/java/dev/peanuts/build/BuildService.java'))
        main = read(APP / 'MainActivity.java')
        self.assertIn('if (!SiteSend.can(this, uid)) return;', main)
        self.assertIn('never from the intent', main, 'the build summary comes from the app\'s own history')
        self.assertIn('!SiteSend.takeBuildNonce(this, tid, nonce)', main, 'only the app\'s own notification opens the sheet, once')
        self.assertIn('SiteUpload.kickIfWaiting(this);', main, 'a waiting report goes when the launcher starts')

    def test_log_limits(self):
        send, up = read(APP / 'SiteSend.java'), read(APP / 'SiteUpload.java')
        self.assertIn('for (long cap = SiteRules.LOG_UNPACKED_MAX, n = 0; n++ < 4; )', send, 'the text cap, then smaller until the gzip fits')
        self.assertIn('preview(a, d, attach.isChecked())', send, 'What is sent follows Attach the log')
        self.assertIn('if (r.code == 413 && report.optInt("rating") < 3)', up, 'a log too large keeps a report that needs it')
        self.assertIn('if (r.code == 413) {   // Perfect needs no log', up)
        self.assertIn('if (!can(a, d.uid) || d.titleId == null) return;', read(APP / 'SiteSend.java'))


if __name__ == '__main__':
    unittest.main()
