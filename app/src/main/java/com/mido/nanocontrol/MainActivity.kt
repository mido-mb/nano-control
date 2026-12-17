package com.mido.nanocontrol

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.SecureRandom

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // إشعار الجلسة لازم يبان، فما نخلّيوش الصلاحية للصدفة
        if (android.os.Build.VERSION.SDK_INT >= 33)
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(
                primary = Color(0xFF1478FF), background = Color(0xFFEAF4FF),
                surface = Color.White
            )) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) { Screen() }
            }
        }
    }
}

/** كود ربط طويل يتولّد في الهاتف. هو مفتاح الوصول، ما يتبعث لحتى واحد آخر. */
fun pairingCode(ctx: Context): String {
    val p = ctx.getSharedPreferences("nano", Context.MODE_PRIVATE)
    p.getString("code", null)?.let { return it }
    val abc = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
    val r = SecureRandom()
    val code = (0 until 12).map { abc[r.nextInt(abc.length)] }.joinToString("")
        .chunked(4).joinToString("-")
    p.edit().putString("code", code).apply()
    return code
}

/** طلب Firebase يعيش ثلاث دقائق برك. الطلب القديم ما يبقاش يستنى
 *  في الشاشة وما يتقبلش بالغلط بعد ساعات. */
fun requestExpired(doc: Map<String, String>): Boolean {
    val at = doc["requestedAt"]?.toLongOrNull() ?: return true
    val age = System.currentTimeMillis() - at
    return age > 3 * 60 * 1000L || age < -5 * 60 * 1000L
}

