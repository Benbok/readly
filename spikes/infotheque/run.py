"""Run synthetic Readly scenarios (no network); render a self-contained HTML report."""
import argparse
from copy import deepcopy
import json
from pathlib import Path

from cards import Ledger, decode

ROOT = Path(__file__).resolve().parent
PILOT = ('01', '03', '07', '11')
BOOK = 'rif'
REVISION = 'synthetic-v1'
NOT_ENOUGH = 'Не удалось найти достаточно сведений для ответа.'


def stable_json(value):
    return json.dumps(value, ensure_ascii=False, separators=(',', ':'))


def utf16(text):
    return len(text.encode('utf-16-le')) // 2


def paired(payload):
    candidate = deepcopy(payload)
    assert candidate['messages'][0]['role'] == 'system'
    candidate['messages'][0]['content'] += '\n\n' + (ROOT / 'prompt-b.txt').read_text(encoding='utf-8').strip()
    return {'A':payload, 'B':candidate}


def run(bridge, fixture):
    chapters, cases = fixture['chapters'], fixture['cases']
    assert len(chapters) == 15 and [c['id'] for c in cases] == [f'{i:02}' for i in range(1,13)]
    assert [c['chapter'] for c in cases] == sorted(c['chapter'] for c in cases)
    wire = {'chapters':chapters, 'cases':[{k:c[k] for k in ('id','chapter','selection','question','skipped')} for c in cases]}
    prepared = bridge(wire)
    assert [r['id'] for r in prepared['cases']] == [c['id'] for c in cases]
    checks = []

    def check(name, ok):
        checks.append({'name':name, 'ok':bool(ok)})

    for name, ok in prepared.get('checks', {}).items():
        if type(ok) is bool:
            check(f'Kotlin · {name}', ok)
    requests, raw_cases = {}, []
    for case, row, entry in zip(cases, prepared['cases'], wire['cases'], strict=True):
        question, chapter, sel = case['question'], case['chapter'], case['selection']
        text = chapters[chapter-1]
        assert text.count(sel) == 1
        start = utf16(text[:text.index(sel)])
        expected_ranges = [(chapter,start,start+utf16(sel),sel)] + [
            (i,0,utf16(part),part) for i, part in enumerate(chapters[:chapter],1) if i not in case['skipped']]
        fragments = row['fragments']
        actual_ranges = [(f['chapter'],f['start'],f['end'],f['text']) for f in fragments]
        ctx = json.loads(row['payload']['messages'][1]['content'])
        unexpected = sorted({f['chapter'] for f in fragments[1:] if f['chapter'] in case['skipped'] or f['chapter'] > chapter})
        case_id = case['id']
        suffix = f" (лишние главы: {', '.join(map(str, unexpected))})" if unexpected else ''
        check(f"{case_id} · фактическая область и поля запроса{suffix}", actual_ranges == expected_ranges
              and ctx == {'question':question,'fragments':[{k:f[k] for k in ('id','text')} for f in fragments]})
        raw_context = {'fragments':len(fragments),'contextErrors':[f'Непрочитанные главы в запросе: {", ".join(map(str, unexpected))}.'] if unexpected else []}
        requests[case['id']] = paired(row['payload'])
        cites = []
        for quote in case['citations']:
            options = [f for f in fragments if f['id'] != 'f0' and f['chapter'] == quote['chapter']
                       and f['text'].count(quote['quote']) == 1]
            if len(options) != 1:
                raise ValueError(f"{case['id']}: эталонная цитата вне запроса или неоднозначна: {quote}")
            cites.append({'fragmentId':options[0]['id'],'quote':quote['quote']})
        raw = {'status':'found','answer':case['answer'],'citations':cites} if cites else {'status':'not_enough'}
        raw_cases.append((raw, raw_context))
        entry['replies'] = [raw, raw | {'card':case['card']}, raw | {'card':{'refs':[999]}},
                            {'content':'{', 'finish_reason':'stop'}]
        entry['probes'] = [cites, [{'fragmentId':'unknown','quote':'не переданный текст'}]]
        if cites:
            entry['probes'].append([cites[0], cites[0]])
    probes = bridge(wire)['cases']
    ledger, archive, rows = Ledger(), [], []
    positions = []

    def position(chapter, skipped, before, after, book=BOOK, revision=REVISION):
        item = {'chapter':chapter,'skipped':skipped,'before':before,'after':after,'book':book,'revision':revision}
        positions.append(item)
        return item

    for case, row, (raw, raw_context) in zip(cases, probes, raw_cases, strict=True):
        assert case['id'] == row['id']
        chapter = case['chapter']
        through = (chapter, utf16(chapters[chapter-1]))
        verified, *negatives = row['probes']
        check(f"{case['id']} · цитаты и отрицательные опоры", (bool(verified) == bool(case['citations']))
              and all(x is None for x in negatives))
        a = decode(raw, verified, experimental=False)
        b = decode(raw | {'card':case['card']}, verified)
        base_parse, extended_parse, invalid_card_parse, invalid_json_parse = row['parse']
        check(f"{case['id']} · общий формат Selection в Kotlin", base_parse == extended_parse == invalid_card_parse
              and base_parse['status'] == raw['status'] and base_parse.get('verified') == verified
              and base_parse.get('answer') == a.answer and invalid_json_parse.get('error') == 'InvalidJson')
        before = len(ledger.entries)
        action = ledger.add(b, BOOK, REVISION, through, True)
        pos = position(chapter, case['skipped'], before, len(ledger.entries))
        if a.answer:
            archive.append({'id':case['id'],'question':case['question'],'answer':a.answer,
                            'through':through,'sources':list(a.sources)})
        errors = [e for e in (a.error,b.error,b.card_error) if e]
        if action != case['action']:
            errors.append('Действие не совпало с эталоном')
        if (a.answer,a.insufficient) != (b.answer,b.insufficient):
            errors.append('Дополнительное поле изменило основной ответ')
        check(f"{case['id']} · ответ и действие карточки", not errors)
        pair = requests[case['id']]
        rows.append({**{k:case[k] for k in ('id','chapter','selection','question','expected','citations')},
                     **raw_context,
                     'bytesA':len(stable_json(pair['A']).encode()), 'bytesB':len(stable_json(pair['B']).encode()),
                     'a':a.answer or (NOT_ENOUGH if a.insufficient else a.error),
                     'b':b.answer or (NOT_ENOUGH if b.insufficient else b.error), 'expectedAction':case['action'],
                     'action':action,'errors':errors,'card':b.card,'position':pos})
    ledger = Ledger(json.loads(stable_json(ledger.entries)))  # Reload persisted representation.
    total = len(ledger.entries)
    skipped = cases[-1]['skipped']
    end = position(15, skipped, total, total)
    back = position(5, skipped, total, total)
    hole = position(15, sorted(set(skipped + [8, 12])), total, total)
    other_book = position(15, skipped, total, total, book='other')
    other_revision = position(15, skipped, total, total, revision='other')
    forward = position(15, skipped, total, total)
    visibility = []
    for pos in positions:
        pos['at'] = len(visibility)
        for item in ledger.entries + archive:
            chapter, offset = item['through']
            visibility.append({'chapter':pos['chapter'],'skipped':pos['skipped'],
                               'through':{'chapter':chapter,'offset':offset},'sources':item['sources']})
    flags = bridge({'chapters':chapters,'cases':[],'visibility':visibility})['visibility']
    assert len(flags) == len(visibility)

    def view(pos, count, query=''):
        at = pos['at']
        return Ledger(ledger.entries[:count]).view(pos['book'],pos['revision'],flags[at:at+count],query)

    def visible_archive(pos):
        return [{k:row[k] for k in ('id','question','answer')} for row, ok in
                zip(archive, flags[pos['at']+total:pos['at']+total+len(archive)], strict=True) if ok]

    for row in rows:
        pos = row.pop('position')
        row.update(before=view(pos,pos['before']),after=view(pos,pos['after']))
    alias = next((c['card']['alias'] for c in cases if c['card'] and c['card']['section'] == 'aliases'), None)
    supported = view(end,total,alias) if alias else []
    check('Раскрытый псевдоним есть в поиске в главе 15', bool(supported))
    check('Возврат к главе 5: снимок карточек и архива без будущих сведений', bool(alias)
          and not view(back,total,alias) and view(back,total) == rows[4]['after']
          and [row['id'] for row in visible_archive(back)] == [c['id'] for c in cases if c['chapter'] <= 5])
    check('Глава 15 без прочтения глав 8 и 12: поздние опоры недоступны', bool(alias) and not view(hole,total,alias)
          and not any(f['status']=='suspicion' for c in view(hole,total) for f in c['facts']))
    check('При возврате вперёд карточки снова видны, ранее записанное не потеряно',
          view(forward,total) == view(end,total) and total == sum(r['action'] in {'create','append'} for r in rows))
    check('Другая книга и другая ревизия не видят карточек', not view(other_book,total) and not view(other_revision,total))
    return {'title':fixture['title'],'chapters':chapters,'cases':rows,'checks':checks,
            'views':[{'label':label,'cards':view(pos,total),'archive':visible_archive(pos)} for label,pos in
                     [('Глава 15 · все доступные сведения',end),('Глава 5 · возврат назад',back),
                      ('Глава 15 · пропущены главы 8 и 12',hole),('Глава 15 · снова вперёд',forward)]]}, requests


