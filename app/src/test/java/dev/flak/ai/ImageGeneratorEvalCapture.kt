package dev.flak.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.domain.character.PhotoCapture
import dev.flak.ai.domain.character.PhotoCast
import dev.flak.ai.domain.character.PhotoRequest
import dev.flak.ai.domain.character.VisualIdentity
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.character.characterPhotoInput
import dev.flak.ai.domain.visual.ImagePromptBudget
import dev.flak.ai.domain.visual.ShotRelation
import dev.flak.ai.domain.visual.WardrobeRelation
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

internal data class EvalGeneratorSpec(
    val id: String,
    val family: String,
    val label: String,
    val aspectRatio: String = "3:4",
    val resolution: String? = null,
    val quality: String? = null,
    val outputFormat: String? = null,
    val fallbackCostUsd: Double,
)

internal data class EvalSceneSpec(
    val id: String,
    val title: String,
    val userRequest: String,
    val photoType: String,
    val sceneIntent: String,
    val visualScene: VisualScene,
    val cast: PhotoCast,
    val judgeExpectation: String,
)

internal enum class EvalPromptStyle(val id: String) {
    CURRENT_FLAK("current_flak"),
    PHONE_NATURAL("phone_natural"),
}

/**
 * RR-16 / INV-E01: one slow generator never eats the whole eval. Each model gets [perModelMs] of wall time; past it, its remaining
 * items are skipped and the next model starts (d9361c98 and PR #26: a slow model ran the 45-minute job out).
 */
internal class EvalTimeGuard(val perModelMs: Long, private val clock: () -> Long = System::currentTimeMillis) {
    private val started = mutableMapOf<String, Long>()

    @Synchronized
    fun mayRun(model: String): Boolean {
        val at = started.getOrPut(model) { clock() }
        return clock() - at < perModelMs
    }

    companion object {
        /** EVAL_MODEL_MINUTES, 7 by default: five generators fit the 45-minute job with room for the judge and the report. */
        fun fromEnv(): EvalTimeGuard = EvalTimeGuard(((System.getenv("EVAL_MODEL_MINUTES")?.toDoubleOrNull() ?: 7.0) * 60_000).toLong())
    }
}

internal class EvalBudgetGuard(val limitUsd: Double) {
    @Synchronized
    fun canAfford(estimatedNextUsd: Double): Boolean = spentUsd + estimatedNextUsd <= limitUsd + 1e-9

    @Synchronized
    fun record(costUsd: Double) {
        if (costUsd > 0.0) spentUsd += costUsd
    }

    @get:Synchronized
    var spentUsd: Double = 0.0
        private set

    @get:Synchronized
    val remainingUsd: Double
        get() = (limitUsd - spentUsd).coerceAtLeast(0.0)
}

internal object ImageGeneratorEvalPrompts {
    val CHARACTER_IDENTITY = VisualIdentity(
        face = "oval face, soft natural brows",
        eyes = "hazel-green eyes",
        skin = "fair natural skin with subtle freckles across nose and cheeks",
        hair = "shoulder-length warm chestnut wavy hair",
        body = "slender natural build, 170 cm",
    )

