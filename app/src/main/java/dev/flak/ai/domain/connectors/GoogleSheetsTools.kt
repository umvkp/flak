package dev.flak.ai.domain.connectors

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.flak.ai.R
import dev.flak.ai.domain.ToolCall
import dev.flak.ai.domain.ToolSpec
import dev.flak.ai.domain.android.ActionRisk
import dev.flak.ai.domain.android.ConfirmationGate
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class GoogleSheetsTools @Inject constructor(
    private val auth: GoogleAuth, private val api: GoogleApiClient,
    private val gate: ConfirmationGate, @ApplicationContext private val context: Context,
) {
    companion object { val names = setOf("google_sheets_create", "google_sheets_write") }
    private val mutex = Mutex()
    private val completed = linkedMapOf<String, String>()
    fun specs(): List<ToolSpec> = if (!auth.hasSheetsGrant()) emptyList() else listOf(
        ToolSpec("google_sheets_create", "Create a real Google spreadsheet only when the user requests it. Preview and confirmation are mandatory. Return its actual URL. Initial values are literal text (RAW). Never claim success before this tool succeeds.",
            JSONObject("""{"type":"object","properties":{"title":{"type":"string"},"values":{"type":"array","items":{"type":"array","items":{"type":"string"}}}},"required":["title"]}""")),
        ToolSpec("google_sheets_write", "Write literal text rows to a user-specified Google spreadsheet and A1 range after confirmation. update overwrites the range; append adds rows. Never invent a spreadsheet ID. Only use for an explicit user request.",
            JSONObject("""{"type":"object","properties":{"spreadsheet_id":{"type":"string"},"range":{"type":"string"},"mode":{"type":"string","enum":["update","append"]},"values":{"type":"array","items":{"type":"array","items":{"type":"string"}}}},"required":["spreadsheet_id","range","values","mode"]}""")),
    )
    suspend fun run(call: ToolCall, args: JSONObject): String = mutex.withLock {
        check(auth.hasSheetsGrant()) { "Google Sheets write consent required" }
        val key = "${call.name}:${call.id}:${args}"
        completed[key]?.let { return@withLock it }
        val rows = parseRows(args.optJSONArray("values") ?: JSONArray())
        val create = call.name == "google_sheets_create"
        val label = if (create) args.getString("title") else "${args.getString("spreadsheet_id")} · ${args.getString("range")} · ${args.getString("mode") }"
        val preview = label + "\n" + rows.take(12).joinToString("\n") { it.joinToString(" | ") }.take(4000)
        if (!gate.confirm(context.getString(R.string.sheets_confirm_title), preview,
                context.getString(R.string.sheets_confirm_write), ActionRisk.SENSITIVE, "Google Sheets")) {
            return@withLock JSONObject().put("status", "cancelled").toString()
        }
        val result = if (create) {
            val created = api.createSpreadsheet(args.getString("title")).getOrThrow()
            val id = created.getString("spreadsheetId")
            // Cache the created ID before filling so a fill failure never repeats creation.
            val answer = JSONObject().put("status", "created").put("spreadsheetId", id)
                .put("url", created.optString("spreadsheetUrl", "https://docs.google.com/spreadsheets/d/$id/edit"))
            completed[key] = answer.toString()
            if (rows.isNotEmpty()) {
                val written = api.writeRows(id, "A1", rows)
                if (written.isSuccess) answer.put("write", written.getOrThrow()).put("status", "created_and_filled")
                else answer.put("fillError", written.exceptionOrNull()?.message).put("status", "created_but_fill_failed")
            }
            answer
        } else {
            require(rows.isNotEmpty()) { "No rows to write" }
            val mode = args.getString("mode")
            require(mode in setOf("update", "append")) { "Invalid write mode" }
            api.writeRows(args.getString("spreadsheet_id"), args.getString("range"), rows, mode == "append").getOrThrow()
                .put("status", "written")
        }
        result.toString().also { completed[key] = it; if (completed.size > 100) completed.remove(completed.keys.first()) }
    }
    internal fun parseRows(array: JSONArray): List<List<String>> {
        require(array.length() <= 1000) { "Maximum 1000 rows" }
        val rows = List(array.length()) { row -> array.getJSONArray(row).let { cells ->
            List(cells.length()) { column -> cells.getString(column).also { require(it.length <= 10000) } }
        } }
        require(rows.sumOf { it.size } <= 10000) { "Maximum 10000 cells" }
        return rows
    }
}
