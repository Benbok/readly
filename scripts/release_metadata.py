#!/usr/bin/env python3
"""Release metadata and verification helpers for Readly.

The Android build remains the source of truth:
- app/build.gradle.kts defaultConfig gives applicationId, versionCode, versionName.
- CHANGELOG.md ## <versionName> gives the Markdown release notes.

This script has no third-party dependencies so it can run both locally and in
GitHub Actions with the stock python3 interpreter.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import re
import sys
from dataclasses import dataclass
from pathlib import Path

VERSION_RE = re.compile(r"^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$")
APPLICATION_ID_RE = re.compile(r"^[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+$")
SHA256_RE = re.compile(r"^[0-9a-f]{64}$")
MAX_VERSION_CODE = 2_100_000_000


class ReleaseMetadataError(RuntimeError):
    """Raised when release inputs or verification evidence are invalid."""


@dataclass(frozen=True)
class VersionInfo:
    application_id: str
    version_code: int
    version_name: str

    @property
    def tag(self) -> str:
        return f"v{self.version_name}"

    @property
    def asset_name(self) -> str:
        return f"Readly-{self.version_name}.apk"


def _read_text(path: str | Path) -> str:
    try:
        text = Path(path).read_text(encoding="utf-8-sig")
    except OSError as exc:
        raise ReleaseMetadataError(f"Cannot read {path}: {exc}") from exc
    return text.replace("\r\n", "\n").replace("\r", "\n")


def _write_text(path: str | Path, content: str) -> None:
    target = Path(path)
    target.parent.mkdir(parents=True, exist_ok=True)
    with target.open("w", encoding="utf-8", newline="\n") as handle:
        handle.write(content)


def _extract_named_block(source: str, block_name: str) -> str:
    """Return the inner text of a single Kotlin DSL block, ignoring comments/strings."""
    pattern = re.compile(rf"\b{re.escape(block_name)}\s*\{{")
    length = len(source)

    # Locate the block header only in real code, never in comments or strings.
    match_starts: list[int] = []
    index = 0
    while index < length:
        if source.startswith("//", index):
            newline = source.find("\n", index)
            if newline == -1:
                break
            index = newline + 1
            continue
        if source.startswith("/*", index):
            comment_end = source.find("*/", index + 2)
            if comment_end == -1:
                raise ReleaseMetadataError(
                    f"Unterminated block comment while locating {block_name}"
                )
            index = comment_end + 2
            continue
        if source.startswith('"""', index):
            triple_end = source.find('"""', index + 3)
            if triple_end == -1:
                raise ReleaseMetadataError(
                    f"Unterminated triple-quoted string while locating {block_name}"
                )
            index = triple_end + 3
            continue
        char = source[index]
        if char in ('"', "'"):
            quote = char
            index += 1
            while index < length:
                if source[index] == "\\":
                    index += 2
                    continue
                if source[index] == quote:
                    index += 1
                    break
                index += 1
            else:
                raise ReleaseMetadataError(
                    f"Unterminated string while locating {block_name}"
                )
            continue
        match = pattern.match(source, index)
        if match:
            match_starts.append(index)
            index = match.end()
            continue
        index += 1

    if len(match_starts) != 1:
        raise ReleaseMetadataError(
            f"Expected exactly one {block_name} block in app/build.gradle.kts, "
            f"found {len(match_starts)}"
        )

    match = pattern.match(source, match_starts[0])
    assert match is not None
    start = match.end() - 1
    depth = 0
    index = start

    while index < length:
        if source.startswith("//", index):
            newline = source.find("\n", index)
            if newline == -1:
                break
            index = newline + 1
            continue

        if source.startswith("/*", index):
            comment_end = source.find("*/", index + 2)
            if comment_end == -1:
                raise ReleaseMetadataError(
                    f"Unterminated block comment while reading {block_name}"
                )
            index = comment_end + 2
            continue

        if source.startswith('"""', index):
            triple_end = source.find('"""', index + 3)
            if triple_end == -1:
                raise ReleaseMetadataError(
                    f"Unterminated triple-quoted string while reading {block_name}"
                )
            index = triple_end + 3
            continue

        char = source[index]
        if char == '"':
            index += 1
            while index < length:
                if source[index] == "\\":
                    index += 2
                    continue
                if source[index] == '"':
                    index += 1
                    break
                index += 1
            else:
                raise ReleaseMetadataError(
                    f"Unterminated string while reading {block_name}"
                )
            continue

        if char == "'":
            index += 1
            while index < length:
                if source[index] == "\\":
                    index += 2
                    continue
                if source[index] == "'":
                    index += 1
                    break
                index += 1
            else:
                raise ReleaseMetadataError(
                    f"Unterminated character literal while reading {block_name}"
                )
            continue

        if char == "{":
            depth += 1
        elif char == "}":
            depth -= 1
            if depth == 0:
                return source[start + 1 : index]
        index += 1

    raise ReleaseMetadataError(f"Unclosed {block_name} block in app/build.gradle.kts")


