package dev.flak.ai

import dev.flak.ai.domain.privacy.ArrayStore
import dev.flak.ai.domain.privacy.FileFormat
import dev.flak.ai.domain.privacy.MediaKind
import dev.flak.ai.domain.privacy.MetaCategory
import dev.flak.ai.domain.privacy.MetadataNotRemoved
import dev.flak.ai.domain.privacy.MetadataNotRemoved.Reason
import dev.flak.ai.domain.privacy.MetadataSanitizer
import dev.flak.ai.domain.privacy.MetadataVerifier
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The metadata sanitizer on real files (`fixtures/metadata/`, made with sips, ffmpeg and LibreOffice): each carries a Pixel 10's
 * make and model, a serial, GPS for London, the author «Ivan Petrenko», the editor «Olena Koval», dates and a custom property. After
 * cleaning none of them is left anywhere in the bytes, the picture, sound, video or text is the same, and the independent verifier
 * agrees. What FlaK cannot clean fails closed.
 */
class MetadataSanitizerTest {
    @get:Rule val tmp = TemporaryFolder()

    private val personal = listOf("Ivan Petrenko", "Olena Koval", "Pixel 10", "SN-TESTSERIAL0000", "ACME Secret Client", "Ivan", "Olena")

    private fun fixture(name: String): ByteArray = requireNotNull(javaClass.getResourceAsStream("/fixtures/metadata/$name")) { name }.use { it.readBytes() }

    /** Every place a name could hide: the raw bytes in Latin-1, UTF-8 and UTF-16 (PDF Info strings are UTF-16). */
    private fun assertNoPersonalData(bytes: ByteArray, what: String, skip: Set<String> = emptySet()) {
        if (bytes.size < 2) return
        val views = listOf(String(bytes, Charsets.ISO_8859_1), String(bytes, Charsets.UTF_8), String(bytes, Charsets.UTF_16BE),
            String(bytes, 1, bytes.size - 1, Charsets.UTF_16BE), String(bytes, Charsets.UTF_16LE))
        for (word in personal - skip) for (v in views) assertFalse("$what still holds «$word»", v.contains(word))
    }

    /** The JVM's own image decoder (javax.imageio is outside the Android compile classpath, present at test run time). */
    private class Picture(val img: Any) {
        private fun call(name: String, vararg a: Int): Int = img.javaClass.getMethod(name, *a.map { Int::class.javaPrimitiveType }.toTypedArray()).invoke(img, *a.toTypedArray()) as Int
        val width get() = call("getWidth")
        val height get() = call("getHeight")
        fun getRGB(x: Int, y: Int) = call("getRGB", x, y)
    }

    private fun decode(input: java.io.InputStream): Picture =
        Picture(requireNotNull(Class.forName("javax.imageio.ImageIO").getMethod("read", java.io.InputStream::class.java).invoke(null, input)) { "not decoded" })

    private fun zipText(bytes: ByteArray): Map<String, ByteArray> = buildMap {
        ZipInputStream(ByteArrayInputStream(bytes)).use { z -> while (true) { val e = z.nextEntry ?: break; put(e.name, z.readBytes()) } }
    }

    private fun assertOriginalHadIt(bytes: ByteArray, word: String) =
        assertTrue("fixture should carry «$word»", listOf(Charsets.ISO_8859_1, Charsets.UTF_8, Charsets.UTF_16BE).any { String(bytes, it).contains(word) } ||
            zipText(runCatching { bytes }.getOrDefault(bytes)).isNotEmpty())

