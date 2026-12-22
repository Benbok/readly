"""Python-callable bridge to the offline Readly Infotheque JVM adapter.

Public API:
    bridge(document: dict) -> dict

`document` matches the JSON stdin contract:
    {
      "chapters": [str, ...],                       # 1-based chapter numbers externally
      "cases": [{
          "id": str,
          "chapter": int,                           # 1-based chapter containing selection
          "selection": str,
          "question": str,
          "skipped": [int, ...],                    # 1-based chapters excluded from coverage
          "probes": [[{"fragmentId": str, "quote": str}, ...], ...]  # optional
          "replies": [...]                          # optional DeepSeekClient parser probes
      }, ...],
      "visibility": [{                              # optional
          "chapter": int,
          "skipped": [int, ...],
          "through": {"chapter": int, "offset": int},
          "sources": [{"chapter": int, "start": int, "end": int}, ...]
      }, ...]
    }

The returned dict is the adapter's stdout JSON object:
    {
      "cases": [{
          "id": str,
          "fragments": [{"id", "text", "chapter", "start", "end"}, ...],
          "payload": object | null,
          "error": str,                             # only when preparation/transport refused
          "probes": [null | [{"chapter", "start", "end"}, ...], ...],  # same order as input
          "parse": [...]                            # only when input case had "replies"
      }, ...],
      "checks": {
          "ok": bool,
          "scope": {case_id: {...}},
          "oversize": {case_id: {...}},
          "payload": {case_id: {...}},
          "probes": {case_id: [...]}
      },
      "visibility": [bool, ...]                     # same order as input visibility checks
    }

The bridge only runs local cached Java/Kotlin artifacts. It uses no network, socket, or API key.
"""
from __future__ import annotations

import importlib.util
import json
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
JVM_DIR = HERE / "jvm"
_BUILD_MODULE = None


def _load_build_module():
    global _BUILD_MODULE
    if _BUILD_MODULE is None:
        build_path = JVM_DIR / "build.py"
        if not build_path.is_file():
            raise FileNotFoundError(f"Missing JVM build helper: {build_path}")
        spec = importlib.util.spec_from_file_location("_infotheque_jvm_build", build_path)
        if spec is None or spec.loader is None:
            raise RuntimeError(f"Cannot load {build_path}")
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        _BUILD_MODULE = module
    return _BUILD_MODULE


def bridge(document: dict) -> dict:
    """Run one batch document through the production Kotlin domain + DeepSeekClient stub."""
    if not isinstance(document, dict):
        raise TypeError("document must be a dict")
    build = _load_build_module()
    info = build.ensure_built()
    classpath = build.runtime_classpath(info)
    request = json.dumps(document, ensure_ascii=False).encode("utf-8")
    completed = subprocess.run(
        [info["java"], "-cp", classpath, build.MAIN_CLASS],
        input=request,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        check=False,
    )
    if completed.returncode != 0:
        stderr = completed.stderr.decode("utf-8", errors="replace")
        stdout = completed.stdout.decode("utf-8", errors="replace")
        raise RuntimeError(
            f"JVM adapter exited with {completed.returncode}\nstdout:\n{stdout}\nstderr:\n{stderr}"
        )
    try:
        return json.loads(completed.stdout.decode("utf-8"))
    except json.JSONDecodeError as exc:
        raise RuntimeError(
            "JVM adapter produced invalid JSON: "
            + completed.stdout.decode("utf-8", errors="replace")
        ) from exc


def main() -> int:
    document = json.loads(sys.stdin.buffer.read().decode("utf-8"))
    result = bridge(document)
    sys.stdout.buffer.write(json.dumps(result, ensure_ascii=False).encode("utf-8") + b"\n")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
