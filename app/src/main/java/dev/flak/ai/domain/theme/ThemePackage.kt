package dev.flak.ai.domain.theme

import dev.flak.ai.R
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import org.json.JSONObject

/** V1 is deliberately data-only: no SVG, fonts, bitmaps, URLs, executable assets or arbitrary paths. */
data class ThemeTextToken(val sizeSp: Float, val lineHeightSp: Float, val weight: Int)

/** FlaK's own palettes, always available and never deleted; every other id is an imported package. */
object BuiltinThemes {
    const val DEFAULT = "Default"
    const val ANTIGRAVITY = "Antigravity"
    const val ANTIGRAVITY_GREEN = "AntigravityGreen"
    const val MINT = "Mint"
    // «Flak G» (Graphite) was removed on 2026-10-25 (the user: «видали тему графіт взагалі. вона погана»). A stored «Graphite»
    // is no theme any more: the app's recovery of a missing theme (Shell.appearance, ThemeRepository.recoverSelection) sets Default.
    /** Accent themes: Mint with one accent colour (`ui.theme.AccentTheme`). */
    const val BLUE = "Blue"
    const val ORANGE = "Orange"
    const val PURPLE = "Purple"
    const val SEA_GREEN = "SeaGreen"
    val ids = setOf(DEFAULT, ANTIGRAVITY, ANTIGRAVITY_GREEN, MINT, BLUE, ORANGE, PURPLE, SEA_GREEN)
    fun isBuiltin(id: String) = id in ids
}

data class ThemeSpec(
    val id: String,
    val name: String,
    val author: String,
    val version: String,
    val description: String,
    val themeMode: String,
    val capabilities: Set<String>,
    val colors: Map<String, String>,
    val typography: Map<String, ThemeTextToken>,
    val shapes: Map<String, Float>,
    val metrics: Map<String, Float>,
    val icons: Map<String, String>,
    val preview: Map<String, String>,
    val motionPreset: String? = null,
    val importedAt: Long = 0L,
    val contentHash: String = "",
)

/**
 * A rejected theme package. The reason is a string resource ([res], [args]) shown in the app's
 * language by [text]; [message] keeps the plain arguments for logs. [fallback] replaces a blank
 * first argument.
 */
class ThemeFormatException private constructor(message: String, @androidx.annotation.StringRes val res: Int, private val args: Array<out Any>, @androidx.annotation.StringRes private val fallback: Int) :
    IllegalArgumentException(message) {
    /** An already localized reason. */
    constructor(message: String) : this(message, 0, emptyArray(), 0)

    constructor(@androidx.annotation.StringRes res: Int, vararg args: Any, fallback: Int = 0) : this("theme rejected: ${args.joinToString()}", res, args, fallback)

    fun text(context: android.content.Context): String {
        if (res == 0) return message.orEmpty()
        val shown = args.mapIndexed { i, a -> if (i == 0 && fallback != 0 && a.toString().isBlank()) dev.flak.ai.data.AppLanguageSettings.text(context, fallback) else a }.toTypedArray()
        return dev.flak.ai.data.AppLanguageSettings.text(context, res, *shown)
    }
}

object ThemePackage {
    const val MAX_PACKAGE_BYTES = 512 * 1024
    const val MAX_ENTRY_BYTES = 64 * 1024
    const val MAX_TOTAL_BYTES = 256 * 1024
    const val MAX_ENTRIES = 12
    const val MAX_THEMES = 32

