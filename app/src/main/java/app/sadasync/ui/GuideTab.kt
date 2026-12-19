package app.sadasync.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.sadasync.guide.GuideCapture
import app.sadasync.guide.GuideMatch
import app.sadasync.guide.GuideRepository
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private sealed class GuideRow {
    class Header(val title: String, val sub: String) : GuideRow()
    class Item(val m: GuideMatch, val key: String) : GuideRow()
}

private val DAYS_AR = arrayOf("الأحد", "الإثنين", "الثلاثاء", "الأربعاء", "الخميس", "الجمعة", "السبت")
private val BADGES = arrayOf(
    Color(0xFF2EC4B6), Color(0xFF5B8DEF), Color(0xFFE0A84A), Color(0xFFD9738A),
    Color(0xFF8F7AE0), Color(0xFF4FB477), Color(0xFFE08A5B), Color(0xFF5AAFC9),
)

private fun dayLabel(id: String, today: String): String {
    val p = id.split("-")
    val y = p.getOrNull(0)?.toIntOrNull() ?: return id
    val mo = p.getOrNull(1)?.toIntOrNull() ?: return id
    val d = p.getOrNull(2)?.toIntOrNull() ?: return id
    val c = Calendar.getInstance().apply { clear(); set(y, mo - 1, d) }
    val name = DAYS_AR[c.get(Calendar.DAY_OF_WEEK) - 1]
    return (if (id == today) "اليوم  " else "") + name + " " + d
}

private fun localTime(ms: Long): String =
    SimpleDateFormat("HH:mm", Locale.US).format(Date(ms))

private fun initials(name: String): String {
    val w = name.trim().split(" ").filter { it.isNotEmpty() }
    return when {
        w.isEmpty() -> "?"
        w.size == 1 -> w[0].take(2).uppercase(Locale.US)
        else -> (w[0].take(1) + w[1].take(1)).uppercase(Locale.US)
    }
}

