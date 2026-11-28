package dev.flak.ai

import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.domain.character.CharacterAvatarStore
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CharacterAvatarStoreTest {
    @Test fun referenceRemainsUntouchedAndAvatarPersistsIndependently() { runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val original = File(context.cacheDir, "reference-avatar-test.png")
        Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888).also { bitmap ->
            original.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
        val sourceBytes = original.readBytes()
        val draft = CharacterAvatarStore.prepareReference(context, original)
        assertTrue(CharacterAvatarStore.path(draft)!!.startsWith(context.cacheDir.absolutePath))
        val saved = CharacterAvatarStore.persist(context, draft)
        val savedPath = CharacterAvatarStore.path(saved)!!
        assertTrue(savedPath.startsWith(File(context.filesDir, "character-avatars").absolutePath))
        assertArrayEquals(sourceBytes, File(savedPath).readBytes())
        assertArrayEquals(sourceBytes, original.readBytes())
        assertTrue(original.delete())
        assertArrayEquals(sourceBytes, File(savedPath).readBytes())
        File(savedPath).delete()
    } }

    @Test fun missingPhotoFallsBackWithoutCrashing() {
        assertNull(CharacterAvatarStore.path("avatar:/missing/photo.png"))
        assertNull(CharacterAvatarStore.path("🙂"))
    }
}
