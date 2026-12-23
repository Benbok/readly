#!/usr/bin/env python3
"""Tests for scripts/release_metadata.py."""

from __future__ import annotations

import argparse
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT_DIR = Path(__file__).resolve().parent
REPO_ROOT = SCRIPT_DIR.parent
SCRIPT = SCRIPT_DIR / "release_metadata.py"
sys.path.insert(0, str(SCRIPT_DIR))

import release_metadata as metadata  # noqa: E402


GRADLE_FIXTURE = """\
plugins { id("com.android.application") }

android {
    namespace = "com.example.readly"
    defaultConfig {
        applicationId = "com.example.readly"
        minSdk = 34
        targetSdk = 37
        versionCode = 7
        versionName = "2.3.4"
    }
    buildTypes {
        release {
            versionCode = 999 // outside defaultConfig must be ignored
        }
    }
}
"""

CHANGELOG_FIXTURE = """\
# История изменений Readly

## 2.3.4

- Added **Markdown** [link](https://example.com) and `code`.
- Kept a trailing dot.

  Continuation paragraph.

```markdown
## 9.9.9
not a heading
```

## 2.3.3

- Older note.
"""


def _badging(package="com.example.readly", code="7", version="2.3.4"):
    return (
        f"package: name='{package}' versionCode='{code}' versionName='{version}' "
        "platformBuildVersionName='17' platformBuildVersionCode='37' "
        "compileSdkVersion='37' compileSdkVersionCodename='17'\n"
        "minSdkVersion:'34'\n"
        "targetSdkVersion:'37'\n"
    )


SIGNER_FIXTURE = """\
Verifies
Verified using v2 scheme (APK Signature Scheme v2): true
Verified using v3 scheme (APK Signature Scheme v3): true
Number of signers: 1
Signer #1 certificate DN: CN=Readly Release
Signer #1 certificate SHA-256 digest: {digest}
Signer #1 certificate SHA-1 digest: 45989dc9ad8728c2aa9a82fa55503e34a8879374
"""


SHA_A = "ab" * 32
SHA_B = "cd" * 32


def _release_fixture(
    tag="v2.3.4",
    asset_name="Readly-2.3.4.apk",
    digest=SHA_A,
    body="- one\n",
):
    return {
        "tag_name": tag,
        "name": f"Readly {tag.lstrip('v')}",
        "draft": False,
        "prerelease": False,
        "published_at": "2026-12-23T10:00:00Z",
        "html_url": f"https://github.com/Benbok/readly/releases/tag/{tag}",
        "body": body,
        "assets": [
            {
                "name": asset_name,
                "state": "uploaded",
                "size": 123456,
                "digest": f"sha256:{digest}",
                "browser_download_url": (
                    f"https://github.com/Benbok/readly/releases/download/"
                    f"{tag}/{asset_name}"
                ),
            }
        ],
    }


class ParseGradleTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.path = Path(self.temp.name) / "build.gradle.kts"
        self.path.write_text(GRADLE_FIXTURE, encoding="utf-8")

    def test_parses_default_config_only(self):
        info = metadata.parse_gradle(self.path)
        self.assertEqual(info.application_id, "com.example.readly")
        self.assertEqual(info.version_code, 7)
        self.assertEqual(info.version_name, "2.3.4")
        self.assertEqual(info.tag, "v2.3.4")
        self.assertEqual(info.asset_name, "Readly-2.3.4.apk")

    def test_handles_braces_and_comments_outside_default_config(self):
        self.path.write_text(
            """\
android {
  // defaultConfig { versionCode = 1 versionName = "0.0.1" }
  /* defaultConfig { versionCode = 2 } */
  buildTypes { release { versionName = "9.9.9" } }
  defaultConfig {
    applicationId = "com.example.readly"
    versionCode = 42 // comment
    versionName = "1.0.0"
  }
}
""",
            encoding="utf-8",
        )
        info = metadata.parse_gradle(self.path)
        self.assertEqual(info.version_code, 42)
        self.assertEqual(info.version_name, "1.0.0")

    def test_rejects_missing_or_duplicate_default_config(self):
        self.path.write_text("android { buildTypes { } }\n", encoding="utf-8")
        with self.assertRaisesRegex(metadata.ReleaseMetadataError, "defaultConfig"):
            metadata.parse_gradle(self.path)

        self.path.write_text(
            "android { defaultConfig { } defaultConfig { } }\n", encoding="utf-8"
        )
        with self.assertRaisesRegex(metadata.ReleaseMetadataError, "exactly one"):
            metadata.parse_gradle(self.path)

    def test_rejects_non_literal_version_name_and_bad_version(self):
        self.path.write_text(
            """\
android { defaultConfig {
  applicationId = "com.example.readly"
  versionCode = 1
  versionName = computeVersion()
} }
""",
            encoding="utf-8",
        )
        with self.assertRaisesRegex(metadata.ReleaseMetadataError, "literal"):
            metadata.parse_gradle(self.path)

        self.path.write_text(
            """\
android { defaultConfig {
  applicationId = "com.example.readly"
  versionCode = 1
  versionName = "1.2.0-rc1"
} }
""",
            encoding="utf-8",
        )
        with self.assertRaisesRegex(metadata.ReleaseMetadataError, "MAJOR.MINOR.PATCH"):
            metadata.parse_gradle(self.path)

    def test_rejects_out_of_range_version_code(self):
        self.path.write_text(
            """\
android { defaultConfig {
  applicationId = "com.example.readly"
  versionCode = 0
  versionName = "1.2.0"
} }
""",
            encoding="utf-8",
        )
        with self.assertRaisesRegex(metadata.ReleaseMetadataError, "versionCode"):
            metadata.parse_gradle(self.path)


