package dev.flak.ai.domain.character

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import java.io.File

/**
 * What a face reference sends to an image model: the person, not everything else in the picture (docs/CHARACTER_ENGINE.md § 4.10).
 *
 * Pixel 10, 2026-10-15: Ksyusha's only enabled face reference was a full screen capture of a video app — status bar, player
 * controls, two thumbnails of other videos and the user's old prompt «Відео 4k 60fps зняте на сучасний». Sent whole, Seedream drew
 * that interface into her photo, with the prompt text and the thumbnails. The reference is the face: the image model gets the face
 * found in it, forehead to chin. The user's file is never changed; a picture with no face found, or one that is
 * already mostly the person, goes as it is.
 */
object IdentityImage {
    /** The face found in a picture: the point between the eyes and the distance between them, in the picture's pixels. */
    data class Face(val midX: Float, val midY: Float, val eyesDistance: Float)

    /** Between the source file's name and its version in a prepared copy's name: the copy names its reference. */
    const val MARK = ".identity-"

    /** The file name (without extension) of the reference a prepared copy at [path] was made from; [path]'s own otherwise. */
    fun sourceName(path: String): String = File(path).name.let { if (it.contains(MARK)) it.substringBefore(MARK) else File(path).nameWithoutExtension }

    /** Finds the face; replaceable in tests (Robolectric has no face detector). */
    @Volatile var detector: (Bitmap) -> Face? = { anyTilt(it, ::detect) }

    /**
     * The turns a face is looked for at, upright first (IMG-78, the user's «дозволяю», docs/PHOTO_FREEZE.md): Android's detector
     * finds only upright faces, and Ksyusha's «6153.jpg», her head tilted, read as «no face» — her photos went without it.
     */
    val TILTS = listOf(0f, 20f, -20f, 35f, -35f)