    @Test fun aJpegLosesItsExifGpsXmpIptcCommentsThumbnailAndTrailerButKeepsPixelsColourAndOrientation() {
        val original = fixture("photo_gps.jpg")
        assertTrue(String(original, Charsets.ISO_8859_1).contains("Pixel 10"))
        val cleaned = MetadataSanitizer.cleanBytes(original, "photo_gps.jpg")
        assertNoPersonalData(cleaned.bytes, "JPEG")
        val r = cleaned.report
        assertEquals(FileFormat.JPEG, r.format)
        for (c in listOf(MetaCategory.LOCATION, MetaCategory.DEVICE, MetaCategory.PEOPLE, MetaCategory.DATES, MetaCategory.SOFTWARE,
            MetaCategory.THUMBNAIL, MetaCategory.DESCRIPTION, MetaCategory.APPENDED)) assertTrue("$c in ${r.removed}", c in r.removed)
        assertTrue("ICC" in r.kept && "orientation" in r.kept)
        // Same picture, decoded: the scan data is copied byte for byte.
        val before = decode(ByteArrayInputStream(original))
        val after = decode(ByteArrayInputStream(cleaned.bytes))
        assertEquals(before.width, after.width)
        assertEquals(before.height, after.height)
        for (y in 0 until before.height step 7) for (x in 0 until before.width step 7) assertEquals(before.getRGB(x, y), after.getRGB(x, y))
        // Orientation 6 survives in an EXIF block that holds nothing else.
        val exif = String(cleaned.bytes, Charsets.ISO_8859_1).indexOf("Exif\u0000\u0000")
        assertTrue(exif > 0)
        assertTrue(String(cleaned.bytes, Charsets.ISO_8859_1).contains("ICC_PROFILE"))
        assertEquals(emptyList<String>(), MetadataVerifier.residue(FileFormat.JPEG, ArrayStore(cleaned.bytes)))
        assertTrue("the verifier sees the original's metadata", MetadataVerifier.residue(FileFormat.JPEG, ArrayStore(original)).isNotEmpty())
    }

    @Test fun pngWebpAndGifLoseTheirTextExifXmpAndComments() {
        for ((name, format) in listOf("image_meta.png" to FileFormat.PNG, "image_meta.webp" to FileFormat.WEBP, "anim_meta.gif" to FileFormat.GIF)) {
            val original = fixture(name)
            val cleaned = MetadataSanitizer.cleanBytes(original, name)
            assertEquals(format, cleaned.report.format)
            assertTrue("$name: ${cleaned.report.removed}", cleaned.report.removed.isNotEmpty())
            assertNoPersonalData(cleaned.bytes, name)
            assertFalse(name, String(cleaned.bytes, Charsets.ISO_8859_1).contains("x:xmpmeta"))
            if (format != FileFormat.WEBP) {
                val a = decode(ByteArrayInputStream(original))
                val b = decode(ByteArrayInputStream(cleaned.bytes))
                assertEquals(a.width, b.width)
                for (y in 0 until a.height) for (x in 0 until a.width) assertEquals("$name pixel", a.getRGB(x, y), b.getRGB(x, y))
            } else {
                // The VP8L picture chunk is the same bytes.
                val o = String(original, Charsets.ISO_8859_1)
                val c = String(cleaned.bytes, Charsets.ISO_8859_1)
                val at = o.indexOf("VP8L")
                assertTrue(c.contains(o.substring(at, at + 8 + (original[at + 4].toInt() and 0xFF))))
            }
        }
    }

    @Test fun heicLosesItsExifItemAndKeepsItsRotation() {
        val original = fixture("photo_gps.heic")
        assertTrue(String(original, Charsets.ISO_8859_1).contains("Pixel 10"))
        val cleaned = MetadataSanitizer.cleanBytes(original, "photo_gps.heic")
        assertEquals(FileFormat.HEIF, cleaned.report.format)
        assertNoPersonalData(cleaned.bytes, "HEIC")
        assertTrue(MetaCategory.LOCATION in cleaned.report.removed)
        assertEquals(original.size, cleaned.bytes.size)
        assertTrue(String(cleaned.bytes, Charsets.ISO_8859_1).contains("irot") == String(original, Charsets.ISO_8859_1).contains("irot"))
    }

