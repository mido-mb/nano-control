package com.mido.nanocontrol

import android.app.Notification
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
import android.os.IBinder
import android.os.Looper
import android.util.Base64
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

object SessionState {
    @Volatile var active = false
    @Volatile var expiresAt = 0L
    @Volatile var lastStatus = ""
}

/**
 * الجلسة نفسها. تبدا غير بعد قبول المستخدم وموافقتو على تصوير الشاشة،
 * وتخلص بزر الإيقاف ولا وحدها بعد عشر دقائق.
 *
 * الحلقة معلنة وبطيئة: كل ثانيتين تقرا الوثيقة، وإذا لقات أمر جديد
 * تحرّك المؤشر، تنفّذ، تستنى الشاشة تستقر، وتبعث لقطة وحدة.
 * ما كاش لقطات خارج الجلسة، وآخر لقطة تتمسح من Firestore كي تخلص.
 */
class SessionService : Service() {

    private val scope = CoroutineScope(Dispatchers.IO)
    private var job: Job? = null
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private lateinit var overlay: CursorOverlay
    private var code = ""
    private var mode = "nano"
    private var task = ""
    private var screenW = 1080
    private var screenH = 2400
    private var lastCmdId = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { scope.launch { endSession("stopped-by-user") }; return START_NOT_STICKY }
        code = intent?.getStringExtra("code") ?: return START_NOT_STICKY
        mode = intent.getStringExtra("mode") ?: "nano"
        task = intent.getStringExtra("task") ?: ""
        val resultCode = intent.getIntExtra("resultCode", 0)
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableExtra("data", Intent::class.java)
        else @Suppress("DEPRECATION") intent.getParcelableExtra("data")
        if (data == null) { stopSelf(); return START_NOT_STICKY }

