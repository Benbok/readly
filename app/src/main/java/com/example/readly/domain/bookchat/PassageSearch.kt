package com.example.readly.domain.bookchat

/** Текстовый индекс книги в терминах домена: без Readium, Android и хранилища. */
interface PassageIndex {
    val revision: String
    fun block(resource: Int, block: Int): String?
    fun blocks(): Sequence<IndexedTextBlock>
}

data class IndexedTextBlock(val resource: Int, val block: Int, val text: String)

data class PassageMatch(
    val range: TextRange,
    val anchor: Int,
    val score: Int,
    /** Прямой ответ на часть вопроса: не отсекается порогом релевантности. */
    val essential: Boolean = false,
)

/**
 * Простой лексический поиск строго внутри разрешённых диапазонов.
 * Русские словоформы сопоставляются по основе слова; ё и е считаются одной буквой.
 */
class PassageSearch(private val index: PassageIndex) {
    fun find(allowed: List<TextRange>, question: String): List<PassageMatch> {
        val profile = isProfile(question)
        val recent = recentQuestion.containsMatchIn(question)
        val retelling = isRetelling(question)
        val clauseTexts = question.split(clauseBoundary).filter { queryTerms(it).isNotEmpty() }
        val clauses = clauseTexts.map(::queryTerms)
        val subjects = recognitionSubjects(clauseTexts)
        val trackRecognition = !profile && !recent && subjects.isNotEmpty()
        val allTerms = queryTerms(question)
        val terms = allTerms.filterNot {
            (recent && it in recentTerms) || (trackRecognition && isRecognitionTerm(it))
        }
        if (terms.isEmpty()) return emptyList()
        val result = ArrayList<PassageMatch>()
        val recognition = ArrayList<RecognitionCandidate>()
        val clauseScores = HashMap<TextRange, List<Int>>()
        val distinctTerms = clauses.map { clause -> clause.filter { term -> clauses.count { term in it } == 1 } }
        var previous: TextRange? = null
        var subject: PassageMatch? = null
        var subjectOffset = -1
        var episodeBase = 0
        for (range in allowed.sortedBy { it.start }) {
            if (range.isEmpty) continue
            val full = index.block(range.resource, range.block) ?: continue
            if (range.end.offset > full.length) continue
            val text = full.substring(range.start.offset, range.end.offset)
            val tokens = tokens(text)
            val prior = previous
            val continuous = prior != null && prior.resource == range.resource &&
                prior.block + 1 == range.block && range.start.offset == 0 &&
                prior.end.offset == index.block(prior.resource, prior.block)?.length
            if (!continuous) {
                episodeBase = 0
                subject = null
                subjectOffset = -1
            }
            if (trackRecognition) {
                val mentionIndex = tokens.indexOfFirst { token -> subjects.any { matchWeight(it, token.value) >= 9 } }
                if (mentionIndex >= 0) {
                    val mention = tokens[mentionIndex]
                    subject = PassageMatch(range, range.start.offset + mention.start, 9, essential = true)
                    subjectOffset = episodeBase + mention.start
                }
                val evidenceIndex = tokens.indexOfFirst { isRecognitionTerm(it.value) }
                val sceneAnchor = subject
                val anchorOffset = subjectOffset
                if (evidenceIndex >= 0 && sceneAnchor != null && anchorOffset >= 0) {
                    val evidence = tokens[evidenceIndex]
                    val distance = episodeBase + evidence.start - anchorOffset
                    val aboutHero = mentionIndex >= 0 ||
                        !mentionsOtherHero(text, tokens, evidenceIndex, subjects, allTerms)
                    if (distance in 0..MAX_RECOGNITION_EPISODE_CHARS && aboutHero) {
                        recognition.add(
                            RecognitionCandidate(
                                distance,
                                sceneAnchor,
                                PassageMatch(range, range.start.offset + evidence.start, 12, essential = true),
                            ),
                        )
                        // Событие узнавания, привязанное к герою, обрывает прежнюю привязку.
                        subject = null
                        subjectOffset = -1
                    }
                }
            }
            previous = range
            episodeBase += text.length
            val weights = HashMap<String, Int>()
            var score = 0
            var anchor = -1
            var anchorWeight = 0
            for (term in terms) {
                var best = 0
                var position = -1
                for (token in tokens) {
                    val weight = matchWeight(term, token.value)
                    if (weight > best) {
                        best = weight
                        position = token.start
                    }
                    if (best == 12) break
                }
                score += best
                if (clauses.size > 1 && best >= 4) weights[term] = best
                if (best > anchorWeight) {
                    anchorWeight = best
                    anchor = position
                }
            }
            if (score > 0 && anchor >= 0) {
                if (profile && anchorWeight >= 9) {
                    val fact = profileEvidence.find(text, anchor)
                    if (fact != null && fact.range.first - anchor <= 100) score += 4
                }
                result.add(PassageMatch(range, range.start.offset + anchor, score))
                if (clauses.size > 1) clauseScores[range] = distinctTerms.map { part -> part.sumOf { weights[it] ?: 0 } }
            }
        }
        val ranked = result.sortedWith(
            compareByDescending<PassageMatch> { it.score }
                .thenByDescending { it.range.start },
        )
        if (profile || recent) return ranked
        val bestRecognition = recognition.minByOrNull { it.distance }
        val priorities = clauses.mapIndexedNotNull { i, clause ->
            when {
                trackRecognition && clause.any(::isRecognitionTerm) -> bestRecognition?.evidence
                clauses.size <= 1 -> null
                else -> ranked.maxByOrNull { clauseScores[it.range]?.get(i) ?: 0 }
                    ?.takeIf { (clauseScores[it.range]?.get(i) ?: 0) > 0 }
            }
        }
        val ordered = (priorities + listOfNotNull(bestRecognition?.subject) + ranked).distinctBy { it.range }
        val essentialRanges = priorities.mapNotNull { it?.range }.toSet() +
            listOfNotNull(bestRecognition?.subject?.range, bestRecognition?.evidence?.range)
        val marked = ordered.map { match ->
            if (match.range in essentialRanges) match.copy(essential = true) else match
        }
        return if (retelling) marked.sortedBy { it.range.start } else marked
    }