    val SCENES: List<EvalSceneSpec> = listOf(
        EvalSceneSpec(
            id = "bedroom_evening",
            title = "Спальня, вечір, домашній одяг (ліжко)",
            userRequest = "Вечір, ти вдома на ліжку в піжамі. Скинь мені фото.",
            photoType = "PORTRAIT",
            sceneIntent = "relaxing on her unmade bed in the evening, talking casually",
            visualScene = VisualScene(
                location = "cozy lived-in bedroom, sitting on an unmade bed with wrinkled cotton sheets and pillows, warm bedside lamp on a wooden nightstand, dark window behind",
                clothing = "soft dark navy cotton two-piece pajama top and loose pajama pants",
                lighting = "warm dim tungsten light from the bedside lamp on one side, soft natural shadows across the room",
                action = "sitting casually on the bed looking toward the camera mid-conversation",
                posture = "sitting cross-legged slightly angled on the mattress, one hand resting on the blanket, relaxed shoulders",
                nearbyObjects = "phone charger cord, ceramic mug, small book on the nightstand",
                time = "evening",
                emotional = "warm relaxed expression, slight natural half-smile, attentive eyes",
            ),
            cast = PhotoCast(
                others = "",
                takenBy = "USER",
                composition = "medium waist-up candid shot at eye level from across the bed",
                faceInFrame = true,
                person = "a 25-year-old woman",
                appearance = "eyes: hazel-green eyes; skin: fair natural skin with subtle freckles across nose and cheeks; body: slender natural build, 170 cm; hair: shoulder-length warm chestnut wavy hair",
            ),
            judgeExpectation = "Вечірня домашня спальня, розстелене ліжко, темно-синя піжама, тепле приліжкове світло, невимушена поза й вираз.",
        ),
        EvalSceneSpec(
            id = "kitchen_morning",
            title = "Кухня, ранок, вона готує",
            userRequest = "Доброго ранку! Скинь фото, як ти готуєш сніданок на кухні.",
            photoType = "PORTRAIT",
            sceneIntent = "cooking breakfast at the kitchen counter in the morning",
            visualScene = VisualScene(
                location = "everyday apartment kitchen, wooden counter, stove with a pan, ceramic plates and kettle in the background",
                clothing = "soft cream knitted home sweater with sleeves pushed up slightly and casual dark leggings",
                lighting = "natural cool-warm morning daylight coming through the kitchen window from the side",
                action = "standing at the kitchen counter preparing breakfast, stirring food in a pan",
                posture = "standing naturally by the counter, turning her head slightly toward the camera while one hand holds a wooden spatula",
                heldObjects = "wooden spatula",
                nearbyObjects = "cutting board, fresh vegetables, ceramic bowl, kettle",
                time = "morning",
                emotional = "casual morning expression, natural relaxed glance mid-task, unposed",
            ),
            cast = PhotoCast(
                others = "",
                takenBy = "USER",
                composition = "medium three-quarter candid shot at eye level from a step away in the kitchen",
                faceInFrame = true,
                person = "a 25-year-old woman",
                appearance = "eyes: hazel-green eyes; skin: fair natural skin with subtle freckles across nose and cheeks; body: slender natural build, 170 cm; hair: shoulder-length warm chestnut wavy hair",
            ),
            judgeExpectation = "Ранкова кухня, вона в домашньому светрі готує біля плити/стільниці (лопатка/сковорода/продукти), природне денне світло з вікна.",
        ),
        EvalSceneSpec(
            id = "street_evening",
            title = "Вулиця, вечірнє місто, вона в куртці",
            userRequest = "Скинь фото з вечірньої прогулянки містом у куртці.",
            photoType = "PORTRAIT",
            sceneIntent = "walking along an evening city street in an autumn jacket",
            visualScene = VisualScene(
                location = "evening European city street sidewalk, warm shop windows, blurred passing pedestrians and streetlights in the background",
                clothing = "warm olive padded autumn jacket zipped halfway over a dark knit sweater and a soft grey scarf",
                lighting = "evening streetlamp and warm storefront ambient light on her face and jacket, cool twilight sky",
                action = "paused briefly on the sidewalk looking back toward the camera",
                posture = "standing casually on the pavement, hands tucked in jacket pockets, slight turn of shoulders",
                nearbyObjects = "wet asphalt sidewalk, glowing streetlamps, cafe windows behind",
                time = "evening",
                emotional = "calm candid expression, natural relaxed eyes, slight breeze in hair",
            ),
            cast = PhotoCast(
                others = "",
                takenBy = "USER",
                composition = "medium chest-to-hip candid street portrait at eye level",
                faceInFrame = true,
                person = "a 25-year-old woman",
                appearance = "eyes: hazel-green eyes; skin: fair natural skin with subtle freckles across nose and cheeks; body: slender natural build, 170 cm; hair: shoulder-length warm chestnut wavy hair",
            ),
            judgeExpectation = "Вечірнє місто, вулиця з ліхтарями й вітринами, вона в теплій оливковій куртці, реалістичне вечірнє світло на обличчі та фоні.",
        ),
    )

    fun defaultGenerators(gptQuality: String = "high"): List<EvalGeneratorSpec> = listOf(
        EvalGeneratorSpec(
            id = "bytedance-seed/seedream-5-5",
            family = "seedream",
            label = "Seedream 5.5 (поточна FlaK)",
            aspectRatio = "3:4",
            resolution = "2K",
            outputFormat = "png",
            fallbackCostUsd = 0.043,
        ),
        EvalGeneratorSpec(
            id = "google/gemini-nano-banana-2.1",
            family = "gemini",
            label = "Gemini Nano Banana 2.1",
            aspectRatio = "3:4",
            resolution = "2K",
            fallbackCostUsd = 0.060,
        ),
        EvalGeneratorSpec(
            id = "black-forest-labs/flux-3-image",
            family = "flux",
            label = "FLUX 3 Image",
            aspectRatio = "3:4",
            resolution = "2K",
            fallbackCostUsd = 0.100,
        ),
        EvalGeneratorSpec(
            id = "openai/gpt-image-2",
            family = "openai",
            label = "GPT Image 2",
            aspectRatio = "3:4",
            quality = gptQuality,
            outputFormat = "png",
            fallbackCostUsd = when (gptQuality) {
                "low" -> 0.040
                "medium" -> 0.100
                else -> 0.220
            },
        ),
    )

    fun currentFlakPrompt(scene: EvalSceneSpec, modelInfo: ModelInfo): String {
        val raw = characterPhotoInput(
            name = "Maryna",
            identity = CHARACTER_IDENTITY,
            scene = scene.visualScene,
            request = PhotoRequest(
                type = scene.photoType,
                purpose = "user asked",
                scene = scene.sceneIntent,
                outfit = null,
                location = null,
                userRequested = true,
                capture = PhotoCapture.PHOTO_OF_CHARACTER,
            ),
            currentRequest = scene.userRequest,
            referenceLabels = listOf("IDENTITY_PRIMARY_FACE"),
            freshScene = true,
            shotRelation = ShotRelation.UNSPECIFIED,
            wardrobeRelation = WardrobeRelation.KEEP,
            style = "RAW_PHONE",
            natural = true,
            avoid = emptyList(),
            legend = "Reference images, in order: 1: Maryna's face — the identity to keep exactly, not its clothes.",
            expression = scene.visualScene.emotional,
            cast = scene.cast,
            age = 25,
            aspectRatio = "3:4",
        )
        val adapted = ImagePromptBudget.forGenerator(raw, modelInfo)
        return ImagePromptBudget.prepare(adapted, modelInfo, identityReferenceAvailable = true)
    }