        startForegroundWithNotification()
        overlay = CursorOverlay(this)
        overlay.show()

        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val m = DisplayMetrics()
        @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(m)
        screenW = m.widthPixels; screenH = m.heightPixels

        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = mpm.getMediaProjection(resultCode, data)
        projection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { scope.launch { endSession("projection-stopped") } }
        }, Handler(Looper.getMainLooper()))
        val imageReader = ImageReader.newInstance(screenW, screenH, PixelFormat.RGBA_8888, 2)
        reader = imageReader
        virtualDisplay = projection?.createVirtualDisplay(
            "nano-control", screenW, screenH, m.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, imageReader.surface, null, null
        )

        SessionState.active = true
        SessionState.expiresAt = System.currentTimeMillis() + SESSION_MS
        job = scope.launch { if (mode == "gemini") loopGemini() else loop() }
        return START_NOT_STICKY
    }

    private suspend fun loop() {
        Relay.patch(code, mapOf(
            "state" to "active",
            "expiresAt" to SessionState.expiresAt,
            "deviceW" to screenW, "deviceH" to screenH,
            "cmdStatus" to "session-started"
        ))
        // ما ننفّذوش أمر قديم بقى من جلسة فاتت
        lastCmdId = Relay.get(code)?.get("cmdId") ?: ""
        delay(300)
        sendShot("start")
        while (SessionState.active) {
            if (System.currentTimeMillis() > SessionState.expiresAt) { endSession("timeout"); break }
            val doc = Relay.get(code)
            if (doc != null) {
                if (doc["state"] == "ended") { cleanup(); break }
                val cmdId = doc["cmdId"] ?: ""
                if (cmdId.isNotEmpty() && cmdId != lastCmdId && doc["state"] == "active") {
                    lastCmdId = cmdId
                    runCommand(doc, cmdId)
                }
            }
            delay(450) // قراءة متقاربة: جلسة عشر دقائق ~800 قراءة، والحد المجاني 50 ألف في النهار
        }
    }


    /** وضع Gemini: الحلقة كاملة في الهاتف، بلا وسيط وبلا انتظار المحادثة.
     *  لقطة، قرار، تنفيذ، ويعاود حتى تكمل المهمة ولا يخلص حد الخطوات
     *  ولا الوقت. الأفعال الخطيرة توقف وتسقسي المستخدم في التطبيق. */
    private suspend fun loopGemini() {
        val key = GeminiKey.load(this)
        if (key == null) {
            GeminiState.status = "ما كاش مفتاح Gemini محفوظ."
            endSession("no-gemini-key"); return
        }
        GeminiState.running = true
        GeminiState.step = 0
        GeminiState.maxSteps = 15
        GeminiState.status = "بديت المهمة…"
        val deadline = System.currentTimeMillis() + 5 * 60 * 1000L
        val history = StringBuilder()
        delay(400)
        try {
            while (SessionState.active && GeminiState.step < GeminiState.maxSteps) {
                if (System.currentTimeMillis() > deadline) {
                    GeminiState.status = "خلص وقت المهمة (خمس دقائق) قبل ما تكمل."
                    break
                }
                val jpeg = captureJpeg()
                if (jpeg == null) { GeminiState.status = "ما قدرتش نصور الشاشة."; break }
                val reply = Gemini.ask(key, task, history.toString(), jpeg)
                if (!SessionState.active) break
                if (reply.say.isNotBlank()) GeminiState.status = reply.say
                if (reply.state == "done") {
                    GeminiState.status = "كملت 🌹 " + reply.say
                    break
                }
                if (reply.state == "need_user" || reply.actions.isEmpty()) {
                    GeminiState.status = "حبسّت وخاصّني انت: " + reply.say.ifBlank { "ما عرفتش نكمل." }
                    break
                }
                val invalid = reply.actions.firstNotNullOfOrNull { Gemini.validate(it) }
                if (invalid != null) {
                    history.appendLine("- التطبيق رفض فعل: $invalid")
                    continue
                }
                val risky = reply.actions.filter { Gemini.isRisky(it, reply.say) }
                if (risky.isNotEmpty()) {
                    val what = risky.joinToString("؛ ") { it.reason.ifBlank { it.type } }
                    if (!askUser(what)) {
                        GeminiState.status = "وقّفت كيما قلت، ما نفّذتش: $what"
                        break
                    }
                    history.appendLine("- المستخدم وافق على: $what")
                }
                val a11y = ControlAccessibilityService.instance
                if (a11y == null) { GeminiState.status = "خدمة إمكانية الوصول طافية."; break }
                for (a in reply.actions) {
                    if (!SessionState.active || GeminiState.step >= GeminiState.maxSteps) break
                    GeminiState.step++
                    val r = runGAction(a11y, a)
                    history.appendLine("- ${a.type} ${a.x},${a.y} ${a.reason} -> $r")
                    if (r == "refused-password-field")
                        history.appendLine("- التطبيق يرفض الكتابة في خانات كلمة السر، ما تعاودش")
                    delay(250)
                }
                delay(500) // الشاشة تستقر قبل اللقطة الجاية
            }
            if (SessionState.active && GeminiState.step >= GeminiState.maxSteps)
                GeminiState.status = "وصلت لحد ${GeminiState.maxSteps} خطوة وحبسّت. إذا مازال خاصك، عاود اطلب."
        } catch (e: GeminiError) {
            GeminiState.status = e.message ?: "مشكل مع Gemini."
        }
        GeminiState.running = false
        endSession("gemini-done")
    }

    private suspend fun runGAction(a11y: ControlAccessibilityService, a: GAction): String {
        fun px(v: Int, total: Int) = v / 1000f * total
        return when (a.type) {
            "tap" -> {
                val x = px(a.x, screenW); val y = px(a.y, screenH)
                moveCursor(x, y)
                if (tap(a11y, x, y)) "ok" else "tap-cancelled"
            }
            "swipe" -> {
                val x1 = px(a.x, screenW); val y1 = px(a.y, screenH)
                moveCursor(x1, y1)
                val ok = suspendCancellableCoroutine { c ->
                    a11y.swipe(x1, y1, px(a.x2, screenW), px(a.y2, screenH)) { c.resume(it) }
                }
                if (ok) "ok" else "swipe-cancelled"
            }
            "text" -> a11y.typeText(a.text)
            "wait" -> { delay(a.ms); "ok" }
            "back", "home", "recents" -> if (a11y.global(a.type)) "ok" else "global-failed"
            else -> "unknown"
        }
    }

    /** يجيب التطبيق للواجهة ويسقسي. بلا جواب في دقيقتين، الجواب هو لا. */
    private suspend fun askUser(what: String): Boolean {
        GeminiState.answer = null
        GeminiState.question = what
        GeminiState.status = "يستنى موافقتك…"
        runCatching {
            startActivity(Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        val until = System.currentTimeMillis() + 2 * 60 * 1000L
        while (SessionState.active && System.currentTimeMillis() < until) {
            GeminiState.answer?.let { GeminiState.question = ""; return it }
            delay(400)
        }
        GeminiState.question = ""
        return false
    }

    private fun captureJpeg(): ByteArray? {
        val bmp = capture() ?: return null
        val scale = 640f / bmp.width
        val small = Bitmap.createScaledBitmap(bmp, 640, (bmp.height * scale).toInt(), true)
        val bytes = ByteArrayOutputStream()
            .also { small.compress(Bitmap.CompressFormat.JPEG, 70, it) }.toByteArray()
        bmp.recycle(); small.recycle()
        return bytes
    }

    private suspend fun runCommand(doc: Map<String, String>, cmdId: String) {
        val type = doc["cmdType"] ?: ""
        fun px(key: String, total: Int) = ((doc[key]?.toFloatOrNull() ?: 0f) / 1000f * total)
        val a11y = ControlAccessibilityService.instance
        var status = "ok"
        when {
            type == "shot" -> {}
            type == "end" -> { endSession("ended-by-assistant"); return }
            a11y == null -> status = "accessibility-off"
            type == "tap" -> {
                val x = px("cmdX", screenW); val y = px("cmdY", screenH)
                moveCursor(x, y)
                if (!tap(a11y, x, y)) status = "tap-cancelled"
            }
            type == "swipe" -> {
                val x1 = px("cmdX", screenW); val y1 = px("cmdY", screenH)
                moveCursor(x1, y1)
                val ok = suspendCancellableCoroutine { c ->
                    a11y.swipe(x1, y1, px("cmdX2", screenW), px("cmdY2", screenH)) { c.resume(it) }
                }
                if (!ok) status = "swipe-cancelled"
            }
            type == "text" -> status = a11y.typeText(doc["cmdText"] ?: "")
            type in listOf("back", "home", "recents") ->
                if (!a11y.global(type)) status = "global-failed"
            type == "seq" -> status = runSeq(a11y, doc["cmdText"] ?: "")
            else -> status = "unknown-command"
        }
        SessionState.lastStatus = "$type: $status"
        delay(450) // الشاشة تستقر قبل اللقطة
        sendShot(cmdId, status)
    }


    /** بزاف خطوات في جولة وحدة: "tap 500 640; wait 800; tap 500 300".
     *  أكبر ربح في السرعة هو نقص الجولات، ماشي تقصير كل انتظار.
     *  الكتابة تبقى خارج seq باش خانة كلمة السر ما تتدورش عليها بالغلط. */
    private suspend fun runSeq(a11y: ControlAccessibilityService, spec: String): String {
        val steps = spec.split(";").map { it.trim() }.filter { it.isNotEmpty() }
        if (steps.size > 8) return "too-many-steps"
        for (raw in steps) {
            if (!SessionState.active) return "seq-stopped"
            val p = raw.split(Regex("\\s+"))
            fun n(i: Int, total: Int) = ((p.getOrNull(i)?.toFloatOrNull() ?: 0f) / 1000f * total)
            when (p[0]) {
                "tap" -> {
                    val x = n(1, screenW); val y = n(2, screenH)
                    moveCursor(x, y)
                    if (!tap(a11y, x, y)) return "tap-cancelled"
                }
                "swipe" -> {
                    val x1 = n(1, screenW); val y1 = n(2, screenH)
                    moveCursor(x1, y1)
                    val ok = suspendCancellableCoroutine { c ->
                        a11y.swipe(x1, y1, n(3, screenW), n(4, screenH)) { c.resume(it) }
                    }
                    if (!ok) return "swipe-cancelled"
                }
                "wait" -> delay((p.getOrNull(1)?.toLongOrNull() ?: 500L).coerceIn(0, 5000))
                "back", "home", "recents" -> if (!a11y.global(p[0])) return "global-failed"
                else -> return "unknown-step"
            }
            delay(200)
        }
        return "ok"
    }

    private suspend fun moveCursor(x: Float, y: Float) =
        suspendCancellableCoroutine { c -> overlay.moveTo(x, y) { c.resume(Unit) } }

    private suspend fun tap(a: ControlAccessibilityService, x: Float, y: Float): Boolean =
        suspendCancellableCoroutine { c -> a.tap(x, y) { c.resume(it) } }

    /** لقطة وحدة، مصغّرة لعرض 640 باش تبقى تحت حد وثيقة Firestore. */
    private fun sendShot(cmdId: String, status: String = "ok") {
        val bmp = capture() ?: run {
            Relay.patch(code, mapOf("doneCmdId" to cmdId, "cmdStatus" to "capture-failed")); return
        }
        val scale = 640f / bmp.width
        val small = Bitmap.createScaledBitmap(bmp, 640, (bmp.height * scale).toInt(), true)
        val bytes = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 60, it) }.toByteArray()
        Relay.patch(code, mapOf(
            "shot" to Base64.encodeToString(bytes, Base64.NO_WRAP),
            "shotId" to cmdId, "shotW" to small.width, "shotH" to small.height,
            "shotAt" to System.currentTimeMillis(),
            "doneCmdId" to cmdId, "cmdStatus" to status
        ))
        bmp.recycle(); small.recycle()
    }

    private fun capture(): Bitmap? {
        repeat(6) {
            val img = reader?.acquireLatestImage()
            if (img != null) {
                val plane = img.planes[0]
                val rowPadding = plane.rowStride - plane.pixelStride * screenW
                val bmp = Bitmap.createBitmap(
                    screenW + rowPadding / plane.pixelStride, screenH, Bitmap.Config.ARGB_8888
                )
                bmp.copyPixelsFromBuffer(plane.buffer)
                img.close()
                return Bitmap.createBitmap(bmp, 0, 0, screenW, screenH)
            }
            Thread.sleep(150)
        }
        return null
    }

    private fun endSession(reason: String) {
        if (!SessionState.active) { cleanup(); return }
        SessionState.active = false
        GeminiState.running = false
        GeminiState.question = ""
        // نمسحو اللقطة من الوسيط، ما تبقى حتى صورة بعد الجلسة
        if (mode == "nano")
            Relay.patch(code, mapOf("state" to "ended", "cmdStatus" to reason, "shot" to ""))
        cleanup()
    }

    private fun cleanup() {
        SessionState.active = false
        job?.cancel()
        if (::overlay.isInitialized) overlay.hide()
        virtualDisplay?.release()
        reader?.close()
        projection?.stop()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() { SessionState.active = false; super.onDestroy() }

    private fun startForegroundWithNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel("session", "جلسة التحكم", NotificationManager.IMPORTANCE_HIGH)
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, SessionService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val n: Notification = NotificationCompat.Builder(this, "session")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("نانو يتحكم في هاتفك ذرك")
            .setContentText("الجلسة مرئية وتخلص وحدها بعد عشر دقائق")
            .setOngoing(true)
            .addAction(0, "إيقاف", stop)
            .build()
        // minSdk هو 29، فالنوع هذا ديما متوفر
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
    }

    companion object {
        const val ACTION_STOP = "stop"
        const val SESSION_MS = 10 * 60 * 1000L
        fun stop(ctx: Context) =
            ctx.startService(Intent(ctx, SessionService::class.java).setAction(ACTION_STOP))
    }
}