    private data class RecognitionCandidate(val distance: Int, val subject: PassageMatch, val evidence: PassageMatch)

    companion object {
        private val clauseBoundary = Regex("[?!;]+|\\s+и\\s+(?=(?:как|почему|зачем|где|когда|кто|что)\\s)", RegexOption.IGNORE_CASE)
        private val recognitionVerb = Regex("(?:узна|призна)(?:л\\p{L}*|[ею]т|ть|ю)")
        private fun isRecognitionTerm(word: String): Boolean = recognitionVerb.matches(word)
        private val objectPronounPattern = Regex("(?<!\\p{L})(?:его|ее|их|ней|нему|ним|него|них|ими)(?!\\p{L})")
        private const val MAX_RECOGNITION_EPISODE_CHARS = 1_500
        private val commonMentionWords = setOf(
            "никто", "никого", "никому", "ничто", "ничего",
            "все", "всех", "всем", "люди", "человек", "людьми",
            "мужчина", "женщина", "девушка", "парень", "старик", "старуха",
            "толпа", "народ", "хозяин", "слуга", "горожане", "жители",
        )

        /**
         * Не приписывать герою событие узнавания, если рядом с глаголом назван другой человек.
         * Слова из вопроса и обычные участники сцены («никто», «люди») не считаются чужим именем.
         */
        private fun mentionsOtherHero(
            text: String,
            tokens: List<Token>,
            evidenceIndex: Int,
            subjects: Set<String>,
            questionTerms: Set<String>,
        ): Boolean {
            val from = maxOf(0, evidenceIndex - 2)
            val to = minOf(tokens.lastIndex, evidenceIndex + 2)
            for (index in from..to) {
                val token = tokens[index]
                if (token.value.length < 3) continue
                val original = wordPattern.find(text, token.start)?.value ?: continue
                if (!original.first().isUpperCase()) continue
                if (token.value in questionWords || token.value in questionTerms) continue
                if (subjects.any { matchWeight(it, token.value) >= 9 }) continue
                if (token.value in commonMentionWords) continue
                return true
            }
            return false
        }
        private val profileQuestion = Regex("^(?:кто так(?:ой|ая|ие)|расскажи(?:те)? (?:о(?:б|бо)?|про))\\s", RegexOption.IGNORE_CASE)
        private val retellingQuestion = Regex(
            "(?<!\\p{L})(?:перескаж\\p{L}*|(?:подробн\\p{L}*\\s+(?:расскаж|опиш|излож)\\p{L}*)|" +
                "(?:расскаж|опиш|излож)\\p{L}*\\s+подробн\\p{L}*)",
            RegexOption.IGNORE_CASE,
        )
        internal fun isRetelling(question: String): Boolean = retellingQuestion.containsMatchIn(question.trim())

        /**
         * Герой части про узнавание: либо назван прямо в ней, либо однозначно восстанавливается
         * из местоимения-дополнения по имени в другой части этого же вопроса.
         * Предыдущий ответ не участвует.
         */
        private fun recognitionSubjects(clauseTexts: List<String>): Set<String> {
            val terms = clauseTexts.map(::queryTerms)
            val subjects = LinkedHashSet<String>()
            for (index in clauseTexts.indices) {
                val clauseTerms = terms[index]
                if (clauseTerms.none(::isRecognitionTerm)) continue
                val explicit = clauseTerms.filterNot(::isRecognitionTerm)
                val normalized = clauseTexts[index].lowercase().replace('ё', 'е')
                if (objectPronounPattern.containsMatchIn(normalized)) {
                    val named = namedParticipants(clauseTexts, index)
                    when {
                        named.size == 1 -> subjects += named.single()
                        named.size > 1 -> Unit
                        else -> subjects += capitalizedTerms(clauseTexts[index], explicit)
                    }
                    continue
                }
                if (explicit.isNotEmpty()) subjects += explicit
            }
            return subjects
        }

        private fun capitalizedTerms(clause: String, terms: Collection<String>): Set<String> {
            val found = LinkedHashSet<String>()
            var position = 0
            for (match in wordPattern.findAll(clause)) {
                if (position > 0 && match.value.first().isUpperCase()) {
                    val normalized = match.value.lowercase().replace('ё', 'е')
                    if (normalized in terms) found += normalized
                }
                position++
            }
            return found
        }

        private fun namedParticipants(clauseTexts: List<String>, skip: Int): Set<String> {
            val nonInitial = LinkedHashSet<String>()
            val initial = LinkedHashSet<String>()
            for (index in clauseTexts.indices) {
                if (index == skip) continue
                var position = 0
                for (match in wordPattern.findAll(clauseTexts[index])) {
                    val word = match.value
                    if (word.length >= 3 && word.first().isUpperCase()) {
                        val normalized = word.lowercase().replace('ё', 'е')
                        if (normalized !in questionWords && !isRecognitionTerm(normalized)) {
                            if (position == 0) initial += normalized else nonInitial += normalized
                        }
                    }
                    position++
                }
            }
            val selected = if (nonInitial.isNotEmpty()) nonInitial else initial
            return selected.groupBy(::stem).mapTo(LinkedHashSet()) { it.value.first() }
        }
        internal fun isProfile(question: String): Boolean = profileQuestion.containsMatchIn(question.trim())
        internal fun hasProfileEvidence(text: String): Boolean = profileEvidence.containsMatchIn(text)
        private val recentQuestion = Regex("\\b(?:последним|последней|напоследок|в последний раз)\\b", RegexOption.IGNORE_CASE)
        private val recentTerms = setOf("последним", "последней", "напоследок", "последний", "раз", "сделал", "сделала", "сделали")
        private val profileEvidence = Regex("[—–]|(?<!\\p{L})(?:врач|капитан|командир|учител\\p{L}*|работа\\p{L}+|искал\\p{L}*|ищ\\p{L}+|хоч\\p{L}+|решил\\p{L}*|мечта\\p{L}+|цель|брат\\p{L}*|сестр\\p{L}+|родил\\p{L}*)(?!\\p{L})", RegexOption.IGNORE_CASE)
        private val wordPattern = Regex("[\\p{L}\\p{N}]+")
        private val questionWords = setOf(
            "кто", "что", "чтобы", "почему", "зачем", "где", "когда", "куда", "откуда", "как", "сколько",
            "какой", "какая", "какое", "какие", "какого", "каком", "какую", "каких", "каким", "какими",
            "такой", "такая", "такое", "такие", "этот", "эта", "это", "эти", "этого", "этому", "этим",
            "этом", "этой", "эту", "этих", "этими", "имя", "был", "была", "было", "были", "будет", "есть",
            "быть", "расскажи", "расскажите", "объясни", "объясните", "опиши", "опишите", "напиши",
            "напишите", "напомни", "напомните", "скажи", "скажите", "подскажи", "подскажите",
            "перескажи", "перескажите", "подробно", "подробнее", "подробный", "кратко",
            "пожалуйста", "можно", "ли", "про", "об", "обо", "мне", "меня", "нам", "нас", "вам", "вас",
            "его", "ее", "её", "их", "они", "оно", "она", "он", "чем", "чего", "чему", "кому", "кого",
            "кем", "ком", "ней", "нему", "ним", "него", "неё", "нее", "них", "ими", "ему",
            "не", "ни", "но", "а", "и", "в", "во", "на", "с", "со", "по", "до", "из", "от",
            "у", "к", "ко", "за", "для", "же", "бы", "то", "так", "там", "тут", "здесь", "уже", "еще", "ещё",
            "the", "who", "why", "where", "what", "when", "how", "which", "this", "that",
        )
        private val endings = listOf(
            "иями", "ями", "ами", "ого", "его", "ому", "ему", "ыми", "ими", "ешь", "ете", "ишь",
            "ить", "ать", "ять", "еть", "ой", "ей", "ая", "яя", "ое", "ее", "ые", "ие", "ых", "их",
            "ий", "ый", "ом", "ем", "ам", "ям", "ах", "ях", "ов", "ев", "ую", "юю", "а", "я", "о",
            "е", "ы", "и", "ь", "й", "у", "ю",
        ).sortedByDescending { it.length }

        private data class Token(val start: Int, val value: String)

        private fun tokens(text: String): List<Token> {
            val lower = text.lowercase().replace('ё', 'е')
            return wordPattern.findAll(lower).map { Token(it.range.first, it.value) }.toList()
        }

        private fun queryTerms(question: String): Set<String> =
            wordPattern.findAll(question.lowercase().replace('ё', 'е'))
                .map { it.value }
                .filter { it.length >= 3 && it !in questionWords }
                .toSet()

        fun stem(word: String): String {
            val normalized = word.lowercase().replace('ё', 'е')
            if (normalized.length < 3) return normalized
            for (ending in endings) {
                // Короткие окончания снимаем уже с трёхбуквенной основы (Анной -> анн,
                // Аня -> ан), длинные — только с четырёхбуквенной, чтобы не склеивать разные слова.
                val minStem = when {
                    normalized.length == 3 -> if (ending.length == 1) 2 else 4
                    ending.length >= 3 -> 4
                    else -> 3
                }
                if (normalized.length - ending.length >= minStem && normalized.endsWith(ending)) {
                    return normalized.dropLast(ending.length)
                }
            }
            return normalized
        }

        fun termsMatch(term: String, token: String): Boolean = matchWeight(term, token) > 0

        private fun matchWeight(term: String, token: String): Int {
            if (term == token) return 12
            val a = stem(term)
            val b = stem(token)
            if (a.length >= 2 && b.length >= 2 && a == b) return 9
            if (term.length >= 5 && token.length >= 5 && term.take(4) == token.take(4)) return 4
            return if (fuzzyMatch(a, b)) 2 else 0
        }

        /**
         * Допускает опечатки: одну замену/вставку/пропуск/перестановку в словах от 4 букв,
         * две — в длинных словах от 8 букв. Короткие слова сравниваются только по основе.
         */
        private fun fuzzyMatch(a: String, b: String): Boolean {
            val shortest = minOf(a.length, b.length)
            val longest = maxOf(a.length, b.length)
            if (shortest < 3 || longest < 4) return false
            val max = if (shortest >= 8) 2 else 1
            if (longest - shortest > max) return false
            return withinDistance(a, b, max)
        }

        private fun withinDistance(a: String, b: String, max: Int): Boolean {
            var prevPrev = IntArray(b.length + 1) { it }
            var prev = IntArray(b.length + 1) { it }
            var curr = IntArray(b.length + 1)
            for (i in 1..a.length) {
                curr[0] = i
                for (j in 1..b.length) {
                    val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                    var value = minOf(prev[j] + 1, curr[j - 1] + 1, prev[j - 1] + cost)
                    if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                        value = minOf(value, prevPrev[j - 2] + 1)
                    }
                    curr[j] = value
                }
                val oldPrev = prevPrev
                prevPrev = prev
                prev = curr
                curr = oldPrev
            }
            return prev[b.length] <= max
        }
    }
}