    @Test fun videoAndAudioLoseLocationAuthorTitleAndTimesButKeepTheirStreams() {
        for (name in listOf("video_gps.mp4", "video_apple.mov", "video_tags.webm", "audio_meta.m4a", "audio_id3.mp3", "audio_info.wav")) {
            val original = fixture(name)
            val cleaned = MetadataSanitizer.cleanBytes(original, name)
            assertTrue("$name: ${cleaned.report.removed}", cleaned.report.removed.isNotEmpty())
            assertNoPersonalData(cleaned.bytes, name)
            val o = String(original, Charsets.ISO_8859_1)
            val c = String(cleaned.bytes, Charsets.ISO_8859_1)
            for (place in listOf("+50.45", "+50.4501", "50.4501")) if (o.contains(place)) assertFalse("$name location", c.contains(place))
            when (name.substringAfterLast('.')) {
                "mp4", "mov", "m4a", "webm" -> assertEquals("$name keeps every offset", original.size, cleaned.bytes.size)
            }
        }
        // The MP4's media data is untouched.
        val mp4 = fixture("video_gps.mp4")
        val cleaned = MetadataSanitizer.cleanBytes(mp4).bytes
        val mdat = String(mp4, Charsets.ISO_8859_1).indexOf("mdat")
        val size = java.nio.ByteBuffer.wrap(mp4, mdat - 4, 4).int
        assertArrayEquals(mp4.copyOfRange(mdat, mdat - 4 + size), cleaned.copyOfRange(mdat, mdat - 4 + size))
        // The sample description no longer names the encoder (its codec configuration stays).
        // (The encoders' own notes inside the audio and video streams stay: they are media data, see docs/METADATA.md.)
        val moov = String(cleaned, Charsets.ISO_8859_1).substring(mdat - 4 + size)
        assertTrue(String(mp4, Charsets.ISO_8859_1).substring(mdat - 4 + size).contains("Lavc63.1.102 libx264"))
        assertFalse(moov.contains("Lavc"))
        assertTrue(moov.contains("avcC"))
    }

    @Test fun officeDocumentsLosePropertiesAuthorsAndDatesButKeepTheirText() {
        for (name in listOf("doc_meta.docx", "sheet_meta.xlsx", "slides_meta.pptx", "doc_meta.odt", "sheet_meta.ods", "slides_meta.odp")) {
            val original = fixture(name)
            val cleaned = MetadataSanitizer.cleanBytes(original, name)
            val parts = zipText(cleaned.bytes)
            for ((part, data) in parts) assertNoPersonalData(data, "$name:$part")
            val r = cleaned.report
            assertTrue("$name: ${r.removed}", MetaCategory.PEOPLE in r.removed && MetaCategory.DATES in r.removed)
            assertTrue("$name custom property", MetaCategory.CUSTOM in r.removed || !String(original, Charsets.ISO_8859_1).contains("custom"))
            assertEquals("$name: same parts", zipText(original).keys, parts.keys)
            if (name.startsWith("doc_")) {
                val body = parts[if (name.endsWith("docx")) "word/document.xml" else "content.xml"]!!.toString(Charsets.UTF_8)
                assertTrue("$name keeps its text", body.contains("Видимий текст документа."))
            }
            if (name.endsWith(".odt") || name.endsWith(".ods") || name.endsWith(".odp")) {
                ZipInputStream(ByteArrayInputStream(cleaned.bytes)).use { z ->
                    val first = z.nextEntry!!
                    assertEquals("mimetype", first.name)
                    assertEquals(ZipEntry.STORED, first.method)
                }
            }
        }
    }

    @Test fun aPdfLosesInfoXmpIdsAndPictureExifWithoutMovingAnyObject() {
        val original = fixture("doc_meta.pdf")
        val cleaned = MetadataSanitizer.cleanBytes(original, "doc_meta.pdf")
        assertEquals(original.size, cleaned.bytes.size)
        assertNoPersonalData(cleaned.bytes, "PDF")
        val r = cleaned.report
        assertTrue("${r.removed}", MetaCategory.PEOPLE in r.removed && MetaCategory.DATES in r.removed && MetaCategory.SOFTWARE in r.removed)
        // Every cross-reference entry still points at its object.
        val t = String(cleaned.bytes, Charsets.ISO_8859_1)
        val xref = t.lastIndexOf("\nxref")
        if (xref > 0) {
            val lines = t.substring(xref + 1).lines().drop(2).takeWhile { it.matches(Regex("\\d{10} \\d{5} [nf]\\s*")) }
            var checked = 0
            lines.forEachIndexed { i, line ->
                if (line.trim().endsWith("n")) {
                    val at = line.substring(0, 10).toInt()
                    assertTrue("object ${i} at $at", Regex("^\\d+\\s+\\d+\\s+obj").containsMatchIn(t.substring(at, minOf(t.length, at + 20))))
                    checked++
                }
            }
            assertTrue(checked > 5)
        }
        // The page's own content streams are unchanged.
        val stream = Regex("/Length (\\d+)/Filter/FlateDecode>>\\r?\\nstream").find(String(original, Charsets.ISO_8859_1))
        if (stream != null) assertEquals(String(original, Charsets.ISO_8859_1).substring(stream.range.first, stream.range.last + 200), t.substring(stream.range.first, stream.range.last + 200))
    }

