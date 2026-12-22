package com.example.readly.domain.infotheque

/** The optional card is independent of the answer. Never coerce JSON scalar types. */
class CardCandidate private constructor(
    val kind: String, val name: String, val identity: String,
    val section: String, val key: String, val text: String, val status: String,
    val refs: List<Int>, val alias: String?, val related: String?,
) {
    companion object {
        private val required = setOf("kind", "name", "identity", "section", "key", "text", "status", "refs")

        fun parse(raw: Any?, count: Int): CardCandidate? {
            if (raw !is Map<*, *> || count !in 1..3) return null
            val kind = raw["kind"] as? String ?: return null
            val section = raw["section"] as? String ?: return null
            val status = raw["status"] as? String ?: return null
            if (kind !in setOf("person", "place") || status !in setOf("fact", "suspicion")) return null
            val extra = when (section) {
                "profile", "events" -> null
                "aliases" -> "alias"
                "relations" -> "related"
                else -> return null
            }
            if (raw.keys != (if (extra == null) required else required + extra)) return null
            if (extra != null && (kind != "person" || status != "fact" || field(raw[extra]) == null)) return null
            val refs = (raw["refs"] as? List<*>)?.map {
                if (it !is Int || it !in 1..count) return null
                it
            } ?: return null
            if (refs.isEmpty() || refs.distinct().size != refs.size) return null
            return CardCandidate(kind, field(raw["name"]) ?: return null, field(raw["identity"]) ?: return null,
                section, field(raw["key"]) ?: return null, field(raw["text"], 500) ?: return null, status,
                refs, raw["alias"] as? String, raw["related"] as? String)
        }

        // Python len/isprintable count Unicode code points, not UTF-16 units.
        internal fun field(value: Any?, limit: Int = 100): String? {
            if (value !is String || value.isBlank() || value.codePointCount(0, value.length) > limit) return null
            var i = 0
            while (i < value.length) {
                val cp = value.codePointAt(i)
                when (Character.getType(cp).toByte()) {
                    Character.CONTROL, Character.FORMAT, Character.SURROGATE, Character.PRIVATE_USE,
                    Character.UNASSIGNED, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> return null
                    Character.SPACE_SEPARATOR -> if (cp != 32) return null
                }
                i += Character.charCount(cp)
            }
            return value
        }
    }
}
