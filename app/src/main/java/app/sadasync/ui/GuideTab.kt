package app.sadasync.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.sadasync.epg.TvGuide
import app.sadasync.guide.GuideBuilder
import app.sadasync.guide.GuideMatch
import app.sadasync.guide.LogoStore
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private sealed class GuideRow {
    class Header(val title: String) : GuideRow()
    class Item(val m: GuideMatch, val key: String) : GuideRow()
}

private val DAYS_AR = arrayOf("الأحد", "الإثنين", "الثلاثاء", "الأربعاء", "الخميس", "الجمعة", "السبت")
private val BADGES = arrayOf(
    Color(0xFF2EC4B6), Color(0xFF5B8DEF), Color(0xFFE0A84A), Color(0xFFD9738A),
    Color(0xFF8F7AE0), Color(0xFF4FB477), Color(0xFFE08A5B), Color(0xFF5AAFC9),
)

private fun dayId(ms: Long): String {
    val c = Calendar.getInstance().apply { timeInMillis = ms }
    return String.format(Locale.US, "%04d-%02d-%02d", c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))
}

private fun dayLabel(id: String, today: String): String {
    val p = id.split("-")
    val c = Calendar.getInstance().apply { clear(); set(p[0].toInt(), p[1].toInt() - 1, p[2].toInt()) }
    return (if (id == today) "اليوم  " else "") + DAYS_AR[c.get(Calendar.DAY_OF_WEEK) - 1] + " " + p[2].toInt()
}

private fun hm(ms: Long): String = SimpleDateFormat("HH:mm", Locale.US).format(Date(ms))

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
    var logo by remember(name) { mutableStateOf(LogoStore.peek(name)) }
    LaunchedEffect(name) { if (logo == null) logo = LogoStore.get(name) }
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        val bmp = logo
        if (bmp != null) {
            Image(bmp.asImageBitmap(), null, Modifier.size(42.dp))
        } else {
            Box(
                Modifier.size(42.dp).background(c.copy(alpha = 0.2f), CircleShape).border(1.dp, c.copy(alpha = 0.7f), CircleShape),
                contentAlignment = Alignment.Center,
            ) { Text(initials(name), color = c, fontSize = 14.sp, fontWeight = FontWeight.Bold) }
        }
        Text(name, fontSize = 20.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun MatchRow(m: GuideMatch, now: Long, open: Boolean, onClick: () -> Unit) {
    val live = now in m.startMs..(if (m.endMs > 0) m.endMs else m.startMs + 135 * 60_000L)
    Column(Modifier.fillMaxWidth()) {
        FocusBox(onClick = onClick, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Box(
                    Modifier.background((if (live) Good else Accent).copy(alpha = 0.16f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                ) { Text(hm(m.startMs), color = if (live) Good else AccentHi, fontSize = 22.sp, fontWeight = FontWeight.Bold) }
                TeamChip(m.home, Modifier.weight(1f))
                TeamChip(m.away, Modifier.weight(1f))
                if (live) Pill("مباشر", Good)
                Text(
                    m.channels.firstOrNull().orEmpty(),
                    Modifier.weight(0.7f), fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (m.channels.size > 1) {
                    Box(Modifier.background(Surf3, CircleShape).padding(horizontal = 12.dp, vertical = 5.dp)) {
                        Text("+${m.channels.size - 1}", fontSize = 16.sp, fontWeight = FontWeight.Bold)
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
                if (m.league.isNotEmpty()) Text(m.league, color = Muted, fontSize = 17.sp)
                Text(hm(m.startMs) + (if (m.endMs > 0) " - " + hm(m.endMs) else ""), fontSize = 18.sp)
                Text("القنوات: " + m.channels.joinToString("، "), fontSize = 18.sp)
            }
        }
    }
}

@Composable
internal fun GuideTab() {
    val all by TvGuide.matches.collectAsState()
    val tick by TvGuide.tick.collectAsState()
    val status by TvGuide.status.collectAsState()
    var picked by rememberSaveable { mutableStateOf("") }
    var openKey by rememberSaveable { mutableStateOf("") }

    val list = remember(all) { GuideBuilder.build(all) }
    val days = remember(list) { list.map { dayId(it.startMs) }.distinct().take(4) }
    val now = remember(tick) { System.currentTimeMillis() }
    val today = remember(tick) { dayId(now) }
    val day = if (picked in days) picked else (days.firstOrNull { it == today } ?: days.firstOrNull() ?: "")

    val rows = remember(list, day) {
        val out = ArrayList<GuideRow>()
        val shown = list.filter { dayId(it.startMs) == day }
        shown.groupBy { it.league }.entries.sortedBy { e -> e.value.first().startMs }.forEach { (league, g) ->
            out.add(GuideRow.Header(league.ifEmpty { "مباريات أخرى" }))
            g.forEachIndexed { i, m -> out.add(GuideRow.Item(m, "$day|$league|$i")) }
        }
        out
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        PageHeader(SadaIcon.Guide, "دليل المباريات")
        if (days.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                days.forEach { d ->
                    FocusBox(
                        onClick = { picked = d; openKey = "" },
                        shape = RoundedCornerShape(14.dp),
                        color = if (d == day) Accent.copy(alpha = 0.22f) else Surf2,
                    ) {
                        Text(
                            dayLabel(d, today),
                            Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                            fontSize = 18.sp,
                            fontWeight = if (d == day) FontWeight.Bold else FontWeight.Medium,
                            color = if (d == day) AccentHi else TextMain,
                        )
                    }
                }
            }
        }
        if (rows.isEmpty()) {
            SadaCard(Modifier.fillMaxWidth()) {
                Text(if (all.isEmpty()) "لم يُحمَّل الجدول بعد" else "لا مباريات في هذه الفترة", style = MaterialTheme.typography.titleMedium)
                Text(status, color = Muted, fontSize = 17.sp)
            }
        } else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(rows) { r ->
                    when (r) {
                        is GuideRow.Header -> Text(
                            r.title, Modifier.padding(top = 8.dp, start = 6.dp),
                            fontSize = 22.sp, fontWeight = FontWeight.Bold, color = AccentHi,
                        )
                        is GuideRow.Item -> MatchRow(r.m, now, openKey == r.key) { openKey = if (openKey == r.key) "" else r.key }
                    }
                }
            }
            Text(status.lineSequence().first(), color = Muted, fontSize = 15.sp)
        }
    }
}
