package dev.flak.ai.domain.visual

import dev.flak.ai.domain.ModelInfo

/** Limits are model capabilities, measured on the exact prompt string sent in ImageRequest. */
internal object ImagePromptBudget {
    // Every section label the photo packets write (characterPhotoInput, the generic compiler).
    // Case-sensitive: the lower-case «place: … ; pose: …» inside a scene summary is not a section.
    // «Current request» and the reference legend were missing, so on a trim the user's own words
    // were glued to the Appearance chunk and dropped with it whenever a face reference existed.
    private const val NAMES = "Subject|Appearance|Fixed visual traits|Current request|Current visual request|Reference images, in order|References|" +
        "Requested for this photo|Composition|Horizontal composition|In the photo|Current scene|Scene continuity|Edit source assignments|Target object only|Operation|Destination|Setting|Objects|Place|Action|Holding|Nearby|Posture|Pose|Mood|Expression|Gaze|Hair|" +
        "Clothing|Accessories|Point of view|Capture|Camera height|Rear-view clothing orientation|Camera|Lighting|Light|Time|Text in the image|Skin and anatomy|Style|Avoid|Do not show|Latest user request"
    private val labels = Regex("(?=\\b(?:$NAMES):\\s)")
    private val required = Regex("^(?:Subject|Appearance|Fixed visual traits|Current request|Current visual request|Reference images, in order|References|Requested for this photo|Composition|" +
        "Current scene|Scene continuity|Edit source assignments|Target object only|Operation|Destination|Setting|Objects|Place|Action|Holding|Nearby|Posture|Pose|Expression|Clothing|Point of view|Capture|Camera height|Text in the image|Skin and anatomy|Style|Do not show|Latest user request):")
    private val useful = Regex("^(?:Horizontal composition|In the photo|Mood|Gaze|Hair|Accessories|Rear-view clothing orientation|Camera|Lighting|Light|Time|Avoid):")

    /**
     * IMG-69 (the user, 2026-10-24: «промпт під особливості генератора»): a generator that reads no negation — FLUX, a diffusion
     * model with a text encoder — draws what a «Do not show: hoodie, night» line names and reads «never above her» as «above her».
     * For it the prompt says what is there: the «Do not show» line and the negative tails of a line are left out; the rest stays.
     */
    fun forGenerator(prompt: String, info: ModelInfo): String {
        if (!readsNoNegation(info)) return prompt
        return prompt.lines().filterNot { it.startsWith("Do not show:") }.joinToString("\n") { line ->
            line.replace(Regex("[,;]\\s*(never|no|not|nobody|without)\\b[^;.]*"), "")
                .replace(Regex("\\s*[;,]\\s*\\."), ".")
                .replace(Regex("\\s+\\."), ".")
                .replace(Regex("\\s{2,}"), " ")
        }.trim()
    }

    /** FLUX (Black Forest Labs / unprefixed Venice FLUX) takes the prompt as a description, not as instructions: negations are drawn. */
    fun readsNoNegation(info: ModelInfo): Boolean =
        dev.flak.ai.domain.photo.PhotoGeneratorAdapter.readsNoNegation(info)

    fun limit(info: ModelInfo): Int? {
        val raw = info.raw
        val declared = listOf(raw.optInt("max_prompt_length"), raw.optInt("prompt_max_length"),
            raw.optInt("max_prompt_chars"), raw.optJSONObject("limits")?.optInt("max_prompt_length") ?: 0)
            .firstOrNull { it > 0 }
        if (declared != null) return declared
        val tail = info.id.substringAfterLast('/').lowercase()
        return when {
            tail == "qwen-edit-uncensored" || tail == "firered-image-edit" -> 1500
            info.id.contains("grok-imagine-image-2.0", true) || info.name.contains("Grok Imagine Image 2.0", true) -> 8000
            tail.startsWith("gpt-image-1") -> 32000
            tail == "dall-e-3" -> 4000
            else -> null
        }
    }

    fun sections(prompt: String): List<String> = labels.split(prompt).map(String::trim).filter(String::isNotBlank)
        .map { it.substringBefore(':').take(32) }.filter { it.matches(Regex("[A-Za-z ]+")) }

    fun reportedLimit(message: String): Int? {
        if (!isLengthRejection(message)) return null
        val nearLimit = Regex("(?i)(?:limit|max(?:imum)?|allowed length of)\\D{0,25}(\\d{3,6})")
            .find(message)?.groupValues?.get(1)?.toIntOrNull()
        if (nearLimit != null) return nearLimit
        return Regex("(?i)(?<!\\d)(\\d{3,6})\\s*(?:characters?|chars?|symbols?)\\b")
            .findAll(message).mapNotNull { it.groupValues[1].toIntOrNull() }.minOrNull()
    }

