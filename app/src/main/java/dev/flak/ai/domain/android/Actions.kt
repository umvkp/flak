package dev.flak.ai.domain.android

import dev.flak.ai.R
import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.Settings
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.flak.ai.data.Preferences
import dev.flak.ai.data.LumaDao
import dev.flak.ai.data.uid
import dev.flak.ai.domain.MAX_ATTACHMENT_FILE_BYTES
import dev.flak.ai.domain.ToolSpec
import dev.flak.ai.domain.copyBounded
import dev.flak.ai.domain.readBounded
import dev.flak.ai.domain.context.ConversationScope
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.domain.toolRecord
import java.util.concurrent.ConcurrentHashMap
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

enum class ActionRisk { PASSIVE, LOW, EXTERNAL, SENSITIVE }

/** Outcome of a real device action. SUCCESS only when the effect actually happened. */
enum class ActionStatus { SUCCESS, OPENED_UI, CANCELLED, PERMISSION_DENIED, UNAVAILABLE, INVALID_ARGUMENTS, FAILED }

enum class Availability { AVAILABLE, NEEDS_PERMISSION, NEEDS_SYSTEM_CONSENT, UNSUPPORTED, DISABLED_BY_USER }

internal data class DeferredDeviceAction(val name: String, val arguments: String, val conversationId: String, val recordId: String, val requester: String, val created: Long = System.currentTimeMillis())

/** Short lived, process local intent. A token is consumed once, only after the setting is enabled. */
@Singleton
class DeferredDeviceActions @Inject constructor() {
    private val actions = ConcurrentHashMap<String, DeferredDeviceAction>()
    fun add(name: String, arguments: String, conversationId: String, recordId: String, requester: String): String = uid().also {
        actions[it] = DeferredDeviceAction(name, arguments, conversationId, recordId, requester)
    }
    internal fun peek(token: String): DeferredDeviceAction? = actions[token]?.takeIf { System.currentTimeMillis() - it.created < 15 * 60_000 }
    internal fun take(token: String, expected: DeferredDeviceAction): Boolean = actions.remove(token, expected)
}

/** User-facing capability groups; each agent/character has its own allowlist of groups. */
enum class ActionGroup(val label: String) {
    ALARMS("Будильники"),
    TIMERS("Таймери"),
    PHONE("Телефон"),
    CONTACTS("Контакти"),
    MESSAGING("SMS і пошта"),
    CALENDAR("Календар"),
    CAMERA("Камера"),
    SCREEN("Знімок екрана"),
    FILES("Файли й фото"),
    MAPS("Карти й навігація"),
    APPS("Відкриття застосунків"),
    WEB("Посилання й поширення"),
    SETTINGS("Системні налаштування й ліхтарик"),
    CLIPBOARD("Буфер обміну"),
    NOTIFICATIONS("Сповіщення й нагадування");

    companion object {
        fun parse(values: Collection<String>) = values.mapNotNull { v -> entries.find { it.name == v.trim() } }.toSet()

        /** Main chat defaults: everything whose effect the user sees; no screen capture/contacts/clipboard reads. */
        val MAIN_DEFAULT = setOf(ALARMS, TIMERS, PHONE, MESSAGING, CALENDAR, CAMERA, FILES, MAPS, APPS, WEB, SETTINGS, NOTIFICATIONS)
    }
}

data class ActionResult(val status: ActionStatus, val message: String, val data: JSONObject = JSONObject(), val attachments: List<String> = emptyList()) {
    fun toJson(): JSONObject = JSONObject().put("status", status.name).put("message", message).put("data", data).apply { if (attachments.isNotEmpty()) put("attachments", attachments.size) }

    val success
        get() = status == ActionStatus.SUCCESS || status == ActionStatus.OPENED_UI

    /** Why a confirmation-gated action did not run; null for every other result. */
    val confirmationReason: String?
        get() = data.optString("reason").takeIf { it in CONFIRMATION_REASONS }

    /**
     * The tool result the model reads. Confirmation outcomes are plain facts, never internal status
     * codes the model could build an explanation on (e.g. an invented permission error).
     */
    fun forModel(): String {
        val note =
            when (confirmationReason) {
                REASON_USER_DECLINED -> "The user tapped Cancel in the app's confirmation dialog. The action was not performed and nothing changed on the device. Acknowledge this briefly; do not suggest other causes."
                REASON_CONFIRMATION_UNAVAILABLE -> "The app could not show its confirmation dialog because of an internal app error. This was not the user's decision and not an Android permission problem. The action was not performed and nothing changed on the device. Say briefly that it could not be done this time and the user can ask again; do not guess at causes."
                REASON_CONFIRMATION_TIMEOUT -> "No decision was made in the app's confirmation dialog in time. The action was not performed and nothing changed on the device. Say so briefly; the user can ask again."
                else -> return toJson().toString()
            }
        return JSONObject().put("performed", false).put("result", note).toString()
    }

    companion object {
        const val REASON_USER_DECLINED = "USER_DECLINED"
        const val REASON_CONFIRMATION_UNAVAILABLE = "CONFIRMATION_UNAVAILABLE"
        const val REASON_CONFIRMATION_TIMEOUT = "CONFIRMATION_TIMEOUT"
        private val CONFIRMATION_REASONS = setOf(REASON_USER_DECLINED, REASON_CONFIRMATION_UNAVAILABLE, REASON_CONFIRMATION_TIMEOUT)

        /** Result of a confirmation that did not end in Confirm. */
        fun notConfirmed(decision: ConfirmationDecision): ActionResult =
            when (decision) {
                ConfirmationDecision.DECLINED -> ActionResult(ActionStatus.CANCELLED, "The user declined the action", JSONObject().put("reason", REASON_USER_DECLINED))
                ConfirmationDecision.TIMED_OUT -> ActionResult(ActionStatus.FAILED, "No confirmation decision was received", JSONObject().put("reason", REASON_CONFIRMATION_TIMEOUT))
                else -> ActionResult(ActionStatus.FAILED, "The confirmation dialog could not be shown", JSONObject().put("reason", REASON_CONFIRMATION_UNAVAILABLE))
            }
    }
}

class ActionArgs(val o: JSONObject) {
    fun str(k: String) = o.optString(k).trim()
    fun int(k: String, default: Int? = null): Int? = if (o.has(k) && !o.isNull(k)) o.optInt(k) else default
    fun bool(k: String, default: Boolean = false) = if (o.has(k)) o.optBoolean(k, default) else default
}