data class PreparedFragment(val id: String, val range: TextRange, val text: String)

data class PreparedQuestion(
    val question: String,
    val fragments: List<PreparedFragment>,
    val mode: AnswerMode = AnswerMode.General,
) {
    fun fragment(id: String): PreparedFragment? = fragments.firstOrNull { it.id == id }

    companion object {
        const val MAX_FRAGMENTS = 8
        const val MAX_FRAGMENT_CHARS = 1_500
        const val MAX_QUESTION_CHARS = 1_000
        const val MAX_TOTAL_CHARS = 12_000
    }
}

/**
 * Собирает ограниченную подборку фрагментов внутри разрешённой области.
 * Окно фрагмента никогда не пересекает непрочитанный промежуток.
 */
class ContextAssembler(private val index: PassageIndex) {
    fun assemble(
        allowed: List<TextRange>,
        question: String,
        selection: TextRange?,
        matches: List<PassageMatch>,
    ): PreparedQuestion? {
        val trimmed = question.trim()
        if (trimmed.isEmpty()) return null
        val limitedQuestion = if (trimmed.length > PreparedQuestion.MAX_QUESTION_CHARS) {
            trimmed.take(PreparedQuestion.MAX_QUESTION_CHARS)
        } else trimmed
        val chosen = ArrayList<PreparedFragment>(PreparedQuestion.MAX_FRAGMENTS)
        val segments = allowed.groupBy { it.resource to it.block }
        val fingerprints = HashSet<String>()
        val profile = PassageSearch.isProfile(limitedQuestion)

        fun textOf(range: TextRange): String? {
            val block = index.block(range.resource, range.block) ?: return null
            if (range.end.offset > block.length) return null
            return block.substring(range.start.offset, range.end.offset)
        }

        fun add(range: TextRange): Boolean {
            if (chosen.size >= PreparedQuestion.MAX_FRAGMENTS) return false
            if (range.isEmpty || range.length > PreparedQuestion.MAX_FRAGMENT_CHARS) return false
            if (segments[range.resource to range.block]?.none { it.contains(range) } != false) return false
            if (chosen.any { it.range.overlaps(range) }) return false
            val text = textOf(range)?.takeIf { it.isNotBlank() } ?: return false
            val used = chosen.sumOf { it.text.length } + limitedQuestion.length
            if (used + text.length > PreparedQuestion.MAX_TOTAL_CHARS) return false
            if (!fingerprints.add(normalizedForMatch(text).lowercase())) return false
            chosen.add(PreparedFragment("f${chosen.size}", range, text))
            return true
        }

        selection?.let { add(it) }

        val bestScore = matches.maxOfOrNull { it.score } ?: 0
        val scoreFloor = maxOf(4, bestScore / 3)
        for (match in matches) {
            if (chosen.size >= PreparedQuestion.MAX_FRAGMENTS) break
            if (!match.essential && match.score < scoreFloor) continue
            val segment = segments[match.range.resource to match.range.block]
                ?.firstOrNull { it.contains(match.range) } ?: continue
            val window = window(segment, match.anchor)
            if (!add(window) || !profile) continue
            if (window.end.offset != index.block(window.resource, window.block)?.length) continue
            val next = segments[window.resource to (window.block + 1)]
                ?.firstOrNull { it.start.offset == 0 } ?: continue
            val opening = window(next, 0)
            val text = textOf(opening) ?: continue
            if (descriptionOpening.containsMatchIn(text) && PassageSearch.hasProfileEvidence(text)) add(opening)
        }
        if (chosen.isEmpty()) return null
        return PreparedQuestion(limitedQuestion, chosen.toList(), if (profile) AnswerMode.Profile else AnswerMode.General)
    }

    private val descriptionOpening = Regex("^\\s*(?:она|он)\\s", RegexOption.IGNORE_CASE)

    private fun window(segment: TextRange, anchor: Int): TextRange {
        val startOffset = segment.start.offset
        val endOffset = segment.end.offset
        if (endOffset - startOffset <= PreparedQuestion.MAX_FRAGMENT_CHARS) return segment
        val clampedAnchor = anchor.coerceIn(startOffset, endOffset)
        var from = (clampedAnchor - PreparedQuestion.MAX_FRAGMENT_CHARS / 3).coerceAtLeast(startOffset)
        from = from.coerceAtMost(endOffset - PreparedQuestion.MAX_FRAGMENT_CHARS)
        val to = (from + PreparedQuestion.MAX_FRAGMENT_CHARS).coerceAtMost(endOffset)
        return TextRange(
            TextPosition(segment.resource, segment.block, from),
            TextPosition(segment.resource, segment.block, to),
        )
    }
}
