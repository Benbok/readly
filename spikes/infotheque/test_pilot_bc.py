import json
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch

from pilot_preflight import prepare
from pilot_live import run_pilot


class PilotBcTest(unittest.TestCase):
    def test_fresh_pairs_preserve_b_and_change_only_card_instruction(self):
        baseline = {p['id']:p['B'] for p in prepare()}
        pairs = prepare('bc')
        self.assertEqual([p['id'] for p in pairs], ['01','03','04'])
        self.assertEqual([p['order'] for p in pairs], [('B','C'),('C','B'),('B','C')])
        for pair in pairs:
            b, c = pair['B'], pair['C']
            if pair['id'] in baseline:
                self.assertEqual(b, baseline[pair['id']])
            self.assertEqual({k:v for k,v in b.items() if k != 'messages'},
                             {k:v for k,v in c.items() if k != 'messages'})
            self.assertEqual(b['messages'][1:], c['messages'][1:])
            self.assertNotEqual(b['messages'][0], c['messages'][0])

    def test_transport_failure_stops_without_retry(self):
        pairs = prepare('bc')
        with TemporaryDirectory() as tmp, (Path(tmp)/'trial.jsonl').open('w+',encoding='utf-8') as f:
            with patch('pilot_live.inspect_reply', return_value={}) as parse:
                calls = []
                def transport(payload, key):
                    calls.append(payload)
                    if len(calls) == 2:
                        raise TimeoutError()
                    return b'{}'
                self.assertEqual(run_pilot(pairs, [], 'local-test', f, transport=transport, experiment='bc'), 1)
                self.assertEqual(calls,[pairs[0]['B'],pairs[0]['C']])
                parse.assert_called_once()
            f.seek(0)
            self.assertEqual([json.loads(line)['event'] for line in f], ['attempt','reply','attempt','transport_error'])