/** Declared action: schema is validated before execution; nothing is parsed from free text. */
class AndroidAction(
    val name: String,
    val group: ActionGroup,
    val risk: ActionRisk,
    val description: String,
    val schema: JSONObject,
    val permission: String? = null,
    /** Short confirmation text shown before the action runs (title, detail, button), in the app's language. */
    val confirmation: dev.flak.ai.domain.UiText.(ActionArgs) -> Triple<String, String, String>,
    /** Actions that only open another app's screen, where the user completes the effect. */
    val opensUi: Boolean = false,
) {
    fun spec() = ToolSpec(name, "$description $CONFIRMATION_NOTE", schema)

    private companion object {
        /** Confirmation belongs to the app's own dialog; the model neither imitates nor pre-empts it. */
        // PROMPT-01 (the user, 2026-10-30: «оптимізуй промти … без втрат»): the same rule in fewer words; it rides on every device tool.
        const val CONFIRMATION_NOTE = "FlaK asks the user to confirm when needed: call it directly, never ask in text, and never say it is done before its result does."
    }
}

private fun schema(required: List<String>, vararg props: Pair<String, String>): JSONObject {
    val properties = JSONObject()
    props.forEach { (k, spec) -> properties.put(k, JSONObject(spec)) }
    return JSONObject().put("type", "object").put("properties", properties).put("required", JSONArray(required))
}

private const val STR = """{"type":"string"}"""
private const val INT = """{"type":"integer"}"""
private const val BOOL = """{"type":"boolean"}"""
private const val NUM = """{"type":"number"}"""

/** Validates arguments against the declared JSON schema subset (required, types, enums, ranges). */
object ArgumentValidator {
    fun validate(schema: JSONObject, args: JSONObject): String? {
        val required = schema.optJSONArray("required") ?: JSONArray()
        for (i in 0 until required.length()) {
            val k = required.getString(i)
            if (!args.has(k) || args.isNull(k) || (args.opt(k) is String && args.optString(k).isBlank())) return "missing required argument '$k'"
        }
        val props = schema.optJSONObject("properties") ?: return null
        for (k in args.keys()) {
            val p = props.optJSONObject(k) ?: return "unknown argument '$k'"
            val v = args.get(k)
            if (v == JSONObject.NULL) continue
            val ok =
                when (p.optString("type")) {
                    "string" -> v is String
                    "integer" -> v is Int || v is Long || (v is Number && v.toDouble() % 1.0 == 0.0)
                    "number" -> v is Number
                    "boolean" -> v is Boolean
                    "array" -> v is JSONArray
                    else -> true
                }
            if (!ok) return "argument '$k' must be ${p.optString("type")}"
            p.optJSONArray("enum")?.let { e -> if ((0 until e.length()).none { e.get(it).toString() == v.toString() }) return "argument '$k' must be one of $e" }
            if (v is Number) {
                if (p.has("minimum") && v.toDouble() < p.getDouble("minimum")) return "argument '$k' below minimum ${p.get("minimum")}"
                if (p.has("maximum") && v.toDouble() > p.getDouble("maximum")) return "argument '$k' above maximum ${p.get("maximum")}"
            }
        }
        return null
    }
}