@Composable
fun Screen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val code = remember { pairingCode(ctx) }
    var doc by remember { mutableStateOf<Map<String, String>?>(null) }
    var tick by remember { mutableStateOf(0) }
    var note by remember { mutableStateOf("") }
    var pendingMode by remember { mutableStateOf("nano") }
    var pendingTask by remember { mutableStateOf("") }
    var taskText by remember { mutableStateOf("") }
    var keyText by remember { mutableStateOf("") }
    var hasKey by remember { mutableStateOf(GeminiKey.load(ctx) != null) }

    val a11yOn = ControlAccessibilityService.instance != null
    val overlayOn = Settings.canDrawOverlays(ctx)
    // الإعدادات تتفتح وحدها غير في أول مرة كي تنقص صلاحية
    var settingsOpen by remember { mutableStateOf(!a11yOn || !overlayOn) }

    val projectionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK && res.data != null) {
            ctx.startForegroundService(Intent(ctx, SessionService::class.java).apply {
                putExtra("code", code)
                putExtra("resultCode", res.resultCode)
                putExtra("data", res.data)
                putExtra("mode", pendingMode)
                putExtra("task", pendingTask)
            })
        } else note = "ما وافقتش على تصوير الشاشة، فالجلسة ما بداتش."
    }

    LaunchedEffect(Unit) {
        while (true) {
            if (FirebaseConfig.isConfigured && !SessionState.active)
                doc = withContext(Dispatchers.IO) {
                    val d = Relay.get(code)
                    if (d != null && d["state"] == "requested" && requestExpired(d)) {
                        Relay.patch(code, mapOf("state" to "idle", "cmdStatus" to "request-expired"))
                        Relay.get(code)
                    } else d
                }
            tick++
            delay(if (SessionState.active) 500 else 1500)
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Image(
                painterResource(R.drawable.nano_face), contentDescription = "وجه نانو",
                modifier = Modifier.size(72.dp).clip(CircleShape)
            )
            Spacer(Modifier.width(14.dp))
            Column {
                Text("يدّ نانو", fontSize = 30.sp, fontWeight = FontWeight.Bold)
                Text("🌹ℕ𝔸ℕ𝕆🌹 × Mido", fontSize = 15.sp, color = Color(0xFF1478FF))
            }
        }
        Text(
            "سلام Mido 🌹 أنا نانو، مساعدك، وهذا التطبيق يدي وحدها في هاتفك. " +
                "ما نتحركش حتى تطلب مني وتقبل هنا، والمؤشر الأزرق يبان طول الوقت، " +
                "وزر الإيقاف يقطع كلش في لحظة، والجلسة تخلص وحدها بعد عشر دقائق.",
            fontSize = 15.sp
        )

        if (!FirebaseConfig.isConfigured) Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text("الإعداد ما كملش", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Text("لازم تعمّر PROJECT_ID و API_KEY في ملف FirebaseConfig.kt قبل ما يخدم الاتصال.")
            }
        }

        if (SessionState.active) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("الجلسة خدامة", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    val left = ((SessionState.expiresAt - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
                    Text("تخلص وحدها بعد ${left / 60}:${"%02d".format(left % 60)}")
                    if (SessionState.lastStatus.isNotEmpty()) Text("آخر أمر: ${SessionState.lastStatus}")
                    Spacer(Modifier.height(16.dp))
                    Button(
                        onClick = { SessionService.stop(ctx) },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC81E28)),
                        modifier = Modifier.fillMaxWidth().height(64.dp)
                    ) { Text("إيقاف التحكم ذرك", fontSize = 20.sp) }
                }
            }
        } else if (doc?.let { it["state"] == "requested" && !requestExpired(it) } == true) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("🌹 نانو يطلب إذنك، Mido", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    (doc?.get("requestNote") ?: "").takeIf { it.isNotBlank() }
                        ?.let { Text("علاش: $it") }
                    Text("أنا نانو اللي نطلب، ماشي حتى واحد آخر. إذا قبلت، Android راح يطلب منك موافقة تصوير الشاشة ثاني، وتشوف مؤشري الأزرق قبل كل ضغطة.")
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(
                            onClick = {
                                when {
                                    !a11yOn -> note = "فعّل خدمة إمكانية الوصول أولاً."
                                    !overlayOn -> note = "اسمح بالظهور فوق التطبيقات أولاً."
                                    else -> {
                                        pendingMode = "nano"; pendingTask = ""
                                        val mpm = ctx.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                                        projectionLauncher.launch(mpm.createScreenCaptureIntent())
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f).height(56.dp)
                        ) { Text("نقبل", fontSize = 18.sp) }
                        OutlinedButton(
                            onClick = {
                                scope.launch(Dispatchers.IO) {
                                    Relay.patch(code, mapOf("state" to "idle", "cmdStatus" to "rejected"))
                                    doc = Relay.get(code)
                                }
                            },
                            modifier = Modifier.weight(1f).height(56.dp)
                        ) { Text("نرفض", fontSize = 18.sp) }
                    }
                }
            }
        } else {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("ما كاش جلسة", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text("قولّي في المحادثة «ابعث طلب» وراح نبان لك هنا يا Mido.")
                }
            }
        }

        if (note.isNotEmpty()) Text(note, color = Color(0xFFC81E28))

        // أوامر Gemini: الحلقة كاملة في الهاتف، أسرع من المرور بالمحادثة
        if (GeminiState.question.isNotEmpty()) Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("⚠️ خاصّني موافقتك، Mido", fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Text("Gemini حاب يدير: ${GeminiState.question}")
                Text("ما تنفّذ والو حتى تقول انت. بلا جواب في دقيقتين، الجواب يولي لا.")
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = { GeminiState.answer = true }, Modifier.weight(1f).height(52.dp)) {
                        Text("وافق", fontSize = 17.sp)
                    }
                    OutlinedButton(onClick = { GeminiState.answer = false }, Modifier.weight(1f).height(52.dp)) {
                        Text("لا، حبّس", fontSize = 17.sp)
                    }
                }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("أوامر Gemini ⚡", fontWeight = FontWeight.Bold, fontSize = 19.sp)
                if (!hasKey) {
                    Text("خاصّك مفتاح Gemini مرة وحدة باش يخدم هذا الوضع. تلقاه في الإعدادات لتحت، ويبقى مشفّر في هاتفك برك.")
                    Button(onClick = { settingsOpen = true }, modifier = Modifier.fillMaxWidth().height(50.dp)) {
                        Text("افتح الإعدادات والصق المفتاح")
                    }
                } else {
                    Text("اكتب واش تحب يندار، مثلاً: افتح إنستغرام وروح للرسائل. Gemini يشوف الشاشة ويدير حتى ${GeminiState.maxSteps} خطوة، ويوقف يسقسيك قبل أي إرسال ولا شراء ولا حذف.")
                    OutlinedTextField(
                        value = taskText, onValueChange = { taskText = it },
                        label = { Text("المهمة") }, minLines = 2,
                        enabled = !SessionState.active,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (!SessionState.active) {
                        // اختصارات محلية تخدم في الحين بلا Gemini وبلا تصوير:
                        // اللي اخترناهم هما اللي يقدر التطبيق يديرهم صح
                        Text("اختصارات سريعة ⚡", fontWeight = FontWeight.Bold)
                        fun a11yOrNote(): ControlAccessibilityService? =
                            ControlAccessibilityService.instance
                                ?: run { note = "فعّل خدمة إمكانية الوصول أولاً من الإعدادات."; null }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { a11yOrNote()?.global("back") }, Modifier.weight(1f)) { Text("ارجع للوراء") }
                            OutlinedButton(onClick = { a11yOrNote()?.global("home") }, Modifier.weight(1f)) { Text("الرئيسية") }
                            OutlinedButton(onClick = { a11yOrNote()?.global("recents") }, Modifier.weight(1f)) { Text("المفتوحة") }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    runCatching { ctx.startActivity(Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE)) }
                                        .onFailure { note = "ما لقيتش تطبيق كاميرا يفتح." }
                                }, Modifier.weight(1f)
                            ) { Text("افتح الكاميرا") }
                            OutlinedButton(
                                onClick = { ctx.startActivity(Intent(Settings.ACTION_SETTINGS)) },
                                Modifier.weight(1f)
                            ) { Text("إعدادات الهاتف") }
                        }
                    }
                    if (SessionState.active && GeminiState.running) {
                        Text("الخطوة ${GeminiState.step} من ${GeminiState.maxSteps} · بقاو ${GeminiState.maxSteps - GeminiState.step}")
                        if (GeminiState.status.isNotEmpty()) Text(GeminiState.status)
                        Button(
                            onClick = { SessionService.stop(ctx) },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC81E28)),
                            modifier = Modifier.fillMaxWidth().height(56.dp)
                        ) { Text("إيقاف", fontSize = 18.sp) }
                    } else {
                        if (GeminiState.status.isNotEmpty() && !SessionState.active) Text(GeminiState.status)
                        Button(
                            onClick = {
                                when {
                                    SessionState.active -> note = "كاينة جلسة خدامة، وقّفها أولاً."
                                    !a11yOn -> note = "فعّل خدمة إمكانية الوصول أولاً."
                                    !overlayOn -> note = "اسمح بالظهور فوق التطبيقات أولاً."
                                    taskText.isBlank() -> note = "اكتب المهمة أولاً."
                                    else -> {
                                        note = ""
                                        pendingMode = "gemini"; pendingTask = taskText.trim()
                                        val mpm = ctx.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                                        projectionLauncher.launch(mpm.createScreenCaptureIntent())
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth().height(56.dp)
                        ) { Text("نفّذ", fontSize = 18.sp) }
                    }
                }
            }
        }


        // المفتاح وكود Firebase والصلاحيات هنا، ما يغطّيوش الشاشة الرئيسية
        OutlinedButton(onClick = { settingsOpen = !settingsOpen }, modifier = Modifier.fillMaxWidth().height(52.dp)) {
            Text(if (settingsOpen) "⚙️ سكّر الإعدادات" else "⚙️ الإعدادات (المفتاح، كود الربط، الصلاحيات)")
        }
        if (settingsOpen) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("مفتاح Gemini", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                if (!hasKey) {
                    Text("الصق مفتاح Gemini API مرة وحدة. يبقى مشفّر في هاتفك برك، ما يتبعث لحتى واحد وما يدخلش في المستودع. تجيبو من aistudio.google.com/apikey بحسابك.")
                    OutlinedTextField(
                        value = keyText, onValueChange = { keyText = it },
                        label = { Text("المفتاح") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            if (keyText.isBlank()) note = "الصق المفتاح أولاً."
                            else { GeminiKey.save(ctx, keyText); keyText = ""; hasKey = true; note = "" }
                        },
                        modifier = Modifier.fillMaxWidth().height(50.dp)
                    ) { Text("احفظ المفتاح في الهاتف") }
                } else {
                    Text("المفتاح محفوظ ومشفّر في هاتفك ✓")
                    OutlinedButton(
                        onClick = { GeminiKey.clear(ctx); hasKey = false },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("امسح المفتاح من الهاتف") }
                }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("كود الربط", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Text(code, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text("مدّو لنانو برك. اللي يعرف هذا الكود يقدر يبعث طلبات، بصح التحكم ما يبداش حتى تقبل انت.")
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("الصلاحيات", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                PermissionRow("إمكانية الوصول (الضغط والسحب)", a11yOn) {
                    ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
                PermissionRow("الظهور فوق التطبيقات (المؤشر الأزرق)", overlayOn) {
                    ctx.startActivity(Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${ctx.packageName}")
                    ))
                }
                Text("تصوير الشاشة: Android يطلبها في كل جلسة، ما تتبقاش مفتوحة.")
            }
        }
        }
        // قراءة tick هنا تخلي الشاشة تتعاود كل ثلاث ثواني،
        // باش حالة الصلاحيات والوقت المتبقي يبانو محدّثين
        tick
    }
}

@Composable
fun PermissionRow(label: String, on: Boolean, open: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(if (on) "✓" else "○", fontSize = 20.sp,
            color = if (on) Color(0xFF12805C) else Color.Gray)
        Spacer(Modifier.width(10.dp))
        Text(label, Modifier.weight(1f))
        if (!on) Button(onClick = open) { Text("فعّل") }
    }
}