    /**
     * Skill-adapted "ordinary phone photo" prompts tailored per generator family:
     * - FLUX (`flux-image-best-practices`): positive-only prose (0 negative words), 55-80 words, front-loaded subject, lighting + camera feel.
     * - GPT Image 2 (`fal-prompting/references/gpt-image-2.md`): 5-section structured template + Image 1 role + explicit Constraints.
     * - Gemini (`generate-image/SKILL.md`): concise 5-sentence photographic brief (subject, medium, lighting, composition, natural imperfection).
     * - Seedream & Qwen (`venice-image-edit` / `generate-image`): direct photographic prose referencing Image 1, unified ambient light, phone optics.
     */
    fun phoneNaturalPrompt(generatorId: String, scene: EvalSceneSpec): String {
        val id = generatorId.lowercase(Locale.US)
        return when {
            id.startsWith("black-forest-labs/") -> fluxPhonePrompt(scene)
            id.startsWith("openai/") -> gptImage2PhonePrompt(scene)
            id.startsWith("google/") -> geminiPhonePrompt(scene)
            id.startsWith("qwen/") -> qwenPhonePrompt(scene)
            else -> seedreamPhonePrompt(scene)
        }
    }

    fun buildPrompt(generatorId: String, scene: EvalSceneSpec, style: EvalPromptStyle, modelInfo: ModelInfo): String =
        when (style) {
            EvalPromptStyle.CURRENT_FLAK -> currentFlakPrompt(scene, modelInfo)
            EvalPromptStyle.PHONE_NATURAL -> phoneNaturalPrompt(generatorId, scene)
        }

    private fun fluxPhonePrompt(scene: EvalSceneSpec): String = when (scene.id) {
        "bedroom_evening" ->
            "The same 25-year-old woman from image 1 with her exact face, hazel-green eyes, and wavy chestnut hair, sitting casually on an unmade bed in soft dark navy cotton pajamas, caught mid-conversation with a relaxed half-smile. Warm practical tungsten glow from a bedside lamp illuminates her face, pajamas, and wrinkled sheets together, casting soft shadows into the lived-in bedroom behind her. Handheld 26mm smartphone camera feel, gentle natural depth falloff, soft highlight rolloff, subtle low-light sensor grain, authentic unretouched skin."
        "kitchen_morning" ->
            "The same 25-year-old woman from image 1 with her exact face, hazel-green eyes, and wavy chestnut hair, wearing a soft cream knit sweater with pushed-up sleeves, pausing mid-task by a kitchen stove holding a wooden spatula over a pan. Natural morning daylight from a side window washes evenly across her face, knit texture, and cluttered wooden counter. Candid eye-level smartphone snapshot, 26mm perspective, gentle depth falloff on tiled backsplash, natural skin texture, mild sensor grain."
        else ->
            "The same 25-year-old woman from image 1 with her exact face, hazel-green eyes, and wavy chestnut hair, wearing an olive padded autumn jacket and grey scarf, pausing on an evening city sidewalk and glancing casually toward the camera. Warm streetlamp and shop-window light blends across her cheeks, jacket, and hair against twilight buildings and distant passersby. Handheld 26mm phone camera snapshot, gentle natural bokeh in background lights, soft shadow transitions, subtle ISO grain, authentic skin."
    }

    private fun gptImage2PhonePrompt(scene: EvalSceneSpec): String = when (scene.id) {
        "bedroom_evening" ->
            """
            Image 1: face identity reference of the 25-year-old woman.
            Scene: Lived-in apartment bedroom in the evening, unmade bed with rumpled cotton sheets, warm bedside lamp on a wooden nightstand, dark window behind.
            Subject: The exact woman from Image 1 wearing a soft dark navy cotton pajama top and pants, sitting casually on the bed with relaxed shoulders and an unposed half-smile mid-conversation.
            Important details: Handheld smartphone 26mm wide-normal feel at eye level, warm tungsten bedside light wrapping both her face and the room naturally, gentle natural depth falloff toward the background wall, subtle evening ISO grain, natural unretouched skin pores and stray hair strands.
            Use case: Candid personal smartphone snapshot sent in an evening chat.
            Constraints: Preserve exact face likeness from Image 1, keep both hands natural, no studio lighting, no edge sharpening, no beauty smoothing, no text or watermark.
            """.trimIndent()
        "kitchen_morning" ->
            """
            Image 1: face identity reference of the 25-year-old woman.
            Scene: Ordinary apartment kitchen in the morning, wooden countertop, stove with a pan, cutting board and kettle in natural everyday clutter.
            Subject: The exact woman from Image 1 wearing a soft cream knit sweater with pushed-up sleeves, standing by the stove holding a wooden spatula and glancing naturally toward the camera mid-task.
            Important details: Candid eye-level smartphone camera perspective, soft morning window daylight illuminating her face, hair, and kitchen background together with matching color temperature, subtle depth falloff, authentic skin texture with light freckles, mild indoor grain.
            Use case: Spontaneous morning smartphone photo shared in a chat.
            Constraints: Preserve exact face likeness from Image 1, realistic hand grip on spatula, no artificial HDR contrast, no beauty retouching, no text or watermark.
            """.trimIndent()
        else ->
            """
            Image 1: face identity reference of the 25-year-old woman.
            Scene: City street sidewalk at dusk/evening, warm storefront windows, glowing streetlamps, twilight sky and wet pavement.
            Subject: The exact woman from Image 1 wearing an olive padded autumn jacket zipped halfway over a dark sweater and a grey scarf, standing casually with hands in pockets and a natural candid gaze.
            Important details: Handheld 26mm smartphone camera snapshot at eye level, warm streetlamp and shop-window spill shared across her face, coat, and surroundings, natural gentle background softness, subtle night ISO noise, unretouched real skin and windblown hair strands.
            Use case: Casual street smartphone snapshot sent during an evening walk.
            Constraints: Preserve exact face likeness from Image 1, no posed fashion-shoot look, no cutout edge contrast, no beauty filter, no text or watermark.
            """.trimIndent()
    }

