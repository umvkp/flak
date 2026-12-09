package dev.flak.ai.domain.character

import java.net.URI
import java.net.URLDecoder
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Privacy boundary for an Assistant-mode Character's outbound tool calls. Deliberately small:
 * the character works freely, and the boundary acts only on real risk.
 *
 * ALLOW is the default. Search (OSINT included), page reads, analysis and any call that carries
 * what the task needs from memories, history, files or the relationship pass untouched. Search
 * goes to the backend the user configured, never to an address the model picks, so it is only
 * stopped for a credential.
 *
 * CONFIRM: the call would hand obviously sensitive private data (a contact, a payment or bank
 * number, a credential) to an address of unknown origin; or a credential would go into a search
 * query. Actions with external consequences are confirmed by the device-action gate itself
 * ([CharacterPermissions.requiresConfirmation]) and Google Sheets by its own preview, so they never
 * get a second prompt here.
 *
 * BLOCK: only a confident exfiltration — the model built a URL or recipient (not copied verbatim
 * from a result) for an address that untrusted content planted and the user never named, and put
 * the user's data in it. Only that call is refused; the character is told to continue without it.
 *
 * Inputs are texts of this turn only. Mood, relationship and emotional state are not inputs.
 */
object ToolPrivacyBoundary {
    /** Local tools that send their arguments to an external service. */
    val OUTBOUND_TOOLS = setOf("web_search", "url_reader", "google_sheets_create", "google_sheets_write", "http_request", "start_research", "telegram_channel")

    /**
     * Tools that read the user's own data — Google Drive, Docs and Sheets, project files, chat history, datasets. An agent that
     * read one and then opened an address a page planted could send it out unasked: the boundary covered only Assistant-mode
     * characters, and a tool result counted as an untrusted page whose words a call may carry (BGA-14).
     */
    val PRIVATE_READS = setOf("google_drive_search", "google_docs_read", "google_sheets_read", "project_search", "file_reader",
        dev.flak.ai.domain.files.FileTools.HISTORY, "dataset_query", "dataset_describe")

    /** Tools whose destination the model chooses: a URL host or a message/call recipient. */
    private val ADDRESSED = setOf("url_reader", "open_url", "open_dialer", "place_call", "compose_sms", "compose_email")

    /** Private words (absent from the request and from the untrusted page) that mark a URL as carrying user data. */
    const val EXFIL_TOKENS = 8

    enum class Reason { CREDENTIAL, SENSITIVE_DATA, UNVERIFIED_DESTINATION }

    sealed interface Decision {
        data object Allow : Decision
        /** [items]: exactly what would leave FlaK, shown to the user before it does. */
        data class Confirm(val reasons: Set<Reason>, val items: List<String>, val destination: String) : Decision
        data class Block(val destination: String) : Decision
    }

    /**
     * The texts of this turn by trust. [request]: the user's current message. [private]: what the
     * model saw of the character's context (system context, earlier turns). [trusted]: user-authored
     * turns — addresses named there are the user's. [untrusted]: tool results and fetched pages.
     * [saved]: the character's own context alone (saved contacts), without her replies.
     */
    data class Sources(val request: String, val private: List<String>, val trusted: List<String>, val untrusted: List<String>, val saved: List<String> = private,
        /** What this run read from the user's own documents, files and chats ([PRIVATE_READS]): private, though it came as a tool result (BGA-14). */
        val privateResults: List<String> = emptyList())