@Composable
private fun TeamChip(name: String, modifier: Modifier = Modifier) {
    val c = BADGES[(name.hashCode() and 0x7fffffff) % BADGES.size]
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(38.dp).background(c.copy(alpha = 0.2f), CircleShape).border(1.dp, c.copy(alpha = 0.7f), CircleShape), contentAlignment = Alignment.Center) {
            Text(initials(name), color = c, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
        Text(name, fontSize = 20.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun MatchRow(m: GuideMatch, open: Boolean, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        FocusBox(onClick = onClick, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Box(Modifier.background(Accent.copy(alpha = 0.16f), RoundedCornerShape(12.dp)).padding(horizontal = 14.dp, vertical = 8.dp)) {
                    Text(localTime(m.startMs), color = AccentHi, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                }
                TeamChip(m.home, Modifier.weight(1f))
                TeamChip(m.away, Modifier.weight(1f))
                Column(Modifier.weight(0.9f)) {
                    Text(m.channel, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (m.commentator.isNotEmpty()) Text(m.commentator, color = Muted, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (m.channelCount > 0) {
                    Box(Modifier.background(Surf3, CircleShape).padding(horizontal = 12.dp, vertical = 5.dp)) {
                        Text("${m.channelCount}", color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        if (open) {
            Column(
                Modifier.fillMaxWidth().padding(top = 8.dp)
                    .background(Surf1, RoundedCornerShape(16.dp))
                    .border(1.dp, Line, RoundedCornerShape(16.dp))
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("${m.home} × ${m.away}", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text(listOf(m.league, m.country).filter { it.isNotEmpty() }.joinToString(" · "), color = Muted, fontSize = 17.sp)
                if (m.channel.isNotEmpty()) Text("القناة: ${m.channel}", fontSize = 18.sp)
                if (m.commentator.isNotEmpty()) Text("المعلّق: ${m.commentator}", fontSize = 18.sp)
                if (m.channelCount > 0) Text("القنوات الناقلة: ${m.channelCount}", fontSize = 18.sp)
            }
        }
    }
}

@Composable
internal fun GuideTab() {
    val st by GuideRepository.state.collectAsState()
    LaunchedEffect(Unit) { GuideRepository.ensureFresh() }

    val data = st.data
    val today = remember { GuideRepository.todayId() }
    var picked by rememberSaveable { mutableStateOf("") }
    var openKey by rememberSaveable { mutableStateOf("") }
    val days = data?.days.orEmpty()
    val day = if (days.any { it.id == picked }) picked else (days.firstOrNull { it.id == today } ?: days.firstOrNull())?.id ?: ""

    val rows = remember(data, day) {
        val list = ArrayList<GuideRow>()
        val shown = data?.matches.orEmpty().filter { it.day == day }
        shown.groupBy { it.league + "|" + it.country }.values.forEach { g ->
            val f = g.first()
            list.add(GuideRow.Header(f.league, listOf(f.sport, f.country).filter { it.isNotEmpty() }.joinToString(" · ")))
            g.sortedBy { it.startMs }.forEachIndexed { i, m -> list.add(GuideRow.Item(m, "$day|${f.league}|$i|${m.home}")) }
        }
        list
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { PageHeader(SadaIcon.Guide, "دليل المباريات") }
            TvButton(if (st.loading) "جارٍ التحديث" else "تحديث", icon = SadaIcon.Refresh) { GuideRepository.refreshNow() }
        }
        if (days.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                days.forEach { d ->
                    FocusBox(
                        onClick = { picked = d.id; openKey = "" },
                        shape = RoundedCornerShape(14.dp),
                        color = if (d.id == day) Accent.copy(alpha = 0.22f) else Surf2,
                    ) {
                        Text(
                            dayLabel(d.id, today),
                            Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                            fontSize = 18.sp,
                            fontWeight = if (d.id == day) FontWeight.Bold else FontWeight.Medium,
                            color = if (d.id == day) AccentHi else TextMain,
                        )
                    }
                }
            }
        }
        if (rows.isEmpty()) {
            SadaCard(Modifier.fillMaxWidth()) {
                Text(
                    if (data == null) "لم يُحمَّل الدليل بعد" else "لا مباريات لهذا اليوم",
                    style = MaterialTheme.typography.titleMedium,
                )
                if (st.message.isNotEmpty()) Text(st.message, color = Muted, fontSize = 17.sp)
            }
        } else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(rows) { r ->
                    when (r) {
                        is GuideRow.Header -> Column(Modifier.padding(top = 8.dp, start = 6.dp)) {
                            Text(r.title, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = AccentHi)
                            if (r.sub.isNotEmpty()) Text(r.sub, fontSize = 15.sp, color = Muted)
                        }
                        is GuideRow.Item -> MatchRow(r.m, openKey == r.key) { openKey = if (openKey == r.key) "" else r.key }
                    }
                }
            }
        }
        if (data != null) {
            Text(
                "آخر تحديث " + SimpleDateFormat("d/M HH:mm", Locale.US).format(Date(data.fetchedMs)) +
                    (if (st.message.isNotEmpty()) " · ${st.message}" else ""),
                color = Muted, fontSize = 15.sp,
            )
        }
    }
}

/** بطاقة التشخيص: حفظ الصفحة الأصلية وتنزيلها على الموبايل. */
@Composable
internal fun GuideCaptureCard() {
    val s by GuideCapture.state.collectAsState()
    SadaCard(Modifier.fillMaxWidth()) {
        Text("دليل المباريات: حفظ الصفحة", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(10.dp))
        TvButton(
            if (s.busy) "جارٍ الحفظ" else if (s.url != null) "إغلاق صفحة التنزيل" else "حفظ صفحة الدليل",
            icon = SadaIcon.Download, primary = true,
        ) { GuideCapture.run() }
        s.url?.let {
            Spacer(Modifier.height(10.dp))
            Text(it, color = AccentHi, fontWeight = FontWeight.Bold, fontSize = 26.sp)
        }
        if (s.message.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(s.message, fontSize = 17.sp)
        }
    }
}