    val colorRoles = setOf(
        "background", "surface", "surfaceVariant", "surfaceElevated", "surfaceLow", "surfaceHighest",
        "primary", "secondary", "tertiary", "border", "borderSubtle", "userMessage", "assistantMessage",
        "textPrimary", "textSecondary", "textMuted", "destructive", "success", "warning",
        "selected", "disabled", "mediaBackground", "mediaChrome", "mediaText",
        "generationBackground", "generationAccent", "noticeBackground", "noticeText",
        "onPrimary", "primaryContainer", "onPrimaryContainer", "onSecondary", "secondaryContainer", "onSecondaryContainer",
        "onTertiary", "tertiaryContainer", "onTertiaryContainer", "onBackground", "onSurface", "surfaceLowest", "surfaceContainer",
        "onError", "errorContainer", "onErrorContainer",
    )
    val textRoles = setOf("body", "bodySmall", "label", "title", "headline", "code")
    val shapeRoles = setOf("card", "button", "input", "sheet", "messageBubble", "chip", "row", "media", "notice", "compact", "thumbnail", "panel", "micro")
    val metricRanges = mapOf(
        "cardPaddingDp" to (8f..20f), "sectionSpacingDp" to (4f..16f),
        "messagePaddingDp" to (6f..18f), "rowHeightDp" to (40f..72f),
        "iconSizeDp" to (16f..32f), "elevationDp" to (0f..8f),
        // Layout of the chat and the settings (ThemeLayout): 0/1 switches and the chat's side margin.
        "chatSideInsetDp" to (8f..24f), "assistantBubble" to (0f..1f), "dividedRows" to (0f..1f), "mutedGroupTitles" to (0f..1f), "singleRowComposer" to (0f..1f),
    )
    val iconSlots = setOf("send", "stop", "attach", "menu", "back", "settings", "copy", "retry", "readAloud", "delete", "character", "image", "model", "search", "close", "more")
    /** Prevent an untrusted theme from making STOP look like Send or Delete look like Back. */
    val glyphsForSlot = mapOf(
        "send" to setOf("arrowUp", "send"), "stop" to setOf("stop", "stopCircle"), "attach" to setOf("add", "attachFile"),
        "menu" to setOf("menu"), "back" to setOf("arrowBack"), "settings" to setOf("settings"),
        "copy" to setOf("contentCopy"), "retry" to setOf("refresh"), "readAloud" to setOf("volumeUp"),
        "delete" to setOf("delete"), "character" to setOf("face"), "image" to setOf("image", "autoAwesome"),
        "model" to setOf("smartToy"), "search" to setOf("search"), "close" to setOf("close"), "more" to setOf("moreVert"),
    )
    private val optionalFiles = setOf("colors.json", "typography.json", "shapes.json", "metrics.json", "motion.json", "icons/slots.json", "preview/swatch.json")
    private val capabilityFiles = mapOf("colors" to "colors.json", "typography" to "typography.json", "shapes" to "shapes.json", "metrics" to "metrics.json", "motion" to "motion.json", "icons" to "icons/slots.json")
    private val idPattern = Regex("[a-z][a-z0-9-]{0,39}(\\.[a-z][a-z0-9-]{0,39}){1,3}")
    private val colorPattern = Regex("#[0-9a-fA-F]{6}")

