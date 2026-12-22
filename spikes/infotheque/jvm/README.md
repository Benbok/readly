# Offline JVM adapter for the Infotheque spike

Owned files: `spikes/infotheque/jvm/` and `spikes/infotheque/jvm.py`.

## Commands

```bash
# Rebuild / inspect cached toolchain and runtime classpath
python spikes/infotheque/jvm/build.py --force

# Independent smoke verification (no network)
python spikes/infotheque/jvm/smoke.py

# Python API
#   import sys; sys.path.insert(0, 'spikes/infotheque')
#   import jvm
#   result = jvm.bridge(document_dict)

# CLI (same contract as stdin/stdout JSON)
python spikes/infotheque/jvm.py < fixture.json > out.json
```

The builder only uses cached artifacts: `kotlin-compiler-embeddable`, `kotlin-stdlib`,
helper jars, and `org.json` classes extracted from the cached Robolectric android-all jar.
It compiles the production Kotlin sources unchanged:

- `app/src/main/java/com/example/readly/domain/bookchat/{AskBook,CitationVerifier,PassageSearch,QuoteSelector,TextCoordinates}.kt`
- `app/src/main/java/com/example/readly/data/ai/DeepSeekClient.kt`
- `spikes/infotheque/jvm/src/Adapter.kt`

## Contract

Input object (stdin or `bridge(document)`):

```json
{
  "chapters": ["..."],
  "cases": [
    {
      "id": "01",
      "chapter": 1,
      "selection": "exact unique substring in chapter",
      "question": "text",
      "skipped": [3],
      "probes": [[{"fragmentId": "f1", "quote": "..."}]],
      "replies": [{"status": "not_enough"}]
    }
  ],
  "visibility": [
    {
      "chapter": 15,
      "skipped": [9],
      "through": {"chapter": 15, "offset": 100},
      "sources": [{"chapter": 15, "start": 0, "end": 10}]
    }
  ]
}
```

Semantics:

- Chapters are 1-based in JSON and internally one `PassageIndex` block each
  (`resource = 0`, `block = chapter - 1`).
- `selection` must occur exactly once in `chapter`; `start`/`end` are UTF-16 offsets in that chapter.
- Coverage is the chapter prefix `1..chapter`, excluding chapters listed in `skipped`.
- Reading boundary defaults to the end of `chapter`. `boundaryAtSelection: true` uses
  the start of the selection, as in the native «Спросить» path.
- `AskBook.prepareSelectionQuestion` runs unchanged against an index containing the whole
  story. The production reading scope, not the index, excludes skipped and future chapters.
- Payload comes from production `DeepSeekClient.ask(..., AnswerMode.Selection)` with an
  in-memory `HttpURLConnection` stub; no key, socket, or network is used.
- Optional `probes` are verified with production `CitationVerifier.verify` against a fresh
  `PreparedQuestion` and `request.allowed`. Results preserve input order; invalid is `null`.
- Optional `replies` are exercised through the production `DeepSeekClient` parser and reported
  under the case's `parse` array.
- Optional root `visibility` uses `ScopePolicy.exchangeVisible` with the same coverage prefix
  and boundary model; root `visibility` output preserves input order.

Output object:

```json
{
  "cases": [
    {
      "id": "01",
      "fragments": [{"id": "f0", "text": "...", "chapter": 1, "start": 0, "end": 4}],
      "payload": {"model": "deepseek-flash", "messages": []},
      "probes": [null],
      "parse": []
    }
  ],
  "checks": {
    "ok": true,
    "scopeOk": true,
    "oversizeOk": true,
    "payloadOk": true,
    "scope": {"01": {"ok": true}},
    "oversize": {"01": {"contextChars": 0, "payloadBytes": 0}},
    "payload": {"01": {"ok": true}},
    "probes": {"01": []}
  },
  "visibility": [true]
}
```

Refusals are per case and keep the batch alive:

- `selection_blank`, `selection_not_found`, `selection_not_unique`, `chapter_out_of_range`
- `question_blank`, `prepare_failed`
- `selection_context_too_large` when selection + read prefix exceeds 1,500,000 UTF-16 units
- `payload_too_large` when the serialized Selection request exceeds 5 MiB
