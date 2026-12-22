package dev.flak.ai.domain.character

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Rect
import java.io.File

/**
 * What a face reference sends to an image model: the person, not everything else in the picture (docs/CHARACTER_ENGINE.md § 4.10).
 *
 * Pixel 10, 2026-10-15: Character 1's only enabled face reference was a full screen capture of a video app — status bar, player
 * controls, two thumbnails of other videos and the user's old prompt «Відео 4k 60fps зняте на сучасний». Sent whole, Seedream drew
 * that interface into her photo, with the prompt text and the thumbnails. The reference is the face: the image model gets the face
 * found in it, forehead to chin. The user's file is never changed; a picture with no face found, or one that is
 * already mostly the person, goes as it is.
 */
object IdentityImage {
    /** The face found in a picture: the point between the eyes and the distance between them, in the picture's pixels. */
    data class Face(val midX: Float, val midY: Float, val eyesDistance: Float)

    /** Between the source file's name and its version in a prepared copy's name: the copy names its reference. */
    const val MARK = ".identity-v2-"

    /** The file name (without extension) of the reference a prepared copy at [path] was made from; [path]'s own otherwise. */
    fun sourceName(path: String): String = File(path).name.let { if (it.contains(MARK)) it.substringBefore(MARK) else File(path).nameWithoutExtension }

    private val defaultDetector: (Bitmap) -> Face? = { anyTilt(it, ::detect) }

    /** Finds the face; replaceable in tests (Robolectric has no face detector). */
    @Volatile var detector: (Bitmap) -> Face? = defaultDetector

    /**
     * The turns a face is looked for at, upright first (IMG-78, the user's «дозволяю», docs/PHOTO_FREEZE.md): Android's detector
     * finds only upright faces, and Character 1's «6153.jpg», her head tilted, read as «no face» — her photos went without it.
     */
    val TILTS = listOf(0f, 20f, -20f, 35f, -35f)

    /** The face [find] sees in [bitmap] or in a copy turned by one of [TILTS], in [bitmap]'s own pixels. */
    fun anyTilt(bitmap: Bitmap, find: (Bitmap) -> Face?): Face? {
        for (angle in TILTS) {
            if (angle == 0f) { find(bitmap)?.let { return it }; continue }
            val turn = android.graphics.Matrix().apply { setRotate(angle, bitmap.width / 2f, bitmap.height / 2f) }
            val turned = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, turn, true)
            val face = try {
                find(turned)
            } finally {
                if (turned !== bitmap) turned.recycle()
            } ?: continue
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
        // A small face is never grown into her body (IMG-126, the user, 2026-11-13: «є треті руки і інші проблеми», «довзовляю»).
        // Since 2026-10-17 the region grew around a small face to 512 px — «her head, hair and shoulders». On Персонаж 5's
        // reference «6d60» (a half-length photo, eyes ~120 px apart) that took her shoulders, a strap, her chest and the room
        // with its lamp; the same bed-selfie prompt came 4 of 4 with a third arm, a phone in a hand, a changed face or a
        // wide-angle head, and soft (sharpness 70 against 207). Forehead to chin, the same prompt came 4 of 4 clean and sharp.
        // The face is what a reference gives; a small one is made bigger ([forFace]), never wider.
        val share = (right - left).toFloat() * (bottom - top) / (width.toFloat() * height)
        return if (share >= 0.7f) null else Rect(left, top, right, bottom)
    }

    /**
     * The user, 2026-12-03: «перевір, що референс іде без агресивної обрізки» — Seedream keeps her face, hair and skin tone from the
     * reference, so it gets her head with its hair (2.4 eye distances above the eyes, 2.0 to each side) down to the neck (2.3 below),
     * still short of the shoulders, hands and room that brought third arms (IMG-126).
     */
    fun headRegion(width: Int, height: Int, face: Face): Rect? {
        val e = face.eyesDistance.coerceAtLeast(1f)
        val left = (face.midX - 2.0f * e).toInt().coerceAtLeast(0)
        val right = (face.midX + 2.0f * e).toInt().coerceAtMost(width)
        val top = (face.midY - 2.4f * e).toInt().coerceAtLeast(0)
        val bottom = (face.midY + 2.3f * e).toInt().coerceAtMost(height)
        if (right - left < 64 || bottom - top < 64) return null
        val share = (right - left).toFloat() * (bottom - top) / (width.toFloat() * height)
        return if (share >= 0.7f) null else Rect(left, top, right, bottom)
    }