object ActionCatalog {
    val all: List<AndroidAction> =
        listOf(
            AndroidAction(
                "set_alarm", ActionGroup.ALARMS, ActionRisk.LOW,
                "Set an alarm in the device's clock app. Use only when the user asks for an alarm.",
                schema(listOf("hour", "minute"), "hour" to """{"type":"integer","minimum":0,"maximum":23}""", "minute" to """{"type":"integer","minimum":0,"maximum":59}""", "label" to STR,
                    "days" to """{"type":"array","items":{"type":"integer","minimum":1,"maximum":7},"description":"1=Sunday … 7=Saturday for repeating alarms"}""", "vibrate" to BOOL),
                confirmation = { a -> Triple(t(R.string.act_alarm), "%02d:%02d".format(a.int("hour") ?: 0, a.int("minute") ?: 0) + a.str("label").let { if (it.isBlank()) "" else " · «$it»" }, t(R.string.act_set)) },
            ),
            AndroidAction("show_alarms", ActionGroup.ALARMS, ActionRisk.PASSIVE, "Open the list of alarms in the clock app.", schema(emptyList()), confirmation = { Triple(t(R.string.act_group_alarms), t(R.string.act_alarms_open), t(R.string.act_open)) }, opensUi = true),
            AndroidAction(
                "set_timer", ActionGroup.TIMERS, ActionRisk.LOW, "Start a countdown timer in the clock app.",
                schema(listOf("duration_seconds"), "duration_seconds" to """{"type":"integer","minimum":1,"maximum":86400}""", "label" to STR),
                confirmation = { a -> Triple(t(R.string.act_timer), formatDuration(a.int("duration_seconds") ?: 0, this) + a.str("label").let { if (it.isBlank()) "" else " · «$it»" }, t(R.string.act_start)) },
            ),
            AndroidAction(
                "open_dialer", ActionGroup.PHONE, ActionRisk.EXTERNAL, "Open the phone dialer with a number filled in. The user places the call.",
                schema(listOf("phone_number"), "phone_number" to STR, "contact_name" to STR),
                confirmation = { a -> Triple(t(R.string.act_dialer), listOf(a.str("contact_name"), a.str("phone_number")).filter { it.isNotBlank() }.joinToString("\n"), t(R.string.act_open)) }, opensUi = true,
            ),
            AndroidAction(
                "place_call", ActionGroup.PHONE, ActionRisk.SENSITIVE, "Call a phone number directly. Never invent numbers; use a number the user gave or pick_contact.",
                schema(listOf("phone_number"), "phone_number" to STR, "contact_name" to STR), permission = Manifest.permission.CALL_PHONE,
                confirmation = { a -> Triple(t(R.string.act_call), listOf(a.str("contact_name"), a.str("phone_number")).filter { it.isNotBlank() }.joinToString("\n"), t(R.string.act_call)) },
            ),
            AndroidAction("pick_contact", ActionGroup.CONTACTS, ActionRisk.PASSIVE, "Let the user pick one contact; returns only its name and phone number.", schema(emptyList(), "purpose" to STR), confirmation = { Triple(t(R.string.act_pick_contact), "", t(R.string.act_choose)) }),
            AndroidAction(
                "compose_sms", ActionGroup.MESSAGING, ActionRisk.EXTERNAL, "Open the messaging app with a draft SMS. The user sends it.",
                schema(listOf("recipient"), "recipient" to STR, "message" to STR),
                confirmation = { a -> Triple("SMS", a.str("recipient") + "\n" + a.str("message").take(160), t(R.string.act_open)) }, opensUi = true,
            ),
            AndroidAction(
                "compose_email", ActionGroup.MESSAGING, ActionRisk.EXTERNAL, "Open an email app with a draft. The user sends it.",
                schema(emptyList(), "to" to STR, "subject" to STR, "body" to STR),
                confirmation = { a -> Triple(t(R.string.act_email), listOf(a.str("to"), a.str("subject")).filter { it.isNotBlank() }.joinToString("\n"), t(R.string.act_open)) }, opensUi = true,
            ),
            AndroidAction(
                "create_calendar_event", ActionGroup.CALENDAR, ActionRisk.LOW, "Open the calendar app's new-event screen prefilled. Times are ISO-8601 local date-times (2026-09-24T10:00) or dates for all-day events.",
                schema(listOf("title", "start"), "title" to STR, "start" to STR, "end" to STR, "location" to STR, "description" to STR, "all_day" to BOOL),
                confirmation = { a -> Triple(t(R.string.act_calendar_event), a.str("title") + "\n" + a.str("start"), t(R.string.act_open)) }, opensUi = true,
            ),
            AndroidAction("take_photo", ActionGroup.CAMERA, ActionRisk.LOW, "Open the phone's camera so the user can take a photo for you to see: they take it after confirming, it comes on their message, and you see it right after this call when this model can see images.", schema(emptyList(), "purpose" to STR), confirmation = { Triple(t(R.string.act_group_camera), t(R.string.act_take_photo), t(R.string.act_open_camera)) }),
            AndroidAction("record_video", ActionGroup.CAMERA, ActionRisk.LOW, "Open the camera to record a video; the file is saved in the app.", schema(emptyList(), "purpose" to STR), confirmation = { Triple(t(R.string.act_group_camera), t(R.string.act_record_video), t(R.string.act_open_camera)) }),
            AndroidAction(
                "capture_screen", ActionGroup.SCREEN, ActionRisk.SENSITIVE, "Capture the device screen after Android's screen-capture consent. Optional delay lets the user switch to another app.",
                schema(emptyList(), "delay_seconds" to """{"type":"integer","minimum":0,"maximum":15}""", "purpose" to STR),
                confirmation = { a -> Triple(t(R.string.act_group_screen), t(R.string.act_screenshot_consent) + (a.int("delay_seconds")?.takeIf { it > 0 }?.let { " " + t(R.string.act_screenshot_delay, it) } ?: ""), t(R.string.act_continue)) },
            ),
            AndroidAction("capture_app_screen", ActionGroup.SCREEN, ActionRisk.PASSIVE, "Take a screenshot of this app's own window and attach it.", schema(emptyList()), confirmation = { Triple(t(R.string.act_app_screenshot), "", t(R.string.act_take)) }),
            AndroidAction("pick_file", ActionGroup.FILES, ActionRisk.PASSIVE, "Let the user pick a document; text content is returned, images are attached.", schema(emptyList(), "mime_types" to """{"type":"array","items":{"type":"string"}}"""), confirmation = { Triple(t(R.string.act_pick_file), "", t(R.string.act_choose)) }),
            AndroidAction("pick_photo", ActionGroup.FILES, ActionRisk.PASSIVE, "Let the user pick a photo with the system photo picker; it is attached.", schema(emptyList()), confirmation = { Triple(t(R.string.act_pick_photo), "", t(R.string.act_choose)) }),
            AndroidAction(
                "open_map", ActionGroup.MAPS, ActionRisk.PASSIVE, "Show a place in the user's map app.",
                schema(emptyList(), "query" to STR, "latitude" to NUM, "longitude" to NUM),
                confirmation = { a -> Triple(t(R.string.act_map), a.str("query"), t(R.string.act_open)) }, opensUi = true,
            ),
            AndroidAction(
                "navigate_to", ActionGroup.MAPS, ActionRisk.PASSIVE, "Start navigation to a destination in the user's map app.",
                schema(emptyList(), "destination" to STR, "latitude" to NUM, "longitude" to NUM, "travel_mode" to """{"type":"string","enum":["driving","walking","bicycling","transit"]}"""),
                confirmation = { a -> Triple(t(R.string.act_navigation), a.str("destination"), t(R.string.act_begin)) }, opensUi = true,
            ),
            AndroidAction("open_app", ActionGroup.APPS, ActionRisk.LOW, "Open an installed app by its visible name.", schema(listOf("app_name"), "app_name" to STR), confirmation = { a -> Triple(t(R.string.act_open_app), a.str("app_name"), t(R.string.act_open)) }, opensUi = true),
            AndroidAction("open_url", ActionGroup.WEB, ActionRisk.LOW, "Open an http(s) link in the browser or the app that handles it.", schema(listOf("url"), "url" to STR), confirmation = { a -> Triple(t(R.string.act_open_link), a.str("url"), t(R.string.act_open)) }, opensUi = true),
            AndroidAction(
                "share_content", ActionGroup.WEB, ActionRisk.SENSITIVE, "Share text or a link through the Android share sheet.",
                schema(emptyList(), "text" to STR, "url" to STR, "subject" to STR),
                confirmation = { a -> Triple(t(R.string.act_share), (a.str("text") + " " + a.str("url")).trim().take(200), t(R.string.act_share)) }, opensUi = true,
            ),
            AndroidAction(
                "open_settings", ActionGroup.SETTINGS, ActionRisk.PASSIVE, "Open a system settings screen. Opening a screen does not change any setting.",
                schema(listOf("screen"), "screen" to """{"type":"string","enum":["main","wifi","bluetooth","display","location","notifications","app","sound","battery","date"]}"""),
                confirmation = { a -> Triple(t(R.string.act_settings), a.str("screen"), t(R.string.act_open)) }, opensUi = true,
            ),
            AndroidAction("set_flashlight", ActionGroup.SETTINGS, ActionRisk.LOW, "Turn the flashlight on or off.", schema(listOf("on"), "on" to BOOL), confirmation = { a -> Triple(t(R.string.act_flashlight), if (a.bool("on")) t(R.string.act_turn_on) else t(R.string.act_turn_off), t(R.string.act_yes)) }),
            AndroidAction("copy_to_clipboard", ActionGroup.CLIPBOARD, ActionRisk.LOW, "Copy text to the clipboard.", schema(listOf("text"), "text" to STR), confirmation = { a -> Triple(t(R.string.act_copy), a.str("text").take(200), t(R.string.act_copy)) }),
            AndroidAction("read_clipboard", ActionGroup.CLIPBOARD, ActionRisk.SENSITIVE, "Read the current clipboard text (only while the app is open).", schema(emptyList()), confirmation = { Triple(t(R.string.act_read_clipboard), t(R.string.act_read_clipboard_detail), t(R.string.act_allow)) }),
            AndroidAction(
                "show_notification", ActionGroup.NOTIFICATIONS, ActionRisk.LOW, "Show a local notification now.",
                schema(listOf("title"), "title" to STR, "text" to STR), permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else null,
                confirmation = { a -> Triple(t(R.string.act_notification), a.str("title"), t(R.string.act_show)) },
            ),
            AndroidAction(
                "set_reminder", ActionGroup.NOTIFICATIONS, ActionRisk.LOW, "Schedule a local reminder notification after a delay.",
                schema(listOf("title", "delay_minutes"), "title" to STR, "text" to STR, "delay_minutes" to """{"type":"integer","minimum":1,"maximum":525600}"""),
                permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else null,
                confirmation = { a -> Triple(t(R.string.act_reminder), t(R.string.act_reminder_after, a.str("title"), formatDuration((a.int("delay_minutes") ?: 0) * 60, this)), t(R.string.act_schedule)) },
            ),
        )

