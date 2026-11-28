package dev.flak.ai.domain.android

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.view.PixelCopy
import android.view.WindowManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.NotificationCompat
import androidx.core.graphics.createBitmap
import androidx.work.CoroutineWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.flak.ai.MainActivity
import dev.flak.ai.R
import dev.flak.ai.data.uid
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlinx.coroutines.*
import org.json.JSONObject

/**
 * Screen capture. Device capture always goes through Android's MediaProjection consent and a
 * visible foreground service; everything (projection, virtual display, reader) is released after
 * one frame. Secure windows stay black — the platform decides, the app does not work around it.
 */
@Singleton
class ScreenCapture @Inject constructor(@ApplicationContext private val context: Context, private val bridge: ActivityBridge) {
    suspend fun captureDevice(delaySeconds: Int): ActionResult {
        val manager = context.getSystemService(MediaProjectionManager::class.java) ?: return ActionResult(ActionStatus.UNAVAILABLE, "Screen capture is not available")
        val consent = bridge.launch(ActivityResultContracts.StartActivityForResult(), manager.createScreenCaptureIntent()) ?: return ActionResult.notConfirmed(ConfirmationDecision.UI_UNAVAILABLE)
        if (consent.resultCode != Activity.RESULT_OK || consent.data == null) return ActionResult(ActionStatus.CANCELLED, "The user declined screen capture")
        val result = CompletableDeferred<Result<File>>()
        pending = result
        val start = Intent(context, ScreenCaptureService::class.java).putExtra("code", consent.resultCode).putExtra("data", consent.data).putExtra("delay", delaySeconds)
        try {
            context.startForegroundService(start)
            val file = withTimeoutOrNull((delaySeconds + 30) * 1000L) { result.await() }
            if (file == null) {
                context.stopService(Intent(context, ScreenCaptureService::class.java))
                return ActionResult(ActionStatus.FAILED, "Screen capture timed out")
            }
            return file.fold(
                onSuccess = { ActionResult(ActionStatus.SUCCESS, "Screenshot captured and attached to the chat", JSONObject().put("file", it.name), listOf("image/png|${it.absolutePath}")) },
                onFailure = { ActionResult(ActionStatus.FAILED, "Screen capture failed: ${it.message}") },
            )
        } finally {
            if (pending === result) pending = null
            if (!result.isCompleted) {
                result.cancel()
                context.stopService(Intent(context, ScreenCaptureService::class.java))
            }
        }
    }

    /** This app's own window via PixelCopy — no system-wide capture needed. */
    suspend fun captureApp(): ActionResult {
        val window = bridge.window() ?: return ActionResult(ActionStatus.UNAVAILABLE, "App window is not visible")
        val view = window.decorView
        if (view.width == 0 || view.height == 0) return ActionResult(ActionStatus.FAILED, "Window has no size yet")
        val bitmap = createBitmap(view.width, view.height)
        val thread = HandlerThread("pixel-copy").apply { start() }
        try {
            val code = suspendCancellableCoroutine { cont -> PixelCopy.request(window, bitmap, { cont.resume(it) }, Handler(thread.looper)) }
            if (code != PixelCopy.SUCCESS) return ActionResult(ActionStatus.FAILED, "PixelCopy failed ($code)")
            val file = withContext(Dispatchers.IO) { save(context, bitmap) }
            return ActionResult(ActionStatus.SUCCESS, "Screenshot of the app attached", JSONObject().put("file", file.name), listOf("image/png|${file.absolutePath}"))
        } finally {
            bitmap.recycle()
            thread.quitSafely()
        }
    }

    companion object {
        @Volatile internal var pending: CompletableDeferred<Result<File>>? = null

        fun save(context: Context, bitmap: Bitmap): File {
            val file = File(context.filesDir, "media/${uid()}.png").apply { parentFile!!.mkdirs() }
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            return file
        }
    }
}