    private fun joinClausesWithin(clauses: List<String>, limit: Int): String {
        val kept = mutableListOf<String>()
        for (c in clauses) {
            val candidate = if (kept.isEmpty()) c else kept.joinToString("; ") + "; $c"
            if (candidate.length <= limit) kept += c else break
        }
        if (kept.isNotEmpty()) return kept.joinToString("; ")
        val first = clauses.firstOrNull().orEmpty()
        if (first.length <= limit) return first
        return first.substring(0, limit).let { cut ->
            listOf(cut.lastIndexOf("; "), cut.lastIndexOf(", "), cut.lastIndexOf(' '))
                .filter { it >= limit / 3 }.maxOrNull()?.let { cut.substring(0, it).trimEnd(',', ';', ' ') }
                ?: cut.trimEnd(',', ';', ' ')
        }
    }

    fun prepare(prompt: String, info: ModelInfo, stronger: Boolean = false, ceilingOverride: Int? = null,
        identityReferenceAvailable: Boolean = false): String {
        val ceiling = ceilingOverride ?: limit(info) ?: return prompt
        val fullSafe = (ceiling * if (stronger) 0.86 else 0.95).toInt()
        if (prompt.length <= fullSafe && !stronger) return prompt
        // RFC 5.3.1: the Quality Core is lifted out before any shortening and goes back word for word (QualityCore).
        val (protectedPrompt, cores) = dev.flak.ai.domain.photo.QualityCore.protect(prompt)
        // The first line of a compact portrait carries the identity AND the scene. The
        // labelled prompt trimmer would keep just Expression and discard that entire line.
        if (cores.isNotEmpty() && prompt.substringBefore('\n').contains("Candid iPhone")) {
            val concise = prompt
                .replace("their face, features, hair colour, proportions and skin tone; expression, gaze, makeup and light belong to this moment.",
                    "match facial geometry, hair colour and skin tone; use current light and expression.")
                .replace("unedited iPhone front-camera shot at arm's length, phone just outside the frame", "arm's length, phone outside frame")
                .replace("unedited iPhone main-camera photo", "main camera")
                .replace("close arm's-length front-camera perspective, camera held outside the frame",
                    "close front-camera perspective, phone out of frame")
                .trim()
            if (concise.length <= (if (stronger) fullSafe else ceiling)) return concise
            throw PromptTooLong("Опис фото з референсами перевищує ліміт моделі $ceiling символів. Скоротіть опис сцени.")
        }
        val safe = fullSafe - dev.flak.ai.domain.photo.QualityCore.reserve(cores)
        return dev.flak.ai.domain.photo.QualityCore.restore(shorten(protectedPrompt, ceiling, safe, stronger, identityReferenceAvailable), cores)
    }

