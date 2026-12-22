"""From repo root: python -B -X utf8 app/src/test/generate_orbit.py > app/src/test/resources/orbit.tsv"""
import json
from pathlib import Path
import sys

stand = Path(__file__).resolve().parents[3] / 'spikes/infotheque'
sys.path.insert(0, str(stand))
from cards import Ledger, decode

html = (stand / 'orbit-report.html').read_text(encoding='utf-8')
data = json.loads(html.split('<script id="data" type="application/json">')[1].split('</script>')[0])
assert data['replies'] == len(data['cases']) == len(data['views']) == 12
ledger = Ledger()
rows = []
for n, case in enumerate(data['cases'], 1):
    assert case['chapter'] == n and case['answer'] and not case['insufficient'] and not case['error']
    card = case['card'] or {}
    # Public report omits quote coordinates. Model only anchor equality (11 repeats 3).
    anchor = 3 if n == 11 else n
    refs = card.get('refs', [])
    sources = [dict(chapter=anchor, start=i, end=i+1) for i in range(max(refs, default=1))]
    raw = dict(status='found', answer=case['answer'], citations=[dict(id=f'f{i}', quote='q') for i in range(len(sources))])
    if card:
        raw['card'] = card
    reply = decode(raw, sources)
    assert not reply.error and not reply.card_error and reply.card == case['card']
    action = ledger.add(reply, 'orbit', 'E', (n, 10), True)
    assert action == case['outcome'], (n, action)
    fields = ('kind', 'name', 'identity', 'section', 'key', 'text', 'status', 'alias')
    rows.append([n, action, anchor, ','.join(map(str, refs)), *(card.get(k, '') for k in fields), case['answer']])

for n, (row, view) in enumerate(zip(rows, data['views']), 1):
    flags = [entry['through'][0] <= n for entry in ledger.entries]
    groups = ledger.view('orbit', 'E', flags, group_similar=True)
    assert view['chapter'] == n and groups == view['cards'], n
    # Each fact in this story uniquely identifies a saved case; keep group boundaries.
    ids = {entry['card']['text']: entry['through'][0] for entry in ledger.entries}
    assert len(ids) == len(ledger.entries)
    row.append(';'.join(','.join(str(ids[f['text']]) for f in g['facts']) for g in groups))
    assert not any(c in str(value) for value in row for c in '\t\r\n')
    print(*row, sep='\t')
