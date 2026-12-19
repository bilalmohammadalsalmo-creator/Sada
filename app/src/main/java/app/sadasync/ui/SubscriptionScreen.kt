package app.sadasync.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.sadasync.BuildConfig
import app.sadasync.data.LicStatus
import app.sadasync.data.LicenseManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** شاشة الاشتراك: تظهر فقط حين لا يوجد اشتراك فعّال. التفعيل يتم من عند المشرف بسيريال الجهاز. */
@Composable
fun SubscriptionScreen(st: LicenseManager.UiState) {
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        delay(200)
        runCatching { focus.requestFocus() }
    }
    // بعد أن يفعّل المشرف الاشتراك يُفتح التطبيق وحده خلال ثوانٍ
    LaunchedEffect(Unit) {
        while (true) {
            delay(15_000)
            LicenseManager.refresh()
        }
    }

    val title = when (st.status) {
        LicStatus.Unknown -> "جارٍ التحقق من الاشتراك…"
        LicStatus.Expired -> "انتهت مدة الاستخدام"
        LicStatus.Revoked -> "هذا الجهاز موقوف"
        LicStatus.NeedsCheck -> "اتصل بالإنترنت للتحقق من الاشتراك"
        is LicStatus.Active -> ""
    }
    val bot = BuildConfig.SUPPORT_TELEGRAM.substringAfterLast('/').let { if (it.isBlank()) "" else "@$it" }

    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, style = MaterialTheme.typography.headlineLarge, color = Accent)
        Spacer(Modifier.height(20.dp))
        Text("رقم جهازك", style = MaterialTheme.typography.bodyLarge, color = Muted)
        Spacer(Modifier.height(8.dp))
        SadaCard {
            Text(
                st.serial.ifBlank { "—" },
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 40.sp,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
        }
        Spacer(Modifier.height(16.dp))
        if (bot.isNotEmpty()) {
            Text("أرسل هذا الرقم على تيليغرام إلى $bot ليتم تفعيل اشتراكك", style = MaterialTheme.typography.bodyLarge)
        } else {
            Text("أرسل هذا الرقم لمسؤول الخدمة ليتم تفعيل اشتراكك", style = MaterialTheme.typography.bodyLarge)
        }
        Text("بعد التفعيل يفتح التطبيق تلقائيًا", style = MaterialTheme.typography.bodyMedium, color = Muted)
        Spacer(Modifier.height(20.dp))
        TvButton(
            if (st.checking) "جارٍ التحقق…" else "تحقق الآن",
            Modifier.focusRequester(focus),
            primary = true,
            enabled = !st.checking,
        ) {
            scope.launch { LicenseManager.refresh() }
        }
        st.error?.let {
            Spacer(Modifier.height(10.dp))
            Text(it, color = Color(0xFFFF6B6B))
        }
    }
}

/** سطرا السيريال والحالة في تبويب الدعم. */
@Composable
fun SubscriptionInfo() {
    val st by LicenseManager.state.collectAsState()
    Text("رقم الجهاز: ${st.serial}", color = Muted)
    Text(LicenseManager.describe(st), color = Muted)
}
