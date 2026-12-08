package dev.flak.ai.data

import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Android reads a row through a 2 MB window: a larger one is written and can never be read back. The list of characters is read at
 * every start, so one such character closed FlaK for good (DAT-03). Half the window leaves room for the rest of the row.
 */
object CharacterRowSize {
    const val MAX_BYTES = 1_000_000

    fun requireReadable(c: Character) {
        val bytes = listOf(c.description, c.instructions, c.instructionSections, c.canon, c.profile, c.visualIdentity).sumOf { it.toByteArray().size }
        require(bytes <= MAX_BYTES) { "File exceeds $MAX_BYTES bytes" }
    }

    /** A character saved too large by an earlier version keeps the beginning of its text, so that FlaK opens again. */
    val callback = object : RoomDatabase.Callback() {
        override fun onOpen(db: SupportSQLiteDatabase) = shorten(db)
    }

    fun shorten(db: SupportSQLiteDatabase) =
        listOf("instructions", "canon").forEach { column ->
            // Four bytes is the longest character: the kept part is within the limit in any script.
            db.execSQL("UPDATE Character SET $column = substr($column, 1, ${MAX_BYTES / 8}) WHERE length(CAST($column AS BLOB)) > $MAX_BYTES")
        }
}