def _literal_assignment(block: str, prop: str, value_pattern: str, kind: str) -> str:
    pattern = re.compile(
        rf"(?m)^[ \t]*{re.escape(prop)}[ \t]*=[ \t]*{value_pattern}[ \t]*(?://[^\n]*)?$"
    )
    matches = pattern.findall(block)
    if len(matches) == 1:
        return matches[0]

    assignments = re.findall(
        rf"(?m)^[ \t]*{re.escape(prop)}[ \t]*=", block
    )
    if not assignments:
        raise ReleaseMetadataError(
            f"Missing {prop} in app/build.gradle.kts defaultConfig"
        )
    if len(assignments) > 1:
        raise ReleaseMetadataError(
            f"Expected exactly one {prop} in defaultConfig, found {len(assignments)}"
        )
    raise ReleaseMetadataError(
        f"{prop} in defaultConfig must be a literal {kind}"
    )


def parse_gradle(path: str | Path) -> VersionInfo:
    source = _read_text(path)
    block = _extract_named_block(source, "defaultConfig")

    application_id = _literal_assignment(
        block, "applicationId", r'"([^"\n]+)"', "quoted string"
    )
    version_name = _literal_assignment(
        block, "versionName", r'"([^"\n]+)"', "quoted string"
    )
    version_code_text = _literal_assignment(
        block, "versionCode", r"([0-9]+)", "base-10 integer"
    )

    if not APPLICATION_ID_RE.fullmatch(application_id):
        raise ReleaseMetadataError(
            f"Invalid applicationId in defaultConfig: {application_id!r}"
        )
    if not VERSION_RE.fullmatch(version_name):
        raise ReleaseMetadataError(
            f"versionName {version_name!r} must be MAJOR.MINOR.PATCH with no suffix"
        )

    try:
        version_code = int(version_code_text, 10)
    except ValueError as exc:
        raise ReleaseMetadataError(
            f"Invalid versionCode in defaultConfig: {version_code_text!r}"
        ) from exc
    if not 1 <= version_code <= MAX_VERSION_CODE:
        raise ReleaseMetadataError(
            f"versionCode {version_code} must be between 1 and {MAX_VERSION_CODE}"
        )

    return VersionInfo(
        application_id=application_id,
        version_code=version_code,
        version_name=version_name,
    )


_HEADING_RE = re.compile(r"^(#{1,6})[ \t]+(.*?)[ \t]*$")
_FENCE_RE = re.compile(r"^[ \t]{0,3}(`{3,}|~{3,})(.*)$")


def _iter_headings(lines: list[str]):
    fence_char: str | None = None
    fence_len = 0
    for index, line in enumerate(lines):
        fence_match = _FENCE_RE.match(line)
        if fence_char is not None:
            if (
                fence_match
                and fence_match.group(1)[0] == fence_char
                and len(fence_match.group(1)) >= fence_len
                and not fence_match.group(2).strip()
            ):
                fence_char = None
            continue
        if fence_match:
            fence_char = fence_match.group(1)[0]
            fence_len = len(fence_match.group(1))
            continue
        heading_match = _HEADING_RE.match(line)
        if heading_match:
            yield index, len(heading_match.group(1)), heading_match.group(2)


def extract_changelog_notes(changelog_text: str, version: str) -> str:
    """Extract the Markdown body of the exact ## <version> section.

    The heading itself and surrounding blank separator lines are omitted.
    Internal Markdown, blank lines and punctuation are preserved verbatim.
    Headings inside fenced code blocks are ignored.
    """
    normalized = changelog_text.replace("\r\n", "\n").replace("\r", "\n")
    lines = normalized.splitlines()
    headings = list(_iter_headings(lines))

    matches = [
        (index, title)
        for index, level, title in headings
        if level == 2 and title == version
    ]
    if not matches:
        available = [
            title for _, level, title in headings if level == 2
        ]
        found = ", ".join(available) if available else "none"
        raise ReleaseMetadataError(
            f"CHANGELOG.md has no '## {version}' section (found H2: {found})"
        )
    if len(matches) > 1:
        raise ReleaseMetadataError(
            f"CHANGELOG.md has duplicate '## {version}' sections"
        )

    start_index = matches[0][0]
    end_index = len(lines)
    for index, level, _title in headings:
        if index > start_index and level <= 2:
            end_index = index
            break

    body = lines[start_index + 1 : end_index]
    while body and not body[0].strip():
        body.pop(0)
    while body and not body[-1].strip():
        body.pop()

    if not body or not any(line.strip() for line in body):
        raise ReleaseMetadataError(
            f"CHANGELOG.md section '## {version}' is empty"
        )
    return "\n".join(body)