    private fun shorten(prompt: String, ceiling: Int, safe: Int, stronger: Boolean, identityReferenceAvailable: Boolean): String {
        // IMG-133: before anything is left out, FlaK's own fixed wording is said in its fewest words; a prompt that fits stays as it is.
        val prompt = dev.flak.ai.domain.character.CharacterImagePromptCompiler.compact(prompt)
        if (prompt.length <= safe && !stronger) return prompt
        // Character compiler labels the current identity, scene and user delta. Keep these verbatim.
        // Freeform prompts have no safe section boundaries: report mismatch instead of truncating intent.
        val currentMarker = "\nLatest user request:"
        val currentAt = prompt.lastIndexOf(currentMarker)
        val body = if (currentAt >= 0) prompt.substring(0, currentAt) else prompt
        val current = if (currentAt >= 0) prompt.substring(currentAt + 1).trim() else ""
        val chunks = labels.split(body).map(String::trim).filter(String::isNotBlank) + listOfNotNull(current.takeIf(String::isNotBlank))
        if (chunks.none { required.containsMatchIn(it) }) {
            if (prompt.length <= safe) return prompt
            throw PromptTooLong("Промпт ${prompt.length} символів перевищує ліміт моделі $ceiling; змініть генератор або скоротіть запит")
        }
        val identityText = Regex("(?i)^(?:Appearance|Fixed visual traits):")
        // The reference line stands in for a written look it leaves out; a prompt with none had 95 characters added for nothing.
        // Her figure and features (body:, features:) stay when written so dressed frames without a body reference keep her build.
        val replacesLook = identityReferenceAvailable && chunks.any { identityText.containsMatchIn(it) }
        val figureList = if (replacesLook) chunks.filter { it.startsWith("Appearance:", ignoreCase = true) }
            .flatMap { it.substringAfter(':').trim().trimEnd('.').split(';') }
            .map(String::trim).filter { Regex("(?i)^(body|features)\\s*:").containsMatchIn(it) }
        else emptyList()
        val figureClauses = if (figureList.isNotEmpty()) joinClausesWithin(figureList, 160) else ""
        val replacementLook = if (!replacesLook) null
            else if (figureClauses.isNotBlank()) "Appearance: preserve the exact canonical identity from the supplied face/body reference images; $figureClauses."
            else "Appearance: preserve the exact canonical identity from the supplied face/body reference images."
        val must = chunks.filter { required.containsMatchIn(it) && !(identityReferenceAvailable && identityText.containsMatchIn(it)) } +
            listOfNotNull(replacementLook)
        val optional = chunks.filter { useful.containsMatchIn(it) }
        val extras = chunks.filterNot { it in must || it in optional || identityReferenceAvailable && identityText.containsMatchIn(it) }
        fun packet(parts: List<String>) = parts.joinToString("\n")
        var kept = must
        val fill = if (stronger) optional else optional + extras
        for (part in fill) {
            if (packet(kept + part).length <= safe) kept = kept + part
        }
        var result = packet(kept)
        // IMG-133, IMG-159: then the secondary context by meaning, whole clauses at a time, before refusing the generator.
        if (result.length > safe) result = shortenScene(result, safe)
        if (result.length > safe) result = shortenScene(result, safe, stage = SceneStage.ACTION)
        if (result.length > safe) result = shortenSecondary(result, safe)
        if (result.length > safe) result = shortenScene(result, safe, stage = SceneStage.PLACE)
        if (result.length > safe) result = shortenClauses(result, safe)
        if (result.length > safe) throw PromptTooLong("Обов'язковий контекст фото (${result.length} символів) перевищує ліміт моделі $ceiling; оберіть генератор з більшим лімітом")
        return result
    }

    /**
     * IMG-133: the scene summary («Scene continuity:» / «Current scene:», `place: …; action: …; outfit: …; pose: …; props: …`) loses its
     * secondary clauses one by one until the prompt fits; where she is, what she wears and her pose are never dropped (a request that
     * names none of them would lose them), so a prompt that still does not fit is refused. The request and the composition say this frame.
     * IMG-159 (backup 2026-11-24 06:36): the pose went before the details of the kitchen. Now light, things and time go first; at
     * [SceneStage.ACTION] her action goes (her pose, the composition and the outfit already say her body); at [SceneStage.PLACE],
     * after the secondary lines, the place keeps only its first phrase («kitchen at home»). Her pose and outfit always stay.
     */
    internal enum class SceneStage { SECONDARY, ACTION, PLACE }

    internal fun shortenScene(prompt: String, safe: Int, stage: SceneStage = SceneStage.SECONDARY): String {
        val lines = prompt.lines().toMutableList()
        val at = lines.indexOfFirst { it.startsWith("Scene continuity:") || it.startsWith("Current scene:") }.takeIf { it >= 0 } ?: return prompt
        val label = lines[at].substringBefore(':') + ": "
        val clauses = lines[at].removePrefix(label).trimEnd('.').split("; ").toMutableList()
        fun name(clause: String) = clause.substringBefore(':').trim().lowercase()
        fun fits() = lines.joinToString("\n").length <= safe
        fun write() { lines[at] = label + clauses.joinToString("; ") + "." }
        while (!fits()) {
            val drop = clauses.indexOfLast { name(it) !in KEPT_SCENE && name(it) !in DEEP_SCENE }.takeIf { it >= 0 && clauses.size > 1 } ?: break
            clauses.removeAt(drop); write()
        }
        if (stage == SceneStage.ACTION) while (!fits()) {
            val drop = clauses.indexOfLast { name(it) in DEEP_SCENE }.takeIf { it >= 0 && clauses.size > 1 } ?: break
            clauses.removeAt(drop); write()
        }
        val place = clauses.indexOfFirst { name(it) == "place" }
        if (stage == SceneStage.PLACE && !fits() && place >= 0) {
            val head = clauses[place].substringAfter(':').trim().split(", ").first().trim()
            clauses[place] = "place: $head"; write()
        }
        return lines.joinToString("\n")
    }

    private val KEPT_SCENE = setOf("place", "outfit", "pose")
    /** Dropped after light, things and time: her pose, the composition and the outfit already say her body. */
    private val DEEP_SCENE = setOf("action")

