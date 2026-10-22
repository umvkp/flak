package dev.flak.ai.domain.connectors

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * REST access to Google Drive, Docs and Sheets using only the OAuth bearer token. We don't
 * pull the full Google API client library: the surface we need (file list, file content, sheet
 * values) is straightforward REST, and shipping without the 5+ MB of generated client code
 * keeps the APK small.
 */
@Singleton
class GoogleApiClient internal constructor(
    private val http: OkHttpClient,
    private val accessToken: suspend () -> String?,
    private val sheetsBaseUrl: String,
    private val docsBaseUrl: String = "https://docs.googleapis.com/v1/documents",
    private val driveBaseUrl: String = "https://www.googleapis.com/drive/v3/files",
) {
    @Inject constructor(http: OkHttpClient, auth: GoogleAuth) : this(http, { auth.validAccessToken() }, "https://sheets.googleapis.com/v4/spreadsheets")
    /**
     * Lists files in Drive. `query` filters by a `name contains 'foo'`-style clause; pass null for
     * "all". `pageSize` is capped server-side; the caller should handle pagination tokens if it
     * needs more than 100 results.
     */
    suspend fun listDriveFiles(
        query: String? = null,
        pageSize: Int = 100,
    ): Result<List<DriveFile>> = runApi {
        val q = query?.let { " and $it" } ?: ""
        val url = driveBaseUrl.toHttpUrl().newBuilder()
            .addQueryParameter("pageSize", pageSize.toString())
            .addQueryParameter("fields", "nextPageToken,files(id,name,mimeType,modifiedTime,size,webViewLink,iconLink,thumbnailLink)")
            .addQueryParameter("q", "trashed = false$q")
            // GDOC-04: newest first, so the files a cut list keeps are the ones most likely meant.
            .addQueryParameter("orderBy", "modifiedTime desc")
            .build()
        val request = Request.Builder().url(url).bearer().build()
        val text = call(request)
        val body = JSONObject(text)
        lastSearchHadMore = body.optString("nextPageToken").isNotBlank()
        val arr = body.optJSONArray("files") ?: JSONArray()
        List(arr.length()) { i ->
            val f = arr.getJSONObject(i)
            DriveFile(
                id = f.getString("id"),
                name = f.getString("name"),
                mimeType = f.getString("mimeType"),
                modifiedTime = f.optString("modifiedTime", null).takeIf { it != "null" },
                size = f.optLong("size", 0L),
                webViewLink = f.optString("webViewLink", null).takeIf { it != "null" },
                iconLink = f.optString("iconLink", null).takeIf { it != "null" },
                thumbnailLink = f.optString("thumbnailLink", null).takeIf { it != "null" },
            )
        }
    }

    /** Whether the last [listDriveFiles] left more files on Drive's next page (GDOC-04). */
    @Volatile var lastSearchHadMore = false
        private set

    /** Plain-text export of a Google Doc. Returns the rendered text. */
    suspend fun readDoc(fileId: String): Result<String> = runApi {
        require(fileId.matches(Regex("[A-Za-z0-9_-]{1,200}"))) { "Invalid document ID" }
        val url = docsBaseUrl.toHttpUrl().newBuilder().addPathSegment(fileId).build()
        val request = Request.Builder().url(url).bearer().build()
        extractDocText(JSONObject(call(request)).optJSONObject("body")?.optJSONArray("content"))
    }

    private fun extractDocText(content: JSONArray?): String {
        val out = StringBuilder()
        if (content != null) {
            for (i in 0 until content.length()) {
                val element = content.optJSONObject(i) ?: continue
                val runs = element.optJSONObject("paragraph")?.optJSONArray("elements")
                if (runs != null) {
                    for (j in 0 until runs.length()) {
                        out.append(runs.optJSONObject(j)?.optJSONObject("textRun")?.optString("content", "").orEmpty())
                    }
                }
                val rows = element.optJSONObject("table")?.optJSONArray("tableRows")
                if (rows != null) {
                    for (j in 0 until rows.length()) {
                        val cells = rows.optJSONObject(j)?.optJSONArray("tableCells") ?: continue
                        for (k in 0 until cells.length()) {
                            if (k > 0) out.append('\t')
                            out.append(extractDocText(cells.optJSONObject(k)?.optJSONArray("content")).trimEnd('\n'))
                        }
                        out.append('\n')
                    }
                }
            }
        }
        return out.toString()
    }

    /** Reads a range from a Google Sheet. `range` uses A1 notation (e.g. "Sheet1!A1:C10"). */
    suspend fun readSheet(fileId: String, range: String): Result<List<List<String>>> = runApi {
        require(fileId.matches(ID)) { "Invalid spreadsheet ID" }
        require(range.isNotBlank() && range.length <= 200) { "Invalid A1 range" }
        val url = sheetsBaseUrl.toHttpUrl().newBuilder().addPathSegment(fileId).addPathSegment("values").addPathSegment(range).build()
        val request = Request.Builder().url(url).bearer().build()
        val text = call(request)
        val body = JSONObject(text)
        val arr = body.optJSONArray("values") ?: JSONArray()
        List(arr.length()) { i ->
            val row = arr.getJSONArray(i)
            List(row.length()) { j -> row.optString(j, "") }
        }
    }

    /** Returns the spreadsheet's default sheet + first row (used to offer useful ranges). */
    suspend fun sheetMetadata(fileId: String): Result<SheetMetadata> = runApi {
        require(fileId.matches(ID)) { "Invalid spreadsheet ID" }
        val url = sheetsBaseUrl.toHttpUrl().newBuilder().addPathSegment(fileId)
            .addQueryParameter("fields", "sheets(properties(title,sheetId,gridProperties(rowCount,columnCount)))")
            .build()
        val request = Request.Builder().url(url).bearer().build()
        val text = call(request)
        val body = JSONObject(text)
        val sheets = body.optJSONArray("sheets") ?: JSONArray()
        val titles = (0 until sheets.length()).mapNotNull { i ->
            sheets.optJSONObject(i)?.optJSONObject("properties")?.optString("title", null)?.takeIf { it != "null" }
        }
        SheetMetadata(fileId = fileId, sheets = titles)
    }

    suspend fun createSpreadsheet(title: String): Result<JSONObject> = runApi {
        require(title.isNotBlank() && title.length <= 200) { "Invalid spreadsheet title" }
        val payload = JSONObject().put("properties", JSONObject().put("title", title))
        // Create is non-idempotent: no automatic network replay or retry.
        JSONObject(call(Request.Builder().url(sheetsBaseUrl)
            .bearer().post(payload.toString().toRequestBody("application/json".toMediaType())).build()))
    }

    suspend fun writeRows(fileId: String, range: String, values: List<List<String>>, append: Boolean = false): Result<JSONObject> = runApi {
        require(fileId.matches(Regex("[A-Za-z0-9_-]{1,200}"))) { "Invalid spreadsheet ID" }
        require(range.isNotBlank() && range.length <= 200) { "Invalid A1 range" }
        require(values.isNotEmpty() && values.size <= 1000 && values.sumOf { it.size } <= 10000) { "Maximum 1000 rows / 10000 cells" }
        val url = sheetsBaseUrl.toHttpUrl().newBuilder()
            .addPathSegment(fileId).addPathSegment("values").addPathSegment(range + if (append) ":append" else "")
            .addQueryParameter("valueInputOption", "RAW").apply { if (append) addQueryParameter("insertDataOption", "INSERT_ROWS") }.build()
        val payload = JSONObject().put("majorDimension", "ROWS").put("values", JSONArray(values.map { JSONArray(it) }))
        require(payload.toString().toByteArray().size <= 1024 * 1024) { "Maximum payload 1 MiB" }
        val request = Request.Builder().url(url).bearer()
            .method(if (append) "POST" else "PUT", payload.toString().toRequestBody("application/json".toMediaType())).build()
        // Deterministic update is safe to retry; append is not (no invented Idempotency-Key).
        var response: String? = null
        for (attempt in 0..2) {
            try { response = call(request); break }
            catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
            catch (failure: Exception) {
                val retryable = if (failure is GoogleHttpError) failure.status in setOf(429, 500, 502, 503, 504) else failure is java.io.IOException
                if (append || !retryable || attempt == 2) throw failure
                kotlinx.coroutines.delay(500L shl attempt)
            }
        }
        JSONObject(response ?: error("Missing Sheets response"))
    }

    /** A Drive file's name, type and size (Drive read scope). */
    suspend fun fileMetadata(fileId: String): Result<DriveFile> = runApi {
        require(fileId.matches(ID)) { "Invalid file ID" }
        val url = driveBaseUrl.toHttpUrl().newBuilder().addPathSegment(fileId).addQueryParameter("fields", "id,name,mimeType,size,modifiedTime,webViewLink").build()
        val f = JSONObject(call(Request.Builder().url(url).bearer().build()))
        DriveFile(f.getString("id"), f.getString("name"), f.getString("mimeType"), f.optString("modifiedTime").ifBlank { null }, f.optLong("size", 0L), f.optString("webViewLink").ifBlank { null })
    }

    /** A Drive file's bytes as stored (`alt=media`), or a Google file exported as [exportMime]; at most [limit] bytes. */
    suspend fun downloadFile(fileId: String, limit: Int, exportMime: String? = null): Result<ByteArray> = runApi {
        require(fileId.matches(ID)) { "Invalid file ID" }
        val url = driveBaseUrl.toHttpUrl().newBuilder().addPathSegment(fileId).apply {
            if (exportMime != null) addPathSegment("export").addQueryParameter("mimeType", exportMime) else addQueryParameter("alt", "media")
        }.build()
        callBytes(Request.Builder().url(url).bearer().build(), limit)
    }

    /** A new, empty Google Doc (Docs write scope). Non-idempotent: never retried. */
    suspend fun createDoc(title: String): Result<JSONObject> = runApi {
        require(title.isNotBlank() && title.length <= 200) { "Invalid document title" }
        JSONObject(call(Request.Builder().url(docsBaseUrl).bearer()
            .post(JSONObject().put("title", title).toString().toRequestBody("application/json".toMediaType())).build()))
    }

    /** Docs `batchUpdate` with [requests] (insertText, replaceAllText). Non-idempotent: never retried. */
    suspend fun updateDoc(documentId: String, requests: JSONArray): Result<JSONObject> = runApi {
        require(documentId.matches(ID)) { "Invalid document ID" }
        val payload = JSONObject().put("requests", requests).toString()
        require(payload.toByteArray().size <= 2 * 1024 * 1024) { "Maximum payload 2 MiB" }
        JSONObject(call(Request.Builder().url("$docsBaseUrl/$documentId:batchUpdate").bearer()
            .post(payload.toRequestBody("application/json".toMediaType())).build()))
    }

    companion object {
        private val ID = Regex("[A-Za-z0-9_-]{1,200}")
        private val LINK_ID = Regex("/d/([A-Za-z0-9_-]{10,200})")
        private val QUERY_ID = Regex("[?&]id=([A-Za-z0-9_-]{10,200})")

        /**
         * GDOC-01: a Drive, Docs or Sheets link as its file ID — what the user pastes is a link (`/document/d/<id>/edit`,
         * `/spreadsheets/d/<id>`, `/file/d/<id>/view`, `open?id=<id>`), and «Invalid document ID» stopped it before any request.
         * Anything else is returned trimmed, and checked where it is used.
         */
        fun fileId(text: String): String {
            val t = text.trim()
            if (!t.contains("google.com")) return t
            return LINK_ID.find(t)?.groupValues?.get(1) ?: QUERY_ID.find(t)?.groupValues?.get(1) ?: t
        }

        /** A Drive `q` clause for a name search, quotes and backslashes escaped as Drive requires. */
        fun nameContains(text: String): String = "name contains '" + text.replace("\\", "\\\\").replace("'", "\\'") + "'"

        fun mimeIs(mime: String): String = "mimeType = '" + mime.replace("\\", "\\\\").replace("'", "\\'") + "'"
    }

    private suspend fun Request.Builder.bearer(): Request.Builder {
        val token = accessToken() ?: error("Google consent required. Reconnect in Settings → Connectors.")
        return this.header("Authorization", "Bearer $token")
    }

    private suspend fun call(request: Request): String = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { cont ->
            val call = http.newBuilder().retryOnConnectionFailure(false).followRedirects(false).build().newCall(request)
            cont.invokeOnCancellation { runCatching { call.cancel() } }
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }
                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                    response.use { resp ->
                        val text = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) {
                            if (cont.isActive) cont.resumeWithException(GoogleHttpError(resp.code))
                        } else {
                            if (cont.isActive) cont.resume(text)
                        }
                    }
                }
            })
        }
    }

    /** A body as bytes, at most [limit]: a data file is no text to decode. */
    private suspend fun callBytes(request: Request, limit: Int): ByteArray = withContext(Dispatchers.IO) {
        val call = http.newBuilder().retryOnConnectionFailure(false).followRedirects(true).callTimeout(180, java.util.concurrent.TimeUnit.SECONDS).build().newCall(request)
        // Stop cancels the download; the handler goes with the call, never left on the turn's job.
        val stop = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.invokeOnCompletion { if (it != null) runCatching { call.cancel() } }
        try { call.execute().use { resp ->
            if (!resp.isSuccessful) throw GoogleHttpError(resp.code)
            val body = resp.body ?: error("Empty Google response")
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            body.byteStream().use { input ->
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    require(out.size() + n <= limit) { "File exceeds $limit bytes" }
                    out.write(buffer, 0, n)
                }
            }
            out.toByteArray()
        } } finally { stop?.dispose() }
    }

    private suspend inline fun <T> runApi(block: () -> T): Result<T> = try { Result.success(block()) }
        catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
        catch (failure: Exception) { Result.failure(failure) }
}

/**
 * GDOC-03: what Google's answer means and what to do, never only «Google API HTTP 403». The response body is not in it (it can
 * quote the file).
 */
class GoogleHttpError(val status: Int) : java.io.IOException(when (status) {
    401 -> "Google access expired or was revoked (HTTP 401). Reconnect Google in Settings → Connectors."
    403 -> "Google says this account has no access to the file (HTTP 403): it is not shared with this account, the owner limited it, or the connection lacks the permission. Ask the owner to share it, or reconnect Google."
    404 -> "Google file not found (HTTP 404): check the ID or link — the file may be deleted, in the trash or not shared with this account."
    429 -> "Google: too many requests right now (HTTP 429). Try again in a minute."
    in 500..599 -> "Google is not answering properly right now (HTTP $status). Try again later."
    else -> "Google API error (HTTP $status)."
})

data class DriveFile(
    val id: String,
    val name: String,
    val mimeType: String,
    val modifiedTime: String? = null,
    val size: Long = 0L,
    val webViewLink: String? = null,
    val iconLink: String? = null,
    val thumbnailLink: String? = null,
)

data class SheetMetadata(val fileId: String, val sheets: List<String>)
