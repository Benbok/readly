"""Run one bounded DeepSeek pilot on the synthetic story only."""
import argparse
import getpass
import json
import os
from pathlib import Path
import sys
from time import perf_counter
import warnings
from urllib.error import HTTPError, URLError
from urllib.request import HTTPRedirectHandler, Request, build_opener

from cards import decode
from jvm import bridge
from pilot_preflight import EXPERIMENTS, load_fixture, prepare
from run import ROOT, stable_json

ENDPOINT = 'https://api.deepseek.com/chat/completions'
MAX_REPLY = 65_536


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def send(payload, key):
    req = Request(ENDPOINT, data=stable_json(payload).encode('utf-8'), method='POST',
                  headers={'Authorization':f'Bearer {key}', 'Content-Type':'application/json'})
    with build_opener(NoRedirect()).open(req, timeout=120) as response:
        return response.read(MAX_REPLY + 1)


def inspect_reply(body, scope, chapters, variant):
    if len(body) > MAX_REPLY:
        return {'protocol_error':'response_too_large'}
    try:
        text = body.decode('utf-8')
        envelope = json.loads(text)
        content = envelope['choices'][0]['message']['content']
        if not isinstance(content, str):
            return {'protocol_error':'invalid_content'}
    except (ValueError, TypeError, KeyError, IndexError):
        return {'protocol_error':'invalid_envelope'}
    usage = envelope.get('usage')
    counters = {k:usage[k] for k in ('prompt_tokens','completion_tokens','total_tokens','prompt_cache_hit_tokens')
                if isinstance(usage,dict) and type(usage.get(k)) is int}
    parsed = bridge({'chapters':chapters,'cases':[scope | {'replies':[{'raw_body':text}]}]})['cases'][0]['parse'][0]
    row = {'usage':counters, 'kotlin_status':parsed['status']}
    if parsed['status'] == 'failed' or parsed['status'] == 'found' and not parsed.get('verified'):
        return row | {'protocol_error':parsed.get('error','InvalidSelection'), 'model_content':content}
    try:
        raw = json.loads(content)
    except ValueError:
        return row | {'protocol_error':'invalid_model_json','model_content':content}
    result = decode(raw, parsed.get('verified'), experimental=variant in ('B','C','D','E'))
    return row | {'answer':result.answer,'insufficient':result.insufficient,'card':result.card,
                  'card_error':result.card_error,'protocol_error':result.error,'model_content':content}


def record(handle, row):
    handle.write(stable_json(row) + '\n')
    handle.flush()
    os.fsync(handle.fileno())


def run_pilot(pairs, chapters, key, handle, transport=send, *, experiment='ab'):
    ids, variants = EXPERIMENTS[experiment]
    order = [(pair, variant) for pair in pairs for variant in pair['order']]
    expected = [(ident,variant) for i,ident in enumerate(ids)
                for variant in (variants if i % 2 == 0 else variants[::-1])]
    if [(p['id'],v) for p,v in order] != expected:
        raise ValueError('Unexpected pilot request order')
    limit = len(expected)
    for attempt, (pair, variant) in enumerate(order, 1):
        current = {'attempt':attempt,'case':pair['id'],'variant':variant}
        record(handle,current | {'event':'attempt'})
        start = perf_counter()
        try:
            body = transport(pair[variant],key)
        except HTTPError as error:
            record(handle,current | {'event':'transport_error','http_status':error.code})
            error.close()
            print(f"Stopped at attempt {attempt}/{limit}: HTTP {error.code}. No retry.",file=sys.stderr)
            return 1
        except (OSError,URLError) as error:
            record(handle,current | {'event':'transport_error','category':type(error).__name__})
            print(f"Stopped at attempt {attempt}/{limit}: transport error. No retry.",file=sys.stderr)
            return 1
        elapsed_ms = round((perf_counter()-start)*1000)
        result = inspect_reply(body,pair['scope'],chapters,variant)
        record(handle,current | {'event':'reply','elapsed_ms':elapsed_ms,**result})
        print(f"{attempt}/{limit} recorded",flush=True)
    return 0


def main():
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument('--prompt-key',action='store_true',help='Use masked input in your own local terminal')
    args.add_argument('--experiment',choices=EXPERIMENTS,default='ab')
    args.add_argument('--out',type=Path,help='New file only; preserves the attempt ledger')
    options = args.parse_args()
    names = {'ab':'pilot-live.jsonl','bc':'pilot-bc-live.jsonl','story':'pilot-story-live.jsonl',
             'story-d':'pilot-story-d-live.jsonl','story-e':'pilot-story-e-live.jsonl',
             'orbit-e':'pilot-orbit-e-live.jsonl'}
    out = options.out or ROOT / names[options.experiment]
    key = os.environ.get('DEEPSEEK_API_KEY', '').strip()
    if not key and options.prompt_key and sys.stdin.isatty():
        try:
            with warnings.catch_warnings():
                warnings.simplefilter('error',getpass.GetPassWarning)
                key = getpass.getpass('DeepSeek API key (hidden): ').strip()
        except (getpass.GetPassWarning,EOFError,KeyboardInterrupt):
            pass
    if not key:
        print('No DeepSeek API key in this process. 0 attempts; nothing sent.',file=sys.stderr)
        return 2
    pairs = prepare(options.experiment)
    chapters = load_fixture(options.experiment)['chapters']
    try:
        handle = out.open('x',encoding='utf-8')
    except FileExistsError:
        print('Output file already exists; no attempts made.',file=sys.stderr)
        return 2
    with handle:
        print(f'Attempt ledger: {out}',flush=True)
        return run_pilot(pairs,chapters,key,handle,experiment=options.experiment)


if __name__ == '__main__':
    raise SystemExit(main())
