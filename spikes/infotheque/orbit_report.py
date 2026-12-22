"""Rebuild the reader's notebook from the orbit pilot without calling DeepSeek."""
import argparse
import json
from pathlib import Path

from cards import Ledger, decode
from jvm import bridge
from pilot_preflight import load_fixture, prepare
from pilot_story import read_replies
from run import ROOT, stable_json

BOOK, REVISION = 'orbit', 'orbit-v1'
LOG = ROOT / 'pilot-orbit-e-live.jsonl'


def collect(log):
    fixture = load_fixture('orbit-e')
    pairs = prepare('orbit-e')
    rows = read_replies(log, pairs) if log is not None else {}
    attempts = (sum(json.loads(line)['event'] == 'attempt' for line in log.read_text(encoding='utf-8').splitlines())
                if log is not None else 0)
    raw = {k:json.loads(r['model_content']) for k,r in rows.items()
           if not r.get('protocol_error') and 'model_content' in r}
    probes = [p['scope'] | {'probes':[raw[p['id']].get('citations', [])]}
              for p in pairs if p['id'] in raw]
    chapters = fixture['chapters']
    verified = {r['id']:r for r in bridge({'chapters':chapters,'cases':probes})['cases']}
    ledger, cases, manual = Ledger(), [], []
    for case in fixture['cases']:
        ident = case['id']
        summary = {k:case.get(k) for k in ('id','chapter','question','expected','action','target','required')}
        row = rows.get(ident)
        outcome, reply, card_error = 'pending', None, None
        if row is not None:
            outcome = 'protocol_error'
        if ident in raw:
            out = verified[ident]
            reply = decode(raw[ident], out['probes'][0])
            if (reply.card,reply.error,reply.card_error) != (row.get('card'),row.get('protocol_error'),row.get('card_error')):
                raise ValueError(f'{ident}: live journal differs from Kotlin replay')
            f0 = out['fragments'][0]
            through = (f0['chapter'], f0['end'])
            card_error = reply.card_error
            outcome = ('card_error' if card_error else ledger.add(reply,BOOK,REVISION,through,True))
            if outcome in ('none','card_error') and case.get('target') and reply.answer and reply.sources:
                manual.append({'id':ident,'title':case['target'],'chapter':case['chapter'], 'question':case['question'],
                               'answer':reply.answer,'through':through,'sources':list(reply.sources)})
        cases.append(summary | {'outcome':outcome,'answer':reply.answer if reply else None,
                                'insufficient':reply.insufficient if reply else False,
                                'card':reply.card if reply else None,'cardError':card_error,
                                'error':row.get('protocol_error') if row else None,
                                'usage':row.get('usage',{}) if row else {}})

    records = ledger.entries + manual
    checks = [{'chapter':ch,'skipped':[],'through':{'chapter':e['through'][0],'offset':e['through'][1]},
               'sources':e['sources']} for ch in range(1,len(chapters)+1) for e in records]
    flags = bridge({'chapters':chapters,'cases':[],'visibility':checks})['visibility'] if checks else []
    n, auto = len(records), len(ledger.entries)
    if len(flags) != len(checks):
        raise ValueError('Incomplete Kotlin visibility replay')
    views = []
    for ch in range(1,len(chapters)+1):
        start = (ch-1)*n
        cards = ledger.view(BOOK,REVISION,flags[start:start+auto],group_similar=True)
        # A manual item is deliberately a saved answer, not a verified extracted fact.
        available = [{k:v for k,v in e.items() if k not in ('through','sources')} for e,ok in
                     zip(manual,flags[start+auto:start+n],strict=True) if ok]
        audit = [c for c in cases if c['chapter'] <= ch]
        views.append({'chapter':ch,'cards':cards,'available':available,'audit':audit})
    return {'title':fixture['title'],'attempts':attempts,'replies':len(rows),'cases':cases,'views':views}


def render(data, output):
    template = (ROOT/'orbit_report.html.template').read_text(encoding='utf-8')
    output.write_text(template.replace('%%DATA%%',stable_json(data).replace('<','\\u003c')), encoding='utf-8')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--log',type=Path,default=LOG)
    parser.add_argument('--out',type=Path,default=ROOT/'orbit-report.html')
    args = parser.parse_args()
    if not args.log.exists() and args.log != LOG:
        parser.error('Specified live journal does not exist')
    report = collect(args.log if args.log.exists() else None)
    render(report,args.out)
    print(f'{report["attempts"]} logged attempts, {report["replies"]} live replies; report: {args.out}')
