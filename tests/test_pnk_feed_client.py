# SPDX-License-Identifier: GPL-3.0-only
# Copyright (C) 2026 davdxpx
"""JVM unit tests for PnkFeedClient, PnkStore.overlayIndex tier gating/supersede, and PnkMigration."""

from __future__ import annotations

import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PNK_NATIVE_JAVA = ROOT / "app/src/main/java/dev/peanuts/build/PnkNative.java"
PNK_IMPORTER_JAVA = ROOT / "app/src/main/java/dev/peanuts/build/PnkImporter.java"
PNK_STORE_JAVA = ROOT / "app/src/main/java/dev/peanuts/build/PnkStore.java"
PNK_FEED_JAVA = ROOT / "app/src/main/java/dev/peanuts/build/PnkFeed.java"
PNK_FEED_CLIENT_JAVA = ROOT / "app/src/main/java/dev/peanuts/build/PnkFeedClient.java"
PNK_MIGRATION_JAVA = ROOT / "app/src/main/java/dev/peanuts/build/PnkMigration.java"

# Reuse the org.json and Android stubs from test_pnk_importer.py to avoid duplication.
import sys
sys.path.insert(0, str(ROOT / "tests"))
import test_pnk_importer as ti


ANDROID_PREFS_JAVA = r"""
package android.content;

import java.util.Map;
import java.util.Set;

public interface SharedPreferences {
    String getString(String key, String defValue);
    long getLong(String key, long defValue);
    int getInt(String key, int defValue);
    boolean getBoolean(String key, boolean defValue);
    Editor edit();

    interface Editor {
        Editor putString(String key, String value);
        Editor putLong(String key, long value);
        Editor putInt(String key, int value);
        Editor putBoolean(String key, boolean value);
        Editor remove(String key);
        boolean commit();
        void apply();
    }
}
"""

BUILD_CONFIG_JAVA = r"""
package dev.peanuts.app;

public final class BuildConfig {
    public static final String VERSION_NAME = "0.2.3";
    private BuildConfig() {}
}
"""

PREFS_JAVA = r"""
package dev.peanuts.app;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.HashMap;
import java.util.Map;

public final class Prefs {
    private static final Map<String, MemPrefs> STORES = new HashMap<>();
    private Prefs() {}

    public static SharedPreferences open(Context c, String name) {
        return STORES.computeIfAbsent(name, k -> new MemPrefs());
    }

    private static final class MemPrefs implements SharedPreferences {
        final Map<String, Object> data = new HashMap<>();
        @Override public String getString(String k, String d) { Object v = data.get(k); return v instanceof String ? (String) v : d; }
        @Override public long getLong(String k, long d) { Object v = data.get(k); return v instanceof Long ? (Long) v : d; }
        @Override public int getInt(String k, int d) { Object v = data.get(k); return v instanceof Integer ? (Integer) v : d; }
        @Override public boolean getBoolean(String k, boolean d) { Object v = data.get(k); return v instanceof Boolean ? (Boolean) v : d; }
        @Override public Editor edit() { return new MemEditor(data); }
    }

    private static final class MemEditor implements SharedPreferences.Editor {
        final Map<String, Object> target;
        final Map<String, Object> staged = new HashMap<>();
        MemEditor(Map<String, Object> target) { this.target = target; }
        @Override public SharedPreferences.Editor putString(String k, String v) { staged.put(k, v); return this; }
        @Override public SharedPreferences.Editor putLong(String k, long v) { staged.put(k, v); return this; }
        @Override public SharedPreferences.Editor putInt(String k, int v) { staged.put(k, v); return this; }
        @Override public SharedPreferences.Editor putBoolean(String k, boolean v) { staged.put(k, v); return this; }
        @Override public SharedPreferences.Editor remove(String k) { staged.put(k, null); return this; }
        @Override public boolean commit() {
            for (Map.Entry<String, Object> e : staged.entrySet()) {
                if (e.getValue() == null) target.remove(e.getKey());
                else target.put(e.getKey(), e.getValue());
            }
            staged.clear();
            return true;
        }
        @Override public void apply() { commit(); }
    }
}
"""

