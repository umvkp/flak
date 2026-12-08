package dev.flak.ai.data

import android.util.JsonReader
import android.util.JsonToken
import java.io.File
import java.io.Writer
import org.json.JSONArray
import org.json.JSONObject

/**
 * `data.json` of a backup, written and read piece by piece. As one string the whole database stood in memory twice more, which is
 * what the old 32 MB limit of the import was for (DAT-02).
 */
internal object BackupJson {
    fun write(bundle: JSONObject, out: Writer) {
        out.write("{")
        bundle.keys().asSequence().forEachIndexed { i, key ->
            if (i > 0) out.write(",")
            out.write(JSONObject.quote(key)); out.write(":")
            when (val value = bundle.get(key)) {
                is JSONArray -> {
                    out.write("[")
                    for (row in 0 until value.length()) { if (row > 0) out.write(","); out.write(text(value.get(row))) }
                    out.write("]")
                }
                else -> out.write(text(value))
            }
        }
        out.write("}")
    }

    fun read(file: File): JSONObject = file.bufferedReader().use { source ->
        JsonReader(source).use { reader ->
            (value(reader) as? JSONObject ?: throw org.json.JSONException("data.json is not an object"))
                .also { if (reader.peek() != JsonToken.END_DOCUMENT) throw org.json.JSONException("data.json has text after its end") }
        }
    }

    private fun text(value: Any): String = if (value is String) JSONObject.quote(value) else value.toString()

    private fun value(reader: JsonReader): Any = when (reader.peek()) {
        JsonToken.BEGIN_OBJECT -> JSONObject().also { o ->
            reader.beginObject()
            while (reader.hasNext()) { val name = reader.nextName(); o.put(name, value(reader)) }
            reader.endObject()
        }
        JsonToken.BEGIN_ARRAY -> JSONArray().also { a ->
            reader.beginArray()
            while (reader.hasNext()) a.put(value(reader))
            reader.endArray()
        }
        JsonToken.BOOLEAN -> reader.nextBoolean()
        JsonToken.NULL -> { reader.nextNull(); JSONObject.NULL }
        JsonToken.NUMBER -> reader.nextString().let { it.toLongOrNull() ?: it.toDouble() }
        else -> reader.nextString()
    }
}
