"""Independent smoke verifier for the offline Readly Infotheque JVM bridge.

Run from anywhere:
    python spikes/infotheque/jvm/smoke.py

It calls jvm.bridge(document) and a CLI subprocess, and checks the outputs against
an independent Python model of the contracted selection/scope rules, UTF-16 offsets,
production payload shape, CitationVerifier probes, ScopePolicy visibility, oversize
refusals, and the production DeepSeekClient reply parser.
"""
from __future__ import annotations

import json
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
INFOTHEQUE = HERE.parent
sys.path.insert(0, str(INFOTHEQUE))
import jvm  # noqa: E402

SEL_SUFFIX = (
    "\n\nThe fragment with id f0 is the reader's selection and the focus of the question. "
    "The remaining fragments are confirmed reading in book order and may contain gaps or repeat the selection. "
    "Do not infer events across gaps. For an isolated word, explain its meaning in this book context."
)


def u16(text: str) -> int:
    return len(text.encode("utf-16-le")) // 2


def expected_fragments(chapters, chapter, selection, skipped):
    idx = chapters[chapter - 1].index(selection)
    assert chapters[chapter - 1].count(selection) == 1
    start = u16(chapters[chapter - 1][:idx])
    out = [{
        "id": "f0",
        "text": selection,
        "chapter": chapter,
        "start": start,
        "end": start + u16(selection),
    }]
    for number in range(1, chapter + 1):
        if number in skipped:
            continue
        text = chapters[number - 1]
        if text.strip() == "":
            continue
        out.append({
            "id": f"f{len(out)}",
            "text": text,
            "chapter": number,
            "start": 0,
            "end": u16(text),
        })
    return out


def check_payload(case, row, chapters):
    payload = row["payload"]
    assert isinstance(payload, dict), (case["id"], "payload missing")
    assert set(payload) == {
        "model", "messages", "response_format", "thinking", "stream", "temperature", "max_tokens",
    }
    assert payload["model"] == "deepseek-flash"
    assert payload["response_format"] == {"type": "json_object"}
    assert payload["thinking"] == {"type": "disabled"}
    assert payload["stream"] is False
    assert payload["temperature"] == 0
    assert payload["max_tokens"] == 4096
    messages = payload["messages"]
    assert isinstance(messages, list) and len(messages) == 2
    assert messages[0]["role"] == "system"
    assert messages[0]["content"].startswith("You are a friend who is reading this book")
    assert messages[0]["content"].endswith(SEL_SUFFIX)
    assert messages[1]["role"] == "user"
    user_raw = messages[1]["content"]
    assert isinstance(user_raw, str)
    user = json.loads(user_raw)
    bounded_question = case["question"].strip()[:1000]
    assert set(user) == {"question", "fragments"}
    assert user["question"] == bounded_question
    assert user["fragments"] == [{"id": f["id"], "text": f["text"]} for f in row["fragments"]]
    serialized = json.dumps(payload, ensure_ascii=False, separators=(",", ":"))
    assert "offline-no-key" not in serialized
    assert "chapter" not in user["fragments"][0]
    assert row["error"] if "error" in row else True


def run_case_basics():
    chapters = [
        "Глава 1. Мара смотрит на море. 😀 Тут маяк.",
        "Глава 2. Пропущенная буря.",
        "Глава 3. Риф опасен. Мара сказала: «Я не вернусь».",
        "Глава 4. Будущее не отправлять. Мара и Риф. Мара.",
    ]
    cases = [
        {"id": "normal", "chapter": 3, "selection": "Мара", "question": "  Кто это?  ", "skipped": [2]},
        {"id": "boundary", "chapter": 4, "selection": "Мара.", "question": "Кто?", "skipped": [2, 3]},
        {"id": "skipped-selection", "chapter": 2, "selection": "буря", "question": "Что?", "skipped": [2]},
        {"id": "not-unique", "chapter": 4, "selection": "Мара", "question": "Кто?", "skipped": []},
        {"id": "missing", "chapter": 3, "selection": "Нет такого", "question": "Кто?", "skipped": []},
        {"id": "blank", "chapter": 3, "selection": "", "question": "Кто?", "skipped": []},
    ]
    doc = {"chapters": chapters, "cases": cases}
    out = jvm.bridge(doc)
    assert [r["id"] for r in out["cases"]] == [c["id"] for c in cases]
    by_id = {r["id"]: r for r in out["cases"]}

    for case in cases[:3]:
        row = by_id[case["id"]]
        assert "error" not in row, (case["id"], row.get("error"))
        exp = expected_fragments(chapters, case["chapter"], case["selection"], case["skipped"])
        assert row["fragments"] == exp, (case["id"], row["fragments"], exp)
        # Independent UTF-16 bounds check.
        for frag in row["fragments"]:
            assert frag["end"] - frag["start"] == u16(frag["text"])
        check_payload(case, row, chapters)
        assert row["probes"] == []

    # Emoji before a selection must shift UTF-16 offsets by 2, not 1.
    emoji_chapter = "😀😀 abc"
    emoji_out = jvm.bridge({"chapters": [emoji_chapter], "cases": [
        {"id": "emoji", "chapter": 1, "selection": "abc", "question": "?", "skipped": []},
    ]})
    assert emoji_out["cases"][0]["fragments"][0]["start"] == 5
    assert emoji_out["cases"][0]["fragments"][0]["end"] == 8

    assert by_id["not-unique"]["error"] == "selection_not_unique"
    assert by_id["not-unique"]["fragments"] == []
    assert by_id["not-unique"]["payload"] is None
    assert out["checks"]["scope"]["not-unique"]["ok"] is False
    assert by_id["missing"]["error"] == "selection_not_found"
    assert by_id["blank"]["error"] == "selection_blank"
    assert out["checks"]["ok"] is False
    assert out["checks"]["scopeOk"] is False
    print("ok basic fragments, UTF-16, payload, selection errors")


