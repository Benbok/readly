"""Local EPUB scope diagnostics; never writes book text or sends a request."""
import argparse
import json
import posixpath
import xml.etree.ElementTree as ET
from pathlib import Path
from urllib.parse import unquote, urlsplit
from zipfile import ZipFile

from jvm import bridge
from cards import Ledger, decode


def local(tag):
    return tag.rsplit('}', 1)[-1]


def read_spine(path):
    with ZipFile(path) as archive:
        container = ET.fromstring(archive.read('META-INF/container.xml'))
        rootfile = next(e.get('full-path') for e in container.iter() if local(e.tag) == 'rootfile')
        opf = ET.fromstring(archive.read(rootfile))
        manifest = {e.get('id'):e for e in opf.find('{*}manifest')}
        units = []
        for ref in opf.find('{*}spine'):
            item = manifest[ref.get('idref')]
            if item.get('media-type') != 'application/xhtml+xml':
                continue
            href = urlsplit(item.get('href'))
            if href.scheme or href.netloc:
                raise ValueError('Remote spine entries are not supported')
            name = posixpath.normpath(posixpath.join(posixpath.dirname(rootfile), unquote(href.path)))
            doc = ET.fromstring(archive.read(name))
            paragraphs = [' '.join(''.join(e.itertext()).split()) for e in doc.find('{*}body').iter()
                          if local(e.tag) in {'p','h1','h2','h3','h4','h5','h6'}]
            paragraphs = [p for p in paragraphs if p]
            if paragraphs:
                units.append({'heading':paragraphs[0], 'paragraphs':paragraphs})
    if not units:
        raise ValueError('No readable XHTML in EPUB spine')
    return units


