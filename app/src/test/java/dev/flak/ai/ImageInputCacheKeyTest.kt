package dev.flak.ai

import dev.flak.ai.domain.copyBounded
import dev.flak.ai.network.ImageInput
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

/** Two different images never share a prepared-copy cache entry (it would send the wrong one). */
class ImageInputCacheKeyTest {
    @Test
    fun filesWhoseOldShortKeysCollideGetDifferentCacheKeys() {
        val dir = Files.createTempDirectory("flak-key").toFile()
        // "Aa" and "BB" have the same String.hashCode, so these two versions collided under the old key.
        val a = File(dir, "Aa.png").apply { writeBytes(byteArrayOf(1, 2, 3)); setLastModified(1_000_000L) }
        val b = File(dir, "BB.png").apply { writeBytes(byteArrayOf(4, 5, 6)); setLastModified(1_000_000L) }
        fun old(f: File) = "${f.absolutePath}:${f.length()}:${f.lastModified()}".hashCode()
        assertEquals("the old 32-bit key collided", old(a), old(b))
        assertNotEquals(ImageInput.cacheKey(a), ImageInput.cacheKey(b))
        // Stable for the same file version; a changed file is a new version.
        assertEquals(ImageInput.cacheKey(a), ImageInput.cacheKey(a))
        val before = ImageInput.cacheKey(a)
        a.writeBytes(byteArrayOf(1, 2, 3, 4))
        assertNotEquals(before, ImageInput.cacheKey(a))
        dir.deleteRecursively()
    }
}

/** A picked image is copied with the composer's attachment limit, streamed, and nothing partial stays. */
class BoundedCopyTest {
    @Test
    fun copiesWithinTheLimitAndLeavesNothingPastIt() {
        val dir = Files.createTempDirectory("flak-copy").toFile()
        val ok = File(dir, "ok.bin")
        java.io.ByteArrayInputStream(ByteArray(10_000) { 7 }).use { it.copyBounded(ok, 10_000) }
        assertEquals(10_000L, ok.length())
        val big = File(dir, "big.bin")
        assertThrows(IllegalArgumentException::class.java) {
            java.io.ByteArrayInputStream(ByteArray(10_001)).use { it.copyBounded(big, 10_000) }
        }
        assertFalse("the partial copy is removed", big.exists())
        dir.deleteRecursively()
    }
}