class ChangelogTests(unittest.TestCase):
    def test_extracts_exact_markdown_body(self):
        notes = metadata.extract_changelog_notes(CHANGELOG_FIXTURE, "2.3.4")
        self.assertEqual(
            notes,
            "\n".join(
                [
                    "- Added **Markdown** [link](https://example.com) and `code`.",
                    "- Kept a trailing dot.",
                    "",
                    "  Continuation paragraph.",
                    "",
                    "```markdown",
                    "## 9.9.9",
                    "not a heading",
                    "```",
                ]
            ),
        )

    def test_ignores_fenced_h2_and_handles_last_section(self):
        notes = metadata.extract_changelog_notes(CHANGELOG_FIXTURE, "2.3.3")
        self.assertEqual(notes, "- Older note.")

    def test_requires_exact_heading_and_single_match(self):
        with self.assertRaisesRegex(metadata.ReleaseMetadataError, "no '## 9.9.9'"):
            metadata.extract_changelog_notes(CHANGELOG_FIXTURE, "9.9.9")

        duplicate = "## 1.0.0\n\n- a\n\n## 1.0.0\n\n- b\n"
        with self.assertRaisesRegex(metadata.ReleaseMetadataError, "duplicate"):
            metadata.extract_changelog_notes(duplicate, "1.0.0")

    def test_rejects_empty_section(self):
        with self.assertRaisesRegex(metadata.ReleaseMetadataError, "empty"):
            metadata.extract_changelog_notes("## 1.0.0\n\n## 1.1.0\n- b\n", "1.0.0")


class BadgingTests(unittest.TestCase):
    def test_accepts_matching_badging(self):
        metadata.verify_badging_text(_badging(), "com.example.readly", "2.3.4", 7)

    def test_rejects_mismatched_values(self):
        with self.assertRaisesRegex(metadata.ReleaseMetadataError, "package expected"):
            metadata.verify_badging_text(_badging(), "com.example.other", "2.3.4", 7)
        with self.assertRaisesRegex(metadata.ReleaseMetadataError, "versionName expected"):
            metadata.verify_badging_text(_badging(), "com.example.readly", "2.3.5", 7)
        with self.assertRaisesRegex(metadata.ReleaseMetadataError, "versionCode expected"):
            metadata.verify_badging_text(_badging(), "com.example.readly", "2.3.4", 8)

    def test_rejects_missing_or_duplicate_package_line(self):
        with self.assertRaisesRegex(metadata.ReleaseMetadataError, "exactly one"):
            metadata.verify_badging_text("minSdkVersion:'34'\n", "com.example.readly", "2.3.4", 7)
        with self.assertRaisesRegex(metadata.ReleaseMetadataError, "exactly one"):
            metadata.verify_badging_text(_badging() + _badging(), "com.example.readly", "2.3.4", 7)