    val names = all.map { it.name }.toSet()

    fun find(name: String) = all.find { it.name == name }

    fun formatDuration(seconds: Int, text: dev.flak.ai.domain.UiText): String {
        val h = seconds / 3600
        val m = seconds % 3600 / 60
        val s = seconds % 60
        return listOfNotNull(h.takeIf { it > 0 }?.let { text.t(R.string.act_hours, it) }, m.takeIf { it > 0 }?.let { text.t(R.string.act_minutes, it) }, s.takeIf { it > 0 }?.let { text.t(R.string.act_seconds, it) })
            .joinToString(" ").ifBlank { text.t(R.string.act_seconds, 0) }
    }
}

/**
 * Which device actions a conversation may use, and whether this device can run them. A tool is
 * only advertised to the model when its group is allowed for the owner and the device supports it.
 */
@Singleton
class AndroidToolRegistry @Inject constructor(@ApplicationContext private val context: Context, private val prefs: Preferences, private val bridge: ActivityBridge) {
    suspend fun allowedGroups(scope: ConversationScope?): Set<ActionGroup> {
        val settings = prefs.values.first()
        if (settings["androidActions"] == "false") return emptySet()
        return when (scope) {
            is ConversationScope.AgentChat -> runCatching { JSONObject(scope.agent.config.ifBlank { "{}" }) }.getOrDefault(JSONObject()).optJSONArray("androidTools").groups()
            is ConversationScope.CharacterChat -> runCatching { JSONObject(scope.character.autonomyConfig.ifBlank { "{}" }) }.getOrDefault(JSONObject()).optJSONArray("androidTools").groups()
            is ConversationScope.Orphaned -> emptySet()
            else -> settings["androidTools"]?.let { ActionGroup.parse(it.split(',')) } ?: ActionGroup.MAIN_DEFAULT
        }
    }

    private fun JSONArray?.groups(): Set<ActionGroup> = if (this == null) emptySet() else ActionGroup.parse((0 until length()).map { optString(it) })

    fun availability(action: AndroidAction, allowed: Set<ActionGroup>): Availability {
        if (action.group !in allowed) return Availability.DISABLED_BY_USER
        if (!supported(action)) return Availability.UNSUPPORTED
        if (action.name == "capture_screen") return Availability.NEEDS_SYSTEM_CONSENT
        if (action.permission != null && !bridge.granted(action.permission)) return Availability.NEEDS_PERMISSION
        return Availability.AVAILABLE
    }

    fun supported(action: AndroidAction): Boolean {
        val pm = context.packageManager
        fun resolves(intent: Intent) = intent.resolveActivity(pm) != null
        return when (action.name) {
            "set_alarm" -> resolves(Intent(AlarmClock.ACTION_SET_ALARM))
            "show_alarms" -> resolves(Intent(AlarmClock.ACTION_SHOW_ALARMS))
            "set_timer" -> resolves(Intent(AlarmClock.ACTION_SET_TIMER))
            "open_dialer" -> resolves(Intent(Intent.ACTION_DIAL, "tel:1".toUri()))
            "place_call" -> pm.hasSystemFeature(PackageManager.FEATURE_TELEPHONY) && resolves(Intent(Intent.ACTION_DIAL, "tel:1".toUri()))
            // The type is named: from a content address alone Android asks the provider for it, and the contacts and
            // calendar providers refused FlaK (no permission) on every request's tool list (Pixel 10 logcat, U13).
            "pick_contact" -> resolves(contactPicker)
            "compose_sms" -> resolves(Intent(Intent.ACTION_SENDTO, "smsto:1".toUri()))
            "compose_email" -> resolves(Intent(Intent.ACTION_SENDTO, "mailto:".toUri()))
            "create_calendar_event" -> resolves(calendarEditor)
            "take_photo" -> pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) && resolves(Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE))
            "record_video" -> pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) && resolves(Intent(android.provider.MediaStore.ACTION_VIDEO_CAPTURE))
            "capture_screen" -> context.getSystemService(android.media.projection.MediaProjectionManager::class.java) != null
            "open_map", "navigate_to" -> resolves(Intent(Intent.ACTION_VIEW, "geo:0,0?q=London".toUri()))
            "open_url" -> resolves(Intent(Intent.ACTION_VIEW, "https://example.com".toUri()))
            "set_flashlight" -> pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH)
            else -> true
        }
    }

    companion object {
        internal val contactPicker: Intent get() = Intent(Intent.ACTION_PICK)
            .setDataAndType(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, ContactsContract.CommonDataKinds.Phone.CONTENT_TYPE)
        internal val calendarEditor: Intent get() = Intent(Intent.ACTION_INSERT).setDataAndType(CalendarContract.Events.CONTENT_URI, "vnd.android.cursor.dir/event")
    }

    /** Tool schemas for this conversation: allowed groups ∩ supported on this device. */
    suspend fun specs(scope: ConversationScope?): List<ToolSpec> {
        val allowed = allowedGroups(scope)
        return ActionCatalog.all.filter { supported(it) && it.group in allowed }.map { it.spec() }
    }
}

/** How long an action that opens a screen waits for FlaK to be on screen again (ACT-03). */
const val SCREEN_WAIT_MS = 60_000L

