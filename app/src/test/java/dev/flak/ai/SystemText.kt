package dev.flak.ai

import org.json.JSONArray
import org.json.JSONObject

/** The text of an Anthropic body's `system` field, its blocks joined as the model reads them. */
fun systemText(body: JSONObject): String = when (val s = body.opt("system")) {
    is JSONArray -> (0 until s.length()).joinToString("\n\n") { s.getJSONObject(it).getString("text") }
    else -> s?.toString().orEmpty()
}
