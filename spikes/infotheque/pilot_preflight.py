"""Preflight positional Selection pairs on the synthetic story. No network."""
import argparse
from copy import deepcopy
import json

from jvm import bridge
from run import PILOT, ROOT, paired, stable_json, utf16

EXPERIMENTS = {'ab': (PILOT, ('A','B')), 'bc': (('01','03','04'), ('B','C'))}
EXPERIMENTS['story'] = (('07','08','09','10'), ('C',))
EXPERIMENTS['story-d'] = (EXPERIMENTS['story'][0], ('D',))
EXPERIMENTS['story-e'] = (('09','10'), ('E',))
EXPERIMENTS['orbit-e'] = (tuple(f'{i:02}' for i in range(1,13)), ('E',))


def load_fixture(experiment):
    name = 'orbit.json' if experiment == 'orbit-e' else 'cases.json'
    return json.loads((ROOT / 'fixtures' / name).read_text(encoding='utf-8'))


STORY_ANCHORS = {
    '08': ('Смотрительница ответила', 'Кто скрывался под именем Сова?'),
    '09': ('Смотрительница только повторяла', 'Почему её подозревают?'),
    '10': ('Смотрительница вернулась на маяк', 'Что выяснилось о письме в деле смотрительницы?'),
}


def prepare(experiment='ab'):
    ids, variants = EXPERIMENTS[experiment]
    fixture = load_fixture(experiment)
    chapters = fixture['chapters']
    cases = {case['id']:case for case in fixture['cases']}
    inputs = []
    for ident in ids:
        case = cases[ident]
        chapter, selection = case['chapter'], case['selection']
        question = case['question']
        if experiment == 'orbit-e':
            pass  # The independent fixture freezes each exact selection.
        elif ident == '01':
            selection = case['citations'][0]['quote']
        elif ident == '03':
            # The word in chapter 3 occurs before the answer. Ask after the event instead.
            chapter, selection = cases['04']['chapter'], cases['04']['selection']
        elif ident == '07':
            text = chapters[chapter-1]
            first, last = [citation['quote'] for citation in case['citations']]
            selection = text[text.index(first):text.index(last)+len(last)]
        if experiment.startswith('story') and ident in STORY_ANCHORS:
            selection, question = STORY_ANCHORS[ident]
        inputs.append({'id':ident,'chapter':chapter,'selection':selection,'question':question,
                       'skipped':[],'boundaryAtSelection':True})

    results = bridge({'chapters':chapters,'cases':inputs})
    if not results['checks']['ok']:
        raise ValueError('Kotlin positional Selection preflight failed')
    pairs = []
    for i, (inp, row) in enumerate(zip(inputs,results['cases'],strict=True)):
        ident, chapter, selection = inp['id'], inp['chapter'], inp['selection']
        text = chapters[chapter-1]
        prefix = text[:text.index(selection)]
        allowed = [selection,*chapters[:chapter-1]] + ([prefix] if prefix.strip() else [])
        expected = [{'id':f'f{j}','text':part} for j,part in enumerate(allowed)]
        user = json.loads(row['payload']['messages'][1]['content'])
        if row['id'] != ident or row['fragments'][0]['start'] != utf16(prefix) or user != {
            'question':inp['question'],'fragments':expected
        }:
            raise ValueError(f'{ident}: context differs from selection and exact prefix')
        for citation in cases[ident]['citations']:
            if not any(citation['quote'] in part for part in allowed):
                raise ValueError(f'{ident}: missing reference passage in allowed context')
        params = paired(row['payload'])
        if any(v in variants for v in ('C','D','E')):
            candidate = deepcopy(params['B'])
            instruction = candidate['messages'][0]['content']
            old = 'or when no stable and useful information can be recorded.'
            new = 'or when no standalone claim about the selected entity can be supported.'
            if instruction.count(old) != 1:
                raise ValueError('Cannot isolate the card eligibility rule')
            candidate['messages'][0]['content'] = instruction.replace(old,new,1) + '\n\n' + (
                ROOT / 'prompt-c.txt').read_text(encoding='utf-8').strip()
            params = {'B':params['B'], 'C':candidate}
            if 'D' in variants or 'E' in variants:
                params['D'] = deepcopy(candidate)
                params['D']['messages'][0]['content'] += '\n\n' + (ROOT/'prompt-d.txt').read_text(encoding='utf-8').strip()
            if 'E' in variants:
                params['E'] = deepcopy(params['D'])
                params['E']['messages'][0]['content'] += '\n\n' + (ROOT/'prompt-e.txt').read_text(encoding='utf-8').strip()
        if len(variants) == 2:
            a, b = (params[v] for v in variants)
            if a['messages'][1:] != b['messages'][1:] or any(a[k] != b[k] for k in a if k != 'messages'):
                raise ValueError(f'{ident}: more than system instructions differ')
        params = {v:params[v] for v in variants}
        pairs.append({'id':ident,'chapter':chapter,'order':variants if i % 2 == 0 else variants[::-1],
                      'scope':inp,**params})
    return pairs


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--experiment',choices=EXPERIMENTS,default='ab')
    experiment = parser.parse_args().experiment
    pairs = prepare(experiment)
    for pair in pairs:
        sizes = ' | '.join(f'{v}: {len(stable_json(pair[v]).encode())} bytes' for v in EXPERIMENTS[experiment][1])
        print(f"{pair['id']} | chapter {pair['chapter']} | {'→'.join(pair['order'])} | {sizes}")
    unit = 'cases' if len(EXPERIMENTS[experiment][1]) == 1 else 'pairs'
    print(f'{len(pairs)} synthetic {unit} verified, 0 provider calls; the real EPUB was not opened.')