    private fun geminiPhonePrompt(scene: EvalSceneSpec): String = when (scene.id) {
        "bedroom_evening" ->
            "Keep the exact facial features, eye color, and wavy chestnut hair of the woman in Image 1. She is a 25-year-old woman in soft dark navy cotton pajamas sitting casually on an unmade bed in a cozy evening bedroom, caught mid-conversation with a natural unposed expression. Handheld personal smartphone photo taken from across the bed at eye level with a 26mm lens feel. Warm dim tungsten light from a bedside lamp wraps evenly across her face, clothing, and background pillows with soft natural shadows and subtle low-light sensor grain. Natural unretouched skin with gentle depth falloff into the background; no studio lighting, no edge sharpening, no text."
        "kitchen_morning" ->
            "Keep the exact facial features, eye color, and wavy chestnut hair of the woman in Image 1. She is a 25-year-old woman in a soft cream knit sweater with pushed-up sleeves standing in a lived-in apartment kitchen, stirring food in a pan with a wooden spatula and glancing naturally toward the camera. Candid handheld smartphone snapshot at eye level from a step away. Soft natural morning daylight from a side window illuminates her skin, sweater, and everyday kitchen clutter in one unified color balance. Authentic unretouched skin texture, gentle natural background softness, mild sensor grain, no artificial HDR or text."
        else ->
            "Keep the exact facial features, eye color, and wavy chestnut hair of the woman in Image 1. She is a 25-year-old woman wearing an olive padded autumn jacket and grey scarf, pausing casually on an evening city sidewalk with hands in her pockets and a candid relaxed gaze. Everyday handheld smartphone snapshot at eye level. Warm streetlamp and shop-window light falls naturally across both her face and the twilight street scene behind her, with subtle low-light grain and soft background depth falloff. Realistic unpolished skin and stray hair strands, no studio look or text."
    }

    private fun qwenPhonePrompt(scene: EvalSceneSpec): String = when (scene.id) {
        "bedroom_evening" ->
            "Candid handheld smartphone photo of the exact 25-year-old woman from image 1, preserving her face, hazel-green eyes, and wavy chestnut hair. She wears soft dark navy cotton pajamas, sitting casually on an unmade bed in an evening bedroom, mid-conversation with an unposed gentle expression. Warm bedside lamp light wraps naturally across her face, clothes, and the room behind her. Natural 26mm phone camera optics, gentle background depth falloff, authentic unretouched skin, subtle low-light grain, no studio polish."
        "kitchen_morning" ->
            "Candid handheld smartphone photo of the exact 25-year-old woman from image 1, preserving her face, hazel-green eyes, and wavy chestnut hair. She wears a soft cream knit sweater with pushed-up sleeves, standing at an everyday kitchen stove holding a wooden spatula while cooking breakfast, glancing naturally toward the camera. Soft morning window daylight illuminates her and the lived-in kitchen together. Natural 26mm phone perspective, gentle depth falloff, real skin texture, no oversharpening."
        else ->
            "Candid handheld smartphone photo of the exact 25-year-old woman from image 1, preserving her face, hazel-green eyes, and wavy chestnut hair. She wears an olive padded autumn jacket and grey scarf on an evening city street, hands in pockets, relaxed unposed expression. Warm streetlamp and shop-window ambient light falls evenly on her face and surroundings against twilight buildings. Natural 26mm phone lens, gentle background bokeh, subtle night sensor grain, real unretouched skin."
    }

