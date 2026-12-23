"""Offline build for the Readly Infotheque JVM adapter.

Uses only cached compiler/stdlib/org.json artifacts already present on the machine:
  * kotlin-compiler-embeddable + kotlin-stdlib from ~/.gradle/caches
  * org.json classes extracted from the cached Robolectric android-all jar or Android SDK
No network, Gradle, or Android build is invoked.
"""
from __future__ import annotations

import hashlib
import json
import os
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
DOMAIN_DIR = ROOT / "app" / "src" / "main" / "java" / "com" / "example" / "readly" / "domain" / "bookchat"
CLIENT_FILE = ROOT / "app" / "src" / "main" / "java" / "com" / "example" / "readly" / "data" / "ai" / "DeepSeekClient.kt"
ADAPTER_FILE = HERE / "src" / "Adapter.kt"
BUILD_DIR = HERE / "build"
CLASSES_DIR = BUILD_DIR / "classes"
ORGJSON_DIR = BUILD_DIR / "orgjson"
STAMP_FILE = BUILD_DIR / "build-stamp.json"

DOMAIN_FILES = [
    "AskBook.kt",
    "CitationVerifier.kt",
    "PassageSearch.kt",
    "QuoteSelector.kt",
    "TextCoordinates.kt",
]
PROJECT_SOURCES = [DOMAIN_DIR / name for name in DOMAIN_FILES] + [
    DOMAIN_DIR.parent / "infotheque" / "CardCandidate.kt",
    DOMAIN_DIR.parent / "pdf" / "PdfDocumentText.kt",
    DOMAIN_DIR.parent / "pdf" / "PdfBrief.kt",
    CLIENT_FILE.with_name("PdfBriefReply.kt"),
    CLIENT_FILE, ADAPTER_FILE,
]
MAIN_CLASS = "com.example.readly.spike.AdapterKt"


def _jar_files(version_dir: Path) -> list[Path]:
    result = []
    for path in version_dir.rglob("*.jar"):
        name = path.name.lower()
        if name.endswith("-sources.jar") or name.endswith("-javadoc.jar"):
            continue
        result.append(path)
    return sorted(result)


def find_gradle_jar(group: str, artifact: str, preferred: str | None = None) -> Path:
    base = Path.home() / ".gradle" / "caches" / "modules-2" / "files-2.1" / group / artifact
    if not base.is_dir():
        raise FileNotFoundError(f"Missing cached Gradle artifact directory: {base}")
    versions = [d for d in base.iterdir() if d.is_dir()]
    if preferred and (base / preferred).is_dir():
        versions.sort(key=lambda d: (d.name != preferred, d.name), reverse=False)
    else:
        def version_key(path: Path):
            parts = []
            for piece in path.name.split("."):
                parts.append((0, int(piece)) if piece.isdigit() else (1, piece))
            return parts
        versions.sort(key=version_key, reverse=True)
    for version_dir in versions:
        jars = _jar_files(version_dir)
        if jars:
            return jars[0]
    raise FileNotFoundError(f"No cached jar found for {group}:{artifact}")


def find_orgjson_source() -> Path:
    candidates: list[Path] = []
    m2 = Path.home() / ".m2" / "repository" / "org" / "robolectric"
    if m2.is_dir():
        candidates.extend(p for p in m2.rglob("*.jar") if not p.name.endswith(("-sources.jar", "-javadoc.jar")))
    # Fallback: a platform android.jar has stubs only, but can still be used for compilation.
    sdk = Path(os.environ.get("LOCALAPPDATA", "")) / "Android" / "Sdk" / "platforms"
    if sdk.is_dir():
        candidates.extend(sdk.glob("*/android.jar"))
    for candidate in candidates:
        try:
            with zipfile.ZipFile(candidate) as archive:
                names = archive.namelist()
                if "org/json/JSONObject.class" in names:
                    return candidate
        except (OSError, zipfile.BadZipFile):
            continue
    raise FileNotFoundError("No cached jar with org/json/JSONObject.class found (looked in ~/.m2 and Android SDK)")


def extract_orgjson(source_jar: Path) -> None:
    if ORGJSON_DIR.exists():
        shutil.rmtree(ORGJSON_DIR)
    ORGJSON_DIR.mkdir(parents=True, exist_ok=True)
    members = []
    with zipfile.ZipFile(source_jar) as archive:
        for name in archive.namelist():
            if name.startswith("org/json/") and name.endswith(".class"):
                members.append(name)
        if not members:
            raise RuntimeError(f"No org/json classes in {source_jar}")
        for name in members:
            target = ORGJSON_DIR / name
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(archive.read(name))