def verify_badging_text(
    badging_text: str,
    expected_package: str,
    expected_version_name: str,
    expected_version_code: int,
) -> None:
    lines = [
        line
        for line in badging_text.replace("\r\n", "\n").splitlines()
        if line.startswith("package:")
    ]
    if len(lines) != 1:
        raise ReleaseMetadataError(
            f"Expected exactly one aapt2 package: line, found {len(lines)}"
        )

    match = re.search(
        r"\bname='([^']*)'\s+versionCode='([^']*)'\s+versionName='([^']*)'",
        lines[0],
    )
    if not match:
        raise ReleaseMetadataError(
            f"Could not parse aapt2 package line: {lines[0]!r}"
        )

    actual_package, actual_code_text, actual_version_name = match.groups()
    try:
        actual_code = int(actual_code_text, 10)
    except ValueError as exc:
        raise ReleaseMetadataError(
            f"Invalid APK versionCode in badging output: {actual_code_text!r}"
        ) from exc

    mismatches: list[str] = []
    if actual_package != expected_package:
        mismatches.append(
            f"package expected {expected_package!r}, got {actual_package!r}"
        )
    if actual_version_name != expected_version_name:
        mismatches.append(
            f"versionName expected {expected_version_name!r}, "
            f"got {actual_version_name!r}"
        )
    if actual_code != expected_version_code:
        mismatches.append(
            f"versionCode expected {expected_version_code}, got {actual_code}"
        )
    if mismatches:
        raise ReleaseMetadataError("APK manifest mismatch: " + "; ".join(mismatches))


def normalize_sha256(value: str) -> str:
    cleaned = re.sub(r"[\s:]", "", value.strip()).lower()
    if not SHA256_RE.fullmatch(cleaned):
        raise ReleaseMetadataError(
            f"Expected a 64-hex SHA-256 fingerprint, got {value!r}"
        )
    return cleaned


def verify_signer_text(signer_text: str, expected_sha256: str) -> str:
    expected = normalize_sha256(expected_sha256)
    if "DOES NOT VERIFY" in signer_text:
        raise ReleaseMetadataError("apksigner reported DOES NOT VERIFY")

    signers: dict[int, str] = {}
    for line in signer_text.replace("\r\n", "\n").splitlines():
        match = re.match(
            r"^Signer #([0-9]+) certificate SHA-256 digest:[ \t]*([0-9A-Fa-f:]+)[ \t]*$",
            line,
        )
        if not match:
            continue
        number = int(match.group(1), 10)
        if number in signers:
            raise ReleaseMetadataError(
                f"Duplicate Signer #{number} certificate digest in apksigner output"
            )
        signers[number] = normalize_sha256(match.group(2))

    if len(signers) != 1 or 1 not in signers:
        raise ReleaseMetadataError(
            "Expected exactly one APK signer (Signer #1) with a SHA-256 digest, "
            f"found {len(signers)}"
        )

    actual = signers[1]
    if actual != expected:
        raise ReleaseMetadataError(
            f"APK signer SHA-256 mismatch: expected {expected}, got {actual}"
        )
    return actual


