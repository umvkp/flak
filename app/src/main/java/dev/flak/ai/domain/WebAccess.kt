package dev.flak.ai.domain

/**
 * How web search actually runs for one request. Decided once per turn, before the context is
 * assembled, so the request body and what the model is told about its own capabilities can never
 * disagree: a Character with web on used to receive working search but no word of it, and
 * answered in role that it had no internet access.
 */
enum class WebAccess {
    OFF,
    /** FlaK's own `web_search`/`url_reader` tools (OpenAI-compatible provider without native search). */
    LOCAL_TOOL,
    /** The provider's search: OpenRouter's web plugin, Anthropic's server tool, or `web_search_options`. */
    PROVIDER;

    val available get() = this != OFF

    companion object {
        private val webCue = Regex(
            "(?iu)(?<![\\p{L}])(знайд\\p{L}*|пошука\\p{L}*|пошукай|загугл\\p{L}*|перевір\\p{L}*|глянь|дізнай\\p{L}*|порівня\\p{L}*|скільки (коштує|коштують|стоїть|їхати)|цін[аиі]|курс\\p{L}*|погод\\p{L}*|прогноз\\p{L}*|новин\\p{L}*|розклад\\p{L}*|афіш\\p{L}*|що (йде|показують)|актуальн\\p{L}*|в інтернеті|" +
                "найди|поищи|проверь|узнай|сравни|сколько стоит|цена|погода|новост\\p{L}*|расписани\\p{L}*|" +
                "find|search|look up|google|check|compare|price|cost|weather|forecast|news|schedule|showtimes|latest|current)(?![\\p{L}])"
        )

        /** The user asks for something to be found, checked or looked up (for models that cannot decide to search). */
        fun asksForWeb(text: String) = webCue.containsMatchIn(text)

        /**
         * Whether the turn could be a lookup at all, so the paid WEB_LOOKUP classification is worth
         * asking: a lookup word, a question, or a longer message. A short statement with none of these
         * («Сумую», «Я вдома», «Добраніч») is conversation in every language; it was classified by a
         * separate request on every turn of a chat whose model cannot call tools.
         */
        fun mayAskForWeb(text: String) = asksForWeb(text) || text.contains('?') || learnCue.containsMatchIn(text) ||
            text.trim().split(Regex("\\s+")).count { it.isNotBlank() } > SHORT_STATEMENT_WORDS

        private const val SHORT_STATEMENT_WORDS = 6

        /** «Розкажи про…», «хто такий…»: a short request to learn about something still goes to the classifier. */
        private val learnCue = Regex(
            "(?iu)(?<![\\p{L}])(розкаж\\p{L}*|розпові\\p{L}*|хто так\\p{L}*|що так\\p{L}*|що відомо|що нового|" +
                "расскаж\\p{L}*|кто так\\p{L}*|что так\\p{L}*|что известно|что нового|" +
                "tell me|who is|who was|what is|what's new)(?![\\p{L}])"
        )

        /**
         * [requested]: the chat/global Web switch (already limited to models that can search).
         * [ownerAllows]: the owner's own switch (a Character's "web search"); permissions come
         * only from settings, never from a character's mood or relationship state.
         */
        fun resolve(requested: Boolean, ownerAllows: Boolean, dialect: Dialect, info: ModelInfo, toolsAllowed: Boolean, localSearchConfigured: Boolean,
            /**
             * The user chose FlaK's own search engine for chats too (Settings → «Веб-пошук» → «Де шукати в чатах»): a model
             * that can call tools searches through it (`web_search`, `url_reader`) instead of the provider's own search.
             * A model that cannot call tools keeps the provider's search: FlaK's engine is reachable only as a tool.
             */
            preferLocal: Boolean = false): WebAccess {
            if (!requested || !ownerAllows) return OFF
            if (preferLocal && localSearchConfigured && info.capabilities.tools && toolsAllowed) return LOCAL_TOOL
            if (dialect == Dialect.OPENAI_COMPATIBLE && !info.capabilities.webSearch)
                return if (localSearchConfigured && info.capabilities.tools && toolsAllowed) LOCAL_TOOL else OFF
            return PROVIDER
        }
    }
}
