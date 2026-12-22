import json
import unittest
from pilot_preflight import prepare
from orbit_report import collect, LOG
from cards import Ledger


class OrbitTest(unittest.TestCase):
    @unittest.skipUnless(LOG.exists(), 'Local pilot journal required')
    def test_group_visible_facts_only(self):
        views = collect(LOG)['views']
        def facts(ch):
            return [f for c in views[ch-1]['cards'] for f in c['facts']]
        self.assertEqual(sorted(len(c['facts']) for c in views[-1]['cards']), [2,3,4])
        self.assertNotIn('Эхо', str(facts(7)))
        self.assertIn('Эхо', str(facts(8)))
        self.assertEqual(len(facts(10)), len(facts(9))+1)

    def test_namesakes_and_ambiguous_short_role(self):
        def count(roles, visible):
            entries = [dict(book='b', revision='r', card=dict(kind='person',name='Мара',
                       identity=role,section='events',status='fact',text=role)) for role in roles]
            return len(Ledger(entries).view('b','r',visible, group_similar=True))
        self.assertEqual(count(['смотрительница маяка','торговка Хольм'], [True]*2),2)
        roles = ['начальник склада','начальник склада станции Север','начальник склада станции Юг']
        self.assertEqual(count(roles, [True,True,False]),1)
        self.assertEqual(count(roles, [True]*3),3)

    def test_twelve_cases_use_unchanged_e_and_only_position_context(self):
        original = prepare('story-e')[0]['E']
        series = prepare('orbit-e')
        self.assertEqual([p['id'] for p in series], [f'{i:02}' for i in range(1,13)])
        for p in series:
            self.assertEqual(p['order'], ('E',))
            payload = p['E']
            self.assertEqual(payload['messages'][0], original['messages'][0])
            self.assertEqual({k:v for k,v in payload.items() if k!='messages'},
                             {k:v for k,v in original.items() if k!='messages'})
            data = json.loads(payload['messages'][1]['content'])
            self.assertEqual(set(data), {'question','fragments'})
        self.assertNotIn('я и есть Эхо', series[6]['E']['messages'][1]['content'])

    def test_empty_journal_never_inserts_reference_facts(self):
        data = collect(None)
        self.assertEqual(data['attempts'], 0)
        self.assertEqual(len(data['cases']), 12)
        self.assertTrue(all(not c['cards'] and not c['available'] for c in data['views']))