def run(units):
    # Keep title matter in the index as well; never write extracted text out.
    blocks, coordinates = [], {}
    for unit in units:
        heading = unit['heading']
        for p, text in enumerate(unit['paragraphs'], 1):
            blocks.append(text)
            coordinates[(heading,p)] = len(blocks)

    def at(ch, p):
        return coordinates[(str(ch),p)]

    named = lambda **data: {'kind':'person','name':'Тамир','identity':'тамир из родного города',
                            'status':'fact','refs':[1,2],**data}
    role = named(section='profile', key='занятие', text='Тамир — труповод.')
    relation = named(section='relations', key='родство со Строком', related='Строк',
                     text='Строк — отец Тамира.', refs=[1,2,3])
    # Fixed reference answers: hand-labelled from early reading, never generated.
    specs = [
        ('01',2,72,None,'Кем стал Тамир?',[(2,71,'труповодом стал'),(2,2,'Тамир')],role,'create'),
        ('02',2,75,'Тамир','Чем занимается Тамир?',[(2,71,'труповодом стал'),(2,2,'Тамир')],
         role | {'text':'Тамир занялся труповодством.'},'duplicate'),
        ('03',2,79,'отцом','Что мы знаем о семье Тамира?',[(2,22,'родителя'),(2,64,'Строк'),(2,27,'повел отца')],
         relation,'append'),
        ('04',2,83,'Тамирушка','Как понимать обращение в этой реплике?',[(2,55,'залопотал отец')],None,'none'),
        ('05',3,2,'Тамир','Кем стал Тамир?',[(2,71,'труповодом стал')],None,'none'),
        ('06',2,10,'Тамир','Кем стал Тамир?',[(2,71,'труповодом стал')],None,'none'),
        ('07',45,2,None,'О чём этот отрывок?',[],None,'none'),
        ('08',93,2,None,'О чём этот отрывок?',[],None,'none'),
    ]
    probe_quotes = {}
    cases = []
    for ident,ch,p,selection,question,quotes,_,_ in specs:
        block = at(ch,p)
        paragraph = blocks[block-1]
        if selection is None:
            selection = paragraph[:min(45,len(paragraph))]
        assert paragraph.count(selection) == 1, (ident, ch, p)
        skipped = list(range(at(2,1),at(3,1))) if ident == '05' else []
        eligible = [i for i in range(1,block) if i not in skipped]
        offset = paragraph.index(selection)
        if paragraph[:offset].strip():
            eligible.append(block)
        case = {'id':ident,'chapter':block,'question':question,'selection':selection,'skipped':skipped,
                'boundaryAtSelection':True}
        # f0 = explicit selection, followed by all indexed blocks strictly before it.
        probe = []
        for qch,qp,marker in quotes:
            source = at(qch,qp)
            text = blocks[source-1]
            assert text.count(marker) == 1, (ident,qch,qp)
            if ident != '03' and (qch,qp) != (2,71):
                text = marker
            # Prefix mode numbers prose blocks from f1. Probe the same exact passage
            # even before its position or when coverage intentionally omits it.
            probe.append({'fragmentId':f'f{source}','quote':text})
        probe_quotes[ident] = probe
        case['probes'] = [probe] if probe else []
        cases.append((case,eligible,offset))

    # 01 and 02 deliberately cite the exact same canonical ranges.
    result = bridge({'chapters':blocks,'cases':[case for case,_,_ in cases]})
    ledger, rows = Ledger(), []
    for spec, (case,eligible,offset), row in zip(specs,cases,result['cases'],strict=True):
        ident,ch,p,_,question,_,card,expected = spec
        assert row['id'] == ident
        if row.get('error'):
            raise RuntimeError(f"{ident}: Kotlin preparation failed: {row['error']}")
        fragments = row['fragments']
        payload = row['payload']
        wire = json.loads(payload['messages'][1]['content'])
        assert wire == {'question':question,'fragments':[{k:f[k] for k in ('id','text')} for f in fragments]}
        block = case['chapter']
        limit = len(blocks[block-1][:offset].encode('utf-16-le'))//2
        assert fragments[0]['text'] == case['selection'] and fragments[0]['start'] == limit
        assert not any(f['chapter'] > block or f['chapter'] == block and f['end'] > limit for f in fragments[1:])
        included = [f['chapter'] for f in fragments[1:]]
        unexpected = sorted(set(included)-set(eligible))
        assert not set(eligible)-set(included)
        verified = row['probes'][0] if row['probes'] else None
        if card:
            raw = {'status':'found','answer':card['text'],'citations':probe_quotes[ident],'card':card}
            reply = decode(raw,verified)
            action = ledger.add(reply,'epub','local',(block,fragments[0]['end']),True)
        else:
            action = 'none'
        rows.append({'id':ident,'location':f'гл. {ch}, абз. {p}', 'parts':len(fragments),
                     'bytes':result['checks']['payload'][ident]['bytes'], 'outside':len(unexpected),
                     'cited':bool(verified) if row['probes'] else None, 'action':action, 'expected':expected})

    back = at(2,76)
    end = at(93,2)
    visibility = [{'chapter':position,'skipped':[],'through':{'chapter':e['through'][0], 'offset':e['through'][1]},
                   'sources':e['sources']} for position in (end,back,end) for e in ledger.entries]
    flags = bridge({'chapters':blocks,'cases':[],'visibility':visibility})['visibility']
    count = len(ledger.entries)
    searches = [bool(ledger.view('epub','local',flags[i:i+count],'Строк')) for i in range(0,len(flags),count)] if count else []
    return rows, searches


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('epub', type=Path)
    parser.add_argument('--inventory', action='store_true')
    args = parser.parse_args()
    units = read_spine(args.epub)
    print(f'Spine entries with text: {len(units)}; paragraphs/headings: {sum(len(u["paragraphs"]) for u in units)}')
    if args.inventory:
        for i, unit in enumerate(units, 1):
            print(f"{i:02} | {len(unit['paragraphs']):4} | {unit['heading'][:60]}")
        return
    rows, searches = run(units)
    controls = {'actions':all(r['action'] == r['expected'] for r in rows),
                'citations':[r['cited'] for r in rows[:4]] == [True]*4,
                'future_citation_not_verified':rows[5]['cited'] is False,
                'relationship_visibility':searches == [True,False,True],
                'no_unread_blocks':all(r['outside'] == 0 for r in rows)}
    print(json.dumps({'rows':rows,'checks':controls,'relationship_visible_end_back_end':searches,
                      'provider_calls':0},ensure_ascii=False,indent=2))
    return 0 if all(controls.values()) else 1


if __name__ == '__main__':
    raise SystemExit(main())
