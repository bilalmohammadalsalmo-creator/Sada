package app.sadasync.ui

import androidx.compose.foundation.Image
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.withFrameNanos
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
import app.sadasync.guide.GuideChannel
import app.sadasync.guide.GuideMatch
import app.sadasync.guide.GuideRepository
import app.sadasync.guide.LogoStore
import app.sadasync.overlay.PanelAccessibilityService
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

private fun dayId(ms: Long): String {
    val c = Calendar.getInstance().apply { timeInMillis = ms }
    return String.format(Locale.US, "%04d-%02d-%02d", c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))
}

private fun dayLabel(id: String, today: String): String {
    val p = id.split("-")
    val c = Calendar.getInstance().apply { clear(); set(p[0].toInt(), p[1].toInt() - 1, p[2].toInt()) }
    return (if (id == today) "اليوم  " else "") + DAYS_AR[c.get(Calendar.DAY_OF_WEEK) - 1] + " " + p[2].toInt()
}

/** وقت بنظام 12 ساعة مع ص/م. */
private fun hm(ms: Long): String {
    val c = Calendar.getInstance().apply { timeInMillis = ms }
    val h = c.get(Calendar.HOUR_OF_DAY)
    val h12 = if (h % 12 == 0) 12 else h % 12
    return String.format(Locale.US, "%d:%02d %s", h12, c.get(Calendar.MINUTE), if (h < 12) "ص" else "م")
}

private fun initials(name: String): String {
    val w = name.trim().split(" ").filter { it.isNotEmpty() }
    return when {
        w.isEmpty() -> "?"
        w.size == 1 -> w[0].take(2).uppercase(Locale.US)
        else -> (w[0].take(1) + w[1].take(1)).uppercase(Locale.US)
    }
}

