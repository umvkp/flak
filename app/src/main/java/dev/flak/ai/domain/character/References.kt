package dev.flak.ai.domain.character

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.flak.ai.data.CharacterDao
import dev.flak.ai.data.ChatConfig
import dev.flak.ai.data.CharacterReference
import dev.flak.ai.data.ReferenceTag
import dev.flak.ai.data.uid
import dev.flak.ai.domain.MAX_ATTACHMENT_FILE_BYTES
import dev.flak.ai.domain.OfficeDocumentParser
import dev.flak.ai.network.ImageInput
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Character reference files: photos (appearance references, sent to image/vision models as real
 * images) and text files — TXT, Markdown, PDF — whose text is given to the chat model as reference
 * context of this character. The user's instructions stay text; references never replace them.
 */
@Singleton
class CharacterReferenceStore
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val characters: CharacterDao,
) {
    class Rejected(message: String) : IllegalArgumentException(message)

    /** In the app's language (SCR-21): these were written in Ukrainian whatever the interface said. */
    private fun t(id: Int, vararg args: Any) = dev.flak.ai.data.AppLanguageSettings.text(context, id, *args)

    /** What an image model gets for a face reference: the person, cut from a wider picture (IdentityImage); the file stays. */
    fun identityImage(value: String, head: Boolean = false): String = IdentityImage.forFace(value, context.cacheDir, head)

    /** VEN-07: the empty base of a new photo on a Venice edit model, a mid-grey PNG of the photo's [aspect] («3:4»). */
    fun canvas(aspect: String): String = NewPhotoCanvas.of(aspect, context.cacheDir)

    /** Stores [bytes] as a new reference (or in place of [replacing], keeping its id, tags and order). */
    suspend fun add(characterId: String, name: String, bytes: ByteArray, declaredMime: String?, role: String = "OTHER", replacing: CharacterReference? = null, tags: List<ReferenceTag>? = null): CharacterReference =
        withContext(Dispatchers.IO) {
            if (bytes.size > MAX_BYTES) throw Rejected(t(dev.flak.ai.R.string.ref_too_large, name, bytes.size / 1024 / 1024, MAX_BYTES / 1024 / 1024))
            val image = ImageInput.sniff(bytes.copyOf(minOf(16, bytes.size)))
            val ext = name.substringAfterLast('.', "").lowercase()
            val (mime, path) =
                when {
                    image in IMAGE_TYPES -> image!! to File(dir(), "${uid()}.${ext(image)}").apply { writeBytes(bytes) }.absolutePath
                    image != null || declaredMime?.startsWith("image/") == true -> throw Rejected(t(dev.flak.ai.R.string.ref_image_format, name))
                    ext in TEXT_EXTENSIONS || ext == "pdf" || declaredMime in DOCUMENT_TYPES -> {
                        val docMime = when {
                            ext == "pdf" || declaredMime == "application/pdf" -> "application/pdf"
                            ext == "md" || ext == "markdown" || declaredMime == "text/markdown" -> "text/markdown"
                            else -> "text/plain"
                        }
                        val text =
                            try {
                                OfficeDocumentParser(context).parse(if (docMime == "application/pdf" && ext != "pdf") "$name.pdf" else name, bytes)
                            } catch (e: IllegalArgumentException) {
                                throw Rejected(
                                    when {
                                        e.message.orEmpty().contains("Android 15") -> t(dev.flak.ai.R.string.chat_doc_pdf_android)
                                        e.message.orEmpty().contains("no text layer") -> t(dev.flak.ai.R.string.chat_doc_pdf_scanned)
                                        else -> t(dev.flak.ai.R.string.ref_unreadable, name, e.message.orEmpty())
                                    }
                                )
                            }
                        if (text.isBlank()) throw Rejected(t(dev.flak.ai.R.string.ref_empty, name))
                        // The extracted text is what the model reads; the original bytes are not kept.
                        docMime to File(dir(), "${uid()}.txt").apply { writeText(text) }.absolutePath
                    }
                    else -> throw Rejected(t(dev.flak.ai.R.string.ref_format, name.substringAfterLast('.', name)))
                }
            // SCR-11 (audit 9.5.0): several photos added at once are written one after another — each read the same list, and two
            // became PRIMARY with the same place in the order.
            writing.getOrPut(characterId) { kotlinx.coroutines.sync.Mutex() }.lock()
            try {
            val existing = characters.references(characterId)
            val document = !mime.startsWith("image/")
            val next =
                if (replacing != null)
                    replacing.copy(
                        path = path,
                        mime = mime,
                        name = name,
                        size = bytes.size.toLong(),
                        role = if (document) "DOCUMENT" else replacing.role.takeIf { it != "DOCUMENT" } ?: "OTHER",
                        tags = if (document) "[]" else replacing.tags.takeIf { replacing.tagList.isNotEmpty() } ?: ReferenceTag.json(tags ?: ReferenceTag.fromRole(role)),
                    )
                else {
                    val newRole = if (document) "DOCUMENT" else if (existing.none { it.role == "PRIMARY" }) "PRIMARY" else role
                    CharacterReference(
                        characterId = characterId,
                        path = path,
                        mime = mime,
                        name = name,
                        size = bytes.size.toLong(),
                        role = newRole,
                        tags = if (document) "[]" else ReferenceTag.json(tags ?: ReferenceTag.fromRole(newRole)),
                        sortOrder = (existing.maxOfOrNull { it.sortOrder } ?: -1) + 1,
                    )
                }
            characters.save(next)
            if (replacing != null && replacing.path != path) File(replacing.path).delete()
            next
            } finally { writing[characterId]?.unlock() }
        }

    private val writing = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.sync.Mutex>()

    /** Tags, enabled, notes and default-set membership of one reference. */
    suspend fun update(ref: CharacterReference) = characters.save(ref)

    /** Moves [ref] one place up (-1) or down (+1) in the manual order. */
    suspend fun move(ref: CharacterReference, delta: Int) {
        val list = characters.references(ref.characterId).filter { it.isDocument == ref.isDocument }.toMutableList()
        val from = list.indexOfFirst { it.id == ref.id }
        val to = (from + delta).coerceIn(0, list.lastIndex)
        if (from < 0 || from == to) return
        list.add(to, list.removeAt(from))
        list.forEachIndexed { i, r -> if (r.sortOrder != i) characters.save(r.copy(sortOrder = i)) }
    }

    suspend fun remove(ref: CharacterReference) =
        withContext(Dispatchers.IO) {
            characters.delete(ref)
            File(ref.path).delete()
        }

    /** First lines of a document reference for the editor preview. */
    suspend fun preview(ref: CharacterReference, chars: Int = 160): String =
        withContext(Dispatchers.IO) { runCatching { File(ref.path).bufferedReader().use { r -> CharArray(chars).let { b -> String(b, 0, r.read(b).coerceAtLeast(0)) } } }.getOrDefault("").replace(Regex("\\s+"), " ").trim() }

    private fun dir() = File(context.filesDir, "media").apply { mkdirs() }

    private fun ext(mime: String) = when (mime) { "image/jpeg" -> "jpg"; "image/webp" -> "webp"; else -> "png" }

    companion object {
        const val MAX_BYTES = MAX_ATTACHMENT_FILE_BYTES
        val IMAGE_TYPES = setOf("image/png", "image/jpeg", "image/webp")
        val TEXT_EXTENSIONS = setOf("txt", "md", "markdown")
        val DOCUMENT_TYPES = setOf("text/plain", "text/markdown", "application/pdf")
        /** Upper bound of reference text given to the chat model per turn (the budget may trim more). */
        const val MAX_CONTEXT_CHARS = 60_000

        fun typeLabel(ref: CharacterReference) =
            when (ref.mime) {
                "application/pdf" -> "PDF"
                "text/markdown" -> "MD"
                "text/plain" -> "TXT"
                "image/jpeg" -> "JPG"
                "image/webp" -> "WEBP"
                "image/png" -> "PNG"
                else -> ref.mime.substringAfter('/').uppercase()
            }
    }
}