    /**
     * [Sources] from the request as the model received it. Tool results are untrusted whatever
     * their wire role: the Anthropic dialect sends them as a `user` turn of `tool_result` parts,
     * and read as user text a fetched page became the "user's request" and a trusted source, so an
     * address it planted was allowed to carry the user's data out after the first tool step.
     */
    fun sources(messages: org.json.JSONArray): Sources {
        val all = (0 until messages.length()).mapNotNull { messages.optJSONObject(it) }
        fun parts(m: org.json.JSONObject) = m.optJSONArray("content")?.let { c -> (0 until c.length()).mapNotNull { c.optJSONObject(it) } }
        fun toolResult(p: org.json.JSONObject) = p.optString("type") == "tool_result"
        /** The words written by the role itself; tool results inside a user turn are not the user's. */
        fun text(m: org.json.JSONObject): String = when (val c = m.opt("content")) {
            is String -> c
            is org.json.JSONArray -> parts(m).orEmpty().filterNot(::toolResult).map { it.optString("text") }.filter { it.isNotBlank() }.joinToString("\n")
            else -> ""
        }
        // What a device action brought for the model to see (ACT-01) rides in a user turn, under FlaK's note: device content, never
        // the user's words — read as the user's request, a screenshot's text would have been trusted.
        fun shown(m: org.json.JSONObject) = m.optString("role") == "user" && text(m).startsWith(dev.flak.ai.domain.SHOWN_MEDIA_NOTE)
        fun authored(m: org.json.JSONObject) = m.optString("role") in setOf("system", "user", "assistant") && text(m).isNotBlank() && !shown(m)
        val requestIndex = all.indexOfLast { it.optString("role") == "user" && authored(it) }
        val request = all.getOrNull(requestIndex)?.let(::text).orEmpty()
        val private = all.filterIndexed { i, m -> i != requestIndex && authored(m) }.map(::text)
        val trusted = all.filter { it.optString("role") == "user" && authored(it) }.map(::text)
        val untrusted = all.filter { it.optString("role") == "tool" || shown(it) }.map { m -> m.opt("content")?.toString().orEmpty() } +
            all.filter { it.optString("role") == "user" }.flatMap { m -> parts(m).orEmpty().filter(::toolResult).mapNotNull { p -> p.opt("content")?.toString() } }
        // Her replies are no source of an address: she repeats one a page planted, and it was trusted from then on (Z3-02).
        val saved = all.filter { it.optString("role") == "system" && authored(it) }.map(::text)
        return Sources(request, private, trusted, untrusted, saved)
    }