class ScreenCaptureService : Service() {
    companion object {
        /** The notification's title and text in the app's language, never a literal (the audit of 2026-11-03). */
        fun notificationText(context: Context): Pair<String, String> =
            dev.flak.ai.data.AppLanguageSettings.text(context, dev.flak.ai.R.string.notification_capture_title) to
                dev.flak.ai.data.AppLanguageSettings.text(context, dev.flak.ai.R.string.notification_capture_text)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Notifications.channel(this)
        val notification =
            NotificationCompat.Builder(this, Notifications.CHANNEL)
                .setVisibility(NotificationCompat.VISIBILITY_SECRET)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(notificationText(this).first)
                .setContentText(notificationText(this).second)
                .setOngoing(true)
                .build()
        try {
            startForeground(Notifications.CAPTURE_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } catch (e: Exception) {
            ScreenCapture.pending?.complete(Result.failure(e))
            stopSelf()
            return START_NOT_STICKY
        }
        val code = intent?.getIntExtra("code", 0) ?: 0
        @Suppress("DEPRECATION") val data: Intent? = if (Build.VERSION.SDK_INT >= 33) intent?.getParcelableExtra("data", Intent::class.java) else intent?.getParcelableExtra("data")
        val delay = intent?.getIntExtra("delay", 0) ?: 0
        scope.launch {
            val result = runCatching { capture(code, data ?: error("Missing consent"), delay) }
            ScreenCapture.pending?.complete(result)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private suspend fun capture(code: Int, data: Intent, delay: Int): File {
        val projection: MediaProjection = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data) ?: error("Projection denied")
        val thread = HandlerThread("capture").apply { start() }
        val handler = Handler(thread.looper)
        var display: VirtualDisplay? = null
        var reader: ImageReader? = null
        try {
            projection.registerCallback(object : MediaProjection.Callback() {}, handler)
            if (delay > 0) delay(delay * 1000L)
            val (width, height) =
                if (android.os.Build.VERSION.SDK_INT >= 30) getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds.let { it.width() to it.height() }
                else android.util.DisplayMetrics().also { @Suppress("DEPRECATION") getSystemService(WindowManager::class.java).defaultDisplay.getRealMetrics(it) }.let { it.widthPixels to it.heightPixels }
            val density = resources.displayMetrics.densityDpi
            reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            val frame = CompletableDeferred<Bitmap>()
            reader.setOnImageAvailableListener({ r ->
                r.acquireLatestImage()?.use { image ->
                    if (frame.isCompleted) return@use
                    val plane = image.planes[0]
                    val padded = createBitmap(plane.rowStride / plane.pixelStride, height)
                    padded.copyPixelsFromBuffer(plane.buffer)
                    val cropped = Bitmap.createBitmap(padded, 0, 0, width, height)
                    if (cropped !== padded) padded.recycle()
                    frame.complete(cropped)
                }
            }, handler)
            display = projection.createVirtualDisplay("flak-capture", width, height, density, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.surface, null, handler)
            val bitmap = withTimeout(10_000) { frame.await() }
            return try { withContext(Dispatchers.IO) { ScreenCapture.save(this@ScreenCaptureService, bitmap) } } finally { bitmap.recycle() }
        } finally {
            display?.release()
            reader?.close()
            projection.stop()
            thread.quitSafely()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        ScreenCapture.pending?.let { if (!it.isCompleted) it.complete(Result.failure(IllegalStateException("Capture service stopped"))) }
        super.onDestroy()
    }
}

object Notifications {
    const val CHANNEL = "actions"
    const val CAPTURE_ID = 7001

    fun channel(context: Context) {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "Дії й нагадування", NotificationManager.IMPORTANCE_DEFAULT))
    }
}

/** Local reminders: an immediate notification or a WorkManager-delayed one. */
object Reminders {
    fun show(context: Context, title: String, text: String) {
        Notifications.channel(context)
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, Notifications.CHANNEL).setVisibility(NotificationCompat.VISIBILITY_SECRET).setSmallIcon(R.drawable.ic_notification).setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text)).setContentIntent(open).setAutoCancel(true).build()
        context.getSystemService(NotificationManager::class.java).notify((System.currentTimeMillis() % Int.MAX_VALUE).toInt(), n)
    }

    fun schedule(context: Context, title: String, text: String, delay: Long, unit: TimeUnit) {
        WorkManager.getInstance(context).enqueue(OneTimeWorkRequestBuilder<ReminderWorker>().setInitialDelay(delay, unit).setInputData(workDataOf("title" to title, "text" to text)).addTag("reminder").build())
    }
}

class ReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        Reminders.show(applicationContext, inputData.getString("title").orEmpty(), inputData.getString("text").orEmpty())
        return Result.success()
    }
}
