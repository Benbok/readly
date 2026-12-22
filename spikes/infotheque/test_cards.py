import unittest
from cards import decode, Ledger

BASE = {'status':'found', 'answer':'Ответ', 'citations':[{'fragmentId':'f1','quote':'строка'}]}
CARD = {'kind':'person','name':'Мара','identity':'маяк','section':'events','key':'отмена штрафа',
        'text':'Она отдала плащ.', 'status':'fact','refs':[1]}
RANGE = {'chapter': 3, 'start': 0, 'end': 6}

class CardsTest(unittest.TestCase):
    def test_extra_failures_do_not_hide_base_answer(self):
        for card in ([], CARD | {'refs':[True]}, CARD | {'refs':[2]}, CARD | {'text':' '}, CARD | {'alias':'Сова'}):
            with self.subTest(card=card):
                reply = decode(BASE | {'card':card}, [RANGE])
                self.assertEqual(reply.answer, 'Ответ')
                self.assertTrue(reply.card_error)
                self.assertIsNone(reply.card)

    def test_bad_common_citations_reject_everything(self):
        self.assertIsNone(decode(BASE | {'card':CARD}, None).answer)
        self.assertIsNone(decode(BASE | {'card':CARD}, []).answer)

    def test_not_enough_never_writes(self):
        reply = decode({'status':'not_enough','card':CARD}, [])
        self.assertIsNone(reply.card)
        self.assertTrue(reply.card_error)

    def test_paraphrase_dedup_is_not_same_as_shared_citation(self):
        ledger = Ledger()
        add = lambda card: ledger.add(decode(BASE | {'card':card}, [RANGE]), 'book', 'rev', (3, 7), True)
        self.assertEqual(add(CARD), 'create')
        self.assertEqual(add(CARD | {'text':'Смотрительница поделилась плащом.'}), 'duplicate')
        self.assertEqual(add(CARD | {'key':'другое сведение'}), 'append')
        self.assertEqual(add(CARD | {'identity':'почта'}), 'create')
        self.assertEqual(len(ledger.entries), 3)

    def test_stale_answer_cannot_write(self):
        ledger = Ledger()
        self.assertEqual(ledger.add(decode(BASE | {'card':CARD}, [RANGE]), 'book', 'rev', (3, 7), False), 'stale')
        self.assertEqual(ledger.entries, [])

    def test_alias_does_not_enter_search_when_hidden(self):
        ledger = Ledger()
        ledger.add(decode(BASE | {'card':CARD}, [RANGE]), 'book', 'rev', (3, 7), True)
        alias = CARD | {'section':'aliases','alias':'Сова','key':'псевдоним','text':'Мара называлась Совой.'}
        ledger.add(decode(BASE | {'card':alias}, [RANGE]), 'book', 'rev', (8, 1), True)
        self.assertFalse(ledger.view('book','rev',[True,False],'сова'))
        self.assertTrue(ledger.view('book','rev',[True,True],'сова'))
        self.assertFalse(ledger.view('book','other',[True,True]))
        self.assertFalse(ledger.view('other','rev',[True,True]))

if __name__ == '__main__':
    unittest.main()