    private fun splitTopLevelCommas(text: String): List<String> {
        val out = mutableListOf<String>()
        var depth = 0
        var start = 0
        var i = 0
        while (i < text.length) {
            when (text[i]) {
                '(' -> depth++
                ')' -> if (depth > 0) depth--
                ',' -> if (depth == 0 && i + 1 < text.length && text[i + 1] == ' ') {
                    out += text.substring(start, i)
                    start = i + 2
                    i++
                }
            }
            i++
        }
        out += text.substring(start)
        return out.filter { it.isNotBlank() }
    }

    /**
     * IMG-159: the lines that repeat what another line already says, in this order: «Same place, a new moment…» (the scene line says
     * where), the camera height (the composition places the camera), «(this framing comes first)», then the composition's trailing
     * clauses that only name the background.
     */
    internal fun shortenSecondary(prompt: String, safe: Int): String {
        val lines = prompt.lines().toMutableList()
        fun fits() = lines.joinToString("\n").length <= safe
        lines.indexOfFirst { it.startsWith("Same place, a new moment") }.takeIf { it >= 0 }?.let { if (!fits()) lines.removeAt(it) }
        lines.indexOfFirst { it.startsWith("Camera height:") }.takeIf { it >= 0 }?.let { if (!fits()) lines.removeAt(it) }
        val composition = lines.indexOfFirst { it.startsWith("Composition:") }
        if (composition >= 0 && !fits()) lines[composition] = lines[composition].replace(" (this framing comes first)", "")
        if (composition >= 0) {
            val clauses = splitTopLevelCommas(lines[composition].removePrefix("Composition: ").trimEnd('.')).toMutableList()
            while (!fits() && clauses.size > 1 && BACKGROUND.containsMatchIn(clauses.last()) && !CAMERA.containsMatchIn(clauses.last())) {
                clauses.removeAt(clauses.lastIndex)
                lines[composition] = "Composition: " + clauses.joinToString(", ") + "."
            }
        }
        return lines.joinToString("\n")
    }

    private val BACKGROUND = Regex("(?i)\\b(background|behind her|in the distance)\\b")
    private val CAMERA = Regex("(?i)\\b(camera|lens|shot|from behind|angle)\\b")

    /**
     * IMG-159, the last step: a line still too long loses its trailing clauses (at «, » or «; »), never its first one, in the order
     * point of view → style → rear-view orientation → composition. Who she is, the reference legend, what is asked, what she wears,
     * her pose and the anatomy line are never cut.
     */
    internal fun shortenClauses(prompt: String, safe: Int): String {
        val lines = prompt.lines().toMutableList()
        fun fits() = lines.joinToString("\n").length <= safe
        for (label in CLAUSE_ORDER) {
            val at = lines.indexOfFirst { it.startsWith("$label:") }.takeIf { it >= 0 } ?: continue
            val prefix = "$label: "
            while (!fits()) {
                val body = lines[at].removePrefix(prefix).trimEnd('.')
                var cut = maxOf(body.lastIndexOf(", "), body.lastIndexOf("; "))
                if (cut <= 0) break
                // A clause inside brackets goes with its bracket: never «(back straps, seams».
                val open = body.lastIndexOf(" (", cut)
                if (open > 0 && body.indexOf(')', open) !in open until cut) cut = open
                lines[at] = prefix + body.substring(0, cut).trimEnd(',', ';', ' ') + "."
            }
            if (fits()) break
        }
        return lines.joinToString("\n")
    }

    private val CLAUSE_ORDER = listOf("Point of view", "Style", "Rear-view clothing orientation", "Composition")

    fun isLengthRejection(message: String): Boolean {
        val prompt = Regex("(?i)\\b(prompt|input|request)\\b").containsMatchIn(message)
        val length = Regex("(?i)\\b(length|characters?|chars?|symbols?|tokens?)\\b").containsMatchIn(message)
        val limit = Regex("(?i)\\b(exceeds?|maximum|max|limit|too long|longer than|at most|more than)\\b").containsMatchIn(message)
        if (prompt && length && limit) return true
        return Regex("(?i)(prompt(?:\\s+is)?\\s+too\\s+long|exceeds?\\s+(?:the\\s+)?max(?:imum)?\\s*(?:prompt\\s*)?(?:length|chars?|characters?)|max_?prompt_?length|max_?length|(?:prompt|input)?\\s*(?:character|char|symbol)\\s+limit|(?:prompt|input)\\s+token\\s+limit|length\\s+must\\s+be\\s*<=)").containsMatchIn(message)
    }
}

class PromptTooLong(message: String) : IllegalArgumentException(message)