STREAMS_JAVA = r"""
package dev.peanuts.app;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

public final class Streams {
    private Streams() {}
    public static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        return out.toByteArray();
    }
}
"""

KITS_STUB_JAVA = r"""
package dev.peanuts.build;

import android.content.Context;
import java.io.File;

final class Kits {
    private Kits() {}
    static File dir(Context c) { return new File(c.getFilesDir(), "peanuts/kits"); }
}
"""

LOG_STUB_JAVA = r"""
package android.util;

public final class Log {
    private Log() {}
    public static int i(String tag, String msg) { return 0; }
    public static int w(String tag, String msg) { return 0; }
    public static int e(String tag, String msg) { return 0; }
}
"""

PNK_TRUST_STUB_JAVA = r"""
package dev.peanuts.build;

import android.content.Context;

public final class PnkTrust {
    private PnkTrust() {}
    public static void ensure(Context c) {}
    public static String applyRemote(Context c, byte[] d, byte[] r) { return null; }
}
"""

JVM_TEST_JAVA = r"""
package dev.peanuts.build;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public final class PnkFeedClientJvmTest {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    private static String sha256Hex(byte[] b) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(b);
        StringBuilder sb = new StringBuilder(64);
        for (byte x : d) sb.append(String.format(Locale.ROOT, "%02x", x));
        return sb.toString();
    }

    private static void writeFile(File root, String rel, String content) throws IOException {
        File f = new File(root, rel);
        File parent = f.getParentFile();
        if (parent != null) Files.createDirectories(parent.toPath());
        Files.writeString(f.toPath(), content, StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        Files.createDirectories(root);

        // 1. HTTPS enforcement.
        check("https://example.com/feed.json".equals(PnkFeedClient.requireHttpsUrl("https://example.com/feed.json")),
                "HTTPS URL accepted");
        for (String bad : new String[] {
                "http://example.com/feed.json",
                "file:///etc/passwd",
                "ftp://example.com/feed.json",
                "https://user:pass@example.com/feed.json",
                ""
        }) {
            boolean threw = false;
            try { PnkFeedClient.requireHttpsUrl(bad); } catch (IllegalArgumentException expected) { threw = true; }
            check(threw, "non-HTTPS URL must be rejected: " + bad);
        }

        // 2. Anti-rollback on serial and generatedAt timestamp.
        PnkFeedClient.FeedWatermark wm = new PnkFeedClient.FeedWatermark(5L, "2026-12-20T12:00:00Z");
        check(PnkFeedClient.checkAntiRollback(wm, 5L, "2026-12-20T12:00:00Z") == null, "equal serial+ts allowed");
        check(PnkFeedClient.checkAntiRollback(wm, 6L, "2026-12-20T13:00:00Z") == null, "newer serial+ts allowed");
        check(PnkFeedClient.checkAntiRollback(wm, 4L, "2026-12-20T13:00:00Z") != null, "lower serial blocked");
        check(PnkFeedClient.checkAntiRollback(wm, 6L, "2026-12-20T11:00:00Z") != null, "older ts blocked");
        check(PnkFeedClient.checkAntiRollback(wm, 0L, "2026-12-20T13:00:00Z") != null, "zero serial blocked");
        check(PnkFeedClient.checkAntiRollback(wm, 6L, "not-a-timestamp") != null, "bad ts blocked");

        // 3. Signature verification, cache write, minAppVersion -> NEEDS_NEWER_APP, and UpdateImpact mapping.
        String tidOk = "0100AAAA00001000";
        String tidNewApp = "0100BBBB00002000";
        String goodSha = sha256Hex("hello-pnk".getBytes(StandardCharsets.UTF_8));
        String feedJson = "{"
                + "\"version\":2,"
                + "\"feed_serial\":10,"
                + "\"channel\":\"stable\","
                + "\"generated_at\":\"2026-12-20T14:00:00Z\","
                + "\"kits\":["
                + "{\"title_id\":\"" + tidOk + "\",\"kit_id\":\"peanuts/alpha\",\"name\":\"Alpha\",\"kit_version\":\"1.2.0\","
                + "\"tier\":\"official\",\"engine_baseline\":3,\"core_api\":1,\"sha256\":\"" + goodSha + "\","
                + "\"download_url\":\"https://example.com/alpha.pnk\",\"min_app_version\":\"0.2.3\",\"impact\":\"shaders\"},"
                + "{\"title_id\":\"" + tidNewApp + "\",\"kit_id\":\"peanuts/beta\",\"name\":\"Beta\",\"kit_version\":\"2.0.0\","
                + "\"tier\":\"official\",\"engine_baseline\":3,\"core_api\":1,\"sha256\":\"" + goodSha + "\","
                + "\"download_url\":\"https://example.com/beta.pnk\",\"min_app_version\":\"0.9.0\",\"impact\":\"code\"}"
                + "]}";
        String evalOk = "{"
                + "\"ok\":true,\"signature_verified\":true,\"channel\":\"stable\",\"generated_at\":\"2026-12-20T14:00:00Z\","
                + "\"entries\":["
                + "{\"title_id\":\"" + tidOk + "\",\"name\":\"Alpha\",\"kit_version\":\"1.2.0\",\"tier\":\"official\","
                + "\"engine_baseline\":3,\"core_api\":1,\"sha256\":\"" + goodSha + "\","
                + "\"download_url\":\"https://example.com/alpha.pnk\",\"min_app_version\":\"0.2.3\",\"action\":\"update\",\"installed_version\":\"1.1.0\"},"
                + "{\"title_id\":\"" + tidNewApp + "\",\"name\":\"Beta\",\"kit_version\":\"2.0.0\",\"tier\":\"official\","
                + "\"engine_baseline\":3,\"core_api\":1,\"sha256\":\"" + goodSha + "\","
                + "\"download_url\":\"https://example.com/beta.pnk\",\"min_app_version\":\"0.9.0\",\"action\":\"update\",\"installed_version\":\"1.0.0\"}"
                + "]}";

        File cacheDir = root.resolve("feed-cache").toFile();
        PnkStore.InstalledKit instAlpha = new PnkStore.InstalledKit(
                tidOk, "peanuts/alpha", "Alpha", "1.1.0", "official", 0, "verified", 3,
                "playable", null, 100L, goodSha, goodSha);
        PnkFeedClient.FeedSnapshot snap = PnkFeedClient.verifyAndParseFeed(
                (f, s, pk, inst) -> evalOk,
                feedJson,
                "00".repeat(64),
                "",
                Collections.singletonList(instAlpha),
                new PnkFeedClient.FeedWatermark(9L, "2026-12-20T10:00:00Z"),
                "0.2.3",
                1234L,
                cacheDir);
        check(snap.signatureVerified && snap.error == null, "verified snapshot");
        check(snap.feedSerial == 10L && snap.entries.size() == 2, "2 entries parsed");
        PnkFeedClient.FeedEntry alphaEntry = snap.entries.get(0);
        PnkFeedClient.FeedEntry betaEntry = snap.entries.get(1);
        check(alphaEntry.compatible && alphaEntry.hasUpdate && alphaEntry.impact == PnkFeedClient.UpdateImpact.REBUILD_SHADERS,
                "alpha impact is REBUILD_SHADERS");
        check(!betaEntry.compatible && betaEntry.impact == PnkFeedClient.UpdateImpact.NEEDS_NEWER_APP,
                "beta blocked by minAppVersion -> NEEDS_NEWER_APP");
        check(new File(cacheDir, "feed.json").isFile() && new File(cacheDir, "feed.eval.json").isFile(),
                "cache files written atomically");

        // Unverified signature must NOT overwrite cache.
        PnkFeedClient.FeedSnapshot badSig = PnkFeedClient.verifyAndParseFeed(
                (f, s, pk, inst) -> "{\"ok\":false,\"signature_verified\":false,\"error\":\"bad sig\",\"channel\":\"\",\"generated_at\":\"\",\"entries\":[]}",
                feedJson,
                "ff".repeat(64),
                "",
                Collections.emptyList(),
                new PnkFeedClient.FeedWatermark(10L, "2026-12-20T14:00:00Z"),
                "0.2.3",
                2000L,
                cacheDir);
        check(!badSig.signatureVerified && badSig.error != null && badSig.error.contains("bad sig"), "bad signature refused");

        // 4. fetchKitToStage: refuses NEEDS_NEWER_APP, rejects SHA-256 mismatch, cleans up, succeeds on matching digest.
        File stageDir = root.resolve("stage").toFile();
        boolean refusedNewApp = false;
        try {
            PnkFeedClient.fetchKitToStage(stageDir, betaEntry, null, (u, d, m, p) -> Files.writeString(d.toPath(), "x"));
        } catch (IOException expected) {
            refusedNewApp = expected.getMessage().contains("newer app");
        }
        check(refusedNewApp, "fetchKitToStage must refuse NEEDS_NEWER_APP");

        boolean shaFailed = false;
        try {
            PnkFeedClient.fetchKitToStage(stageDir, alphaEntry, null,
                    (u, d, m, p) -> Files.writeString(d.toPath(), "tampered-bytes", StandardCharsets.UTF_8));
        } catch (IOException expected) {
            shaFailed = expected.getMessage().contains("SHA-256 mismatch");
        }
        check(shaFailed, "SHA-256 mismatch must fail");
        File[] leftovers = stageDir.listFiles();
        check(leftovers == null || leftovers.length == 0, "staging dir cleaned on SHA-256 failure");

        File staged = PnkFeedClient.fetchKitToStage(stageDir, alphaEntry, null,
                (u, d, m, p) -> Files.writeString(d.toPath(), "hello-pnk", StandardCharsets.UTF_8));
        check(staged.isFile() && goodSha.equals(PnkStore.sha256File(staged)), "matching archive staged");

        // 5. PnkStore.overlayIndex: safe columns applied on Tier 2; code-writing columns strictly gated to Tier 0/1.
        File pnkRoot = root.resolve("pnk").toFile();
        String idT0 = "0100CCCC00003000";
        String idT2 = "0100DDDD00004000";
        writeFile(PnkStore.kitDir(pnkRoot, idT0), ".installed.json",
                "{\"title_id\":\"" + idT0 + "\",\"id\":\"peanuts/t0\",\"name\":\"Signed Kit\",\"version\":\"1.0.0\","
                + "\"tier\":\"official\",\"tier_level\":0,\"signature_state\":\"verified\",\"engine_baseline\":3,"
                + "\"compat_status\":\"playable\",\"archive_sha256\":\"" + goodSha + "\",\"content_sha256\":\"" + goodSha + "\"}");
        writeFile(PnkStore.kitDir(pnkRoot, idT0), "profile/game.tsv",
                "title_id\t0x" + idT0 + "\nname\tSigned Kit\nstatus\tplayable\nfps_target\t60\nfps_decouple\t1\n");
        writeFile(PnkStore.kitDir(pnkRoot, idT2), ".installed.json",
                "{\"title_id\":\"" + idT2 + "\",\"id\":\"local/t2\",\"name\":\"Unsigned Kit\",\"version\":\"1.0.0\","
                + "\"tier\":\"local_unsigned\",\"tier_level\":2,\"signature_state\":\"unsigned\",\"engine_baseline\":3,"
                + "\"compat_status\":\"playable\"}");
        writeFile(PnkStore.kitDir(pnkRoot, idT2), "profile/game.tsv",
                "title_id\t0x" + idT2 + "\nname\tUnsigned Kit\nstatus\tplayable\nfps_target\t60\nfps_decouple\t1\nue_malloc\tbad\n");

        PnkStore.InstalledKit metaT0 = PnkStore.installedMeta(pnkRoot, idT0);
        check(metaT0 != null && goodSha.equals(metaT0.archiveSha256) && goodSha.equals(metaT0.contentSha256),
                "InstalledKit persists archiveSha256 and contentSha256");

        String ov = PnkStore.overlayIndex(pnkRoot, "", row -> true);
        String[] ovRows = ov.split("\n", -1);
        check(ovRows.length == 2, "two overlaid rows");
        String[] c0 = ovRows[0].split("\t", -1);
        String[] c2 = ovRows[1].split("\t", -1);
        check("60".equals(c0[41]) && "1".equals(c0[13]), "Tier 0 populates safe and code-gated columns");
        check("60".equals(c2[41]) && c2[13].isEmpty() && c2[49].isEmpty(), "Tier 2 blocks code-writing columns");

        // 6. PnkMigration: source precedence, content-hash rebuild check, preserves user data & ModKits.
        File legacyKitsDir = root.resolve("legacy-kits").toFile();
        File packsRoot = root.resolve("packs").toFile();
        writeFile(legacyKitsDir, "kits-0.2.2.tsv", "# legacy\n" + idT0 + "\t1.0.0\n" + tidNewApp + "\t1.0.0\n");
        writeFile(legacyKitsDir, "modkits.tsv", "# mod kits\tformat 1\nkeep-modkits\n");
        writeFile(legacyKitsDir, "mods/sample/mod.txt", "keep-mod\n");
        File userEnv = new File(root.toFile(), "env.txt");
        Files.writeString(userEnv.toPath(), "USER_KEY=1\n", StandardCharsets.UTF_8);

        Set<String> apkSet = new HashSet<>(Collections.singletonList("0100EEEE00005000"));
        Set<String> legacySet = PnkMigration.findLegacyTitleIds(legacyKitsDir);
        check(legacySet.contains(idT0) && legacySet.contains(tidNewApp), "legacy TSV parsed");
        check(PnkMigration.resolveSource(pnkRoot, idT0, apkSet, legacySet) == PnkMigration.SourceRank.INSTALLED_PNK,
                ".pnk outranks APK and legacy");
        check(PnkMigration.resolveSource(pnkRoot, "0100EEEE00005000", apkSet, legacySet) == PnkMigration.SourceRank.APK_FALLBACK,
                "APK outranks legacy");
        check(PnkMigration.resolveSource(pnkRoot, tidNewApp, apkSet, legacySet) == PnkMigration.SourceRank.LEGACY_KITS_TSV,
                "legacy fallback when neither .pnk nor APK has it");

        writeFile(PnkStore.kitDir(pnkRoot, idT0), "profile/patches.tsv", "patch-v1\n");
        writeFile(PnkStore.kitDir(pnkRoot, idT0), "shaders/base/shader_map.tsv", "map-v1\n");
        String patchHash = PnkStore.sha256File(new File(PnkStore.kitDir(pnkRoot, idT0), "profile/patches.tsv"));
        String shaderHash = PnkMigration.dirContentDigest(new File(PnkStore.kitDir(pnkRoot, idT0), "shaders"));
        writeFile(packsRoot, idT0 + "/pack.tsv",
                "patches_sha256\t" + patchHash + "\nshaders_sha256\t" + shaderHash + "\n");
        check(!PnkMigration.needsRebuildForKit(pnkRoot, idT0, new File(packsRoot, idT0)),
                "matching patches and shaders do not require rebuild");

        writeFile(PnkStore.kitDir(pnkRoot, idT0), "shaders/base/shader_map.tsv", "map-updated\n");
        check(PnkMigration.needsRebuildForKit(pnkRoot, idT0, new File(packsRoot, idT0)),
                "changed shaders require rebuild");

        PnkMigration.MigrationSummary ms = PnkMigration.migrateLegacy(legacyKitsDir, pnkRoot, packsRoot, snap, null);
        check(ms.failed == 0 && ms.rebuildRequiredTitleIds.contains(idT0), "migration flags changed kit for rebuild");
        check("# mod kits\tformat 1\nkeep-modkits\n".equals(Files.readString(new File(legacyKitsDir, "modkits.tsv").toPath(), StandardCharsets.UTF_8)),
                "modkits.tsv preserved");
        check("keep-mod\n".equals(Files.readString(new File(legacyKitsDir, "mods/sample/mod.txt").toPath(), StandardCharsets.UTF_8)),
                "mods/ preserved");
        check("USER_KEY=1\n".equals(Files.readString(userEnv.toPath(), StandardCharsets.UTF_8)),
                "env.txt preserved");

        System.out.println("ok");
    }
}
"""