    /** The face [find] sees in [bitmap] or in a copy turned by one of [TILTS], in [bitmap]'s own pixels. */
    fun anyTilt(bitmap: Bitmap, find: (Bitmap) -> Face?): Face? {
        for (angle in TILTS) {
            if (angle == 0f) { find(bitmap)?.let { return it }; continue }
            val turn = android.graphics.Matrix().apply { setRotate(angle, bitmap.width / 2f, bitmap.height / 2f) }
            val turned = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, turn, true)
            val face = find(turned) ?: continue
            // The turned copy starts at its bounds' corner; back through the inverse turn to the picture.
            val bounds = android.graphics.RectF(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat()).also { turn.mapRect(it) }
            val back = android.graphics.Matrix().also { turn.invert(it) }
            val point = floatArrayOf(face.midX + bounds.left, face.midY + bounds.top).also { back.mapPoints(it) }
            return Face(point[0], point[1], face.eyesDistance)
        }
        return null
    }

    /**
     * The face around [face] in a [width]×[height] picture — forehead to chin, cheek to cheek; null when that is most of the
     * picture anyway. The user, 2026-10-17 («тісніший кадр обличчя без інтерфейсу й рук», docs/PHOTO_FREEZE.md): head and
     * shoulders (1.5 eye distances above the eyes, 2.2 below) kept the viewer's «←» and «HD» above her hair in «3988.png», and
     * Seedream drew them into her photos (15.10 15:09, 16.10 08:10); a hand holding a banana under the chin («5363.png») and a
     * selfie arm («5373.jpg») came along as hands that are not the scene's.
     */
    fun region(width: Int, height: Int, face: Face): Rect? {
        val e = face.eyesDistance.coerceAtLeast(1f)
        val left = (face.midX - 1.3f * e).toInt().coerceAtLeast(0)
        val right = (face.midX + 1.3f * e).toInt().coerceAtMost(width)
        val top = (face.midY - 1.0f * e).toInt().coerceAtLeast(0)
        val bottom = (face.midY + 1.7f * e).toInt().coerceAtMost(height)
        if (right - left < 64 || bottom - top < 64) return null
        // A small face is never cut down to a patch (the user, 2026-10-17: «не стискати дрібне обличчя до клаптика»). From 06:56
        // Ksyusha's only reference was «2812.png», a full-length photo: forehead to chin was about 170 px, and her photos came with
        // another face, blonde hair and flowers in it (17.10 07:10–07:20). The region grows around the face to [MIN_SIDE] — her
        // head, hair and shoulders — or to the whole picture's side when it is smaller.
        val (x0, x1) = grown(left, right, width)
        val (y0, y1) = grown(top, bottom, height)
        val share = (x1 - x0).toFloat() * (y1 - y0) / (width.toFloat() * height)
        return if (share >= 0.7f) null else Rect(x0, y0, x1, y1)
    }

    /** The least side of a face crop, in the picture's pixels. */
    const val MIN_SIDE = 512

    /** [start]..[end] grown evenly to [MIN_SIDE] within 0..[limit]. */
    private fun grown(start: Int, end: Int, limit: Int): Pair<Int, Int> {
        val side = minOf(maxOf(end - start, MIN_SIDE), limit)
        val from = ((start + end) / 2 - side / 2).coerceIn(0, limit - side)
        return from to from + side
    }

    /**
     * The "mime|path" an image model gets for the face reference at [path]: a face crop kept in [cacheDir] (made
     * once per file version), or [value] itself.
     */
    fun forFace(value: String, cacheDir: File): String {
        val path = value.substringAfter('|')
        val source = File(path)
        if (!source.isFile) return value
        val out = File(File(cacheDir, "identity").apply { mkdirs() }, "${source.nameWithoutExtension}$MARK${source.length()}-${source.lastModified()}.jpg")
        if (out.isFile && out.length() > 0) return "image/jpeg|${out.absolutePath}"
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(path, it) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return value
            // Found on a smaller copy; cut from the original.
            val sample = Integer.highestOneBit((maxOf(bounds.outWidth, bounds.outHeight) / 1024).coerceAtLeast(1))
            val small = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return value
            val face = detector(small) ?: return value
            val scale = bounds.outWidth.toFloat() / small.width
            val rect = region(bounds.outWidth, bounds.outHeight, Face(face.midX * scale, face.midY * scale, face.eyesDistance * scale)) ?: return value
            val full = BitmapFactory.decodeFile(path) ?: return value
            val crop = Bitmap.createBitmap(full, rect.left, rect.top, rect.width(), rect.height())
            out.outputStream().use { crop.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            "image/jpeg|${out.absolutePath}"
        }.getOrDefault(value)
    }

    private val faceSeen = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /**
     * Whether a decoded picture shows a face; null when it cannot be told. Robolectric has no face detector: there nothing is
     * decided, as on a device whose detector cannot run. Replaceable in tests.
     */
    @Volatile var faceCheck: (Bitmap) -> Boolean? = { b -> if (android.os.Build.FINGERPRINT == "robolectric") null else detector(b) != null }

    /** Forgets what [hasFace] remembered (tests). */
    fun forgetFaces() = faceSeen.clear()

    /**
     * Whether the picture at [path] shows a face: false when the detector finds none, null when the file cannot be read (then
     * nothing is decided by it). Remembered per file version. The user, 2026-10-19 (backup 13:31): Yulia's only enabled photo,
     * «2340.jpg», had no face in it; FlaK sent it as «Юля's face — the identity to keep exactly», and every photo came with
     * another woman's face.
     */
    fun hasFace(path: String): Boolean? {
        val file = File(path)
        if (!file.isFile) return null
        val key = "${file.absolutePath}:${file.length()}:${file.lastModified()}"
        faceSeen[key]?.let { return it }
        val found = runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(path, it) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val sample = Integer.highestOneBit((maxOf(bounds.outWidth, bounds.outHeight) / 1024).coerceAtLeast(1))
            val small = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
            faceCheck(small)
        }.getOrNull() ?: return null
        faceSeen[key] = found
        return found
    }

    private fun detect(bitmap: Bitmap): Face? {
        // android.media.FaceDetector wants RGB_565 and an even width.
        val width = bitmap.width - bitmap.width % 2
        val rgb = bitmap.copy(Bitmap.Config.RGB_565, false).let { if (it.width != width) Bitmap.createBitmap(it, 0, 0, width, it.height) else it }
        val faces = arrayOfNulls<android.media.FaceDetector.Face>(1)
        if (android.media.FaceDetector(rgb.width, rgb.height, 1).findFaces(rgb, faces) < 1) return null
        val f = faces[0] ?: return null
        val mid = android.graphics.PointF().also { f.getMidPoint(it) }
        return Face(mid.x, mid.y, f.eyesDistance())
    }
}
