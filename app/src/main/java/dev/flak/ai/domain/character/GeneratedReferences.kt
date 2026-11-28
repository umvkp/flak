package dev.flak.ai.domain.character

import dev.flak.ai.data.CharacterReference

/**
 * Which of the photos that tell the generator who she is ([IdentitySet]: her face, her body) are pictures FlaK itself generated,
 * byte for byte, rather than a real photo (IMG-49). Backup 19.10 (rc.7): Character 2's only enabled reference, «5550.jpg», was an
 * earlier Seedream street selfie; every new photo copied that generated look, a slim build over her «[приватна репліка вилучена]». Only the
 * profile's photo tab says so; the references and the photo pipeline stay as the user set them.
 */
object GeneratedReferences {
    /** The identity photos among [identity] whose bytes are one of [generated] (the files of FlaK's generated images). */
    fun among(identity: IdentitySet, generated: List<String>): List<CharacterReference> {
        val photos = (identity.faces + identity.body).distinctBy { it.id }
        if (photos.isEmpty() || generated.isEmpty()) return emptyList()
        val made = SameBytes(generated) { it }
        return photos.filter { made.of(it.path) != null }
    }
}
