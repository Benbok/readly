"""Offline-only card contract and append-only ledger; Kotlin checks source visibility."""
from dataclasses import dataclass
import unicodedata


SECTIONS = {'profile', 'events', 'aliases', 'relations'}


def norm(text):
    return ' '.join(unicodedata.normalize('NFC', text).casefold().split())


@dataclass
class Reply:
    answer: str | None = None
    error: str | None = None
    card: dict | None = None
    card_error: str | None = None
    sources: tuple = ()
    insufficient: bool = False


def decode(raw, verified, *, experimental=True):
    if not isinstance(raw, dict):
        return Reply(error='Неверный формат ответа')
    if raw.get('status') == 'not_enough':
        return Reply(insufficient=True, card_error='Запись при not_enough отклонена'
                     if experimental and raw.get('card') is not None else None)
    answer = raw.get('answer')
    if raw.get('status') != 'found' or not isinstance(answer, str) or not answer.strip():
        return Reply(error='Неверный статус или пустой ответ')
    if len(answer.strip().encode('utf-16-le', errors='surrogatepass')) > 12000:
        return Reply(error='Ответ слишком длинный')
    quotes = raw.get('citations')
    if not isinstance(quotes, list) or not verified or len(quotes) != len(verified) or len(verified) > 3:
        return Reply(error='Общие цитаты не прошли проверку')
    result = Reply(answer=answer.strip(), sources=tuple(verified))
    card = raw.get('card') if experimental else None
    if card is None:
        return result
    try:
        validate_card(card, len(verified))
    except ValueError as error:
        result.card_error = str(error)
        return result
    result.card = card
    return result


def validate_card(card, count):
    required = {'kind','name','identity','section','key','text','status','refs'}
    if not isinstance(card, dict) or not required <= card.keys():
        raise ValueError('Неполный или некорректный блок карточки')
    for key, limit in {'kind':10,'name':100,'identity':100,'section':12,'key':100,'text':500,'status':10}.items():
        value = card[key]
        if not isinstance(value, str) or not value.strip() or len(value) > limit or not value.isprintable():
            raise ValueError(f'Некорректное поле карточки: {key}')
    if card['kind'] not in {'person','place'} or card['section'] not in SECTIONS or card['status'] not in {'fact','suspicion'}:
        raise ValueError('Неизвестный тип, раздел или статус карточки')
    extra = {'aliases':'alias','relations':'related'}.get(card['section'])
    if card.keys() != required | ({extra} if extra else set()):
        raise ValueError('Неожиданные или отсутствующие поля карточки')
    if extra:
        value = card[extra]
        if (card['kind'] != 'person' or card['status'] != 'fact' or not isinstance(value, str)
                or not value.strip() or len(value) > 100 or not value.isprintable()):
            raise ValueError(f'Неподтверждённый или некорректный атрибут: {extra}')
    refs = card['refs']
    if (not isinstance(refs, list) or not refs or
            any(type(ref) is not int or not 1 <= ref <= count for ref in refs) or len(set(refs)) != len(refs)):
        raise ValueError('Неверные номера цитат карточки')


def entity(card):
    return card['kind'], norm(card['name']), norm(card['identity'])


def signature(entry):
    card = entry['card']
    return (card['section'], card['status'], norm(card['key']),
            norm(card.get('alias','')), norm(card.get('related','')))


def compatible(kind, left, right):
    # A qualified role or a purpose inserted before a place's location.
    def words(text):
        return [w for w in text.split() if w != 'на']
    short, long = sorted((words(left), words(right)), key=len)
    if len(short) < 2 or short[:2] != long[:2]:
        return False
    if kind == 'person':
        return long[:len(short)] == short
    return (short == long or (len(short) >= 4 and long[2:3] == ['для']
                              and long[-(len(short)-2):] == short[2:]))


def display_keys(cards):
    buckets = {}
    for card in cards:
        kind, name, description = entity(card)
        buckets.setdefault((kind,name), set()).add(description)
    keys = {}
    for (kind,name), descriptions in buckets.items():
        # Only group mutually compatible descriptions. A short role must not bridge namesakes.
        peers = {a:frozenset(b for b in descriptions if a == b or compatible(kind,a,b))
                 for a in descriptions}
        for a, matches in peers.items():
            label = min(matches) if all(peers[b] == matches for b in matches) else a
            keys[kind,name,a] = (kind,name,label)
    return keys


class Ledger:
    def __init__(self, entries=()):
        self.entries = list(entries)

    def add(self, reply, book, revision, through, current):
        if not current:
            return 'stale'
        if not reply.card:
            return 'none'
        entry = {'book':book, 'revision':revision, 'through':list(through), 'card':reply.card,
                 'sources':[reply.sources[i-1] for i in reply.card['refs']]}
        matching = [old for old in self.entries if old['book'] == book and old['revision'] == revision
                    and entity(old['card']) == entity(reply.card)]
        anchors = lambda row: sorted((r['chapter'],r['start'],r['end']) for r in row['sources'])
        if any(signature(old) == signature(entry) and anchors(old) == anchors(entry)
               and old['through'] <= entry['through'] for old in matching):
            return 'duplicate'
        self.entries.append(entry)
        return 'append' if matching else 'create'

    def view(self, book, revision, allowed, query='', *, group_similar=False):
        groups = {}
        cards = [entry['card'] for entry, visible in zip(self.entries, allowed, strict=True)
                 if visible and entry['book'] == book and entry['revision'] == revision]
        labels = display_keys(cards) if group_similar else {}
        for card in cards:
            key = entity(card)
            key = labels.get(key, key)
            groups.setdefault(key, {'name':card['name'], 'kind':card['kind'], 'facts':[]})
            fact = {k:card[k] for k in ('section','text','status','alias','related') if k in card}
            groups[key]['facts'].append(fact)
        query = norm(query)
        return [group for group in groups.values() if query in norm(' '.join(
            [group['name']] + [str(v) for fact in group['facts'] for v in fact.values()]))]
