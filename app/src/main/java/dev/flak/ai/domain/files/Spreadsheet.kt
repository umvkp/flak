package dev.flak.ai.domain.files

/**
 * A table FlaK writes (XLSX, CSV, TSV). Cells keep their kind: a string is always text — «00123» and «=literal» too — a
 * number keeps its digits, and only a cell given as `{"formula": "SUM(B2:B4)"}` is a formula. A date is
 * `{"date": "2026-10-26"}`.
 */
data class Sheet(val name: String, val rows: List<List<Cell>>)

sealed interface Cell {
    data class Text(val value: String) : Cell
    data class Number(val raw: String) : Cell
    data class Bool(val value: Boolean) : Cell
    /** ISO date (yyyy-MM-dd), optionally with a time (yyyy-MM-ddTHH:mm[:ss]). */
    data class Date(val iso: String) : Cell
    data class Formula(val expression: String) : Cell
    data object Empty : Cell
}

object Sheets {
    /** Significant digits a spreadsheet keeps of a number (IEEE double): a longer one is written as text, never rounded. */
    const val EXACT_DIGITS = 15

    /** Sheets from the tool's `sheets` value (already read by [StrictJson]): `[{"name": …, "rows": [[…], …]}, …]`. */
    fun of(value: Any?): List<Sheet> {
        val list = value as? List<*> ?: throw IllegalArgumentException("sheets must be an array of {name, rows}")
        require(list.isNotEmpty()) { "sheets is empty" }
        val names = mutableSetOf<String>()
        return list.mapIndexed { index, item ->
            val o = item as? Map<*, *> ?: throw IllegalArgumentException("sheet ${index + 1} is not an object")
            val rows = (o["rows"] as? List<*> ?: throw IllegalArgumentException("sheet ${index + 1} has no rows")).map { row ->
                (row as? List<*> ?: listOf(row)).map(::cell)
            }
            Sheet(sheetName(o["name"] as? String ?: "", index, names), rows)
        }
    }

    fun cell(v: Any?): Cell = when (v) {
        null, StrictJson.Null -> Cell.Empty
        is String -> if (v.isEmpty()) Cell.Empty else Cell.Text(v)
        is Boolean -> Cell.Bool(v)
        is StrictJson.Num -> if (v.raw.trimStart('-').replace(".", "").trimStart('0').substringBefore('e').substringBefore('E').length > EXACT_DIGITS) Cell.Text(v.raw) else Cell.Number(v.raw)
        is Map<*, *> -> when {
            v["formula"] is String -> Cell.Formula((v["formula"] as String).removePrefix("="))
            v["date"] is String -> (v["date"] as String).let { if (DATE.matches(it) && runCatching { serial(it) }.isSuccess) Cell.Date(it) else Cell.Text(it) }
            v["text"] != null -> Cell.Text(v["text"].toString())
            else -> Cell.Text(v.toString())
        }
        else -> Cell.Text(v.toString())
    }

    private val DATE = Regex("\\d{4}-\\d{2}-\\d{2}(T\\d{2}:\\d{2}(:\\d{2})?)?")

    /** A sheet name Excel accepts: ≤ 31 characters, none of `[]:*?/\`, unique (case-insensitive). */
    fun sheetName(wanted: String, index: Int, taken: MutableSet<String>): String {
        val base = wanted.replace(Regex("[\\[\\]:*?/\\\\]"), "_").trim().trim('\'').take(31).ifBlank { "Sheet${index + 1}" }
        var name = base
        var n = 2
        while (name.lowercase() in taken) name = "${base.take(31 - " ($n)".length)} ($n)".also { n++ }
        taken += name.lowercase()
        return name
    }

    /** Excel's serial day number of an ISO date (1900 system, with its 29.02.1900): what a date cell stores. */
    fun serial(iso: String): String {
        val date = java.time.LocalDate.parse(iso.substring(0, 10))
        val days = java.time.temporal.ChronoUnit.DAYS.between(java.time.LocalDate.of(1899, 12, 30), date)
        if (iso.length <= 10) return days.toString()
        val time = java.time.LocalTime.parse(iso.substring(11))
        val fraction = time.toSecondOfDay() / 86_400.0
        return java.math.BigDecimal(days + fraction).setScale(8, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    }

    /** The text of a cell in CSV/TSV: a formula keeps its `=`; text a spreadsheet would run as a formula is quoted with «'». */
    fun delimitedText(cell: Cell): String = when (cell) {
        is Cell.Text -> if (cell.value.isNotEmpty() && cell.value[0] in "=+-@\t\r" && cell.value.toBigDecimalOrNull() == null) "'" + cell.value else cell.value
        is Cell.Number -> cell.raw
        is Cell.Bool -> if (cell.value) "TRUE" else "FALSE"
        is Cell.Date -> cell.iso
        is Cell.Formula -> "=" + cell.expression
        Cell.Empty -> ""
    }

    /**
     * RFC 4180 CSV (or TSV with [separator] `\t`), CRLF rows, UTF-8 with a BOM so a spreadsheet reads Cyrillic as such.
     * A field with the separator, a quote or a line break is quoted, its quotes doubled.
     */
    fun delimited(sheet: Sheet, separator: Char): ByteArray {
        val text = buildString {
            sheet.rows.forEach { row ->
                append(row.joinToString(separator.toString()) { c ->
                    val v = delimitedText(c)
                    if (v.any { it == separator || it == '"' || it == '\n' || it == '\r' }) "\"" + v.replace("\"", "\"\"") + "\"" else v
                })
                append("\r\n")
            }
        }
        return byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + text.toByteArray(Charsets.UTF_8)
    }
}