@Composable
private fun TeamChip(name: String, nameEn: String, logoUrl: String, modifier: Modifier = Modifier) {
    val c = BADGES[(nameEn.hashCode() and 0x7fffffff) % BADGES.size]
    var logo by remember(nameEn, logoUrl) { mutableStateOf(LogoStore.peek(nameEn, logoUrl)) }
    LaunchedEffect(nameEn, logoUrl) { if (logo == null) logo = LogoStore.get(nameEn, logoUrl) }
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        val bmp = logo
        if (bmp != null) {
            val img = remember(bmp) { bmp.asImageBitmap() }
            Image(img, null, Modifier.size(42.dp))
        } else {
            Box(
                Modifier.size(42.dp).background(c.copy(alpha = 0.2f), CircleShape).border(1.dp, c.copy(alpha = 0.7f), CircleShape),
                contentAlignment = Alignment.Center,
            ) { Text(initials(nameEn), color = c, fontSize = 14.sp, fontWeight = FontWeight.Bold) }
        }
        Text(name, fontSize = 20.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ChannelLine(ch: GuideChannel) {
    Column(Modifier.fillMaxWidth()) {
        val title = listOf(ch.name, ch.commentator).filter { it.isNotEmpty() }.joinToString("  ·  ")
        val head = listOf(title, ch.country).filter { it.isNotEmpty() }.joinToString("   ")
        if (head.isNotEmpty()) Text(head, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        ch.signals.forEach { Text(it, fontSize = 17.sp, color = AccentHi) }
    }
}

@Composable
private fun MatchRow(m: GuideMatch, now: Long, focus: androidx.compose.ui.focus.FocusRequester, onClick: () -> Unit) {
    val live = now in m.startMs..(if (m.endMs > 0) m.endMs else m.startMs + 135 * 60_000L)
    val minutes = ((now - m.startMs) / 60_000L).coerceAtLeast(0)
    val commentators = m.channels.map { it.commentator }.filter { it.isNotEmpty() }.distinct()
    val first = m.channels.firstOrNull { it.name.isNotEmpty() }?.name ?: commentators.firstOrNull().orEmpty()
    FocusBox(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().focusRequester(focus),
        shape = RoundedCornerShape(18.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Box(
                Modifier.background((if (live) Good else Accent).copy(alpha = 0.16f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) { Text(hm(m.startMs), color = if (live) Good else AccentHi, fontSize = 22.sp, fontWeight = FontWeight.Bold) }
            TeamChip(m.home, m.homeEn, m.homeLogo, Modifier.weight(1f))
            TeamChip(m.away, m.awayEn, m.awayLogo, Modifier.weight(1f))
            if (live) Pill("مباشر · ${minutes} د", Good)
            Text(first, Modifier.weight(0.7f), fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (m.channels.size > 1) {
                Box(Modifier.background(Surf3, CircleShape).padding(horizontal = 12.dp, vertical = 5.dp)) {
                    Text("${m.channels.size}", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

/** صفحة القنوات الناقلة لمباراة، بكامل صفحة الدليل: أسهم أعلى/أسفل للتمرير، رجوع يعيد لقائمة الدليل. */
@Composable
private fun MatchDetail(m: GuideMatch, now: Long, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val fr = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { runCatching { fr.requestFocus() } }
    val live = now in m.startMs..(if (m.endMs > 0) m.endMs else m.startMs + 135 * 60_000L)
    Column(
        Modifier.fillMaxSize()
            .background(Surf1, RoundedCornerShape(20.dp))
            .border(1.dp, Line, RoundedCornerShape(20.dp))
            .padding(22.dp)
            .focusRequester(fr)
            .focusable()
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.key) {
                    Key.DirectionDown -> { scope.launch { scroll.scrollTo((scroll.value + 260).coerceAtMost(scroll.maxValue)) }; true }
                    Key.DirectionUp -> { scope.launch { scroll.scrollTo((scroll.value - 260).coerceAtLeast(0)) }; true }
                    Key.Back, Key.Escape -> { onClose(); true }
                    else -> false
                }
            },
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("${m.home} × ${m.away}", fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Text(
            listOf(m.league, hm(m.startMs)).filter { it.isNotEmpty() }.joinToString("  ·  ") +
                (if (live) "  ·  مباشر منذ ${((now - m.startMs) / 60_000L).coerceAtLeast(0)} د" else ""),
            color = Muted, fontSize = 18.sp,
        )
        Box(Modifier.fillMaxWidth().height(1.dp).background(Line))
        val shown = m.channels.take(80)
        val half = (shown.size + 1) / 2
        Row(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                shown.take(half).forEach { ChannelLine(it) }
            }
            Box(Modifier.width(1.dp).fillMaxHeight().background(Line))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                shown.drop(half).forEach { ChannelLine(it) }
            }
        }
        if (m.channels.size > 80) Text("+${m.channels.size - 80} قناة أخرى", color = Muted, fontSize = 16.sp)
        Text("↑ ↓ للتمرير  ·  رجوع للعودة إلى الدليل", color = Muted, fontSize = 16.sp)
    }
}

@Composable
internal fun GuideTab() {
    val live by GuideRepository.state.collectAsState()
    val bein by TvGuide.matches.collectAsState()
    val tick by TvGuide.tick.collectAsState()
    var picked by rememberSaveable { mutableStateOf("") }
    var openKey by rememberSaveable { mutableStateOf("") }
    var lastKey by rememberSaveable { mutableStateOf("") }
    val listScroll = rememberScrollState()
    val rowFocus = remember { HashMap<String, androidx.compose.ui.focus.FocusRequester>() }
    LaunchedEffect(Unit) { GuideRepository.ensureFresh() }

    val list = remember(live, bein) { if (live.matches.isNotEmpty()) live.matches else GuideBuilder.build(bein) }
    val days = remember(list) { list.map { dayId(it.startMs) }.distinct().take(4) }
    val now = remember(tick) { System.currentTimeMillis() }
    val today = remember(tick) { dayId(now) }
    val day = if (picked in days) picked else (days.firstOrNull { it == today } ?: days.firstOrNull() ?: "")

    val rows = remember(list, day) {
        val out = ArrayList<GuideRow>()
        list.filter { dayId(it.startMs) == day }
            .groupBy { it.sport + "|" + it.league }.values.forEach { g ->
                val f = g.first()
                out.add(GuideRow.Header(f.league.ifEmpty { "مباريات أخرى" }, if (f.sport == "كرة القدم") "" else f.sport))
                g.forEachIndexed { i, m -> out.add(GuideRow.Item(m, "$day|${f.league}|$i|${m.homeEn}")) }
            }
        out
    }

    val detail = if (openKey.isEmpty()) null else rows.firstNotNullOfOrNull { r -> (r as? GuideRow.Item)?.takeIf { it.key == openKey }?.m }
    // بعد الخروج من صفحة القنوات يعود التركيز لنفس المباراة ويبقى مكان التمرير
    LaunchedEffect(openKey) {
        if (openKey.isEmpty() && lastKey.isNotEmpty()) {
            withFrameNanos { }
            runCatching { rowFocus[lastKey]?.requestFocus() }
        }
    }
    if (detail != null) {
        MatchDetail(detail, now) { lastKey = openKey; openKey = "" }
        return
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
                Text("لم يُحمَّل الدليل بعد", style = MaterialTheme.typography.titleMedium)
                if (live.message.isNotEmpty()) Text(live.message, color = Muted, fontSize = 17.sp)
            }
        } else {
            // نعرض 30 مباراة أولًا ثم «عرض المزيد»: تركيب عشرات الصفوف بشعاراتها دفعة واحدة كان يُثقل الدليل
            var limit by rememberSaveable(day) { mutableStateOf(30) }
            val total = rows.count { it is GuideRow.Item }
            val visible = remember(rows, limit) {
                val out = ArrayList<GuideRow>()
                var n = 0
                for (r in rows) {
                    if (r is GuideRow.Item) { if (n >= limit) break; n++ }
                    out.add(r)
                }
                while (out.isNotEmpty() && out.last() is GuideRow.Header) out.removeAt(out.size - 1)
                out
            }
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(listScroll), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                visible.forEach { r ->
                    when (r) {
                        is GuideRow.Header -> Column(Modifier.padding(top = 8.dp, start = 6.dp)) {
                            Text(r.title, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = AccentHi)
                            if (r.sub.isNotEmpty()) Text(r.sub, fontSize = 15.sp, color = Muted)
                        }
                        is GuideRow.Item -> MatchRow(r.m, now, rowFocus.getOrPut(r.key) { androidx.compose.ui.focus.FocusRequester() }) { openKey = r.key }
                    }
                }
                if (total > limit) {
                    TvButton("عرض المزيد (${total - limit})") { limit += 30 }
                }
            }
            val stamp = if (live.matches.isNotEmpty()) live.fetchedMs else 0L
            Text(
                if (stamp > 0) "آخر تحديث " + SimpleDateFormat("d/M", Locale.US).format(Date(stamp)) + " " + hm(stamp) +
                    (if (live.message.isNotEmpty()) " · ${live.message}" else "")
                else "المصدر: جدول beIN" + (if (live.message.isNotEmpty()) " · ${live.message}" else ""),
                color = Muted, fontSize = 15.sp,
            )
        }
    }
}
