"""Offline replay of C replies and local deduplication probes. No network."""
import argparse
import json
from pathlib import Path

from cards import Ledger, decode
from jvm import bridge
from pilot_preflight import prepare
from run import ROOT, stable_json, utf16

BOOK, REVISION = 'rif', 'pilot-c'


def chapters():
    return json.loads((ROOT/'fixtures'/'cases.json').read_text(encoding='utf-8'))['chapters']


def read_replies(path, pairs):
    rows = [json.loads(line) for line in path.read_text(encoding='utf-8').splitlines()]
    order = [(p['id'], v) for p in pairs for v in p['order']]
    if len(rows) > len(order) * 2:
        raise ValueError(f'Unexpected journal length: {path.name}')
    replies = {}
    for index, row in enumerate(rows):
        attempt = index // 2 + 1
        ident, variant = order[attempt-1]
        if (row['attempt'],row['case'],row['variant']) != (attempt,ident,variant):
            raise ValueError(f'Unexpected attempt order: {path.name}')
        if index % 2 == 0 and row['event'] != 'attempt':
            raise ValueError('Missing attempt record')
        if index % 2:
            if row['event'] == 'reply':
                if variant in ('C','D','E'):
                    replies[ident] = row
            elif row['event'] != 'transport_error' or index != len(rows)-1:
                raise ValueError('Unexpected terminal event')
    return replies


def replay(story_log, experiment='story'):
    bc = prepare('bc')
    seed = read_replies(ROOT/'pilot-bc-live.jsonl', bc)
    if not {'01','03'} <= seed.keys():
        raise ValueError('Missing seed replies 01 and 03')
    story = prepare(experiment) if story_log is not None else []
    rows = {k:seed[k] for k in ('01','03')}
    seed_scopes = []
    if experiment == 'story-e':
        prior = prepare('story-d')
        d_rows = read_replies(ROOT/'pilot-story-d-live.jsonl', prior)
        rows.update({k:d_rows[k] for k in ('07','08')})
        seed_scopes = [p for p in prior if p['id'] in ('07','08')]
    if story:
        rows.update(read_replies(story_log, story))
    scopes = {p['id']:p['scope'] for p in bc + seed_scopes + story}
    prose = chapters()
    raw = {k:json.loads(r['model_content']) for k,r in rows.items()
           if not r.get('protocol_error') and 'model_content' in r}
    outputs = bridge({'chapters':prose,'cases':[scopes[k] | {'probes':[r.get('citations',[])]}
                                               for k,r in raw.items()]})['cases']
    verified = {r['id']:r for r in outputs}
    ledger, actions = Ledger(), {}
    for ident,row in rows.items():
        if ident not in raw:
            actions[ident] = 'protocol_error'
            continue
        out = verified[ident]
        reply = decode(raw[ident],out['probes'][0])
        if (reply.card,reply.error,reply.card_error) != (row.get('card'),row.get('protocol_error'),row.get('card_error')):
            raise ValueError(f'{ident}: replay differs from recorded validation')
        f0 = out['fragments'][0]
        actions[ident] = ('card_error' if reply.card_error else ledger.add(
            reply,BOOK,REVISION,(f0['chapter'],f0['end']),True))

    nav = [('15',15),('07',7),('08',8),('12',12),('15-return',15)]
    queries = [{'chapter':ch,'skipped':[],'through':{'chapter':e['through'][0],'offset':e['through'][1]},
                'sources':e['sources']} for _,ch in nav for e in ledger.entries]
    flags = bridge({'chapters':prose,'cases':[],'visibility':queries})['visibility']
    n = len(ledger.entries)
    positions = {}
    for i,(label,_) in enumerate(nav):
        visible = flags[i*n:(i+1)*n]
        positions[label] = {'cards':ledger.view(BOOK,REVISION,visible),
                            'alias_search':ledger.view(BOOK,REVISION,visible,'Сова')}
    return {'actions':actions,'missing_story_replies':[k for k in ('07','08','09','10') if k not in rows],
            'positions':positions}


def check_duplicates():
    bc = prepare('bc')
    raw = json.loads(read_replies(ROOT/'pilot-bc-live.jsonl',bc)['03']['model_content'])
    card = raw['card']
    if card['refs'] != [1]:
        raise ValueError('C03 no longer matches the anchored dedup fixture')
    source = raw['citations'][0]
    shorter = source | {'quote':source['quote'].split('Утром ',1)[1]}
    variants = {
        'exact':raw,
        'paraphrase':raw | {'card':card | {'text':'В благодарность за спасение и плащ инспектор снял с Мары штраф.'}},
        'different_quote':raw | {'citations':[shorter]},
        'different_key':raw | {'card':card | {'key':'штраф снят'}},
        'different_fact_same_quote':raw | {'card':card | {'key':'плащ с капюшоном','text':'Мара дала инспектору плащ с капюшоном.'}},
        'other_mara':raw | {'citations':[{'fragmentId':'f15','quote':'письмо написала торговка Мара Хольм'}],
                            'card':card | {'name':'Мара','identity':'торговка Хольм','key':'автор письма',
                                           'text':'Торговка Мара Хольм написала письмо.'}},
    }
    scope = next(p['scope'] for p in bc if p['id']=='03')
    other_scope = next(p['scope'] for p in prepare('story') if p['id']=='10')
    out, other = bridge({'chapters':chapters(),'cases':[scope | {'probes':[raw['citations'],*[v['citations'] for k,v in variants.items() if k!='other_mara']]},
                                                       other_scope | {'probes':[variants['other_mara']['citations']]}]})['cases']
    original = decode(raw,out['probes'][0])
    result = {}
    for (label,variant),sources in zip(variants.items(),out['probes'][1:]+other['probes'],strict=True):
        ledger = Ledger()
        if ledger.add(original,BOOK,REVISION,(4,0),True) != 'create':
            raise ValueError('Unusable original C03')
        reply = decode(variant,sources)
        result[label] = ledger.add(reply,BOOK,REVISION,(15 if label=='other_mara' else 4,0),True)
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--experiment',choices=('story','story-d','story-e'),default='story')
    parser.add_argument('--story-log',type=Path,help='Optional story journal; otherwise only C01/C03 are replayed')
    args = parser.parse_args()
    print(stable_json({'dedup_probes':check_duplicates(), **replay(args.story_log,args.experiment)}))