def write_report(report, path):
    template = (ROOT / 'report.html.template').read_text(encoding='utf-8')
    path.write_text(template.replace('%%DATA%%',stable_json(report).replace('<','\\u003c')), encoding='utf-8')


def main(bridge):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--out', type=Path, default=ROOT / 'report.html')
    parser.add_argument('--export', type=Path, help='Write pilot payloads only; no network')
    args = parser.parse_args()
    fixture = json.loads((ROOT/'fixtures'/'cases.json').read_text(encoding='utf-8'))
    report, pairs = run(bridge, fixture)
    write_report(report,args.out)
    failed = [c['name'] for c in report['checks'] if not c['ok']]
    if args.export and not failed:
        args.export.write_text(stable_json([{'id':key,'order':['A','B'] if i%2==0 else ['B','A'],**pairs[key]}
                                          for i,key in enumerate(PILOT)]), encoding='utf-8')
    elif args.export:
        print('Export refused: preflight failed; export file not written.')
    print(f"{len(report['cases'])} scenarios, {len(report['checks'])-len(failed)}/{len(report['checks'])} checks, 0 provider calls: {args.out}")
    for name in failed:
        print('FAIL:', name)
    return bool(failed)


if __name__ == '__main__':
    from jvm import bridge
    raise SystemExit(main(bridge))
