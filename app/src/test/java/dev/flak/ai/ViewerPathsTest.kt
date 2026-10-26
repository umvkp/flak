package dev.flak.ai

import dev.flak.ai.data.Message
import dev.flak.ai.ui.images.viewerPaths
import org.junit.Assert.assertEquals
import org.junit.Test

/** VIEW-01: the viewer pages through every picture the chat shows, whatever the reply's status. */
class ViewerPathsTest {
    private fun message(id: String, role: String, status: String, vararg images: String) =
        Message(id = id, conversationId = "c", role = role, status = status, created = id.hashCode().toLong(), text = "",
            images = org.json.JSONArray(images.toList()).toString())

    @Test fun theThreePicturesOfAReplyWhoseFourthFailedPageInTheViewer() {
        // 25.10 20:19 in the main chat: three of four pictures came, 8.1.3 marked the turn Failed.
        val rows = listOf(
            message("u", "user", "Completed"),
            message("a", "assistant", "Failed", "img1|/m/1.jpg", "img2|/m/2.jpg", "img3|/m/3.jpg"),
        )
        assertEquals(listOf("/m/1.jpg", "/m/2.jpg", "/m/3.jpg"), viewerPaths(rows))
    }

    @Test fun theUsersUploadsAndEveryReplyKeepTheirOrder() {
        val rows = listOf(
            message("u", "user", "Completed", "/m/up.jpg"),
            message("a", "assistant", "Completed", "x|/m/a.jpg"),
            message("b", "assistant", "Stopped", "y|/m/b.jpg"),
            message("s", "system", "Completed", "z|/m/s.jpg"),
        )
        assertEquals(listOf("/m/up.jpg", "/m/a.jpg", "/m/b.jpg"), viewerPaths(rows))
    }
}
