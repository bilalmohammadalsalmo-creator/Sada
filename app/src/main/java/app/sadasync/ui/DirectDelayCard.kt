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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.sadasync.App
import app.sadasync.control.ReceiverDelayReport
import kotlinx.coroutines.launch

/** اختبار تأخير الصورة المباشر (بدون القائمة) وقراءة إشعار الريسيفر. */
@Composable
fun DirectDelayCard() {
    val app = App.instance
    val d = app.autoSync.control.direct
    val text by d.text.collectAsState()
    val rep by ReceiverDelayReport.last.collectAsState()
    val scope = rememberCoroutineScope()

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
            TvButton("اختبار قناة الأوامر") { scope.launch { d.probeChannel() } }
            TvButton("تجربة تأخير 10 (بعد 15 ثانية)") { scope.launch { d.trySet(10, calibrate = true, startAfterSec = 15) } }
            TvButton("إعادة التأخير إلى صفر (بعد 15 ثانية)") { scope.launch { d.trySet(0, calibrate = false, startAfterSec = 15) } }
        }
    }
}