def verify_release_data(
    release_data: object,
    repository: str,
    tag: str,
    asset_name: str,
    asset_sha256: str,
    notes_text: str,
) -> dict[str, object]:
    if not isinstance(release_data, dict):
        raise ReleaseMetadataError("Release readback JSON must be an object")

    expected_sha = normalize_sha256(asset_sha256)

    if release_data.get("tag_name") != tag:
        raise ReleaseMetadataError(
            f"Release tag expected {tag!r}, got {release_data.get('tag_name')!r}"
        )
    if release_data.get("draft") is not False:
        raise ReleaseMetadataError("Published release readback has draft != false")
    if release_data.get("prerelease") is not False:
        raise ReleaseMetadataError(
            "Published release readback has prerelease != false"
        )
    if not release_data.get("published_at"):
        raise ReleaseMetadataError("Published release readback has no published_at")

    expected_html = f"https://github.com/{repository}/releases/tag/{tag}"
    if release_data.get("html_url") != expected_html:
        raise ReleaseMetadataError(
            f"Release html_url expected {expected_html!r}, "
            f"got {release_data.get('html_url')!r}"
        )

    body = release_data.get("body")
    if not isinstance(body, str):
        raise ReleaseMetadataError("Published release readback has no Markdown body")
    body_normalized = body.replace("\r\n", "\n").replace("\r", "\n").rstrip("\n")
    notes_normalized = (
        notes_text.replace("\r\n", "\n").replace("\r", "\n").rstrip("\n")
    )
    if body_normalized != notes_normalized:
        raise ReleaseMetadataError(
            "Published release body does not match CHANGELOG.md notes exactly"
        )

    assets = release_data.get("assets")
    if not isinstance(assets, list) or any(not isinstance(asset, dict) for asset in assets):
        raise ReleaseMetadataError("Release assets must be a list of objects")
    names = [asset.get("name") for asset in assets]
    if names.count(asset_name) != 1 or names.count("readly-update.json") > 1 or any(
        name not in (asset_name, "readly-update.json") for name in names
    ):
        raise ReleaseMetadataError("Unexpected release asset names")
    asset = next(asset for asset in assets if asset.get("name") == asset_name)
    if not isinstance(asset, dict):
        raise ReleaseMetadataError("Release asset readback is not an object")
    if asset.get("name") != asset_name:
        raise ReleaseMetadataError(
            f"Release asset name expected {asset_name!r}, got {asset.get('name')!r}"
        )
    if asset.get("state") != "uploaded":
        raise ReleaseMetadataError(
            f"Release asset state expected 'uploaded', got {asset.get('state')!r}"
        )
    size = asset.get("size")
    if not isinstance(size, int) or size <= 0:
        raise ReleaseMetadataError(
            f"Release asset size must be a positive integer, got {size!r}"
        )

    expected_digest = f"sha256:{expected_sha}"
    if asset.get("digest") != expected_digest:
        raise ReleaseMetadataError(
            f"Release asset digest expected {expected_digest!r}, "
            f"got {asset.get('digest')!r}"
        )

    expected_download = (
        f"https://github.com/{repository}/releases/download/{tag}/{asset_name}"
    )
    if asset.get("browser_download_url") != expected_download:
        raise ReleaseMetadataError(
            f"Release asset download URL expected {expected_download!r}, "
            f"got {asset.get('browser_download_url')!r}"
        )

    return {
        "tag": tag,
        "asset_name": asset_name,
        "asset_digest": expected_digest,
        "size": size,
        "html_url": expected_html,
    }


def _append_github_output(path: str, values: dict[str, str]) -> None:
    target = Path(path)
    target.parent.mkdir(parents=True, exist_ok=True)
    with target.open("a", encoding="utf-8", newline="\n") as handle:
        for key, value in values.items():
            if "\n" in value or "\r" in value:
                raise ReleaseMetadataError(
                    f"GitHub output {key} must be a single line"
                )
            handle.write(f"{key}={value}\n")


def _require_nonempty(value: str, name: str) -> str:
    if value is None or not value.strip():
        raise ReleaseMetadataError(f"{name} is empty")
    return value.strip()


def command_metadata(args: argparse.Namespace) -> int:
    info = parse_gradle(args.gradle)
    changelog_text = _read_text(args.changelog)
    notes = extract_changelog_notes(changelog_text, info.version_name)
    _write_text(args.notes_file, notes + "\n")

    outputs = {
        "version": info.version_name,
        "version_code": str(info.version_code),
        "tag": info.tag,
        "asset_name": info.asset_name,
        "application_id": info.application_id,
    }
    if args.github_output:
        _append_github_output(args.github_output, outputs)

    for key, value in outputs.items():
        print(f"{key}={value}")
    print(f"notes_file={args.notes_file} ({len(notes)} chars)")
    return 0


def command_check_version_code(args: argparse.Namespace) -> int:
    current = parse_gradle(args.current)
    previous = parse_gradle(args.previous)
    if current.version_code <= previous.version_code:
        raise ReleaseMetadataError(
            f"versionCode {current.version_code} must be greater than "
            f"{args.previous_label} ({previous.version_code})"
        )
    if tuple(map(int, current.version_name.split("."))) <= tuple(map(int, previous.version_name.split("."))):
        raise ReleaseMetadataError(f"versionName must increase (previous: {previous.version_name})")
    if current.application_id != previous.application_id:
        raise ReleaseMetadataError("applicationId must remain unchanged for in-place updates")
    print(
        f"versionCode {current.version_code} > {args.previous_label} "
        f"({previous.version_code})"
    )
    return 0


