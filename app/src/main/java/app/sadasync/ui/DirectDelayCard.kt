package app.sadasync.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.sadasync.App
import app.sadasync.control.ReceiverDelayReport

/** اختبار قراءة نص شريط معلومات القناة من شاشة الريسيفر. */
@Composable
fun ScreenReadCard() {
    val text by app.sadasync.overlay.PanelAccessibilityService.screenText.collectAsState()
    SadaCard(Modifier.fillMaxWidth()) {
        Text("قراءة نص شريط القناة (تجريبي)", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text(
            "اضغط الزر، ثم ارجع فورًا إلى القناة واضغط زر Info (أو بدّل القناة) ليظهر شريط المعلومات. " +
                "يقرأ التطبيق ما يظهر على الشاشة لمدة 20 ثانية ثم يعرض النصوص هنا. إن لم يقرأ شيئًا، " +
                "أوقف خدمة الوصول وأعد تشغيلها مرة واحدة ثم أعد الاختبار.",
            color = Muted, fontSize = 17.sp,
        )
        Spacer(Modifier.height(10.dp))
        Text(text, fontSize = 16.sp, color = TextMain)
        Spacer(Modifier.height(12.dp))
        TvButton("ابدأ قراءة الشاشة (20 ثانية)") {
            val s = app.sadasync.overlay.PanelAccessibilityService.instance
            if (s != null) s.startScreenRead(20)
            else app.sadasync.overlay.PanelAccessibilityService.screenText.value = "خدمة الوصول غير شغّالة، فعّلها من الإعدادات"
        }
    }
}

/** اختبار قراءة اسم البرنامج الحالي (مثل اسم المباراة) من الريسيفر. */
@Composable
fun EpgProbeCard() {
    val c = App.instance.autoSync.control
    val text by c.epgText.collectAsState()
    SadaCard(Modifier.fillMaxWidth()) {
        Text("اسم المباراة الجارية (تجريبي)", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text(
            "افتح قناة عليها مباراة، ثم اضغط الزر وانتظر نحو 10 ثوانٍ وصوّر النتيجة. الاختبار قراءة فقط ولا يغيّر شيئًا.",
            color = Muted, fontSize = 17.sp,
        )
        Spacer(Modifier.height(10.dp))
        Text(text, fontSize = 17.sp, color = TextMain)
        Spacer(Modifier.height(12.dp))
        TvButton("اختبار قراءة اسم المباراة") { c.startEpgProbe() }
    }
}

/** اختبار تأخير الصورة المباشر (بدون القائمة) وقراءة إشعار الريسيفر. */
@Composable
fun DirectDelayCard() {
    val app = App.instance
    val d = app.autoSync.control.direct
    val text by d.text.collectAsState()
    val rep by ReceiverDelayReport.last.collectAsState()

    SadaCard(Modifier.fillMaxWidth()) {
        Text("تأخير الصورة المباشر (تجريبي)", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text(
            "شغّل قناة أولًا. 1) «اختبار قناة الأوامر» (لا يغيّر شيئًا). " +
                "2) «تجربة تأخير 10»: بعد الضغط عندك 15 ثانية لتخرج إلى القناة، ثم تتأخر القناة نحو 10 ثوانٍ إن نجح. " +
                "3) «إعادة التأخير إلى صفر» (بنفس الطريقة). إن لم ينجح أي شيء يبقى التطبيق يعمل بالقائمة كما قبل.",
            color = Muted, fontSize = 17.sp,
        )
        Spacer(Modifier.height(10.dp))
        Text(text, fontSize = 18.sp, color = TextMain)
        Spacer(Modifier.height(6.dp))
        Text(
            "آخر إشعار من الريسيفر: " + (rep?.raw ?: "لا يوجد بعد (غيّر التأخير من قائمة الريسيفر لتجربة القراءة)"),
            color = Muted, fontSize = 16.sp,
        )
        Spacer(Modifier.height(12.dp))
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TvButton("اختبار قناة الأوامر") { d.startProbeChannel() }
            TvButton("تجربة تأخير 10 (بعد 15 ثانية)") { d.startTry(10, calibrate = true, startAfterSec = 15) }
            TvButton("إعادة التأخير إلى صفر (بعد 15 ثانية)") { d.startTry(0, calibrate = false, startAfterSec = 15) }
        }
    }
}