/**
 * The character's canonical identity: its face references (the first in the manual order is the
 * primary face) and body/proportion references. Only enabled photos the user tagged count — a
 * generated image never becomes part of it by itself.
 */
data class IdentitySet(
    val primaryFace: CharacterReference?,
    val secondaryFaces: List<CharacterReference>,
    val body: List<CharacterReference>,
    /** No photo is tagged "Обличчя": an untagged ("Інше") photo of the character stands in for the face. */
    val assumed: Boolean = false,
) {
    val faces get() = listOfNotNull(primaryFace) + secondaryFaces
    val isEmpty get() = primaryFace == null && body.isEmpty()

    companion object {
        const val MAX_FACES = 3
        const val MAX_BODY = 1

        /**
         * [hasFace]: whether a photo shows a face. A photo without one is never the face, tagged «Обличчя» or not (the user,
         * 2026-10-19: «фото без обличчя не йде як обличчя»); a photo whose face cannot be checked counts as one.
         *
         * [generated]: whether a photo is, byte for byte, an image FlaK generated (IMG-101, the user, 2026-11-10: «вибір реального
         * еталона обличчя замість згенерованого»). Such a photo is her face only when no real one is enabled, whatever its order or
         * its PRIMARY mark: from 07.11 06:51 the PRIMARY face reference was FlaK's own photo of 06.11, and every photo copied a
         * generated face — smoother skin, a polished look (backup 2026-11-10: two of eleven references are FlaK's own files).
         */
        fun of(
            all: List<CharacterReference>,
            generated: (CharacterReference) -> Boolean = { false },
            faceScore: (CharacterReference) -> Int = { 0 },
            hasFace: (CharacterReference) -> Boolean = { true },
        ): IdentitySet {
            val photos = all.filter { !it.isDocument && it.enabled }.sortedWith(compareBy<CharacterReference> { it.sortOrder }.thenBy { it.created })
            // Face references from the default set first; if none is in it, any enabled face photo.
            // Explicit PRIMARY always leads; otherwise prefer the best combination of native face resolution and local detail so a sharp
            // close portrait beats a small blurry JPEG as images[0], breaking ties by manual order.
            val tagged = photos.filter { ReferenceTag.FACE in it.tagList && hasFace(it) }
                .let { f -> f.filterNot(generated).ifEmpty { f } }
                .let { f -> f.filter { it.inDefaultSet }.ifEmpty { f } }
                .sortedWith(compareBy<CharacterReference>({ if (it.role == "PRIMARY") 0 else 1 }, { -faceScore(it) }, { it.sortOrder }, { it.created }))
            val untagged = photos.filter { r -> r.inDefaultSet && r.tagList.all { it == ReferenceTag.OTHER } }
            val faces = tagged.ifEmpty { listOfNotNull(untagged.firstOrNull { hasFace(it) }) }
            val body = photos.filter { r -> r.tagList.any { it == ReferenceTag.BODY || it == ReferenceTag.ANATOMY } && r !in faces }
            return IdentitySet(faces.firstOrNull(), faces.drop(1).take(MAX_FACES - 1), body.take(MAX_BODY), assumed = tagged.isEmpty() && faces.isNotEmpty())
        }
    }
}