def run_probes_and_parser():
    chapters = ["Первая строка\n  с   пробелами. Вторая строка.", "Слово. И снова слово. 😀 Конец."]
    probes = [
        [{"fragmentId": "f1", "quote": "строка с пробелами"}],
        [{"fragmentId": "f1", "quote": "Первая строка"}],
        [{"fragmentId": "f9", "quote": "Первая строка"}],
        [],
        [{"fragmentId": "f1", "quote": "Вторая строка"}],
    ]
    replies = [
        {"status": "not_enough"},
        {"status": "found", "answer": "Ответ", "citations": [
            {"fragmentId": "f1", "quote": "строка с пробелами"},
        ]},
        {"content": json.dumps({"status": "not_enough"}), "finish_reason": "length"},
        {"raw_body": json.dumps({"status": "not_enough"})},
        {"status": "found", "answer": "Ответ", "citations": [
            {"fragmentId": "f9", "quote": "Вторая строка"},
        ]},
    ]
    doc = {"chapters": chapters, "cases": [
        {"id": "p", "chapter": 1, "selection": "Вторая строка", "question": "Что?", "skipped": [],
         "probes": probes, "replies": replies},
    ]}
    out = jvm.bridge(doc)
    row = out["cases"][0]
    fragments = row["fragments"]
    full_chapter1 = next(f for f in fragments if f["id"] == "f1" and f["chapter"] == 1)
    raw = chapters[0]
    at = raw.index("строка")
    canon_start = u16(raw[:at])
    canon_end = u16(raw[:raw.index("пробелами") + len("пробелами")])
    expected_because = [
        [{"chapter": 1, "start": canon_start, "end": canon_end}],
        [{"chapter": 1, "start": 0, "end": u16("Первая строка")}],
        None,
        None,
        [{"chapter": 1, "start": u16("Первая строка\n  с   пробелами. "), "end": u16("Первая строка\n  с   пробелами. Вторая строка")}],
    ]
    assert row["probes"] == expected_because, row["probes"]
    parsed = row["parse"]
    assert parsed[0]["status"] == "not_enough"
    assert parsed[1]["status"] == "found"
    assert parsed[1]["answer"] == "Ответ"
    assert parsed[1]["citations"] == [{"fragmentId": "f1", "quote": "строка\n  с   пробелами"}]
    assert parsed[1]["verified"] == expected_because[0]
    assert parsed[2] == {"status": "failed", "error": "Truncated", "errorKind": "reply"}
    assert parsed[3] == {"status": "failed", "error": "InvalidJson", "errorKind": "reply"}
    assert parsed[4] == {"status": "failed", "error": "InvalidSelection", "errorKind": "reply"}

    # Duplicate canonical range across overlapping fragments (selection f0 vs full chapter f1).
    dup = jvm.bridge({"chapters": [chapters[0]], "cases": [
        {"id": "d", "chapter": 1, "selection": "Вторая строка", "question": "?", "skipped": [],
         "probes": [[
             {"fragmentId": "f0", "quote": "Вторая строка"},
             {"fragmentId": "f1", "quote": "Вторая строка"},
         ]]},
    ]})
    assert dup["cases"][0]["probes"] == [None]
    assert out["checks"]["ok"] is True
    print("ok probes, canonical ranges, production reply parser")


