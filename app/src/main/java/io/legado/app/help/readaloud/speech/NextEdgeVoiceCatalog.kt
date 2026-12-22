package io.legado.app.help.readaloud.speech

import io.legado.app.data.entities.HttpTTS

/** Compatibility for the bundled Next voice table. No catalog network requests or JS evaluation. */
internal object NextEdgeVoiceCatalog {
    private val call = Regex("""apiurl\(\s*speakText\s*,\s*speakSpeed\s*\)\s*;?""")
    private val signature = "function apiurl(speakText, speakSpeed, apiurl)"
    private val voiceLine = "let fyrk = fyrM[fyr];"
    private val styleLine = "let fgk = styleM[fg];"
    private val pair = Regex(""""([^"\r\n]+)"\s*:\s*"([^"\r\n]*)"""")
    private val voiceId = Regex("""[a-z]{2,3}-[A-Z]{2}(?:-[a-z0-9]+)*-[A-Za-z0-9:]+""")
    private val styleId = Regex("""[a-z][a-z0-9-]*""")

    private data class Parsed(
        val library: String,
        val groups: List<SpeechCatalogGroup<SpeechSpeaker>>,
        val styles: List<SpeechEmotion>
    )

    @Volatile private var cached: Parsed? = null

    private fun data(source: HttpTTS): Parsed? {
        if (!call.matches(source.url.trim().removePrefix("@js:").trim())) return null
        val library = source.jsLib ?: return null
        cached?.takeIf { it.library == library }?.let { return it }
        if (!library.contains(signature) || !library.contains(voiceLine) || !library.contains(styleLine)) return null
        fun entries(table: String): List<Pair<String, String>> {
            val body = Regex("""\bvar\s+$table\s*=\s*\{([^{}]*)\}""").find(library)?.groupValues?.get(1)
                ?: return emptyList()
            return pair.findAll(body).map { it.groupValues[1] to it.groupValues[2] }.toList()
        }
        val voices = entries("fyrM").filter { voiceId.matches(it.second) }.distinctBy { it.second }
        if (voices.isEmpty()) return null
        val groups = voices.groupBy { it.second.substringBeforeLast('-') }.map { (locale, rows) ->
            val label = when (locale) {
                "zh-CN" -> "普通话 · 中国大陆"
                "zh-TW" -> "普通话 · 台湾"
                "zh-HK" -> "粤语 · 香港"
                else -> locale
            }
            SpeechCatalogGroup(groupId = locale, groupName = label, items = rows.map { (name, id) ->
                SpeechSpeaker(speakerName = name, toneID = id, groupId = locale, groupName = label)
            })
        }
        val styles = entries("styleM").filter { styleId.matches(it.second) }.distinctBy { it.second }
            .map { (name, tag) -> SpeechEmotion(emotionName = name, emotionTag = tag) }
        return Parsed(library, groups, styles).also { cached = it }
    }

    fun groups(source: HttpTTS): List<SpeechCatalogGroup<SpeechSpeaker>> = data(source)?.groups.orEmpty()
    fun styles(source: HttpTTS): List<SpeechEmotion> = data(source)?.styles.orEmpty()

    /** Only a saved voice from this local table can use the per-request override. */
    fun isExplicitVoice(source: HttpTTS, tone: String?): Boolean =
        !tone.isNullOrBlank() && groups(source).any { g -> g.items.any { it.toneID == tone } }

    data class Rule(val body: String, val library: String)

    fun adapt(source: HttpTTS, rule: String, tone: String?, style: String?): Rule? {
        if (tone.isNullOrBlank() || !call.matches(rule.trim())) return null
        val parsed = data(source) ?: return null
        require(parsed.groups.any { g -> g.items.any { it.toneID == tone } }) {
            "Next 引擎的这个音色已不在本地目录中"
        }
        require(style.isNullOrBlank() || parsed.styles.any { it.emotionTag == style }) {
            "Next 引擎没有声明这个风格"
        }
        // Voice/style come from trusted bindings, never from interpolation into JavaScript.
        // Do not change the source's request endpoint, credentials or saved default voice.
        val library = parsed.library
            .replaceFirst(signature, "function apiurl(speakText, speakSpeed, apiurl, selectedTone, selectedStyle)")
            .replaceFirst(voiceLine, "let fyrk = selectedTone || fyrM[fyr];")
            .replaceFirst(styleLine, "let fgk = selectedTone ? (selectedStyle || '') : styleM[fg];")
        return Rule("apiurl(speakText, speakSpeed, undefined, currentToneID, currentEmotionTag);", library)
    }
}