def _digest_sources() -> str:
    digest = hashlib.sha256()
    for path in PROJECT_SOURCES:
        stat = path.stat()
        digest.update(str(path).encode("utf-8"))
        digest.update(f":{stat.st_size}:{stat.st_mtime_ns}\n".encode("utf-8"))
    return digest.hexdigest()


def resolve_toolchain() -> dict:
    java = shutil.which("java")
    if not java:
        java_home = os.environ.get("JAVA_HOME")
        if java_home:
            candidate = Path(java_home) / "bin" / ("java.exe" if os.name == "nt" else "java")
            if candidate.exists():
                java = str(candidate)
    if not java:
        raise FileNotFoundError("java executable not found")
    compiler = find_gradle_jar("org.jetbrains.kotlin", "kotlin-compiler-embeddable", "2.2.10")
    stdlib = find_gradle_jar("org.jetbrains.kotlin", "kotlin-stdlib", "2.2.10")
    script_runtime = find_gradle_jar("org.jetbrains.kotlin", "kotlin-script-runtime", "2.2.10")
    trove = find_gradle_jar("org.jetbrains.intellij.deps", "trove4j")
    annotations = find_gradle_jar("org.jetbrains", "annotations")
    coroutines = find_gradle_jar("org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm", "1.10.2")
    return {
        "java": java,
        "compiler": compiler,
        "stdlib": stdlib,
        "script_runtime": script_runtime,
        "trove": trove,
        "annotations": annotations,
        "coroutines": coroutines,
    }


def ensure_built(force: bool = False) -> dict:
    if not all(path.exists() for path in PROJECT_SOURCES):
        missing = [str(path) for path in PROJECT_SOURCES if not path.exists()]
        raise FileNotFoundError(f"Missing production/adapter sources: {missing}")
    toolchain = resolve_toolchain()
    digest = _digest_sources()
    stamp = None
    if STAMP_FILE.exists():
        try:
            stamp = json.loads(STAMP_FILE.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError):
            stamp = None
    class_file = CLASSES_DIR / "com" / "example" / "readly" / "spike" / "AdapterKt.class"
    orgjson_ok = (ORGJSON_DIR / "org" / "json" / "JSONObject.class").exists()
    if (
        not force
        and class_file.exists()
        and orgjson_ok
        and stamp
        and stamp.get("digest") == digest
    ):
        return {"built": False, **toolchain}

    orgjson_source = find_orgjson_source()
    extract_orgjson(orgjson_source)
    if CLASSES_DIR.exists():
        shutil.rmtree(CLASSES_DIR)
    CLASSES_DIR.mkdir(parents=True, exist_ok=True)

    compiler_cp = os.pathsep.join(
        str(path)
        for path in [
            toolchain["compiler"],
            toolchain["stdlib"],
            toolchain["script_runtime"],
            toolchain["trove"],
            toolchain["annotations"],
            toolchain["coroutines"],
        ]
    )
    compile_cp = os.pathsep.join(str(path) for path in [toolchain["stdlib"], ORGJSON_DIR])
    command = [
        toolchain["java"],
        "-cp",
        compiler_cp,
        "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
        "-no-stdlib",
        "-no-reflect",
        "-classpath",
        compile_cp,
        "-d",
        str(CLASSES_DIR),
        *[str(path) for path in PROJECT_SOURCES],
    ]
    completed = subprocess.run(command, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if completed.returncode != 0:
        raise RuntimeError(
            "Kotlin compilation failed:\n"
            + f"command: {' '.join(command)}\n"
            + completed.stdout
            + completed.stderr
        )
    stamp = {
        "digest": digest,
        "orgjson": str(orgjson_source),
        "compiler": str(toolchain["compiler"]),
        "stdlib": str(toolchain["stdlib"]),
        "sources": [str(path) for path in PROJECT_SOURCES],
    }
    STAMP_FILE.write_text(json.dumps(stamp, indent=2, ensure_ascii=False), encoding="utf-8")
    return {"built": True, "orgjson_source": str(orgjson_source), **toolchain}


def runtime_classpath(toolchain: dict | None = None) -> str:
    toolchain = toolchain or resolve_toolchain()
    return os.pathsep.join(str(path) for path in [CLASSES_DIR, toolchain["stdlib"], ORGJSON_DIR])


def main(argv: list[str]) -> int:
    force = "--force" in argv
    info = ensure_built(force=force)
    print(f"java={info['java']}")
    print(f"compiler={info['compiler']}")
    print(f"stdlib={info['stdlib']}")
    print(f"classes={CLASSES_DIR}")
    print(f"main={MAIN_CLASS}")
    print(f"runtime_classpath={runtime_classpath(info)}")
    print(f"built_now={info['built']}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
