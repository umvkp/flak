package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.character.CharacterReferenceStore
import dev.flak.ai.network.VeniceImages
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.LiveEvalNetwork
import java.io.File
import java.util.Base64
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Refactor Stage 2.4 (STAGE2_TEST_PLAN_2026-12-11 § 4.4): one arm of the before/after photo eval. The app's own ChatEngine takes
 * «скинь фото …» in a fresh chat per photo and builds the photo as on the phone — references, prompt, generator parameters — and its
 * image request goes to OpenRouter (or Venice, EVAL_PROVIDER=venice). What comes before the photo (the decision, the scene brief, the request in English, her short reply)
 * is answered from [PhotoEvalScenes], so the other arm gets the same scene and the comparison shows only the app's photo code.
 *
 * Runs only in `photo-eval.yml` (FLAK_LIVE_EVAL=1, FLAK_PHOTO_EVAL=1, the provider's key). Env: EVAL_ARM (a name), EVAL_IMAGE_MODEL,
 * EVAL_REPEATS (1..3), EVAL_SCENES ("all" or ids), EVAL_JUDGE_MODEL (vision, optional), EVAL_MAX_BUDGET_USD (this arm, ≤ 5),
 * EVAL_FACE_FILE (the face reference: used when it exists, otherwise generated once with a fixed seed and written there for the
 * other arm). Output: EVAL_OUT_DIR/results.json and photos/; EVAL_PROGRESS_FILE gets only «[eval]» lines with no prompt text.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoEvalCapture {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var referenceStore: CharacterReferenceStore

    private fun env(name: String, default: String = "") = System.getenv(name)?.trim()?.takeIf { it.isNotEmpty() } ?: default

    private val out by lazy { File(env("EVAL_OUT_DIR", "build/outputs/photo-eval")).apply { mkdirs() } }
    private val photos by lazy { File(out, "photos").apply { mkdirs() } }
    private val progressFile by lazy { env("EVAL_PROGRESS_FILE").takeIf { it.isNotEmpty() }?.let(::File) }
    private val http by lazy { LiveEvalNetwork.client() }
    private val json = "application/json".toMediaType()

    private fun progress(line: String) {
        val safe = "[eval] $line"
        println(safe)
        progressFile?.appendText(safe + "\n")
    }

    @Before fun setUp() {
        assumeTrue("the photo eval runs only in photo-eval.yml", LiveEvalNetwork.photoActive)
        hilt.inject()
    }

    @After fun tearDown() { LiveEvalNetwork.script = null }

    /** The scene now being photographed: what the scripted helpers answer. */
    @Volatile private var scene: PhotoEvalScene? = null

    private fun plain(content: String) = "application/json" to JSONObject().put("choices", JSONArray().put(JSONObject()
        .put("message", JSONObject().put("role", "assistant").put("content", content)).put("finish_reason", "stop"))).toString()

    /** The helpers before the photo, answered as a live model answered them; null sends the request to the provider. */
    private fun script(path: String, body: String): Pair<String, String>? {
        if (!path.endsWith("/chat/completions") || body.contains("PHOTO_EVAL_JUDGE")) return null
        val s = scene ?: return null
        return when {
            body.contains("CHARACTER_TURN_DECISION") -> plain(JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER")
                .put("user_quote", Fixtures.latestUserTurn(body)).put("scene_continuation", false).toString())
            body.contains("CHARACTER_SCENE_BRIEF") -> plain(s.brief.toString())
            body.contains("CHARACTER_REQUEST_IN_ENGLISH") -> plain(s.requestEnglish)
            body.contains("FLAK_PHOTO_CHECK") -> plain("{}")
            body.contains("You maintain long-term memory") -> plain("{\"memories\":[]}")
            body.contains("RUNTIME_TRUTH_CHECK") -> plain("{\"unsupported_runtime_claim\":false,\"unsupported_spans\":[]}")
            body.contains("\"stream\":true") -> "text/event-stream" to listOf(Fixtures.chunk("Тримай)"), Fixtures.finish(), "[DONE]").joinToString("") { "data: $it\n\n" }
            else -> null
        }
    }

    private fun post(path: String, body: JSONObject): JSONObject {
        val request = Request.Builder().url("${LiveEvalNetwork.BASE_URL}$path").header("Authorization", "Bearer ${LiveEvalNetwork.key}")
            .post(body.toString().toRequestBody(json)).build()
        return http.newCall(request).execute().use { r -> val text = r.body!!.string(); check(r.isSuccessful) { "POST $path HTTP ${r.code}: ${text.take(200)}" }; JSONObject(text) }
    }

    /** The face reference both arms share: the run's file, or one picture made now with a fixed seed. */
    private fun face(entries: Map<String, JSONObject>): ByteArray {
        val file = File(env("EVAL_FACE_FILE", File(out, "face.png").path))
        if (file.isFile && file.length() > 0) return file.readBytes().also { progress("face=reused") }
        val bytes = if (LiveEvalNetwork.venice) {
            val generators = entries.values.filter { it.optJSONObject(dev.flak.ai.network.VeniceCatalog.BLOCK)?.optString("type") == "image" || it.optString(VeniceImages.TYPE_KEY) == "image" }
            val id = env("EVAL_FACE_MODEL").takeIf { it in entries }
                ?: generators.firstOrNull { it.optString("id").contains("seedream", true) }?.optString("id")
                ?: generators.first().optString("id")
            val body = VeniceImages.generateBody(entries.getValue(id), id, PhotoEvalScenes.FACE_PROMPT, JSONObject().put("aspect_ratio", "3:4").put("seed", PhotoEvalScenes.FACE_SEED))
            val (_, url) = VeniceImages.generated(post("/${VeniceImages.GENERATE}", body), "png").first()
            progress("face=generated model=$id")
            Base64.getMimeDecoder().decode(url.substringAfter(','))
        } else {
            val id = env("EVAL_FACE_MODEL", "bytedance-seed/seedream-5-5")
            val body = JSONObject().put("model", id).put("prompt", PhotoEvalScenes.FACE_PROMPT).put("aspect_ratio", "3:4").put("resolution", "1K").put("output_format", "png")
            progress("face=generated model=$id")
            picture(post("/images", body).toString().toByteArray()) ?: error("no face picture")
        }
        file.parentFile?.mkdirs(); file.writeBytes(bytes)
        return bytes
    }

    /**
     * The photo as the judge sees it: a JPEG of at most 1536 px. A full 2K PNG (several MB of base64) was refused with HTTP 400 by the
     * vision judge in the 2026-12-11 baseline; the sheet and the archive keep the original.
     */
    private fun smaller(bytes: ByteArray): String? = runCatching {
        val bitmap = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        val scale = minOf(1.0, 1536.0 / maxOf(bitmap.width, bitmap.height))
        val scaled = if (scale < 1.0) android.graphics.Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt(), (bitmap.height * scale).toInt(), true) else bitmap
        val out = java.io.ByteArrayOutputStream()
        scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, out)
        dataUrl(out.toByteArray(), "image/jpeg")
    }.getOrNull()

    private fun dataUrl(bytes: ByteArray, mime: String) = "data:$mime;base64," + Base64.getEncoder().encodeToString(bytes)

    private fun judge(model: String, faceUrl: String, photo: ByteArray, mime: String, s: PhotoEvalScene): JSONObject {
        val prompt = """
            |PHOTO_EVAL_JUDGE
            |Фото 1 — еталон обличчя. Фото 2 — знімок, який персонажка надіслала в чат («${s.title}»: ${s.expect}).
            |Оціни Фото 2 від 1 до 5 (5 — не відрізнити від справжнього фото з телефона). Відповідай лише JSON:
            |{"skin":1-5,"pose":1-5,"likeness":1-5,"anatomy":1-5,"light":1-5,"scene":1-5,"real_photo":1-5,"note":"одне-два речення українською"}
            |skin — шкіра жива (пори, нерівності), не пластик і не віск; pose — поза природна й фізично можлива, не студійна;
            |likeness — те саме обличчя, що на Фото 1; anatomy — руки, пальці, кінцівки, пропорції без вад (5 — вад немає);
            |light — світло відповідає часу доби й місцю; scene — місце, одяг і дія як описано; real_photo — загальне враження.
        """.trimMargin()
        val content = JSONArray().put(JSONObject().put("type", "text").put("text", prompt))
            .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", faceUrl)))
            .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", smaller(photo) ?: dataUrl(photo, mime))))
        return LiveEvalNetwork.judge(http, model, JSONArray().put(JSONObject().put("role", "user").put("content", content)))
    }

    /** The picture in an image answer: its own bytes (Venice multi-edit) or the first of `data` (OpenRouter's JSON, base64 or a URL). */
    private fun picture(bytes: ByteArray): ByteArray? {
        if (VeniceImages.picture(bytes) != null) return bytes
        // Venice's image/generate and multi-edit answer {"images":[base64…]}: read as the app reads it (VeniceImages.generated).
        runCatching { VeniceImages.generated(JSONObject(String(bytes)), "png") }.getOrNull()?.firstOrNull()?.second?.let { item ->
            val out = if (item.startsWith("data:")) Base64.getMimeDecoder().decode(item.substringAfter(','))
                else http.newCall(Request.Builder().url(item).build()).execute().use { it.body?.bytes() }
            out?.takeIf { VeniceImages.picture(it) != null }?.let { return it }
        }
        val first = runCatching { JSONObject(String(bytes)).optJSONArray("data")?.optJSONObject(0) }.getOrNull() ?: return null
        val b64 = first.optString("b64_json").ifBlank { first.optString("base64") }.trim()
        val url = first.optString("url").ifBlank { first.optJSONObject("image_url")?.optString("url").orEmpty() }.trim()
        val out = when {
            b64.isNotEmpty() -> Base64.getMimeDecoder().decode(b64.replace('-', '+').replace('_', '/'))
            url.startsWith("data:") -> Base64.getMimeDecoder().decode(url.substringAfter(','))
            url.startsWith("https://") -> http.newCall(Request.Builder().url(url).build()).execute().use { it.body?.bytes() }
            else -> null
        }
        return out?.takeIf { VeniceImages.picture(it) != null }
    }

    /** The app's image request with every picture it sent saved beside the photo and named in its place. */
    private fun request(sent: String, base: String): JSONObject {
        var n = 0
        fun walk(v: Any?): Any? = when (v) {
            is JSONObject -> JSONObject().also { o -> v.keys().forEach { k -> o.put(k, walk(v.get(k))) } }
            is JSONArray -> JSONArray().also { a -> for (i in 0 until v.length()) a.put(walk(v.get(i))) }
            is String -> if (v.startsWith("data:image")) {
                val name = "${base}_sent${n++}.${if (v.startsWith("data:image/png")) "png" else "jpg"}"
                File(photos, name).writeBytes(Base64.getMimeDecoder().decode(v.substringAfter(',')))
                "photos/$name"
            } else v
            else -> v
        }
        return runCatching { walk(JSONObject(sent)) as JSONObject }.getOrDefault(JSONObject())
    }

    @Test fun photoEval() = runBlocking {
        val arm = env("EVAL_ARM", "arm").replace(Regex("[^A-Za-z0-9_-]"), "_")
        val budget = env("EVAL_MAX_BUDGET_USD", "2.5").toDouble().coerceIn(0.0, 5.0)
        val repeats = env("EVAL_REPEATS", "2").toInt().coerceIn(1, 3)
        val wanted = env("EVAL_SCENES", "all").split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val oneChat = "sequence" in wanted || "continuity" in wanted
        val scenes = when {
            "continuity" in wanted -> PhotoEvalScenes.continuity
            oneChat -> PhotoEvalScenes.sequence
            else -> PhotoEvalScenes.all.filter { "all" in wanted || it.id in wanted }
        }
        require(scenes.isNotEmpty()) { "No matching photo scenes" }
        LiveEvalNetwork.script = ::script
        // Refactor stage 3.2: the A/B arm of this run (current, labelled, core); the app itself always runs CURRENT.
        dev.flak.ai.domain.photo.PhotoExperiment.variant = env("EVAL_PHOTO_VARIANT", "current").uppercase()
            .let { v -> dev.flak.ai.domain.photo.PhotoExperiment.Variant.entries.firstOrNull { it.name == v } ?: error("unknown EVAL_PHOTO_VARIANT $v") }
        progress("variant=${dev.flak.ai.domain.photo.PhotoExperiment.variant.name.lowercase()}")

        val entries = LiveEvalNetwork.catalogue(http)
        val venice = LiveEvalNetwork.venice
        val edits = entries.values.filter { if (venice) VeniceImages.isEdit(it) else it.optString("_api") == "images" }.map { it.optString("id") }
        val imageModel = env("EVAL_IMAGE_MODEL", if (venice) "seedream-v5-5" else "bytedance-seed/seedream-5-5").takeIf { it in entries } ?: edits.first { it.contains("seedream", true) }
        val textModel = env("EVAL_TEXT_MODEL", if (venice) "deepseek-v4-1-flash" else "deepseek/deepseek-v4.1-flash").takeIf { it in entries }
            ?: entries.values.first { it.optString("_api") == "chat" }.optString("id")
        val judgeModel = env("EVAL_JUDGE_MODEL", if (venice) "gemini-3-8-flash" else "google/gemini-3.8-flash").let { if (it == "none") "" else it }.let { if (it.isNotEmpty() && it !in entries) { progress("judge_not_in_catalogue=$it"); "" } else it }

        val provider = LiveEvalNetwork.providerEntity()
        dao.save(provider)
        credentials.put(provider.id, LiveEvalNetwork.key)
        val models = listOf(imageModel, textModel).distinct().map { ModelEntity(provider.id, it, entries.getValue(it).optString("name", it), entries.getValue(it).toString(), false) }
        dao.saveModels(models)
        val text = models.first { it.id == textModel }
        prefs.set("textModel", "${provider.id}|$textModel")

        val faceBytes = face(entries)
        val faceMime = VeniceImages.picture(faceBytes) ?: "image/png"
        val faceUrl = smaller(faceBytes) ?: dataUrl(faceBytes, faceMime)
        val imagePrice = LiveEvalNetwork.imagePrices[imageModel] ?: 0.05
        val judgePrice = if (judgeModel.isEmpty()) 0.0 else 0.01

        val results = JSONArray()
        val sequenceChats = mutableMapOf<String, Conversation>()
        var stopped = false
        fun write() = File(out, "results.json").writeText(JSONObject().put("arm", arm).put("gitSha", env("GITHUB_SHA")).put("imageModel", imageModel)
            .put("judgeModel", judgeModel).put("repeats", repeats).put("budgetUsd", budget).put("spentUsd", LiveEvalNetwork.spentUsd)
            .put("stoppedByBudget", stopped).put("face", "face.${if (faceMime == "image/png") "png" else "jpg"}")
            .put("scenes", JSONArray(scenes.map { JSONObject().put("id", it.id).put("title", it.title).put("request", it.request).put("expect", it.expect) }))
            .put("results", results).toString(2))
        File(out, "face.${if (faceMime == "image/png") "png" else "jpg"}").writeBytes(faceBytes)
        progress("start arm=$arm image=$imageModel scenes=${scenes.size} repeats=$repeats budget=$budget")

        loop@ for (n in 1..repeats) for (s in scenes) {
            if (LiveEvalNetwork.spentUsd + (imagePrice + judgePrice) * 1.5 > budget) { stopped = true; progress("stopped_by_budget spent=%.3f".format(LiveEvalNetwork.spentUsd)); break@loop }
            scene = s
            val base = "${arm}_${s.id}_$n"
            val r = JSONObject().put("scene", s.id).put("repeat", n)
            // In a sequence every request goes to one chat, so the app sees her earlier photos there.
            val characterId = if (oneChat) "photo-eval-sequence-$n" else "photo-eval-${s.id}-$n"
            val conversation = (if (oneChat) sequenceChats[characterId] else null) ?: run {
                val character = Character(id = characterId, name = PhotoEvalScenes.NAME, memoryMode = "OFF",
                    instructions = "Даша, 24 роки, Київ. Дизайнерка, тепла й трохи іронічна.", visualIdentity = PhotoEvalScenes.identity.toString())
                characters.save(character)
                referenceStore.add(character.id, "face.${if (faceMime == "image/png") "png" else "jpg"}", faceBytes, faceMime, tags = listOf(ReferenceTag.FACE))
                Conversation.character(character).copy(chatConfig = ChatConfig(imageModel = "${provider.id}|$imageModel").toJson())
                    .also { dao.save(it); sequenceChats[characterId] = it }
            }
            val mark = LiveEvalNetwork.pictures.size
            val began = System.nanoTime()
            try {
                dao.save(Message(conversationId = conversation.id, role = "user", text = s.request))
                val finished = withTimeoutOrNull(420_000) { engine.generate(dao.conversation(conversation.id)!!, provider, text, ChatSettings(), false)?.join(); true } ?: false
                withTimeoutOrNull(120_000) { engine.background.first { it == 0 } }
                val reply = dao.history(conversation.id).lastOrNull { it.role == "assistant" }
                r.put("finished", finished).put("ms", (System.nanoTime() - began) / 1_000_000).put("status", reply?.status.orEmpty())
                val shots = LiveEvalNetwork.pictures.drop(mark)
                r.put("attempts", shots.size)
                val shot = shots.lastOrNull { it.status in 200..299 && picture(it.bytes) != null }
                shots.lastOrNull()?.let { r.put("request", request(it.request, base)).put("httpStatus", it.status) }
                if (shot == null) {
                    r.put("ok", false).put("error", if (shots.isEmpty()) "no image request (${reply?.status})" else "HTTP ${shots.last().status}: ${String(shots.last().bytes).take(200)}")
                } else {
                    val bytes = picture(shot.bytes)!!
                    val mime = VeniceImages.picture(bytes)!!
                    val name = "$base.${if (mime == "image/png") "png" else if (mime == "image/webp") "webp" else "jpg"}"
                    File(photos, name).writeBytes(bytes)
                    r.put("ok", true).put("file", "photos/$name").put("prompt", JSONObject(shot.request).optString("prompt"))
                    if (judgeModel.isNotEmpty()) r.put("judge", judge(judgeModel, faceUrl, bytes, mime, s))
                }
            } catch (e: Exception) {
                r.put("ok", false).put("error", e.javaClass.simpleName + ": " + (e.message ?: "").take(200))
            }
            results.put(r)
            write()
            val j = r.optJSONObject("judge")
            progress("scene=${s.id} repeat=$n ok=${r.optBoolean("ok")} status=${r.optString("status")} attempts=${r.optInt("attempts")} " +
                "real=${j?.optInt("real_photo") ?: 0} skin=${j?.optInt("skin") ?: 0} pose=${j?.optInt("pose") ?: 0}${j?.optString("error")?.takeIf { it.isNotEmpty() }?.let { " judge_error=$it" }.orEmpty()} ms=${r.optLong("ms")} spent=%.3f".format(LiveEvalNetwork.spentUsd))
        }
        write()
        progress("done photos=${(0 until results.length()).count { results.getJSONObject(it).optBoolean("ok") }}/${results.length()} spent=%.3f".format(LiveEvalNetwork.spentUsd))
    }
}