/**
 * Which character references a generation may use. The canonical face references are always sent;
 * a chat's own selection ("Референси для цього чату") adds to them, otherwise every enabled
 * profile image is passed along in deterministic order.
 * Disabled references and text files are never image references.
 */
data class ReferenceSelection(val references: List<CharacterReference>, val explicit: Boolean, val identity: IdentitySet = IdentitySet(null, emptyList(), emptyList())) {
    companion object {
        fun forChat(
            all: List<CharacterReference>,
            config: ChatConfig,
            generated: (CharacterReference) -> Boolean = { false },
            faceScore: (CharacterReference) -> Int = { 0 },
            hasFace: (CharacterReference) -> Boolean = { true },
        ): ReferenceSelection {
            val photos = all.filter { !it.isDocument && it.enabled }
            val chosen = config.references
            val identity = IdentitySet.of(all, generated = generated, faceScore = faceScore, hasFace = hasFace)
            return if (chosen != null) ReferenceSelection(photos.filter { it.id in chosen }, explicit = true, identity = identity)
            else ReferenceSelection(photos, explicit = false, identity = identity)
        }

        /**
         * PHO-15 (audit 9.5.0): [forChat] without the references whose file is gone (the record stayed), while another face is there.
         * PRIMARY first, a missing file failed every photo of hers «Не вдалося підготувати референс» though her other face photos were
         * fine. With no other face the selection is as before, and so is the failure. The second value: how many were left out.
         */
        fun forChatWithFiles(
            all: List<CharacterReference>,
            config: ChatConfig,
            generated: (CharacterReference) -> Boolean = { false },
            faceScore: (CharacterReference) -> Int = { 0 },
            hasFace: (CharacterReference) -> Boolean = { true },
            exists: (CharacterReference) -> Boolean = { java.io.File(it.path).isFile },
        ): Pair<ReferenceSelection, Int> {
            val missing = all.filter { !it.isDocument && it.enabled && !exists(it) }.map { it.id }.toSet()
            val full = { forChat(all, config, generated, faceScore, hasFace) }
            if (missing.isEmpty()) return full() to 0
            val kept = forChat(all.filterNot { it.id in missing }, config, generated, faceScore, hasFace)
            return if (kept.identity.primaryFace != null) kept to missing.size else full() to 0
        }

        fun tagCounts(refs: List<CharacterReference>): Map<String, Int> =
            refs.flatMap { r -> r.tagList.ifEmpty { listOf(ReferenceTag.OTHER) }.take(1) }.groupingBy { it.name }.eachCount()
    }
}