    /** The least side of a face crop sent to an image model: a smaller one is scaled up to it, never widened ([region]). */
    const val MIN_SIDE = 512
    private const val MIN_TINY_CROP = 128
    private const val MAX_TINY_UPSCALE = 2.5f

    /** [crop] scaled so its shorter side is at least [MIN_SIDE]; as it is when it already is. */
    fun atLeastMinSide(crop: Bitmap): Bitmap {
        val short = minOf(crop.width, crop.height)
        if (short >= MIN_SIDE) return crop
        val k = MIN_SIDE.toFloat() / short
        return Bitmap.createScaledBitmap(crop, Math.round(crop.width * k), Math.round(crop.height * k), true)
    }

    /** Scales a prepared face crop while capping extreme >2.5x upscales on tiny <128 px crops to avoid bilinear blur. */
    internal fun scalePreparedFaceCrop(crop: Bitmap): Bitmap {
        val short = minOf(crop.width, crop.height)
        if (short <= 0 || short >= MIN_SIDE) return crop
        if (short >= MIN_TINY_CROP) return atLeastMinSide(crop)
        val k = minOf(MIN_SIDE.toFloat() / short, MAX_TINY_UPSCALE)
        return Bitmap.createScaledBitmap(crop, Math.round(crop.width * k).coerceAtLeast(crop.width), Math.round(crop.height * k).coerceAtLeast(crop.height), true)
    }