def run_oversize():
    big_context = ["а" * 1_500_000, "выделение"]
    out = jvm.bridge({"chapters": big_context, "cases": [
        {"id": "bigctx", "chapter": 2, "selection": "выделение", "question": "Что?", "skipped": []},
    ]})
    row = out["cases"][0]
    assert row["error"] == "selection_context_too_large"
    assert row["fragments"] == [] and row["payload"] is None
    over = out["checks"]["oversize"]["bigctx"]
    assert over["contextTooLarge"] is True and over["contextLimitOk"] is False
    assert over["ok"] is True and out["checks"]["ok"] is True

    big_payload = ["\u0001" * 1_000_000, "выделение"]
    out2 = jvm.bridge({"chapters": big_payload, "cases": [
        {"id": "bigpay", "chapter": 2, "selection": "выделение", "question": "Что?", "skipped": []},
    ]})
    row2 = out2["cases"][0]
    assert row2["error"] == "payload_too_large" and row2["payload"] is None
    assert [f["id"] for f in row2["fragments"]] == ["f0", "f1", "f2"]
    over2 = out2["checks"]["oversize"]["bigpay"]
    assert over2["payloadTooLarge"] is True and over2["payloadLimitOk"] is False
    assert over2["payloadBytes"] is not None and over2["payloadBytes"] > 5 * 1024 * 1024
    assert over2["ok"] is True and out2["checks"]["ok"] is True
    print("ok context/payload oversize refusals")


def run_visibility():
    chapters = ["aaa", "bbb", "ccc", "ddd"]
    checks = [
        # current chapter 4, skipped 2 -> coverage chapters 1,3,4
        {"chapter": 4, "skipped": [2], "through": {"chapter": 4, "offset": 3},
         "sources": [{"chapter": 4, "start": 0, "end": 3}]},  # True
        {"chapter": 4, "skipped": [2], "through": {"chapter": 4, "offset": 3},
         "sources": [{"chapter": 2, "start": 0, "end": 1}]},  # False: skipped source
        {"chapter": 2, "skipped": [], "through": {"chapter": 3, "offset": 0},
         "sources": [{"chapter": 1, "start": 0, "end": 2}]},  # False: through > boundary
        {"chapter": 3, "skipped": [], "through": {"chapter": 2, "offset": 3},
         "sources": [{"chapter": 1, "start": 1, "end": 3}]},  # True
        {"chapter": 4, "skipped": [2], "through": {"chapter": 4, "offset": 3},
         "sources": []},  # False: no sources
        {"chapter": 4, "skipped": [2], "through": {"chapter": 4, "offset": 4},
         "sources": [{"chapter": 4, "start": 0, "end": 3}]},  # False: offset beyond chapter
        {"chapter": 4, "skipped": [], "through": {"chapter": 4, "offset": 3},
         "sources": [{"chapter": 4, "start": 0, "end": 4}]},  # False: source exceeds chapter
        {"chapter": 4, "skipped": [2], "through": {"chapter": 1, "offset": 0},
         "sources": [{"chapter": 1, "start": 0, "end": 3}]},  # True: older boundary
        {"chapter": 4, "skipped": [], "through": {"chapter": 4, "offset": 3},
         "sources": [{"chapter": 4, "start": 1, "end": 1}]},  # False: empty range
    ]
    expected = [True, False, False, True, False, False, False, True, False]
    doc = {"chapters": chapters, "cases": [], "visibility": checks}
    out = jvm.bridge(doc)
    assert out["visibility"] == expected, out["visibility"]
    assert out["cases"] == []
    print("ok combined batch visibility flags")


def run_cli():
    doc = {"chapters": ["abc"], "cases": [
        {"id": "cli", "chapter": 1, "selection": "b", "question": "?", "skipped": []},
    ], "visibility": [
        {"chapter": 1, "skipped": [], "through": {"chapter": 1, "offset": 1},
         "sources": [{"chapter": 1, "start": 0, "end": 1}]},
    ]}
    completed = subprocess.run(
        [sys.executable, str(INFOTHEQUE / "jvm.py")],
        input=json.dumps(doc, ensure_ascii=False).encode("utf-8"),
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        check=False,
    )
    assert completed.returncode == 0, completed.stderr.decode("utf-8", errors="replace")
    cli_out = json.loads(completed.stdout.decode("utf-8"))
    direct = jvm.bridge(doc)
    assert cli_out == direct
    assert cli_out["visibility"] == [True]
    print("ok CLI stdin/stdout and bridge callable")


def main():
    run_case_basics()
    run_probes_and_parser()
    run_oversize()
    run_visibility()
    run_cli()
    print("SMOKE OK")


if __name__ == "__main__":
    main()