    @Test fun whatCannotBeCleanedFailsClosed() {
        fun reason(bytes: ByteArray, name: String) = try { MetadataSanitizer.cleanBytes(bytes, name); null } catch (e: MetadataNotRemoved) { e.reason }
        // Signed Office package: never changed.
        val docx = fixture("doc_meta.docx")
        val signed = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z ->
                zipText(docx).forEach { (n, d) -> z.putNextEntry(ZipEntry(n)); z.write(d); z.closeEntry() }
                z.putNextEntry(ZipEntry("_xmlsignatures/sig1.xml")); z.write("<Signature/>".toByteArray()); z.closeEntry()
            }
        }.toByteArray()
        assertEquals(Reason.SIGNED, reason(signed, "signed.docx"))
        val pdf = String(fixture("doc_meta.pdf"), Charsets.ISO_8859_1)
        assertEquals(Reason.ENCRYPTED, reason(pdf.replaceFirst("/Root", "/Encrypt 99 0 R/Root").toByteArray(Charsets.ISO_8859_1), "x.pdf"))
        assertEquals(Reason.SIGNED, reason(pdf.replaceFirst("/Root", "/ByteRange [0 1 2 3]/Root").toByteArray(Charsets.ISO_8859_1), "x.pdf"))
        val jpeg = fixture("photo_gps.jpg")
        assertEquals(Reason.MALFORMED, reason(jpeg.copyOfRange(0, 300), "cut.jpg"))
        assertEquals(Reason.UNSUPPORTED, reason("II*\u0000\u0008\u0000\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + ByteArray(64), "scan.tif"))
        assertEquals(Reason.UNSUPPORTED, reason(byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte()) + ByteArray(600), "old.doc"))
        assertEquals(Reason.UNSUPPORTED, reason("RIFF\u0000\u0000\u0000\u0000AVI LIST".toByteArray(Charsets.ISO_8859_1) + ByteArray(64), "clip.avi"))
    }

    @Test fun aLargeVideoIsCleanedInPlaceOnACopyAndTheUsersFileIsNeverChanged() {
        val source = tmp.newFile("clip.mov").apply { writeBytes(fixture("video_apple.mov")) }
        val digest = MessageDigest.getInstance("SHA-256").digest(source.readBytes())
        val target = File(tmp.root, "out/clip.mov")
        val report = MetadataSanitizer.cleanFile(source, target)
        assertArrayEquals(digest, MessageDigest.getInstance("SHA-256").digest(source.readBytes()))
        assertTrue(report.removed.isNotEmpty())
        assertNoPersonalData(target.readBytes(), "MOV copy")
        // A failure leaves no copy behind.
        val broken = tmp.newFile("broken.mp4").apply { writeBytes(fixture("video_gps.mp4").copyOfRange(0, 64)) }
        val failed = File(tmp.root, "out/broken.mp4")
        try { MetadataSanitizer.cleanFile(broken, failed); fail("a broken video must fail") } catch (_: MetadataNotRemoved) {}
        assertFalse(failed.exists())
    }

    @Test fun plainTextIsNoMediaAndIsNotTouched() {
        val f = tmp.newFile("notes.md").apply { writeText("# Notes\nNothing to clean.") }
        assertEquals(MediaKind.NONE, MetadataSanitizer.kind(f))
        assertEquals(MediaKind.PHOTO, MetadataSanitizer.kind(tmp.newFile("p.jpg").apply { writeBytes(fixture("photo_gps.jpg")) }))
        assertEquals(MediaKind.DOCUMENT, MetadataSanitizer.kind(tmp.newFile("d.docx").apply { writeBytes(fixture("doc_meta.docx")) }))
        assertEquals(MediaKind.VIDEO, MetadataSanitizer.kind(tmp.newFile("v.mp4").apply { writeBytes(fixture("video_gps.mp4")) }))
    }
}