    /**
     * The "mime|path" an image model gets for the face reference at [path]: a face crop kept in [cacheDir] (made
     * once per file version), or [value] itself.
     */
    fun forFace(value: String, cacheDir: File, head: Boolean = false): String {
        val path = value.substringAfter('|')
        val source = File(path)
        if (!source.isFile) return value
        val out = File(File(cacheDir, "identity").apply { mkdirs() }, "${source.nameWithoutExtension}$MARK${if (head) "head-" else ""}native-${dev.flak.ai.network.ImageInput.cacheKey(source)}.png")
        if (out.isFile && out.length() > 0) return "image/png|${out.absolutePath}"
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(path, it) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return value
            // Found on a smaller copy; cut from the original. IMG-140 (the user's «міняй як потрібно», 2026-11-15): both copies are turned
            // as the file's EXIF says — a camera photo stored sideways (orientation 6/8) showed the detector a face on its side, no face
            // was found and the whole picture, her body and room with it, went as the face reference (IMG-126's third arms).
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            val sample = Integer.highestOneBit((maxDim / 1024).coerceAtLeast(1))
            val small = decodeTurned(source, sample) ?: return value
            val face = detector(small) ?: run { small.recycle(); return value }
            // Never decode huge images at full resolution blindly: an OutOfMemoryError would fall back to sending the
            // uncropped torso/room as "1: face". Decode within a safe ceiling and fall back to smaller samples / `small`.
            val cropSample = if (maxDim <= 3072) 1 else Integer.highestOneBit((maxDim / 2048).coerceAtLeast(1))
            val target = when {
                cropSample == sample -> small
                else -> decodeTurned(source, cropSample)
                    ?: decodeTurned(source, (cropSample * 2).coerceAtMost(sample))
                    ?: small
            }
            val scale = target.width.toFloat() / small.width
            val detected = Face(face.midX * scale, face.midY * scale, face.eyesDistance * scale)
            val rect = if (head) headRegion(target.width, target.height, detected) else region(target.width, target.height, detected)
            if (rect == null) {
                if (target !== small) target.recycle()
                small.recycle()
                return value
            }
            // The detector only needs a preview. Recover real pixels before considering interpolation.
            val native = if (maxOf(target.width, target.height) < maxDim && maxOf(rect.width(), rect.height()) < 1536)
                nativeCrop(source, target, rect) else null
            val rawCrop = native ?: Bitmap.createBitmap(target, rect.left, rect.top, rect.width(), rect.height())
            if (target !== small) target.recycle()
            small.recycle()
            val crop = scalePreparedFaceCrop(rawCrop)
            if (crop !== rawCrop) rawCrop.recycle()
            val tmp = File(out.parentFile, ".tmp-${out.name}-${System.nanoTime()}")
            val saved = try {
                val wrote = tmp.outputStream().use { crop.compress(Bitmap.CompressFormat.PNG, 100, it) }
                wrote && tmp.length() > 0 && (tmp.renameTo(out) || out.isFile || runCatching { tmp.copyTo(out, overwrite = true); true }.getOrDefault(false))
            } finally {
                tmp.delete()
                crop.recycle()
            }
            if (!saved) return value
            "image/png|${out.absolutePath}"
        }.getOrDefault(value)
    }

    /** ImageDecoder applies EXIF before cropping. Keep the preview on unsupported files or oversized regions. */
    private fun nativeCrop(source: File, preview: Bitmap, rect: Rect): Bitmap? = runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)) { decoder, info, _ ->
            val x = info.size.width.toDouble() / preview.width
            val y = info.size.height.toDouble() / preview.height
            require(kotlin.math.abs(x / y - 1.0) < 0.02)
            val area = Rect((rect.left * x).toInt(), (rect.top * y).toInt(),
                (rect.right * x).toInt(), (rect.bottom * y).toInt())
            require(maxOf(area.width(), area.height()) <= 2048)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setCrop(area)
        }
    }.getOrNull()

    /** Decodes [source] at [sampleSize] and rotates it upright by EXIF, catching OOM so callers can step down safely. */
    private fun decodeTurned(source: File, sampleSize: Int): Bitmap? = try {
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize.coerceAtLeast(1) }
        BitmapFactory.decodeFile(source.absolutePath, opts)?.let { turned(source, it) }
    } catch (_: OutOfMemoryError) {
        null
    }

    /**
     * [decoded] turned by [file]'s EXIF ([dev.flak.ai.network.ImageInput.upright], the one owner of that turn); the stored sideways copy is
     * let go at once, so a full-size photo is never held twice (an out-of-memory here would send the whole picture again).
     */
    private fun turned(file: File, decoded: Bitmap): Bitmap =
        dev.flak.ai.network.ImageInput.upright(file, decoded).also { if (it !== decoded) decoded.recycle() }

    private val fileStatSha = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val faceSeen = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    private val faceDetail = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val faceEyePx = java.util.concurrent.ConcurrentHashMap<String, Int>()

    private fun contentKey(file: File): String {
        val statKey = "${file.absolutePath}:${file.length()}:${file.lastModified()}"
        fileStatSha[statKey]?.let { return it }
        val sha = runCatching {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            md.digest().joinToString("") { "%02x".format(it) }
        }.getOrNull() ?: return statKey
        fileStatSha[statKey] = sha
        return sha
    }

    private val defaultFaceCheck: (Bitmap) -> Boolean? = { b -> if (android.os.Build.FINGERPRINT == "robolectric") null else detector(b) != null }

    /**
     * Whether a decoded picture shows a face; null when it cannot be told. Robolectric has no face detector: there nothing is
     * decided, as on a device whose detector cannot run. Replaceable in tests.
     */
    @Volatile var faceCheck: (Bitmap) -> Boolean? = defaultFaceCheck

    /** Forgets what [hasFace] and [faceScore] remembered (tests). */
    fun forgetFaces() {
        fileStatSha.clear()
        faceSeen.clear()
        faceEyePx.clear()
        faceDetail.clear()
    }

    /**
     * IMG-156: rejects low-confidence false positives and tiny `<64 px` specks (e.g. a 45 px back-of-head blob like `7219.png`),
     * which [region] cannot even crop and [forFace] would otherwise send uncropped.
     */
    internal fun isUsableDetection(confidence: Float, eyesDistance: Float, scale: Float = 1f): Boolean =
        confidence >= android.media.FaceDetector.Face.CONFIDENCE_THRESHOLD &&
            eyesDistance * scale * 2.6f >= 64f &&
            eyesDistance * scale * 2.7f >= 64f

    /**
     * Native-pixel inter-eye distance of the detected face at [path] (`0` when unavailable/undetected/Robolectric default),
     * cached per file version and populated alongside [hasFace] without decoding the image a second time.
     */
    fun faceScore(path: String): Int {
        val file = File(path)
        if (!file.isFile) return 0
        val key = contentKey(file)
        faceEyePx[key]?.let { return it }
        if (faceCheck !== defaultFaceCheck) return 0
        if (android.os.Build.FINGERPRINT == "robolectric" && detector === defaultDetector) return 0
        probeFace(file, key, allowCustomFaceCheck = false)
        return faceEyePx[key] ?: 0
    }

    fun selectionScore(path: String): Int {
        val native = faceScore(path)
        return if (native == 0) 0 else faceDetail[contentKey(File(path))] ?: native
    }

    private fun probeFace(file: File, key: String, allowCustomFaceCheck: Boolean): Boolean? {
        val result = runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(file.absolutePath, it) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val sample = Integer.highestOneBit((maxOf(bounds.outWidth, bounds.outHeight) / 1024).coerceAtLeast(1))
            // IMG-140: turned as its EXIF says, as [forFace] does — a sideways camera photo is no picture without a face.
            val small = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })?.let { turned(file, it) } ?: return null
            try {
                if (allowCustomFaceCheck && faceCheck !== defaultFaceCheck) {
                    faceCheck(small)?.let { it to 0 }
                } else if (android.os.Build.FINGERPRINT == "robolectric" && detector === defaultDetector) {
                    null
                } else {
                    val scale = maxOf(bounds.outWidth, bounds.outHeight).toFloat() / maxOf(small.width, small.height).coerceAtLeast(1)
                    val detected = detector(small)
                    if (detected != null && isUsableDetection(android.media.FaceDetector.Face.CONFIDENCE_THRESHOLD, detected.eyesDistance, scale)) {
                        val native = Math.round(detected.eyesDistance * scale).coerceAtLeast(1)
                        faceDetail[key] = runCatching {
                            FaceDetail.score(native, detected.midX, detected.midY, detected.eyesDistance,
                                small.width, small.height, small::getPixel)
                        }.getOrDefault(native)
                        true to native
                    } else {
                        false to 0
                    }
                }
            } finally {
                small.recycle()
            }
        }.getOrNull() ?: return null
        val (found, score) = result
        faceSeen[key] = found
        if (faceCheck === defaultFaceCheck && (android.os.Build.FINGERPRINT != "robolectric" || detector !== defaultDetector)) {
            faceEyePx[key] = score
        }
        return found
    }

    /**
     * Whether the picture at [path] shows a face: false when the detector finds none, null when the file cannot be read (then
     * nothing is decided by it). Remembered per file version. The user, 2026-10-19 (backup 13:31): Character 2's only enabled photo,
     * «2340.jpg», had no face in it; FlaK sent it as «Character 2's face — the identity to keep exactly», and every photo came with
     * another woman's face.
     */
    fun hasFace(path: String): Boolean? {
        val file = File(path)
        if (!file.isFile) return null
        val key = contentKey(file)
        faceSeen[key]?.let { return it }
        return probeFace(file, key, allowCustomFaceCheck = true)
    }

    private fun detect(bitmap: Bitmap): Face? {
        // android.media.FaceDetector wants RGB_565 and an even width.
        val width = bitmap.width - bitmap.width % 2
        val baseRgb = bitmap.copy(Bitmap.Config.RGB_565, false) ?: return null
        val rgb = if (baseRgb.width != width) {
            try {
                Bitmap.createBitmap(baseRgb, 0, 0, width, baseRgb.height)
            } finally {
                baseRgb.recycle()
            }
        } else {
            baseRgb
        }
        return try {
            val faces = arrayOfNulls<android.media.FaceDetector.Face>(1)
            if (android.media.FaceDetector(rgb.width, rgb.height, 1).findFaces(rgb, faces) < 1) return null
            val f = faces[0] ?: return null
            if (f.confidence() < android.media.FaceDetector.Face.CONFIDENCE_THRESHOLD) return null
            val mid = android.graphics.PointF().also { f.getMidPoint(it) }
            Face(mid.x, mid.y, f.eyesDistance())
        } finally {
            if (rgb !== bitmap) rgb.recycle()
        }
    }
}
