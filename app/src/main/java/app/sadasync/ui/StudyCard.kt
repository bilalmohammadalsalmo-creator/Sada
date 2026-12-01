package app.sadasync.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.sadasync.App
import app.sadasync.study.AppStudy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** بطاقة دراسة تطبيق آخر (ZHE / Ben10): اختيار التطبيق، نسخ ملفه، تسجيل عمله، وتنزيل النتيجة. */
@Composable
fun StudyCard() {
    val study = App.instance.study
    val state by study.state.collectAsState()
    var apps by remember { mutableStateOf<List<AppStudy.Target>>(emptyList()) }
    var selected by rememberSaveable { mutableStateOf("") }
    var showAll by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) { runCatching { study.apps() }.getOrDefault(emptyList()) }
        study.refresh()
    }

    SadaCard(Modifier.fillMaxWidth()) {
        Text("دراسة تطبيق ثاني (ZHE / Ben10)", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text(
            "1) اختر التطبيق من القائمة.\n" +
                "2) اضغط «انسخ ملف التطبيق».\n" +
                "3) اضغط «ابدأ التسجيل»، وفي التطبيق الآخر: شغّل المزامنة وانتظر حتى تتطابق، " +
                "ثم اقطع الصوتية 20 ثانية وأعدها، ثم اضغط زر الكتم مرتين بينهما 10 ثوانٍ، واتركه دقيقتين.\n" +
                "4) ارجع إلى هنا واضغط «أوقف التسجيل»، ثم «تنزيل على الموبايل».\n" +
                "ملفات الريسيفر وحدها: اضغط «انسخ ملفات الريسيفر» ثم «تنزيل على الموبايل».\n" +
                "قد يحوي التسجيل معلومات عن جهازك، فلا ترسله إلا لمن تثق به.",
            color = Muted, fontSize = 17.sp,
        )
        Spacer(Modifier.height(12.dp))
        val likely = apps.filter { it.likely }
        val shown = if (showAll || likely.isEmpty()) apps else apps.filter { it.likely || it.pkg == selected }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (a in shown) {
                TvButton(
                    (if (a.pkg == selected) "✔ " else "") + "${a.label}  (${a.pkg})",
                    primary = a.pkg == selected,
                ) { selected = a.pkg }
            }
            if (!showAll && likely.isNotEmpty()) {
                TvButton("عرض كل التطبيقات") { showAll = true }
            }
        }
        Spacer(Modifier.height(16.dp))
        val target = apps.firstOrNull { it.pkg == selected }
        val recording = state.recordingSec
        // الأزرار تبقى مفعّلة دائمًا كي لا يقفز التركيز؛ الضغط أثناء مهمة جارية يُتجاهل
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TvButton("انسخ ملف التطبيق", icon = SadaIcon.Library) {
                if (target != null) study.copyApk(target)
            }
            // لا يحتاج اختيار تطبيق ولا مباراة
            TvButton("انسخ ملفات الريسيفر (لتأخير الصورة)", icon = SadaIcon.Library) {
                study.copyReceiverCode()
            }
            TvButton(
                if (recording != null) "أوقف التسجيل (${recording / 60}:${"%02d".format(recording % 60)})"
                else "ابدأ التسجيل وافتح التطبيق",
                primary = true, icon = SadaIcon.Pulse,
            ) {
                if (recording != null) study.stopRecording()
                else if (target != null) study.startRecording(target)
            }
            TvButton(
                if (state.url != null) "إغلاق صفحة التنزيل" else "تنزيل على الموبايل",
                icon = SadaIcon.Support,
            ) { study.toggleShare() }
        }
        if (target == null && recording == null) {
            Spacer(Modifier.height(10.dp))
            Text("اختر تطبيقًا من القائمة أولًا", color = Gold, fontSize = 16.sp)
        }
        state.url?.let {
            Spacer(Modifier.height(12.dp))
            Text(it, color = AccentHi, fontWeight = FontWeight.Bold, fontSize = 28.sp)
        }
        if (state.message.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Text(state.message, color = TextMain, fontSize = 17.sp)
        }
    }
}