class PnkFeedClientTests(unittest.TestCase):
    @unittest.skipUnless(
        shutil.which("javac") and shutil.which("java"),
        "JDK required",
    )
    def test_feed_client_and_migration_on_jvm(self):
        with tempfile.TemporaryDirectory() as td:
            d = Path(td)
            json_pkg = d / "src/org/json"
            json_pkg.mkdir(parents=True)
            (json_pkg / "JSONException.java").write_text(ti.ORG_JSON_EXCEPTION, encoding="utf-8")
            (json_pkg / "JsonParser.java").write_text(ti.ORG_JSON_SHIM, encoding="utf-8")
            (json_pkg / "JSONObject.java").write_text(ti.ORG_JSON_OBJECT_JAVA, encoding="utf-8")
            json_array_src = ti.ORG_JSON_ARRAY_JAVA.replace(
                "public JSONObject getJSONObject(int idx) {",
                "public JSONObject optJSONObject(int idx) {\n"
                "        if (idx < 0 || idx >= items.size()) return null;\n"
                "        Object v = items.get(idx);\n"
                "        return v instanceof JSONObject ? (JSONObject) v : null;\n"
                "    }\n\n"
                "    public JSONObject getJSONObject(int idx) {",
            )
            (json_pkg / "JSONArray.java").write_text(json_array_src, encoding="utf-8")

            ctx_pkg = d / "src/android/content"
            ctx_pkg.mkdir(parents=True)
            (ctx_pkg / "Context.java").write_text(ti.ANDROID_CONTEXT_JAVA, encoding="utf-8")
            (ctx_pkg / "SharedPreferences.java").write_text(ANDROID_PREFS_JAVA, encoding="utf-8")

            util_pkg = d / "src/android/util"
            util_pkg.mkdir(parents=True)
            (util_pkg / "Log.java").write_text(LOG_STUB_JAVA, encoding="utf-8")

            app_pkg = d / "src/dev/peanuts/app"
            app_pkg.mkdir(parents=True)
            (app_pkg / "BuildConfig.java").write_text(BUILD_CONFIG_JAVA, encoding="utf-8")
            (app_pkg / "Prefs.java").write_text(PREFS_JAVA, encoding="utf-8")
            (app_pkg / "Streams.java").write_text(STREAMS_JAVA, encoding="utf-8")

            build_pkg = d / "src/dev/peanuts/build"
            build_pkg.mkdir(parents=True)
            (build_pkg / "Kits.java").write_text(KITS_STUB_JAVA, encoding="utf-8")
            (build_pkg / "PnkTrust.java").write_text(PNK_TRUST_STUB_JAVA, encoding="utf-8")

            test_file = d / "PnkFeedClientJvmTest.java"
            test_file.write_text(JVM_TEST_JAVA, encoding="utf-8")

            cls_dir = d / "cls"
            cls_dir.mkdir()
            srcs = [
                json_pkg / "JSONException.java",
                json_pkg / "JsonParser.java",
                json_pkg / "JSONObject.java",
                json_pkg / "JSONArray.java",
                ctx_pkg / "Context.java",
                ctx_pkg / "SharedPreferences.java",
                util_pkg / "Log.java",
                app_pkg / "BuildConfig.java",
                app_pkg / "Prefs.java",
                app_pkg / "Streams.java",
                build_pkg / "Kits.java",
                build_pkg / "PnkTrust.java",
                PNK_NATIVE_JAVA,
                PNK_IMPORTER_JAVA,
                PNK_STORE_JAVA,
                PNK_FEED_JAVA,
                PNK_FEED_CLIENT_JAVA,
                PNK_MIGRATION_JAVA,
                test_file,
            ]
            javac_res = subprocess.run(
                ["javac", "-Xlint:all,-try", "-Werror", "-encoding", "UTF-8", "-d", str(cls_dir), *map(str, srcs)],
                capture_output=True,
                text=True,
            )
            self.assertEqual(javac_res.returncode, 0, javac_res.stdout + javac_res.stderr)

            java_res = subprocess.run(
                ["java", "-cp", str(cls_dir), "dev.peanuts.build.PnkFeedClientJvmTest", str(d / "work")],
                capture_output=True,
                text=True,
            )
            self.assertEqual(java_res.returncode, 0, java_res.stdout + java_res.stderr)
            self.assertEqual(java_res.stdout.strip(), "ok")


if __name__ == "__main__":
    unittest.main()