    fun parse(file: File, displayName: String): ThemeSpec {
        if (!displayName.endsWith(".flaktheme", ignoreCase = true)) throw ThemeFormatException(R.string.theme_err_pick_file)
        if (file.length() !in 1..MAX_PACKAGE_BYTES.toLong()) throw ThemeFormatException(R.string.theme_err_size)
        val files = linkedMapOf<String, ByteArray>()
        var total = 0
        try {
            ZipInputStream(file.inputStream().buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val path = entry.name
                    if (path.startsWith('/') || path.contains('\\') || path.contains(':') || path.removeSuffix("/").split('/').any { it == ".." || it == "." || it.isEmpty() })
                        throw ThemeFormatException(R.string.theme_err_unsafe_path)
                    if (entry.isDirectory && path in setOf("icons/", "preview/")) { zip.closeEntry(); continue }
                    if (entry.isDirectory || path !in optionalFiles + "manifest.json") throw ThemeFormatException(R.string.theme_err_unsupported_file, path)
                    if (files.size >= MAX_ENTRIES || files.containsKey(path)) throw ThemeFormatException(R.string.theme_err_entries)
                    val out = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(4096)
                    while (true) {
                        val n = zip.read(buffer)
                        if (n < 0) break
                        total += n
                        if (out.size() + n > MAX_ENTRY_BYTES || total > MAX_TOTAL_BYTES) throw ThemeFormatException(R.string.theme_err_unpacked_size)
                        out.write(buffer, 0, n)
                    }
                    files[path] = out.toByteArray()
                    zip.closeEntry()
                }
            }
        } catch (e: ThemeFormatException) {
            throw e
        } catch (e: Exception) {
            throw ThemeFormatException(R.string.theme_err_zip, e.message ?: "", fallback = R.string.theme_err_unknown)
        }
        val manifest = files["manifest.json"] ?: throw ThemeFormatException(R.string.theme_err_no_manifest)
        val spec = fromObjects(
            json(manifest),
            files["colors.json"]?.let(::json),
            files["typography.json"]?.let(::json),
            files["shapes.json"]?.let(::json),
            files["metrics.json"]?.let(::json),
            files["motion.json"]?.let(::json),
            files["icons/slots.json"]?.let(::json),
            files["preview/swatch.json"]?.let(::json),
            files.keys,
        )
        val hash = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        return spec.copy(contentHash = hash)
    }

    fun storedBytes(spec: ThemeSpec): ByteArray = JSONObject().apply {
        put("manifest", JSONObject().apply {
            put("format", "FlaK Theme"); put("schemaVersion", 1); put("id", spec.id); put("name", spec.name)
            put("author", spec.author); put("version", spec.version); put("description", spec.description)
            put("themeMode", spec.themeMode); put("capabilities", org.json.JSONArray(spec.capabilities.sorted()))
        })
        put("colors", JSONObject(spec.colors))
        put("typography", JSONObject().apply { spec.typography.forEach { (key, value) -> put(key, JSONObject().put("sizeSp", value.sizeSp).put("lineHeightSp", value.lineHeightSp).put("weight", value.weight)) } })
        put("shapes", JSONObject(spec.shapes))
        put("metrics", JSONObject(spec.metrics))
        put("motion", spec.motionPreset?.let { JSONObject().put("preset", it) } ?: JSONObject())
        put("icons", JSONObject(spec.icons))
        put("preview", JSONObject(spec.preview))
        put("importedAt", spec.importedAt)
        put("contentHash", spec.contentHash)
    }.toString().toByteArray(StandardCharsets.UTF_8)

    fun readStored(bytes: ByteArray): ThemeSpec {
        if (bytes.size > MAX_TOTAL_BYTES) throw ThemeFormatException(R.string.theme_err_stored_size)
        val root = json(bytes)
        val manifest = root.getJSONObject("manifest")
        return fromObjects(
            manifest,
            root.getJSONObject("colors"), root.getJSONObject("typography"), root.getJSONObject("shapes"),
            root.getJSONObject("metrics"), root.getJSONObject("motion"), root.getJSONObject("icons"), root.getJSONObject("preview"),
            setOf("manifest.json") + manifest.getJSONArray("capabilities").let { array -> (0 until array.length()).mapNotNull { capabilityFiles[array.optString(it)] } },
        ).copy(importedAt = root.getLong("importedAt"), contentHash = root.getString("contentHash"))
    }

    private fun json(bytes: ByteArray): JSONObject = try {
        val text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        JSONObject(text)
    } catch (e: Exception) { throw ThemeFormatException(R.string.theme_err_json) }

    private fun fromObjects(manifest: JSONObject, colors: JSONObject?, typography: JSONObject?, shapes: JSONObject?, metrics: JSONObject?, motion: JSONObject?, icons: JSONObject?, preview: JSONObject?, paths: Set<String>): ThemeSpec {
        if (manifest.optString("format") != "FlaK Theme") throw ThemeFormatException(R.string.theme_err_format)
        if (manifest.optInt("schemaVersion", -1) != 1) throw ThemeFormatException(R.string.theme_err_schema)
        val id = requiredText(manifest, "id", 160)
        if (!idPattern.matches(id) || id == "default" || id == "mint") throw ThemeFormatException(R.string.theme_err_id)
        val name = requiredText(manifest, "name", 80)
        val author = optionalText(manifest, "author", 80)
        val version = requiredText(manifest, "version", 32)
        val description = optionalText(manifest, "description", 300)
        val mode = requiredText(manifest, "themeMode", 12)
        if (mode !in setOf("dark", "light", "adaptive")) throw ThemeFormatException(R.string.theme_err_mode)
        val declared = manifest.optJSONArray("capabilities") ?: org.json.JSONArray()
        val capabilities = (0 until declared.length()).map { declared.optString(it) }.toSet()
        if (capabilities.size != declared.length() || !capabilityFiles.keys.containsAll(capabilities)) throw ThemeFormatException(R.string.theme_err_capability)
        if (capabilities.any { capabilityFiles[it] !in paths }) throw ThemeFormatException(R.string.theme_err_declared_missing)
        if (capabilityFiles.any { (key, path) -> path in paths && key !in capabilities }) throw ThemeFormatException(R.string.theme_err_undeclared)
        val parsedColors = scalarStrings(colors, colorRoles).mapValues { (key, value) -> color(value, key) }
        validateContrast(parsedColors, mode)
        val parsedText = mutableMapOf<String, ThemeTextToken>()
        typography?.let { obj -> for (key in obj.keys()) {
            if (key !in textRoles) throw ThemeFormatException(R.string.theme_err_font_role, key)
            val value = obj.optJSONObject(key) ?: throw ThemeFormatException(R.string.theme_err_font, key)
            val size = number(value, "sizeSp", 10f, if (key == "headline") 32f else 24f)
            val line = number(value, "lineHeightSp", size, size * 1.8f)
            val weight = value.optInt("weight", -1)
            if (weight !in listOf(400, 500, 600, 700)) throw ThemeFormatException(R.string.theme_err_font_weight)
            if (value.keys().asSequence().any { it !in setOf("sizeSp", "lineHeightSp", "weight") }) throw ThemeFormatException(R.string.theme_err_font_param)
            parsedText[key] = ThemeTextToken(size, line, weight)
        } }
        val parsedShapes = scalarNumbers(shapes, shapeRoles, 0f, 32f)
        val parsedMetrics = mutableMapOf<String, Float>()
        metrics?.let { obj -> for (key in obj.keys()) {
            val range = metricRanges[key] ?: throw ThemeFormatException(R.string.theme_err_metric, key)
            parsedMetrics[key] = number(obj, key, range.start, range.endInclusive)
        } }
        val parsedIcons = scalarStrings(icons, iconSlots)
        if (parsedIcons.any { (slot, glyph) -> glyph !in glyphsForSlot.getValue(slot) }) throw ThemeFormatException(R.string.theme_err_icon)
        val parsedPreview = scalarStrings(preview, setOf("background", "surface", "primary", "userMessage")).mapValues { (key, value) -> color(value, key) }
        val preset = motion?.let { obj ->
            if (obj.length() == 0) null else {
                if (obj.length() != 1 || !obj.has("preset")) throw ThemeFormatException(R.string.theme_err_motion_param)
                (obj.opt("preset") as? String)?.takeIf { it in setOf("standard", "calm", "none") }
                    ?: throw ThemeFormatException(R.string.theme_err_motion_preset)
            }
        }
        if ((parsedColors.isNotEmpty() && "colors" !in capabilities) ||
            (parsedText.isNotEmpty() && "typography" !in capabilities) ||
            (parsedShapes.isNotEmpty() && "shapes" !in capabilities) ||
            (parsedMetrics.isNotEmpty() && "metrics" !in capabilities) ||
            (parsedIcons.isNotEmpty() && "icons" !in capabilities) ||
            (preset != null && "motion" !in capabilities))
            throw ThemeFormatException(R.string.theme_err_tokens)
        return ThemeSpec(id, name, author, version, description, mode, capabilities, parsedColors, parsedText, parsedShapes, parsedMetrics, parsedIcons, parsedPreview, preset)
    }

    private fun requiredText(obj: JSONObject, key: String, max: Int): String = optionalText(obj, key, max).ifBlank { throw ThemeFormatException(R.string.theme_err_field_missing, key) }
    private fun optionalText(obj: JSONObject, key: String, max: Int): String {
        if (!obj.has(key)) return ""
        val value = obj.opt(key) as? String ?: throw ThemeFormatException(R.string.theme_err_field, key)
        if (value.length > max || value.any { it.isISOControl() }) throw ThemeFormatException(R.string.theme_err_field, key)
        return value.trim()
    }
    private fun color(value: String, key: String): String {
        if (!colorPattern.matches(value)) throw ThemeFormatException(R.string.theme_err_color, key)
        return value.uppercase()
    }
    private fun scalarStrings(obj: JSONObject?, allowed: Set<String>): Map<String, String> {
        if (obj == null) return emptyMap()
        return obj.keys().asSequence().associateWith { key ->
            if (key !in allowed) throw ThemeFormatException(R.string.theme_err_token_unknown, key)
            obj.opt(key) as? String ?: throw ThemeFormatException(R.string.theme_err_token, key)
        }
    }
    private fun scalarNumbers(obj: JSONObject?, allowed: Set<String>, min: Float, max: Float): Map<String, Float> {
        if (obj == null) return emptyMap()
        return obj.keys().asSequence().associateWith { key ->
            if (key !in allowed) throw ThemeFormatException(R.string.theme_err_token_unknown, key)
            number(obj, key, min, max)
        }
    }
    private fun number(obj: JSONObject, key: String, min: Float, max: Float): Float {
        val raw = obj.opt(key)
        val n = (raw as? Number)?.toFloat() ?: throw ThemeFormatException(R.string.theme_err_number, key)
        if (!n.isFinite() || n < min || n > max) throw ThemeFormatException(R.string.theme_err_range, key)
        return n
    }

    private fun validateContrast(colors: Map<String, String>, mode: String) {
        val variants = if (mode == "adaptive") listOf(false, true) else listOf(mode == "dark")
        for (dark in variants) {
            val background = colors["background"] ?: if (dark) "#0E1514" else "#F7FBF9"
            val surface = colors["surface"] ?: if (dark) "#0E1514" else "#F7FBF9"
            val primaryText = colors["textPrimary"] ?: if (dark) "#DEE4E1" else "#171D1C"
            val secondaryText = colors["textSecondary"] ?: if (dark) "#BEC9C6" else "#3F4947"
            val elevated = colors["surfaceElevated"] ?: surface
            val assistant = colors["assistantMessage"] ?: surface
            if (contrast(primaryText, background) < 4.5 || contrast(primaryText, surface) < 4.5 ||
                contrast(primaryText, elevated) < 4.5 || contrast(primaryText, assistant) < 4.5 ||
                contrast(secondaryText, surface) < 3.0 || contrast(secondaryText, assistant) < 3.0)
                throw ThemeFormatException(R.string.theme_err_contrast_text)
            val mediaChrome = colors["mediaChrome"] ?: if (dark) "#0E1514" else "#171D1C"
            val mediaText = colors["mediaText"] ?: "#FFFFFF"
            if (("mediaChrome" in colors || "mediaText" in colors) && contrast(mediaText, mediaChrome) < 4.5)
                throw ThemeFormatException(R.string.theme_err_contrast_viewer)
            val noticeBackground = colors["noticeBackground"] ?: if (dark) "#303134" else "#303134"
            val noticeText = colors["noticeText"] ?: "#FFFFFF"
            if (("noticeBackground" in colors || "noticeText" in colors) && contrast(noticeText, noticeBackground) < 4.5)
                throw ThemeFormatException(R.string.theme_err_contrast_notice)
        }
    }

    private fun contrast(a: String, b: String): Double {
        fun luminance(hex: String): Double {
            val rgb = (0..2).map { index -> hex.substring(1 + index * 2, 3 + index * 2).toInt(16) / 255.0 }
            val linear = rgb.map { if (it <= 0.04045) it / 12.92 else Math.pow((it + 0.055) / 1.055, 2.4) }
            return 0.2126 * linear[0] + 0.7152 * linear[1] + 0.0722 * linear[2]
        }
        val x = luminance(a); val y = luminance(b)
        return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)
    }
}