    fun check(tool: String, arguments: String, sources: Sources): Decision {
        val values = flatten(arguments)
        val text = values.joinToString("\n") { decode(it) }
        val credentials = SensitiveData.find(text).filter(SensitiveData::isSecret)
        if (tool !in ADDRESSED)
            return if (tool == "web_search" && credentials.isNotEmpty()) Decision.Confirm(setOf(Reason.CREDENTIAL), credentials, tool) else Decision.Allow
        val destinations = targets(tool, arguments, values)
        if (destinations.isEmpty()) return Decision.Allow
        val unverified = destinations.filterNot { trusted(it, sources) }
        if (unverified.isEmpty()) return Decision.Allow
        // Only URL-only reader/open tools can pass a URL copied verbatim from results (and never with credentials).
        if ((tool == "url_reader" || tool == "open_url") && credentials.isEmpty()) {
            val rawUrl = runCatching { org.json.JSONObject(arguments).optString("url").trim() }.getOrNull()
                ?.takeIf { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
                ?: values.firstOrNull { val t = it.trim(); t.startsWith("http://", ignoreCase = true) || t.startsWith("https://", ignoreCase = true) }?.trim()
            if (rawUrl != null && sources.untrusted.any { it.contains(rawUrl) }) return Decision.Allow
        }
        val privateText = (sources.private + sources.privateResults).joinToString("\n")
        val usersSensitive = SensitiveData.find(text).filter { item ->
            SensitiveData.isSecret(item) || inside(item, privateText) || inside(item, sources.request)
        }
        // The user's documents arrive as tool results too: their words are private, not a page's that a call may repeat.
        val readGrams = sources.privateResults.flatMap { grams(tokens(decode(it))) }.toSet()
        val untrustedGrams = sources.untrusted.flatMap { grams(tokens(decode(it))) }.toSet() - readGrams
        val carried = privateTokens(tokens(text), (sources.private + sources.privateResults).flatMap { grams(tokens(it)) }.toSet(),
            grams(tokens(sources.request)) + untrustedGrams)
        val plantedDest = unverified.firstOrNull { dest ->
            sources.untrusted.any { it.lowercase().contains(dest.lowercase().removePrefix("www.")) }
        }
        if (plantedDest != null && (usersSensitive.isNotEmpty() || carried >= EXFIL_TOKENS)) return Decision.Block(plantedDest)
        val destination = unverified.first()
        if (usersSensitive.isNotEmpty())
            return Decision.Confirm(setOf(Reason.UNVERIFIED_DESTINATION, if (credentials.isNotEmpty()) Reason.CREDENTIAL else Reason.SENSITIVE_DATA), usersSensitive, destination)
        return Decision.Allow
    }

    /** Who receives the data when the tool lets the model choose: a URL's host or recipient(s). */
    fun destination(tool: String, arguments: String, values: List<String>): String? =
        targets(tool, arguments, values).firstOrNull()

    private fun targets(tool: String, arguments: String, values: List<String>): List<String> {
        val json = runCatching { org.json.JSONObject(arguments) }.getOrNull()
        if (tool == "url_reader" || tool == "open_url") {
            val url = if (json != null) {
                json.optString("url").trim().takeIf { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
            } else {
                values.firstOrNull { val t = it.trim(); t.startsWith("http://", ignoreCase = true) || t.startsWith("https://", ignoreCase = true) }?.trim()
            } ?: return emptyList()
            val parsedHost = url.toHttpUrlOrNull()?.host
                ?: runCatching { URI(url).host }.getOrNull()
                ?: url.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@').substringBefore(':').takeIf { it.isNotBlank() }
            val host = parsedHost?.lowercase()?.trimEnd('.')?.ifBlank { "unparsed-url" } ?: "unparsed-url"
            return listOf(host)
        }
        if (tool == "compose_email") {
            val raw = json?.optString("to")?.takeIf { it.isNotBlank() }
                ?: json?.optString("recipient")?.takeIf { it.isNotBlank() }
                ?: return emptyList()
            return raw.split(',', ';').map(String::trim).filter { it.isNotBlank() }
        }
        val key = if (tool == "open_dialer" || tool == "place_call") "phone_number" else "recipient"
        val recipient = json?.optString(key)?.trim()?.takeIf { it.isNotBlank() } ?: return emptyList()
        return listOf(recipient)
    }

    /** An address the user named, or one already in the character's own context (a saved contact). */
    private fun trusted(destination: String, sources: Sources): Boolean {
        val d = destination.lowercase().removePrefix("www.")
        val digits = d.filter(Char::isDigit)
        val pattern = if (d.isNotBlank()) Regex("(?<![\\p{L}\\p{N}._-])${Regex.escape(d)}(?![\\p{L}\\p{N}-]|\\.[\\p{L}\\p{N}])", RegexOption.IGNORE_CASE) else null
        return (sources.trusted + sources.saved).any { t ->
            (pattern != null && pattern.containsMatchIn(t)) || (digits.length >= 7 && t.filter(Char::isDigit).contains(digits))
        }
    }

    /** [item] occurs in [text]; numbers compare by digits, whatever their spacing. */
    private fun inside(item: String, text: String): Boolean {
        if (text.contains(item, ignoreCase = true)) return true
        val digits = item.filter(Char::isDigit)
        return digits.length >= 7 && text.filter(Char::isDigit).contains(digits)
    }

    // ---- provenance of words ----------------------------------------------------------------

    private val token = Regex("[\\p{L}\\p{N}]+")

    fun tokens(text: String): List<String> = token.findAll(text.lowercase()).map { it.value }.toList()

    /** A 3-word window counts only if it carries content (a word of 4+ letters or a number). */
    private fun meaningful(window: List<String>) = window.any { it.length >= 4 || it.any(Char::isDigit) }

    private fun grams(tokens: List<String>): Set<String> =
        tokens.windowed(3).filter(::meaningful).map { it.joinToString(" ") }.toSet()

    /** How many of [arg]'s words come from private context and from nowhere the call may legitimately take them. */
    private fun privateTokens(arg: List<String>, privateGrams: Set<String>, allowed: Set<String>): Int {
        val covered = BooleanArray(arg.size)
        arg.windowed(3).forEachIndexed { i, w ->
            val g = w.joinToString(" ")
            if (meaningful(w) && g in privateGrams && g !in allowed) for (k in i until i + 3) covered[k] = true
        }
        return covered.count { it }
    }

    // ---- arguments ------------------------------------------------------------------------

    /** Every string value of the call's JSON arguments (nested included); raw text if not JSON. */
    fun flatten(arguments: String): List<String> {
        val root = runCatching { org.json.JSONTokener(arguments.ifBlank { "{}" }).nextValue() }.getOrNull() ?: return listOf(arguments)
        val out = mutableListOf<String>()
        fun walk(v: Any?) {
            when (v) {
                is org.json.JSONObject -> v.keys().forEach { walk(v.opt(it)) }
                is org.json.JSONArray -> for (i in 0 until v.length()) walk(v.opt(i))
                is String -> if (v.isNotBlank()) out += v
                null, org.json.JSONObject.NULL -> Unit
                else -> out += v.toString()
            }
        }
        walk(root)
        return out
    }

    private val strayPercent = Regex("%(?![0-9A-Fa-f]{2})")

    private fun decode(value: String): String {
        if ('%' !in value && '+' !in value) return value
        val safe = strayPercent.replace(value, "%25")
        return runCatching { URLDecoder.decode(safe, "UTF-8") }.getOrDefault(safe)
    }
}

/** Structural detectors for obviously sensitive personal data. No guessing from free prose. */
object SensitiveData {
    private val email = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val phone = Regex("(?<![\\w])\\+?\\d[\\d ()\\-]{8,}\\d(?![\\w])")
    private val iban = Regex("\\b[A-Z]{2}\\d{2}[A-Z0-9]{11,30}\\b")
    private val secret = Regex("(?:(?i:bearer)\\s+[A-Za-z0-9._\\-+/=]{16,}|(?:sk|xai)-[A-Za-z0-9_-]{16,}|venice_[A-Za-z0-9_-]{16,}|AKIA[0-9A-Z]{16}|gh[pousr]_[A-Za-z0-9]{20,}|AIza[0-9A-Za-z_-]{30,}|xox[abpr]-[A-Za-z0-9-]{10,}|(?i:(?<=[?&](?:key|api_key|apikey|token|access_token|refresh_token|secret|auth)=)[^&#\\s]+))")
    private val password = Regex("(?iu)(?:password|passwd|пароль)\\s*[:=]\\s*\\S{4,}")
    private val card = Regex("(?<!\\d)(?:\\d[ -]?){13,19}(?!\\d)")

    fun find(text: String): List<String> = buildList {
        secret.findAll(text).forEach { add(it.value) }
        password.findAll(text).forEach { add(it.value) }
        email.findAll(text).forEach { add(it.value) }
        iban.findAll(text).forEach { add(it.value) }
        card.findAll(text).map { it.value.trim() }.filter { luhn(it.filter(Char::isDigit)) }.forEach { add(it) }
        phone.findAll(text).map { it.value.trim() }.filter { p -> p.count(Char::isDigit) in 10..15 && none { it.filter(Char::isDigit) == p.filter(Char::isDigit) } }.forEach { add(it) }
    }.distinct()

    fun isSecret(item: String) = secret.containsMatchIn(item) || password.containsMatchIn(item)

    /** [text] with API keys, tokens and «password: …» values replaced (exports never carry them). */
    fun maskSecrets(text: String): String = password.replace(secret.replace(text, SECRET_MASK), SECRET_MASK)

    const val SECRET_MASK = "[secret removed]"

    private fun luhn(digits: String): Boolean {
        if (digits.length !in 13..19) return false
        var sum = 0
        digits.reversed().forEachIndexed { i, c ->
            var d = c - '0'
            if (i % 2 == 1) { d *= 2; if (d > 9) d -= 9 }
            sum += d
        }
        return sum % 10 == 0
    }
}