class SignerTests(unittest.TestCase):
    def test_accepts_expected_signer_with_colons_and_uppercase(self):
        expected = ":".join(SHA_A.upper()[i : i + 2] for i in range(0, 64, 2))
        actual = metadata.verify_signer_text(
            SIGNER_FIXTURE.format(digest=SHA_A), expected
        )
        self.assertEqual(actual, SHA_A)

    def test_rejects_wrong_signer(self):
        with self.assertRaisesRegex(metadata.ReleaseMetadataError, "mismatch"):
            metadata.verify_signer_text(
                SIGNER_FIXTURE.format(digest=SHA_A), SHA_B
            )

    def test_rejects_multiple_or_missing_signers_and_failed_verify(self):
        two_signers = (
            SIGNER_FIXTURE.format(digest=SHA_A)
            + f"Signer #2 certificate SHA-256 digest: {SHA_A}\n"
        )
        with self.assertRaisesRegex(metadata.ReleaseMetadataError, "exactly one"):
            metadata.verify_signer_text(two_signers, SHA_A)
        with self.assertRaisesRegex(metadata.ReleaseMetadataError, "exactly one"):
            metadata.verify_signer_text("Verifies\n", SHA_A)
        with self.assertRaisesRegex(metadata.ReleaseMetadataError, "DOES NOT VERIFY"):
            metadata.verify_signer_text("DOES NOT VERIFY\n", SHA_A)
        with self.assertRaisesRegex(metadata.ReleaseMetadataError, "SHA-256"):
            metadata.verify_signer_text(SIGNER_FIXTURE.format(digest=SHA_A), "not-a-sha")


class VersionCodeTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)

    def _gradle(self, name, code):
        path = self.root / name
        path.write_text(
            GRADLE_FIXTURE.replace("versionCode = 7", f"versionCode = {code}", 1),
            encoding="utf-8",
        )
        return path

    def test_command_accepts_increasing_and_rejects_equal_or_lower(self):
        current = self._gradle("current.gradle.kts", 8)
        previous = self._gradle("previous.gradle.kts", 7)
        previous.write_text(GRADLE_FIXTURE.replace('versionName = "2.3.4"', 'versionName = "2.3.3"'), encoding="utf-8")
        args = metadata.build_parser().parse_args(
            [
                "check-version-code",
                "--current",
                str(current),
                "--previous",
                str(previous),
                "--previous-label",
                "v2.3.3",
            ]
        )
        self.assertEqual(args.func(args), 0)
        previous.write_text(GRADLE_FIXTURE, encoding="utf-8")
        with self.assertRaisesRegex(metadata.ReleaseMetadataError, "versionName must increase"):
            args.func(args)

        for code in (7, 6):
            current = self._gradle("current.gradle.kts", code)
            with self.assertRaisesRegex(metadata.ReleaseMetadataError, "must be greater"):
                metadata.command_check_version_code(
                    argparse.Namespace(
                        current=str(current),
                        previous=str(previous),
                        previous_label="v2.3.3",
                    )
                )


class ReleaseReadbackTests(unittest.TestCase):
    def _verify(self, release, notes="- one\n", sha=SHA_A):
        return metadata.verify_release_data(
            release,
            repository="Benbok/readly",
            tag="v2.3.4",
            asset_name="Readly-2.3.4.apk",
            asset_sha256=sha,
            notes_text=notes,
        )

    def test_accepts_valid_release(self):
        summary = self._verify(_release_fixture(body="- one\n"))
        self.assertEqual(summary["asset_digest"], f"sha256:{SHA_A}")
        self.assertEqual(summary["asset_name"], "Readly-2.3.4.apk")

    def test_rejects_draft_prerelease_wrong_url_and_notes(self):
        for field, value in (
            ("draft", True),
            ("prerelease", True),
            ("published_at", None),
            ("html_url", "https://github.com/Benbok/readly/releases/tag/v0.0.1"),
        ):
            release = _release_fixture(body="- one\n")
            release[field] = value
            with self.assertRaises(metadata.ReleaseMetadataError):
                self._verify(release, notes="- one\n")

        release = _release_fixture(body="- different\n")
        with self.assertRaisesRegex(metadata.ReleaseMetadataError, "body"):
            self._verify(release, notes="- one\n")

    def test_rejects_bad_asset_digest_name_state_and_count(self):
        release = _release_fixture(digest=SHA_B)
        with self.assertRaisesRegex(metadata.ReleaseMetadataError, "digest"):
            self._verify(release)

        release = _release_fixture(asset_name="Readly-other.apk")
        with self.assertRaisesRegex(metadata.ReleaseMetadataError, "asset name"):
            self._verify(release)

        release = _release_fixture()
        release["assets"][0]["state"] = "starter"
        with self.assertRaisesRegex(metadata.ReleaseMetadataError, "state"):
            self._verify(release)

        release = _release_fixture()
        release["assets"].append(dict(release["assets"][0]))
        with self.assertRaisesRegex(metadata.ReleaseMetadataError, "asset names"):
            self._verify(release)

        release = _release_fixture()
        release["assets"][0]["size"] = 0
        with self.assertRaisesRegex(metadata.ReleaseMetadataError, "size"):
            self._verify(release)


class CliTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        (self.root / "build.gradle.kts").write_text(GRADLE_FIXTURE, encoding="utf-8")
        (self.root / "CHANGELOG.md").write_text(CHANGELOG_FIXTURE, encoding="utf-8")

    def test_update_manifest_matches_the_actual_apk_and_notes(self):
        import hashlib

        apk = self.root / "Readly-2.3.4.apk"
        apk.write_bytes(b"test APK bytes")
        notes = self.root / "notes.md"
        notes.write_text("- Новая версия\n", encoding="utf-8")
        output = self.root / "readly-update.json"
        code = metadata.main([
            "update-manifest", "--gradle", str(self.root / "build.gradle.kts"),
            "--repository", "Benbok/readly", "--apk", str(apk),
            "--notes-file", str(notes), "--output", str(output),
        ])
        self.assertEqual(code, 0)
        manifest = json.loads(output.read_text(encoding="utf-8"))
        self.assertEqual(manifest["tag_name"], "v2.3.4")
        self.assertEqual(manifest["body"], "- Новая версия")
        self.assertIs(manifest["draft"], False)
        self.assertEqual(manifest["assets"], [{
            "name": apk.name, "size": apk.stat().st_size, "state": "uploaded",
            "digest": "sha256:" + hashlib.sha256(apk.read_bytes()).hexdigest(),
            "browser_download_url": "https://github.com/Benbok/readly/releases/download/v2.3.4/Readly-2.3.4.apk",
        }])

    def test_metadata_command_writes_notes_and_github_output(self):
        notes_file = self.root / "out" / "release-notes.md"
        output_file = self.root / "github-output.txt"
        result = subprocess.run(
            [
                sys.executable,
                str(SCRIPT),
                "metadata",
                "--gradle",
                str(self.root / "build.gradle.kts"),
                "--changelog",
                str(self.root / "CHANGELOG.md"),
                "--notes-file",
                str(notes_file),
                "--github-output",
                str(output_file),
            ],
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("version=2.3.4", result.stdout)
        self.assertEqual(
            output_file.read_text(encoding="utf-8").splitlines(),
            [
                "version=2.3.4",
                "version_code=7",
                "tag=v2.3.4",
                "asset_name=Readly-2.3.4.apk",
                "application_id=com.example.readly",
            ],
        )
        notes = notes_file.read_text(encoding="utf-8")
        self.assertTrue(notes.startswith("- Added **Markdown**"))
        self.assertNotIn("## 2.3.4", notes)
        self.assertTrue(notes.endswith("\n"))

    def test_metadata_command_fails_without_changelog_section(self):
        changelog = self.root / "CHANGELOG.md"
        changelog.write_text("# Changelog\n\n## 9.9.9\n- old\n", encoding="utf-8")
        result = subprocess.run(
            [
                sys.executable,
                str(SCRIPT),
                "metadata",
                "--gradle",
                str(self.root / "build.gradle.kts"),
                "--changelog",
                str(changelog),
                "--notes-file",
                str(self.root / "notes.md"),
            ],
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(result.returncode, 1)
        self.assertIn("2.3.4", result.stderr)
        self.assertFalse((self.root / "notes.md").exists())

    def test_verify_release_cli_accepts_readback_json(self):
        release_json = self.root / "release.json"
        release_json.write_text(
            json.dumps(_release_fixture(body="- one\n")), encoding="utf-8"
        )
        notes = self.root / "notes.md"
        notes.write_text("- one\n", encoding="utf-8")
        result = subprocess.run(
            [
                sys.executable,
                str(SCRIPT),
                "verify-release",
                "--release-json",
                str(release_json),
                "--repository",
                "Benbok/readly",
                "--tag",
                "v2.3.4",
                "--asset-name",
                "Readly-2.3.4.apk",
                "--asset-sha256",
                SHA_A,
                "--notes-file",
                str(notes),
            ],
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn(f"sha256:{SHA_A}", result.stdout)

    def test_repository_metadata_is_valid(self):
        result = subprocess.run(
            [
                sys.executable,
                str(SCRIPT),
                "metadata",
                "--gradle",
                str(REPO_ROOT / "app" / "build.gradle.kts"),
                "--changelog",
                str(REPO_ROOT / "CHANGELOG.md"),
                "--notes-file",
                str(self.root / "real-notes.md"),
            ],
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("version=", result.stdout)
        self.assertIn("version_code=", result.stdout)
        self.assertGreater((self.root / "real-notes.md").stat().st_size, 0)


if __name__ == "__main__":
    unittest.main()