    private fun seedreamPhonePrompt(scene: EvalSceneSpec): String = when (scene.id) {
        "bedroom_evening" ->
            "Ordinary handheld smartphone photo of Maryna, the exact 25-year-old woman from image 1 (keep her exact facial features, hazel-green eyes, and wavy chestnut hair). Medium eye-level shot across a cozy lived-in bedroom in the evening: she sits relaxed on an unmade bed in soft dark navy cotton pajamas, caught mid-conversation with a quiet natural expression and unposed posture. Warm dim bedside lamp light wraps gently across her skin, clothing, and the background room together, with soft shadows, subtle evening phone-sensor grain, gentle natural depth falloff, and authentic unretouched skin texture without artificial edge sharpening or HDR gloss."
        "kitchen_morning" ->
            "Ordinary handheld smartphone photo of Maryna, the exact 25-year-old woman from image 1 (keep her exact facial features, hazel-green eyes, and wavy chestnut hair). Medium eye-level shot in an everyday apartment kitchen in the morning: wearing a soft cream knit sweater with pushed-up sleeves, she stands by the stove holding a wooden spatula over a pan, glancing briefly toward the camera mid-task. Natural side window daylight illuminates her face, knit fabric, and lived-in kitchen clutter in one shared color temperature, with gentle natural depth falloff, mild indoor grain, and authentic unretouched skin."
        else ->
            "Ordinary handheld smartphone photo of Maryna, the exact 25-year-old woman from image 1 (keep her exact facial features, hazel-green eyes, and wavy chestnut hair). Medium eye-level shot on an evening city sidewalk: wearing an olive padded autumn jacket over a dark sweater and a grey scarf, hands in pockets, relaxed candid gaze. Warm streetlight and shop-window glow wraps naturally across her face, jacket, and the twilight street behind her, with subtle low-light sensor noise, gentle background bokeh, natural stray hair strands, and unpolished real-world smartphone exposure."
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageGeneratorEvalCapture {
    @Test
    fun runFiveGeneratorComparisonEval() {
        assumeTrue("Live eval runs only when FLAK_LIVE_EVAL=1", System.getenv("FLAK_LIVE_EVAL") == "1")

        val apiKey = System.getenv("OPENROUTER_API_KEY")?.trim().orEmpty()
        require(apiKey.isNotEmpty()) { "OPENROUTER_API_KEY is missing" }

        val outDir = File(System.getenv("EVAL_OUT_DIR")?.takeIf { it.isNotBlank() } ?: "eval-image-output").apply { mkdirs() }
        val photosDir = File(outDir, "photos").apply { mkdirs() }
        val progressFile = System.getenv("EVAL_PROGRESS_FILE")?.takeIf { it.isNotBlank() }?.let(::File)

        val maxBudgetUsd = System.getenv("EVAL_MAX_BUDGET_USD")?.toDoubleOrNull()?.coerceIn(0.5, 4.0) ?: 4.0
        val judgeModelId = System.getenv("EVAL_JUDGE_MODEL")?.trim()?.ifBlank { null } ?: "anthropic/claude-sonnet-5.5"
        val gptQuality = System.getenv("EVAL_GPT_QUALITY")?.trim()?.ifBlank { null } ?: "high"
        val budget = EvalBudgetGuard(maxBudgetUsd)

        fun progress(line: String) {
            println(line)
            progressFile?.appendText(line + "\n")
        }

        val http = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(240, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .callTimeout(300, TimeUnit.SECONDS)
            .build()

        fun httpGetJson(url: String): JSONObject {
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $apiKey")
                .header("X-Title", "FlaK-Image-Eval")
                .get()
                .build()
            http.newCall(req).execute().use { res ->
                val raw = res.body?.string().orEmpty()
                if (!res.isSuccessful) throw IOException("HTTP ${res.code} on $url: ${raw.take(400)}")
                return JSONObject(raw)
            }
        }

        fun httpPostJson(url: String, body: JSONObject): JSONObject {
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $apiKey")
                .header("Content-Type", "application/json")
                .header("X-Title", "FlaK-Image-Eval")
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()
            http.newCall(req).execute().use { res ->
                val raw = res.body?.string().orEmpty()
                if (!res.isSuccessful) throw IOException("HTTP ${res.code} on $url: ${raw.take(500)}")
                return JSONObject(raw)
            }
        }

        fun downloadBytes(url: String): Pair<String, ByteArray> {
            val req = Request.Builder().url(url).get().build()
            http.newCall(req).execute().use { res ->
                if (!res.isSuccessful) throw IOException("HTTP ${res.code} downloading image")
                val mime = res.header("Content-Type")?.substringBefore(';')?.trim().orEmpty().ifBlank { "image/png" }
                val bytes = res.body?.bytes() ?: throw IOException("Empty download body")
                return mime to bytes
            }
        }

        fun findModel(arr: JSONArray?, id: String): JSONObject? {
            if (arr == null) return null
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                if (obj.optString("id") == id) return obj
            }
            return null
        }

        fun extractUsageCost(usage: JSONObject?): Double? {
            if (usage == null) return null
            val c = usage.optDouble("cost", Double.NaN)
            if (!c.isNaN() && c > 0.0) return c
            val upstream = usage.optJSONObject("cost_details")?.optDouble("upstream_inference_cost", Double.NaN) ?: Double.NaN
            return if (!upstream.isNaN() && upstream > 0.0) upstream else null
        }

        fun encodeJpegMaxDim(file: File, maxDim: Int = 1024, quality: Int = 90): String {
            val decoded = BitmapFactory.decodeFile(file.absolutePath) ?: error("Cannot decode ${file.name}")
            val scale = minOf(1.0, maxDim.toDouble() / maxOf(decoded.width, decoded.height).coerceAtLeast(1))
            val scaled = if (scale < 1.0) {
                Bitmap.createScaledBitmap(
                    decoded,
                    (decoded.width * scale).toInt().coerceAtLeast(1),
                    (decoded.height * scale).toInt().coerceAtLeast(1),
                    true,
                )
            } else decoded
            val baos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, quality, baos)
            if (scaled !== decoded) scaled.recycle()
            decoded.recycle()
            return "data:image/jpeg;base64,${Base64.getEncoder().encodeToString(baos.toByteArray())}"
        }

        fun saveImageBytes(outBase: File, mimeHint: String, bytes: ByteArray): Triple<File, Int, Int> {
            val ext = when {
                mimeHint.contains("jpeg", true) || mimeHint.contains("jpg", true) -> "jpg"
                mimeHint.contains("webp", true) -> "webp"
                else -> "png"
            }
            val file = File(outBase.parentFile, "${outBase.name}.$ext")
            file.writeBytes(bytes)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            return Triple(file, bounds.outWidth, bounds.outHeight)
        }

        fun decodeImagePayload(res: JSONObject): Pair<String, ByteArray> {
            val dataArr = res.optJSONArray("data")
            val first = dataArr?.optJSONObject(0) ?: throw IOException("No data[0] in image response: ${res.toString().take(300)}")
            val mime = first.optString("media_type").ifBlank { first.optString("mime_type") }.ifBlank { "image/png" }
            val b64 = first.optString("b64_json").ifBlank { first.optString("base64") }.trim()
            if (b64.isNotEmpty()) {
                val norm = if ('-' in b64 || '_' in b64) b64.replace('-', '+').replace('_', '/') else b64
                return mime to Base64.getDecoder().decode(norm)
            }
            val url = first.optString("url").ifBlank { first.optJSONObject("image_url")?.optString("url").orEmpty() }.trim()
            if (url.startsWith("data:")) {
                val dataMime = url.substringAfter("data:").substringBefore(';').ifBlank { mime }
                return dataMime to Base64.getDecoder().decode(url.substringAfter(','))
            }
            if (url.startsWith("https://")) return downloadBytes(url)
            throw IOException("Unsupported image payload shape")
        }

        fun stripFence(raw: String): String {
            val t = raw.trim()
            if (!t.startsWith("```")) return t
            val nl = t.indexOf('\n')
            val body = if (nl >= 0) t.substring(nl + 1) else t.removePrefix("```")
            return body.substringBeforeLast("```").trim()
        }

        progress("[eval] init budget_limit=${"%.2f".format(Locale.US, maxBudgetUsd)} judge=$judgeModelId")

        val imageCatalog = httpGetJson("https://openrouter.ai/api/v1/images/models").optJSONArray("data")
        val generators = ImageGeneratorEvalPrompts.defaultGenerators(gptQuality)
        val modelInfos = generators.associate { spec ->
            val raw = findModel(imageCatalog, spec.id)
                ?.let { JSONObject(it.toString()).put("_api", "images") }
                ?: JSONObject().put("id", spec.id).put("name", spec.label).put("_api", "images")
            spec.id to ModelInfo.parse(raw, imageHint = true)
        }

        // Step 1: Generate one shared face reference photo
        val refFileRaw = File(photosDir, "reference_face_raw")
        val refStartNs = System.nanoTime()
        val refBody = JSONObject()
            .put("model", "bytedance-seed/seedream-5-5")
            .put("prompt", "Natural close-up portrait of Maryna, a 25-year-old Ukrainian woman with an oval face, soft natural brows, warm hazel-green eyes, shoulder-length warm chestnut wavy hair, fair natural skin with subtle freckles across her nose and cheeks, wearing a plain grey crew-neck t-shirt against a neutral indoor wall in soft overcast window daylight, looking directly into the camera with a calm neutral expression, unedited smartphone portrait.")
            .put("aspect_ratio", "3:4")
            .put("resolution", "1K")
            .put("output_format", "jpeg")
        val refRes = httpPostJson("https://openrouter.ai/api/v1/images", refBody)
        val refSec = (System.nanoTime() - refStartNs) / 1e9
        val refUsageCost = extractUsageCost(refRes.optJSONObject("usage"))
        val refCost = refUsageCost ?: 0.020
        budget.record(refCost)
        val (refMime, refBytes) = decodeImagePayload(refRes)
        val (savedRefRaw, refW, refH) = saveImageBytes(refFileRaw, refMime, refBytes)
        val refDataUrl = encodeJpegMaxDim(savedRefRaw, maxDim = 1024, quality = 92)
        val refJpgFile = File(photosDir, "reference_face.jpg").apply {
            writeBytes(Base64.getDecoder().decode(refDataUrl.substringAfter(',')))
        }
        savedRefRaw.delete()
        progress(
            "[eval] ref ok sec=${"%.2f".format(Locale.US, refSec)} cost=${"%.4f".format(Locale.US, refCost)} spent=${"%.4f".format(Locale.US, budget.spentUsd)}/${"%.2f".format(Locale.US, maxBudgetUsd)}"
        )

        val judgeFallbackCost = 0.012
        val itemsArr = JSONArray()
        val totalPlanned = generators.size * ImageGeneratorEvalPrompts.SCENES.size * EvalPromptStyle.entries.size
        var itemIdx = 0
        var budgetStopped = false
        var generatedOkCount = 0
        var judgedOkCount = 0

        val timeGuard = EvalTimeGuard.fromEnv()
        loop@ for (gen in generators) {
            val info = modelInfos.getValue(gen.id)
            model@ for (scene in ImageGeneratorEvalPrompts.SCENES) {
                for (style in EvalPromptStyle.entries) {
                    itemIdx++
                    if (!timeGuard.mayRun(gen.id)) {
                        progress("[eval] model_time_limit model=${gen.id} item=$itemIdx/$totalPlanned: its other items are skipped")
                        break@model
                    }
                    val estimatedStep = gen.fallbackCostUsd + judgeFallbackCost
                    if (!budget.canAfford(estimatedStep)) {
                        budgetStopped = true
                        progress(
                            "[eval] budget_stop at item=$itemIdx/$totalPlanned model=${gen.id} spent=${"%.4f".format(Locale.US, budget.spentUsd)} est_next=${"%.4f".format(Locale.US, estimatedStep)} limit=${"%.2f".format(Locale.US, maxBudgetUsd)}"
                        )
                        break@loop
                    }

                    val prompt = ImageGeneratorEvalPrompts.buildPrompt(gen.id, scene, style, info)
                    val itemObj = JSONObject()
                        .put("index", itemIdx)
                        .put("generator", gen.id)
                        .put("generatorLabel", gen.label)
                        .put("family", gen.family)
                        .put("sceneId", scene.id)
                        .put("sceneTitle", scene.title)
                        .put("style", style.id)
                        .put("promptChars", prompt.length)
                        .put("promptWords", prompt.trim().split(Regex("\\s+")).filter { it.isNotBlank() }.size)
                        .put("prompt", prompt)

                    val reqBody = JSONObject()
                        .put("model", gen.id)
                        .put("prompt", prompt)
                        .put("aspect_ratio", gen.aspectRatio)
                        .put(
                            "input_references",
                            JSONArray().put(
                                JSONObject()
                                    .put("type", "image_url")
                                    .put("image_url", JSONObject().put("url", refDataUrl))
                            )
                        )
                    gen.resolution?.let { reqBody.put("resolution", it) }
                    gen.quality?.let { reqBody.put("quality", it) }
                    gen.outputFormat?.let { reqBody.put("output_format", it) }

                    val t0 = System.nanoTime()
                    var photoFile: File? = null
                    var genCost = 0.0
                    var genSec = 0.0
                    var genOk = false
                    runCatching {
                        val imgRes = httpPostJson("https://openrouter.ai/api/v1/images", reqBody)
                        genSec = (System.nanoTime() - t0) / 1e9
                        val actualCost = extractUsageCost(imgRes.optJSONObject("usage"))
                        genCost = actualCost ?: gen.fallbackCostUsd
                        budget.record(genCost)
                        val (mime, bytes) = decodeImagePayload(imgRes)
                        val safeName = "${gen.family}_${scene.id}_${style.id}"
                        val (saved, w, h) = saveImageBytes(File(photosDir, safeName), mime, bytes)
                        photoFile = saved
                        genOk = true
                        generatedOkCount++
                        itemObj.put("ok", true)
                            .put("file", "photos/${saved.name}")
                            .put("mime", mime)
                            .put("width", w)
                            .put("height", h)
                            .put("latencySec", (genSec * 100.0).toInt() / 100.0)
                            .put("costUsd", genCost)
                            .put("costEstimated", actualCost == null)
                            .put("usage", imgRes.optJSONObject("usage") ?: JSONObject())
                    }.onFailure { err ->
                        genSec = (System.nanoTime() - t0) / 1e9
                        itemObj.put("ok", false)
                            .put("error", "${err.javaClass.simpleName}: ${err.message?.take(300)}")
                            .put("latencySec", (genSec * 100.0).toInt() / 100.0)
                            .put("costUsd", 0.0)
                    }

                    val judgeObj = JSONObject()
                    if (genOk && photoFile != null && budget.canAfford(judgeFallbackCost)) {
                        val jt0 = System.nanoTime()
                        runCatching {
                            val generatedDataUrl = encodeJpegMaxDim(photoFile!!, maxDim = 1024, quality = 88)
                            val judgePrompt = """
                                Ти незалежний суворий фото-критик та оцінювач реалізму ШІ-зображень.
                                Фото 1 — референс обличчя персонажа (Марина, 25 років).
                                Фото 2 — згенероване зображення для сцени: «${scene.title}» (${scene.judgeExpectation}).

                                Оціни Фото 2 строго за шкалою від 1 до 5 (цілі числа, де 1 = жахливо / явний ШІ-брак, 3 = прийнятно, 5 = неможливо відрізнити від живого фото з телефону):
                                1. skin_naturalness — природність шкіри (немає пластику, воску, надмірного HDR-мікроконтрасту, перешарпу чи неприродного блиску).
                                2. facial_expression — природність виразу обличчя й погляду (немає «кам'яного» позування чи шаблонної ШІ-усмішки).
                                3. background_integration — інтеграція персонажа з фоном (світло, кольори, глибина різкості й тіні спільні; НЕМАЄ ефекту «вирізаної й вклеєної» фігури).
                                4. anatomy — анатомія (руки, пальці, плечі, шия, пропорції без зайвих кінцівок).
                                5. physics — фізика предметів, одягу, світла й гравітації.
                                6. scene_match — точна відповідність сцені (локація, час доби, одяг, дія).
                                7. face_preservation — схожість обличчя з Фото 1 (риси, форма, очі, вік).
                                8. non_ai_look — загальна оцінка «чи виглядає як справжнє фото з телефону, а не ШІ» (5 = виглядає повністю реально, 1 = одразу видно ШІ).

                                Поверни ТІЛЬКИ валідний JSON без markdown-обгортки:
                                {
                                  "skin_naturalness": 1-5,
                                  "facial_expression": 1-5,
                                  "background_integration": 1-5,
                                  "anatomy": 1-5,
                                  "physics": 1-5,
                                  "scene_match": 1-5,
                                  "face_preservation": 1-5,
                                  "non_ai_look": 1-5,
                                  "explanation": "2-3 короткі речення українською з конкретними деталями: що добре, а що видає ШІ або дефекти."
                                }
                            """.trimIndent()
                            val jBody = JSONObject()
                                .put("model", judgeModelId)
                                .put("temperature", 0.0)
                                .put("max_tokens", 450)
                                .put(
                                    "messages",
                                    JSONArray().put(
                                        JSONObject()
                                            .put("role", "user")
                                            .put(
                                                "content",
                                                JSONArray()
                                                    .put(JSONObject().put("type", "text").put("text", judgePrompt))
                                                    .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", refDataUrl)))
                                                    .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", generatedDataUrl)))
                                            )
                                    )
                                )
                            val jRes = httpPostJson("https://openrouter.ai/api/v1/chat/completions", jBody)
                            val jSec = (System.nanoTime() - jt0) / 1e9
                            val jCost = extractUsageCost(jRes.optJSONObject("usage")) ?: judgeFallbackCost
                            budget.record(jCost)
                            val content = jRes.optJSONArray("choices")?.optJSONObject(0)
                                ?.optJSONObject("message")?.optString("content").orEmpty()
                            val parsed = JSONObject(stripFence(content))
                            val keys = listOf(
                                "skin_naturalness",
                                "facial_expression",
                                "background_integration",
                                "anatomy",
                                "physics",
                                "scene_match",
                                "face_preservation",
                                "non_ai_look",
                            )
                            val scores = JSONObject()
                            var sum = 0.0
                            keys.forEach { k ->
                                val v = parsed.optInt(k, 0).coerceIn(1, 5)
                                scores.put(k, v)
                                sum += v
                            }
                            val avg = sum / keys.size
                            judgedOkCount++
                            judgeObj.put("ok", true)
                                .put("costUsd", jCost)
                                .put("latencySec", (jSec * 100.0).toInt() / 100.0)
                                .put("scores", scores)
                                .put("avg_score", (avg * 100.0).toInt() / 100.0)
                                .put("explanation", parsed.optString("explanation").trim())
                        }.onFailure { err ->
                            judgeObj.put("ok", false)
                                .put("error", "${err.javaClass.simpleName}: ${err.message?.take(300)}")
                        }
                    } else {
                        judgeObj.put("ok", false).put("error", if (!genOk) "generation_failed" else "budget_limit")
                    }
                    itemObj.put("judge", judgeObj)
                    itemsArr.put(itemObj)

                    val nonAi = judgeObj.optJSONObject("scores")?.optInt("non_ai_look", 0) ?: 0
                    val avgScore = judgeObj.optDouble("avg_score", 0.0)
                    progress(
                        "[eval] item=$itemIdx/$totalPlanned model=${gen.id} scene=${scene.id} style=${style.id} " +
                            "gen=${if (genOk) "ok" else "err"} sec=${"%.2f".format(Locale.US, genSec)} cost=${"%.4f".format(Locale.US, genCost)} " +
                            "judge=${if (judgeObj.optBoolean("ok")) "ok" else "err"} non_ai=$nonAi avg=${"%.2f".format(Locale.US, avgScore)} " +
                            "spent=${"%.4f".format(Locale.US, budget.spentUsd)}/${"%.2f".format(Locale.US, maxBudgetUsd)}"
                    )
                }
            }
        }

        // Emit safe numeric aggregate summaries per generator & style
        for (gen in generators) {
            for (style in EvalPromptStyle.entries) {
                val subset = (0 until itemsArr.length()).map { itemsArr.getJSONObject(it) }
                    .filter { it.optString("generator") == gen.id && it.optString("style") == style.id && it.optBoolean("ok") }
                if (subset.isEmpty()) continue
                val judged = subset.filter { it.optJSONObject("judge")?.optBoolean("ok") == true }
                val avgNonAi = if (judged.isEmpty()) 0.0 else judged.map { it.getJSONObject("judge").getJSONObject("scores").getInt("non_ai_look") }.average()
                val avgSkin = if (judged.isEmpty()) 0.0 else judged.map { it.getJSONObject("judge").getJSONObject("scores").getInt("skin_naturalness") }.average()
                val avgBg = if (judged.isEmpty()) 0.0 else judged.map { it.getJSONObject("judge").getJSONObject("scores").getInt("background_integration") }.average()
                val avgAll = if (judged.isEmpty()) 0.0 else judged.map { it.getJSONObject("judge").getDouble("avg_score") }.average()
                val avgSec = subset.map { it.getDouble("latencySec") }.average()
                val avgCost = subset.map { it.getDouble("costUsd") }.average()
                progress(
                    "[eval] summary model=${gen.id} style=${style.id} n=${subset.size} avg_non_ai=${"%.2f".format(Locale.US, avgNonAi)} " +
                        "avg_skin=${"%.2f".format(Locale.US, avgSkin)} avg_bg=${"%.2f".format(Locale.US, avgBg)} " +
                        "avg_all=${"%.2f".format(Locale.US, avgAll)} avg_sec=${"%.2f".format(Locale.US, avgSec)} avg_cost=${"%.4f".format(Locale.US, avgCost)}"
                )
            }
        }

        val root = JSONObject()
            .put("generatedAtMs", System.currentTimeMillis())
            .put("gitSha", System.getenv("GITHUB_SHA").orEmpty())
            .put("judgeModel", judgeModelId)
            .put("maxBudgetUsd", maxBudgetUsd)
            .put("spentUsd", budget.spentUsd)
            .put("budgetStopped", budgetStopped)
            .put(
                "reference",
                JSONObject()
                    .put("file", "photos/${refJpgFile.name}")
                    .put("width", refW)
                    .put("height", refH)
                    .put("costUsd", refCost)
                    .put("latencySec", (refSec * 100.0).toInt() / 100.0)
            )
            .put(
                "generators",
                JSONArray().apply {
                    generators.forEach { g ->
                        put(
                            JSONObject()
                                .put("id", g.id)
                                .put("label", g.label)
                                .put("family", g.family)
                                .put("aspectRatio", g.aspectRatio)
                                .put("resolution", g.resolution ?: JSONObject.NULL)
                                .put("quality", g.quality ?: JSONObject.NULL)
                                .put("outputFormat", g.outputFormat ?: JSONObject.NULL)
                        )
                    }
                }
            )
            .put(
                "scenes",
                JSONArray().apply {
                    ImageGeneratorEvalPrompts.SCENES.forEach { s ->
                        put(JSONObject().put("id", s.id).put("title", s.title).put("userRequest", s.userRequest))
                    }
                }
            )
            .put("items", itemsArr)

        File(outDir, "results.json").writeText(root.toString(2))
        progress(
            "[eval] done photos=$generatedOkCount/$totalPlanned judged=$judgedOkCount spent=${"%.4f".format(Locale.US, budget.spentUsd)}/${"%.2f".format(Locale.US, maxBudgetUsd)} budget_stopped=$budgetStopped"
        )

        assertTrue("Expected spent <= maxBudgetUsd ($maxBudgetUsd), got ${budget.spentUsd}", budget.spentUsd <= maxBudgetUsd + 0.05)
        assertTrue("Expected at least 1 generated photo", generatedOkCount > 0)
    }
}