/** Actions that open no screen: they run while FlaK is in the background (ACT-03). */
private val OFF_SCREEN = setOf("set_flashlight", "copy_to_clipboard", "show_notification", "set_reminder")

/** Runs one validated, confirmed device action and reports what really happened. */
@Singleton
class AndroidActionExecutor
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val registry: AndroidToolRegistry,
    private val bridge: ActivityBridge,
    private val gate: ConfirmationGate,
    private val prefs: Preferences,
    private val capture: ScreenCapture,
    private val deferred: DeferredDeviceActions,
    private val resolver: ConversationResolver,
    private val dao: LumaDao,
    private val visibility: dev.flak.ai.domain.background.AppVisibility,
) {
    /** How long an action that opens a screen waits for FlaK to be on screen again (ACT-03); tests make it short. */
    internal var screenWaitMs = SCREEN_WAIT_MS

    /**
     * [onAwaitingConfirmation] runs right before the confirmation sheet is requested, so the caller
     * can show the action as pending (never as cancelled) while the user decides.
     */
    suspend fun execute(name: String, arguments: String, scope: ConversationScope?, requester: String, recordId: String? = null,
        onAwaitingConfirmation: suspend () -> Unit = {}): ActionResult {
        val action = ActionCatalog.find(name) ?: return ActionResult(ActionStatus.UNAVAILABLE, "Unknown device action $name")
        val allowed = registry.allowedGroups(scope)
        when (registry.availability(action, allowed)) {
            Availability.DISABLED_BY_USER -> {
                val owner = scope?.conversation
                val token = if (owner != null && recordId != null) deferred.add(name, arguments, owner.id, recordId, requester) else ""
                val characterId = (scope as? ConversationScope.CharacterChat)?.character?.id.orEmpty()
                val route = if (prefs.values.first()["androidActions"] == "false" || characterId.isBlank()) "settings/actions" else "character-actions/$characterId"
                return ActionResult(ActionStatus.UNAVAILABLE, "Дія «${action.group.label}» вимкнена для «$requester». Увімкніть її в налаштуваннях персонажа.",
                    JSONObject().put("reason", "TOOL_DISABLED").put("group", action.group.name).put("token", token).put("characterId", characterId).put("settingsRoute", route))
            }
            Availability.UNSUPPORTED -> return ActionResult(ActionStatus.UNAVAILABLE, "This device cannot perform $name")
            else -> Unit
        }
        val json = runCatching { JSONObject(arguments.ifBlank { "{}" }) }.getOrNull() ?: return ActionResult(ActionStatus.INVALID_ARGUMENTS, "Arguments are not a JSON object")
        ArgumentValidator.validate(action.schema, json)?.let { return ActionResult(ActionStatus.INVALID_ARGUMENTS, it) }
        val args = ActionArgs(json)
        if (needsConfirmation(action, scope)) {
            val (title, detail, button) = action.confirmation(dev.flak.ai.domain.UiText.of(context), args)
            onAwaitingConfirmation()
            val decision = gate.request(title, detail, button, action.risk, requester)
            if (decision != ConfirmationDecision.CONFIRMED) return ActionResult.notConfirmed(decision)
        }
        // ACT-03: an action that opens a screen runs while FlaK is on it. Minimized, Android blocks the start without a word, and
        // the model was told «Map app opened», «No contact picked» (as if the user had cancelled). A confirmed action already waited
        // for the user; one that needs no confirmation waits here for FlaK to come back, then says it was not done.
        if (action.name !in OFF_SCREEN && bridge.hasActivity && !visibility.visible.value &&
            kotlinx.coroutines.withTimeoutOrNull(screenWaitMs) { visibility.visible.first { it } } == null)
            return ActionResult(ActionStatus.UNAVAILABLE, "Not done: FlaK was not on screen, and Android does not let it open another screen from the background. Nothing was opened; the user can ask again with FlaK open.")
        // BGA-10 (audit 9.5.0): with no FlaK window at all (swiped from Recents while the model answered, a scheduled agent run) Android
        // blocks the screen without a word, and the model was told «Timer started», «Map app opened».
        if (action.name !in OFF_SCREEN && !bridge.hasActivity && !bridge.windowlessStarts)
            return ActionResult(ActionStatus.UNAVAILABLE, "Not done: FlaK has no open window, and Android does not let it open another screen from the background. Nothing was opened; the user can ask again with FlaK open.")
        return try {
            run(action, args)
        } catch (e: SecurityException) {
            ActionResult(ActionStatus.PERMISSION_DENIED, e.message ?: "Permission denied")
        } catch (e: android.content.ActivityNotFoundException) {
            ActionResult(ActionStatus.UNAVAILABLE, "No app can handle this action")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            ActionResult(ActionStatus.FAILED, e.message ?: e.javaClass.simpleName)
        }
    }

    /** Re-check current owner settings, then consume the intent atomically before confirmation. */
    suspend fun resume(token: String): ActionResult {
        val pending = deferred.peek(token) ?: return ActionResult(ActionStatus.UNAVAILABLE, "Термін дії запиту минув. Повторіть запит.")
        val scope = resolver.resolve(pending.conversationId)
        val action = ActionCatalog.find(pending.name) ?: return ActionResult(ActionStatus.UNAVAILABLE, "Дія недоступна")
        if (registry.availability(action, registry.allowedGroups(scope)) == Availability.DISABLED_BY_USER)
            return ActionResult(ActionStatus.UNAVAILABLE, "Спочатку увімкніть «${action.group.label}» в налаштуваннях персонажа.", JSONObject().put("reason", "TOOL_DISABLED").put("token", token).put("characterId", (scope as? ConversationScope.CharacterChat)?.character?.id.orEmpty()))
        if (!deferred.take(token, pending)) return ActionResult(ActionStatus.UNAVAILABLE, "Цей запит уже оброблено")
        val result = execute(pending.name, pending.arguments, scope, pending.requester)
        dao.message(pending.recordId)?.let { record -> dao.save(record.copy(text = toolRecord(pending.name, pending.arguments, result.toJson().toString(), if (result.success) "done" else "failed"))) }
        return result
    }

    private suspend fun needsConfirmation(action: AndroidAction, scope: ConversationScope?): Boolean {
        if (action.risk == ActionRisk.PASSIVE) return false
        val globalPolicyAsks = when (prefs.values.first()["androidConfirm"]) {
            "sensitive" -> action.risk == ActionRisk.SENSITIVE
            else -> true // "always" (default)
        }
        // A character's permissions come from its saved settings only (never mood/relationship);
        // Assistant mode can only add confirmations for outbound actions, never remove one.
        val character = (scope as? ConversationScope.CharacterChat)?.character ?: return globalPolicyAsks
        return dev.flak.ai.domain.character.CharacterPermissions.of(character).requiresConfirmation(action.name, action.risk, globalPolicyAsks)
    }

    private fun opened(what: String, data: JSONObject = JSONObject()) = ActionResult(ActionStatus.OPENED_UI, "$what opened; the user completes the action there. Do not claim it is done.", data)

    private suspend fun run(action: AndroidAction, a: ActionArgs): ActionResult {
        return when (action.name) {
            "set_alarm" -> {
                val intent =
                    Intent(AlarmClock.ACTION_SET_ALARM)
                        .putExtra(AlarmClock.EXTRA_HOUR, a.int("hour")!!)
                        .putExtra(AlarmClock.EXTRA_MINUTES, a.int("minute")!!)
                        .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                a.str("label").takeIf { it.isNotBlank() }?.let { intent.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
                a.o.optJSONArray("days")?.let { d -> intent.putExtra(AlarmClock.EXTRA_DAYS, ArrayList((0 until d.length()).map { d.getInt(it) })) }
                if (a.o.has("vibrate")) intent.putExtra(AlarmClock.EXTRA_VIBRATE, a.bool("vibrate"))
                // Z5-05 (audit 9.5.0): the next alarm before the request — one already set for that time is no proof of the new one.
                val before = context.getSystemService(android.app.AlarmManager::class.java)?.nextAlarmClock?.triggerTime
                bridge.start(intent)
                val data = JSONObject().put("hour", a.int("hour")).put("minute", a.int("minute")).put("label", a.str("label"))
                if (systemAlarmAt(a.int("hour")!!, a.int("minute")!!, before)) ActionResult(ActionStatus.SUCCESS, "Alarm set for %02d:%02d; the system reports it as the next alarm.".format(a.int("hour"), a.int("minute")), data.put("verified", true))
                else ActionResult(ActionStatus.OPENED_UI, "Clock opened with %02d:%02d; confirm the alarm there. FlaK cannot verify that Clock saved it. Do not claim the alarm was set.".format(a.int("hour"), a.int("minute")), data)
            }
            "show_alarms" -> { bridge.start(Intent(AlarmClock.ACTION_SHOW_ALARMS)); opened("Alarm list") }
            "set_timer" -> {
                val intent = Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, a.int("duration_seconds")!!).putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                a.str("label").takeIf { it.isNotBlank() }?.let { intent.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
                bridge.start(intent)
                ActionResult(ActionStatus.SUCCESS, "Timer started in the clock app: ${ActionCatalog.formatDuration(a.int("duration_seconds")!!, dev.flak.ai.domain.UiText.of(context))}", JSONObject().put("seconds", a.int("duration_seconds")))
            }
            "open_dialer" -> { bridge.start(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", phone(a.str("phone_number")), null))); opened("Dialer") }
            "place_call" -> {
                val number = phone(a.str("phone_number"))
                if (bridge.ensurePermission(Manifest.permission.CALL_PHONE)) {
                    bridge.start(Intent(Intent.ACTION_CALL, Uri.fromParts("tel", number, null)))
                    ActionResult(ActionStatus.SUCCESS, "Call started to $number", JSONObject().put("number", number))
                } else {
                    // Fallback to the closest system UI, reported honestly.
                    bridge.start(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)))
                    ActionResult(ActionStatus.OPENED_UI, "Call permission not granted; opened the dialer instead (OPENED_DIALER). The call was not placed.", JSONObject().put("fallback", "OPENED_DIALER"))
                }
            }
            "pick_contact" -> {
                val uri = bridge.launch(PickPhoneContract, Unit) ?: return ActionResult(ActionStatus.CANCELLED, "No contact picked")
                withContext(Dispatchers.IO) {
                    context.contentResolver.query(uri, arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER), null, null, null)?.use { c ->
                        if (c.moveToFirst()) ActionResult(ActionStatus.SUCCESS, "Contact picked", JSONObject().put("name", c.getString(0)).put("phone_number", c.getString(1)))
                        else null
                    } ?: ActionResult(ActionStatus.FAILED, "Picked contact could not be read")
                }
            }
            "compose_sms" -> {
                val intent = Intent(Intent.ACTION_SENDTO, ("smsto:" + Uri.encode(a.str("recipient"))).toUri())
                a.str("message").takeIf { it.isNotBlank() }?.let { intent.putExtra("sms_body", it) }
                bridge.start(intent)
                opened("Messaging app with a draft")
            }
            "compose_email" -> {
                val intent = Intent(Intent.ACTION_SENDTO, "mailto:".toUri())
                a.str("to").takeIf { it.isNotBlank() }?.let { intent.putExtra(Intent.EXTRA_EMAIL, it.split(',', ';').map(String::trim).toTypedArray()) }
                a.str("subject").takeIf { it.isNotBlank() }?.let { intent.putExtra(Intent.EXTRA_SUBJECT, it) }
                a.str("body").takeIf { it.isNotBlank() }?.let { intent.putExtra(Intent.EXTRA_TEXT, it) }
                bridge.start(intent)
                opened("Email draft")
            }
            "create_calendar_event" -> {
                val allDay = a.bool("all_day")
                val start = parseTime(a.str("start")) ?: return ActionResult(ActionStatus.INVALID_ARGUMENTS, "start must be ISO-8601, e.g. 2026-09-24T10:00")
                val end = a.str("end").takeIf { it.isNotBlank() }?.let { parseTime(it) ?: return ActionResult(ActionStatus.INVALID_ARGUMENTS, "end must be ISO-8601") }
                if (end != null && end < start) return ActionResult(ActionStatus.INVALID_ARGUMENTS, "end is before start")
                val intent =
                    Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
                        .putExtra(CalendarContract.Events.TITLE, a.str("title"))
                        .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start)
                        .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, allDay)
                end?.let { intent.putExtra(CalendarContract.EXTRA_EVENT_END_TIME, it) }
                a.str("location").takeIf { it.isNotBlank() }?.let { intent.putExtra(CalendarContract.Events.EVENT_LOCATION, it) }
                a.str("description").takeIf { it.isNotBlank() }?.let { intent.putExtra(CalendarContract.Events.DESCRIPTION, it) }
                bridge.start(intent)
                opened("Calendar new-event screen")
            }
            "take_photo" -> {
                val file = File(context.filesDir, "media/${uid()}.jpg").apply { parentFile!!.mkdirs() }
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
                val ok = bridge.launch(ActivityResultContracts.TakePicture(), uri)
                // BGA-04: the camera wrote the picture even when its answer was lost with a recreated window; a written file is the photo.
                if ((ok == true || ok == null) && file.length() > 0) ActionResult(ActionStatus.SUCCESS, "Photo taken and attached to the chat", JSONObject().put("file", file.name), listOf("image/jpeg|${file.absolutePath}"))
                else { file.delete(); ActionResult(ActionStatus.CANCELLED, "No photo was taken") }
            }
            "record_video" -> {
                val file = File(context.filesDir, "media/${uid()}.mp4").apply { parentFile!!.mkdirs() }
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
                val ok = bridge.launch(ActivityResultContracts.CaptureVideo(), uri)
                // ACT-03: kept only in the app's own folder, the video was nowhere the user could see it.
                if (ok == true && file.length() > 0) when (val saved = dev.flak.ai.ui.components.MediaSaver.save(context, file, "video/mp4", dev.flak.ai.ui.components.SavedMedia.VIDEO)) {
                    is dev.flak.ai.ui.components.MediaSaver.Result.Saved -> ActionResult(ActionStatus.SUCCESS, "Video recorded (${file.length() / 1024} KB) and saved to the phone's gallery, Movies/FlaK. You cannot watch it.", JSONObject().put("file", file.name).put("gallery", saved.uri.toString()))
                    else -> ActionResult(ActionStatus.SUCCESS, "Video recorded (${file.length() / 1024} KB) but not saved to the gallery; it is only in FlaK's own storage. You cannot watch it.", JSONObject().put("file", file.name))
                }
                else { file.delete(); ActionResult(ActionStatus.CANCELLED, "No video was recorded") }
            }
            "capture_screen" -> capture.captureDevice(a.int("delay_seconds", 0) ?: 0)
            "capture_app_screen" -> capture.captureApp()
            "pick_file" -> {
                val types = a.o.optJSONArray("mime_types")?.let { t -> (0 until t.length()).map { t.getString(it) } }?.takeIf { it.isNotEmpty() } ?: listOf("*/*")
                val uri = bridge.launch(ActivityResultContracts.OpenDocument(), types.toTypedArray()) ?: return ActionResult(ActionStatus.CANCELLED, "No file picked")
                readPicked(uri)
            }
            "pick_photo" -> {
                val uri = bridge.launch(ActivityResultContracts.PickVisualMedia(), PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) ?: return ActionResult(ActionStatus.CANCELLED, "No photo picked")
                readPicked(uri)
            }
            "open_map" -> {
                val q = a.str("query")
                val uri =
                    if (a.o.has("latitude") && a.o.has("longitude")) ("geo:${a.o.getDouble("latitude")},${a.o.getDouble("longitude")}" + if (q.isNotBlank()) "?q=" + Uri.encode(q) else "").toUri()
                    else if (q.isNotBlank()) ("geo:0,0?q=" + Uri.encode(q)).toUri()
                    else return ActionResult(ActionStatus.INVALID_ARGUMENTS, "query or latitude/longitude is required")
                bridge.start(Intent(Intent.ACTION_VIEW, uri))
                opened("Map app")
            }
            "navigate_to" -> {
                val target =
                    if (a.o.has("latitude") && a.o.has("longitude")) "${a.o.getDouble("latitude")},${a.o.getDouble("longitude")}"
                    else a.str("destination").ifBlank { return ActionResult(ActionStatus.INVALID_ARGUMENTS, "destination or latitude/longitude is required") }
                val mode = mapOf("driving" to "d", "walking" to "w", "bicycling" to "b", "transit" to "r")[a.str("travel_mode")] ?: "d"
                // Navigation URI is handled by several map apps; otherwise the generic geo: intent.
                val nav = Intent(Intent.ACTION_VIEW, ("google.navigation:q=" + Uri.encode(target) + "&mode=" + mode).toUri())
                bridge.start(if (bridge.resolves(nav)) nav else Intent(Intent.ACTION_VIEW, ("geo:0,0?q=" + Uri.encode(target)).toUri()))
                opened("Navigation")
            }
            "open_app" -> openApp(a.str("app_name"))
            "open_url" -> {
                val uri = a.str("url").toUri()
                if (uri.scheme !in setOf("http", "https") || uri.host.isNullOrBlank()) return ActionResult(ActionStatus.INVALID_ARGUMENTS, "Only http(s) URLs with a host are allowed")
                bridge.start(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
                opened("Link")
            }
            "share_content" -> {
                val text = listOf(a.str("text"), a.str("url")).filter { it.isNotBlank() }.joinToString("\n")
                if (text.isBlank()) return ActionResult(ActionStatus.INVALID_ARGUMENTS, "text or url is required")
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                a.str("subject").takeIf { it.isNotBlank() }?.let { send.putExtra(Intent.EXTRA_SUBJECT, it) }
                bridge.start(Intent.createChooser(send, null))
                opened("Share sheet")
            }
            "open_settings" -> {
                val intent =
                    when (a.str("screen")) {
                        "wifi" -> Intent(Settings.ACTION_WIFI_SETTINGS)
                        "bluetooth" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                        "display" -> Intent(Settings.ACTION_DISPLAY_SETTINGS)
                        "location" -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                        "notifications" -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        "app" -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                        "sound" -> Intent(Settings.ACTION_SOUND_SETTINGS)
                        "battery" -> Intent(Intent.ACTION_POWER_USAGE_SUMMARY)
                        "date" -> Intent(Settings.ACTION_DATE_SETTINGS)
                        else -> Intent(Settings.ACTION_SETTINGS)
                    }
                bridge.start(if (bridge.resolves(intent)) intent else Intent(Settings.ACTION_SETTINGS))
                opened("Settings screen '${a.str("screen")}' (no setting was changed)")
            }
            "set_flashlight" -> {
                val manager = context.getSystemService(CameraManager::class.java)
                val id = manager.cameraIdList.firstOrNull { manager.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true } ?: return ActionResult(ActionStatus.UNAVAILABLE, "No camera with a flash")
                manager.setTorchMode(id, a.bool("on"))
                ActionResult(ActionStatus.SUCCESS, "Flashlight turned " + if (a.bool("on")) "on" else "off")
            }
            "copy_to_clipboard" -> {
                withContext(Dispatchers.Main) { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("FlaK", a.str("text"))) }
                ActionResult(ActionStatus.SUCCESS, "Copied ${a.str("text").length} characters")
            }
            "read_clipboard" -> {
                val text = withContext(Dispatchers.Main) { context.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(context)?.toString() }
                if (text == null) ActionResult(ActionStatus.FAILED, "Clipboard is empty or not readable right now")
                else ActionResult(ActionStatus.SUCCESS, "Clipboard read", JSONObject().put("text", text.take(8000)))
            }
            "show_notification" -> {
                if (!notificationsAllowed()) return ActionResult(ActionStatus.PERMISSION_DENIED, "Notifications are not allowed for this app")
                Reminders.show(context, a.str("title"), a.str("text"))
                ActionResult(ActionStatus.SUCCESS, "Notification shown")
            }
            "set_reminder" -> {
                if (!notificationsAllowed()) return ActionResult(ActionStatus.PERMISSION_DENIED, "Notifications are not allowed for this app")
                Reminders.schedule(context, a.str("title"), a.str("text"), a.int("delay_minutes")!!.toLong(), TimeUnit.MINUTES)
                ActionResult(ActionStatus.SUCCESS, "Reminder scheduled in ${ActionCatalog.formatDuration(a.int("delay_minutes")!! * 60, dev.flak.ai.domain.UiText.of(context))}")
            }
            else -> ActionResult(ActionStatus.UNAVAILABLE, "Not implemented on this device")
        }
    }

    private suspend fun notificationsAllowed() = Build.VERSION.SDK_INT < 33 || bridge.ensurePermission(Manifest.permission.POST_NOTIFICATIONS)

    /**
     * Clock may save ACTION_SET_ALARM without any further step (Google Clock does). The only
     * system-wide proof is the next alarm clock: when it now rings at [hour]:[minute], the alarm
     * exists. Anything else (an earlier alarm hides it, Clock waits for the user) stays unverified.
     */
    private suspend fun systemAlarmAt(hour: Int, minute: Int, before: Long?): Boolean {
        val alarms = context.getSystemService(android.app.AlarmManager::class.java) ?: return false
        repeat(ALARM_VERIFY_ATTEMPTS) { attempt ->
            alarms.nextAlarmClock?.triggerTime?.let { at ->
                val time = java.time.Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault())
                if (at != before && time.hour == hour && time.minute == minute) return true
            }
            if (attempt < ALARM_VERIFY_ATTEMPTS - 1) kotlinx.coroutines.delay(ALARM_VERIFY_STEP_MS)
        }
        return false
    }

    private fun phone(raw: String): String {
        val cleaned = raw.filter { it.isDigit() || it in "+*#" }
        require(cleaned.count(Char::isDigit) >= 3) { "Invalid phone number" }
        return cleaned
    }

    private fun parseTime(value: String): Long? {
        val zone = ZoneId.systemDefault()
        return runCatching { OffsetDateTime.parse(value).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { LocalDateTime.parse(value).atZone(zone).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { LocalDate.parse(value).atStartOfDay(zone).toInstant().toEpochMilli() }.getOrNull()
    }

    /** Resolves a visible app label to one launchable package; ambiguity is returned, not guessed. */
    private fun openApp(name: String): ActionResult {
        val pm = context.packageManager
        val launchable = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val labelled = launchable.map { it to it.loadLabel(pm).toString() }
        val exact = labelled.filter { it.second.equals(name, ignoreCase = true) }
        val matches = exact.ifEmpty { labelled.filter { it.second.contains(name, ignoreCase = true) } }.distinctBy { it.first.activityInfo.packageName }
        return when (matches.size) {
            0 -> ActionResult(ActionStatus.UNAVAILABLE, "No installed app named '$name'")
            1 -> {
                val info = matches.single().first.activityInfo
                bridge.start(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName(info.packageName, info.name))
                ActionResult(ActionStatus.OPENED_UI, "Opened ${matches.single().second}", JSONObject().put("app", matches.single().second))
            }
            else -> ActionResult(ActionStatus.INVALID_ARGUMENTS, "Several apps match '$name'; ask the user which one", JSONObject().put("candidates", JSONArray(matches.take(8).map { it.second })))
        }
    }

    /** Copies a user-picked document into app storage; text goes back to the model, images are attached. */
    private suspend fun readPicked(uri: Uri): ActionResult =
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val mime = resolver.getType(uri) ?: "application/octet-stream"
            val name = resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "file"
            if (mime.startsWith("image/")) {
                val file = File(context.filesDir, "media/${uid()}.${mime.substringAfter('/').take(5)}").apply { parentFile!!.mkdirs() }
                // The same limit as an image attached in the composer; nothing past it is kept.
                try { resolver.openInputStream(uri)!!.use { it.copyBounded(file, MAX_ATTACHMENT_FILE_BYTES.toLong()) } }
                catch (e: IllegalArgumentException) { return@withContext ActionResult(ActionStatus.INVALID_ARGUMENTS, "Image '$name' is larger than ${MAX_ATTACHMENT_FILE_BYTES / 1024 / 1024} MB", JSONObject().put("name", name)) }
                ActionResult(ActionStatus.SUCCESS, "Image '$name' attached to the chat", JSONObject().put("name", name).put("mime", mime), listOf("$mime|${file.absolutePath}"))
            } else {
                val bytes = resolver.openInputStream(uri)!!.use { it.readBounded(MAX_ATTACHMENT_FILE_BYTES) }
                val text = runCatching { dev.flak.ai.domain.OfficeDocumentParser(context).parse(name, bytes) }.getOrElse { e -> return@withContext ActionResult(ActionStatus.SUCCESS, "File '$name' picked but its text could not be extracted: ${e.message}", JSONObject().put("name", name).put("mime", mime)) }
                if (text.isNullOrBlank()) ActionResult(ActionStatus.SUCCESS, "File '$name' picked but it has no readable text", JSONObject().put("name", name).put("mime", mime))
                else ActionResult(ActionStatus.SUCCESS, "File '$name' read", JSONObject().put("name", name).put("mime", mime).put("text", text.take(20_000)).put("truncated", text.length > 20_000))
            }
        }
}

/** ACTION_PICK on phone numbers: grants read access to the one picked row, no READ_CONTACTS needed. */
object PickPhoneContract : androidx.activity.result.contract.ActivityResultContract<Unit, Uri?>() {
    override fun createIntent(context: Context, input: Unit) = Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? = if (resultCode == android.app.Activity.RESULT_OK) intent?.data else null
}

private const val ALARM_VERIFY_ATTEMPTS = 8
private const val ALARM_VERIFY_STEP_MS = 250L
