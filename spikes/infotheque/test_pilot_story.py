import json
import unittest

from pilot_preflight import prepare
from pilot_story import check_duplicates, replay


class StoryTest(unittest.TestCase):
    def test_e_only_adds_two_card_rules_to_d_on_same_inputs(self):
        d = {p['id']:p for p in prepare('story-d')}
        e = prepare('story-e')
        self.assertEqual([p['id'] for p in e], ['09','10'])
        for p in e:
            self.assertEqual(p['order'], ('E',))
            baseline = d[p['id']]
            self.assertEqual(p['scope'], baseline['scope'])
            payload = p['E']
            prefix = baseline['D']['messages'][0]['content']
            instruction = payload['messages'][0]['content']
            self.assertTrue(instruction.startswith(prefix + '\n\n'))
            self.assertIn('past tense',instruction[len(prefix):])
            self.assertIn('three',instruction[len(prefix):])
            payload['messages'][0]['content'] = prefix
            self.assertEqual(payload, baseline['D'])

    def test_e_replay_without_new_replies_does_not_substitute_d_09(self):
        result = replay(None,'story-e')
        self.assertEqual(result['actions'], {'01':'create','03':'append','07':'none','08':'append'})
        self.assertEqual(result['missing_story_replies'], ['09','10'])

    def test_d_only_extends_card_rules(self):
        from pilot_preflight import EXPERIMENTS
        self.assertIn('story-d', EXPERIMENTS)
        for c, d in zip(prepare('story'), prepare('story-d'), strict=True):
            self.assertEqual(d['order'], ('D',))
            self.assertEqual(c['scope'], d['scope'])
            message = d['D']['messages'][0]
            prefix = c['C']['messages'][0]['content']
            self.assertTrue(message['content'].startswith(prefix))
            for rule in ('f0', 'aliases', 'suspicion'):
                self.assertIn(rule, message['content'][len(prefix):])
            message['content'] = prefix
            self.assertEqual(c['C'], d['D'])

    def test_c_only_preserves_prompt_and_spoiler_boundary(self):
        c = prepare('bc')[0]['C']['messages'][0]
        items = prepare('story')
        self.assertEqual([p['id'] for p in items], ['07','08','09','10'])
        for p in items:
            self.assertEqual(p['order'], ('C',))
            self.assertEqual(p['C']['messages'][0], c)
            self.assertTrue(p['scope']['boundaryAtSelection'])
        data = [json.loads(p['C']['messages'][1]['content']) for p in items]
        self.assertNotIn('Сова — это я', str(data[0]))
        self.assertIn('Сова — это я', str(data[1]))
        self.assertNotIn('Смотрительницу полностью оправдали', str(data[2]))
        self.assertIn('Смотрительницу полностью оправдали', str(data[3]))
        self.assertNotIn('обручился', str(data[3]))

    def test_dedup_uses_actual_c03_and_preserves_known_limitations(self):
        self.assertEqual(list(check_duplicates().values()),
                         ['duplicate','duplicate','append','append','append','create'])

    def test_replay_without_story_log_exposes_only_existing_live_cards(self):
        result = replay(None)
        self.assertEqual(result['actions'], {'01':'create','03':'append'})
        self.assertTrue(all(len(s['cards']) == 1 and len(s['cards'][0]['facts']) == 2
                            for s in result['positions'].values()))