def command_verify_badging(args: argparse.Namespace) -> int:
    verify_badging_text(
        _read_text(args.file),
        expected_package=args.expected_package,
        expected_version_name=args.expected_version_name,
        expected_version_code=args.expected_version_code,
    )
    print(
        f"APK manifest verified: {args.expected_package} "
        f"{args.expected_version_name} ({args.expected_version_code})"
    )
    return 0


def command_verify_signer(args: argparse.Namespace) -> int:
    signer = verify_signer_text(_read_text(args.file), args.expected_sha256)
    print(f"APK signer verified: {signer}")
    return 0


def command_verify_release(args: argparse.Namespace) -> int:
    try:
        release_data = json.loads(_read_text(args.release_json))
    except json.JSONDecodeError as exc:
        raise ReleaseMetadataError(
            f"Release readback is not valid JSON: {exc}"
        ) from exc
    notes_text = _read_text(args.notes_file)
    summary = verify_release_data(
        release_data,
        repository=args.repository,
        tag=args.tag,
        asset_name=args.asset_name,
        asset_sha256=args.asset_sha256,
        notes_text=notes_text,
    )
    print(
        f"Release verified: {summary['html_url']} "
        f"asset={summary['asset_name']} digest={summary['asset_digest']} "
        f"size={summary['size']}"
    )
    return 0


def command_update_manifest(args: argparse.Namespace) -> int:
    info = parse_gradle(args.gradle)
    apk = Path(args.apk)
    size = apk.stat().st_size
    if apk.name != info.asset_name or not 0 < size <= 150 * 1024 * 1024:
        raise ReleaseMetadataError("APK name or size is incompatible with in-app updates")
    with apk.open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
    notes = _read_text(args.notes_file).rstrip("\n")
    if not notes.strip():
        raise ReleaseMetadataError("Release notes are empty")
    manifest = {
        "tag_name": info.tag, "draft": False, "prerelease": False, "body": notes,
        "assets": [{"name": info.asset_name, "state": "uploaded", "size": size,
                    "digest": f"sha256:{digest}", "browser_download_url":
                    f"https://github.com/{args.repository}/releases/download/{info.tag}/{info.asset_name}"}],
    }
    _write_text(args.output, json.dumps(manifest, ensure_ascii=False) + "\n")
    return 0


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="Readly release metadata and verification helpers"
    )
    subparsers = parser.add_subparsers(dest="command", required=True)

    metadata = subparsers.add_parser(
        "metadata", help="Read version and CHANGELOG notes; write outputs"
    )
    metadata.add_argument("--gradle", default="app/build.gradle.kts")
    metadata.add_argument("--changelog", default="CHANGELOG.md")
    metadata.add_argument("--notes-file", required=True)
    metadata.add_argument("--github-output")
    metadata.set_defaults(func=command_metadata)

    check_code = subparsers.add_parser(
        "check-version-code",
        help="Require current versionCode to be greater than a previous build file",
    )
    check_code.add_argument("--current", required=True)
    check_code.add_argument("--previous", required=True)
    check_code.add_argument("--previous-label", default="previous release")
    check_code.set_defaults(func=command_check_version_code)

    badging = subparsers.add_parser(
        "verify-badging", help="Verify aapt2 dump badging package and version"
    )
    badging.add_argument("--file", required=True)
    badging.add_argument("--expected-package", required=True)
    badging.add_argument("--expected-version-name", required=True)
    badging.add_argument("--expected-version-code", required=True, type=int)
    badging.set_defaults(func=command_verify_badging)

    signer = subparsers.add_parser(
        "verify-signer", help="Verify apksigner certificate SHA-256 pin"
    )
    signer.add_argument("--file", required=True)
    signer.add_argument("--expected-sha256", required=True)
    signer.set_defaults(func=command_verify_signer)

    release = subparsers.add_parser(
        "verify-release", help="Verify published GitHub release readback JSON"
    )
    release.add_argument("--release-json", required=True)
    release.add_argument("--repository", required=True)
    release.add_argument("--tag", required=True)
    release.add_argument("--asset-name", required=True)
    release.add_argument("--asset-sha256", required=True)
    release.add_argument("--notes-file", required=True)
    release.set_defaults(func=command_verify_release)

    manifest = subparsers.add_parser("update-manifest", help="Write the public fallback update metadata")
    manifest.add_argument("--gradle", default="app/build.gradle.kts")
    manifest.add_argument("--repository", required=True)
    manifest.add_argument("--apk", required=True)
    manifest.add_argument("--notes-file", required=True)
    manifest.add_argument("--output", required=True)
    manifest.set_defaults(func=command_update_manifest)

    return parser


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    try:
        return int(args.func(args))
    except ReleaseMetadataError as exc:
        print(f"error: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
