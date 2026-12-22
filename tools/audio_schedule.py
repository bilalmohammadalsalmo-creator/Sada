#!/usr/bin/env python3
"""
يقرأ المنشورات العامة لجداول الصوتيات من قناتي تيليجرام (صفحة المعاينة العامة t.me/s/...)
ويكتب epg/audio_schedule.json بنفس شكل Bien.json (rows: title/channel/category/startDate/endDate) ليقرأه التطبيق
بنفس قارئ جدول beIN. المصادر: Anis FM (ماكس) و FoX FM (Live). كل الأوقات في المنشورات بتوقيت مكة (GMT+3).

الاستعمال: python3 tools/audio_schedule.py [--out epg/audio_schedule.json] [--html-anis f] [--html-fox f]
(الخيارات html للاختبار بملفات محفوظة بدل الشبكة).
"""
import argparse, datetime as dt, html, json, os, re, sys, urllib.request

SOURCES = {
    "anis": "https://t.me/s/radioanisfm",
    "fox": "https://t.me/s/FoxFmRadio",
}
TZ = 3  # توقيت مكة
MONTHS = {
    "كانون الثاني": 1, "كانون الأول": 12, "تشرين الأول": 10, "تشرين الثاني": 11,
    "يناير": 1, "فبراير": 2, "مارس": 3, "أبريل": 4, "ابريل": 4, "مايو": 5, "ماي": 5, "يونيو": 6, "يوليو": 7,
    "أغسطس": 8, "اغسطس": 8, "سبتمبر": 9, "أكتوبر": 10, "اكتوبر": 10, "نوفمبر": 11, "ديسمبر": 12,
    "شباط": 2, "آذار": 3, "نيسان": 4, "أيار": 5, "حزيران": 6, "تموز": 7, "آب": 8, "أيلول": 9,
    "january": 1, "february": 2, "march": 3, "april": 4, "may": 5, "june": 6, "july": 7, "august": 8,
    "september": 9, "october": 10, "november": 11, "december": 12,
}
MONTH_RE = "|".join(sorted((re.escape(k) for k in MONTHS), key=len, reverse=True))
DATE_RE = re.compile(r"(\d{1,2})\s+(" + MONTH_RE + r")\s+(\d{4})", re.I)
AR_DIGITS = str.maketrans("٠١٢٣٤٥٦٧٨٩", "0123456789")
MATCH_MIN = 120
# وسم القناة الناقلة في منشور أنيس («strz» ستارزبلاي، «shahid»، «shash» شاشة) ← صوتيات مكتبة التطبيق التي تنقل القناة نفسها.
# الوسم بلا رقم، فنربط كل صوتيات العائلة. وسم bs1.. (beIN) يغطيه جدول beIN، وMBC Action لا صوتية له في المكتبة.
TAG_AUDIOS = [
    (re.compile(r"\bstr?z\w*|starz", re.I), ["FoX FM StarzPlay 1", "FoX FM StarzPlay 2"]),
    (re.compile(r"shahid", re.I), ["FoX FM Shahid 1", "FoX FM Shahid 2", "Anis Shahid"]),
    (re.compile(r"shash", re.I), ["FoX FM Shasha 1", "FoX FM Shasha 2", "Anis Shasha"]),
]


def fetch(url):
    req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0 (X11; Linux x86_64) SadaEpgBot/1.0"})
    with urllib.request.urlopen(req, timeout=30) as r:
        return r.read().decode("utf-8", "replace")


def messages(page):
    """[(معرّف الرسالة، وقتها UTC، نصها)] من صفحة المعاينة."""
    out = []
    for chunk in page.split("tgme_widget_message_wrap")[1:]:
        mid = re.search(r'data-post="[^"/]+/(\d+)"', chunk)
        tm = re.search(r'<time[^>]*datetime="([^"]+)"', chunk)
        tx = re.search(r'<div class="tgme_widget_message_text[^"]*"[^>]*>(.*?)</div>', chunk, re.S)
        if not (mid and tx):
            continue
        t = re.sub(r"<br\s*/?>", "\n", tx.group(1))
        t = html.unescape(re.sub(r"<[^>]+>", "", t)).translate(AR_DIGITS)
        when = None
        if tm:
            try:
                when = dt.datetime.fromisoformat(tm.group(1)).astimezone(dt.timezone.utc)
            except ValueError:
                pass
        out.append((int(mid.group(1)), when, t))
    return out


def clean_name(s):
    s = re.sub(r"[^\w\s.'’\-]", " ", s)
    return re.sub(r"\s+", " ", s).strip(" -_")


def header_date(text, when):
    m = DATE_RE.search(text)
    if m:
        return dt.date(int(m.group(3)), MONTHS[m.group(2).lower() if m.group(2).lower() in MONTHS else m.group(2)], int(m.group(1)))
    if when:
        return (when + dt.timedelta(hours=TZ)).date()
    return None


def to_utc(day, hh, mm, plus_days):
    local = dt.datetime(day.year, day.month, day.day, hh, mm) + dt.timedelta(days=plus_days)
    return local - dt.timedelta(hours=TZ)


def iso(d):
    return d.strftime("%Y-%m-%dT%H:%M:%S.000Z")


class Wrap:
    """يكتشف تجاوز منتصف الليل: وقت أصغر بكثير من السابق = اليوم التالي."""
    def __init__(self):
        self.prev, self.add = None, 0

    def day_add(self, hh, mm):
        v = hh * 60 + mm
        if self.prev is not None and v < self.prev - 360:
            self.add += 1
        self.prev = v
        return self.add


def parse_anis(text, when):
    """يدعم شكلين: (1) الوقت في سطر مستقل («14:30 🇸🇦/ 11:30 غرينيتش») ثم سطر المباراة،
    (2) الوقت والمباراة في سطر واحد. المباراة قد تحمل أكثر من صوتية: (الصوتية ماكس 1) ... و (الصوتية ماكس 6)."""
    if "الصوتية" not in text:
        return None
    day = header_date(text, when)
    if not day:
        return None
    rows, wrap = [], Wrap()
    lines = [l.strip() for l in text.split("\n")]
    time_re = re.compile(r"^\W*?(\d{1,2})\s*[:.]\s*(\d{2})(?!\d)")
    aud_re = re.compile(r"[\(（]\s*الصوتية\s*(?:ماكس|max)\s*(\d+)\s*[\)）]", re.I)
    cur = None  # (hh, mm) آخر وقت ظهر (بتوقيت مكة؛ أول رقم في السطر)
    for i, l in enumerate(lines):
        auds = aud_re.findall(l)
        sep = re.search(r"🆚|\bvs\b|ضد", l, re.I)
        tm = time_re.match(l)
        if tm and not (auds and sep):
            cur = (int(tm.group(1)), int(tm.group(2)))
            continue
        if not (auds and sep):
            continue
        body = l
        if tm:  # الشكل القديم: الوقت في بداية سطر المباراة
            cur = (int(tm.group(1)), int(tm.group(2)))
            body = l[tm.end():]
        if cur is None:
            continue
        first_aud = aud_re.search(body)
        head = body[:first_aud.start()] if first_aud else body
        parts = re.split(r"🆚|\bvs\b|ضد", head, maxsplit=1, flags=re.I)
        if len(parts) != 2:
            continue
        home, away = clean_name(parts[0]), clean_name(parts[1])
        if not (home and away):
            continue
        comm = ""
        for l2 in [l] + lines[i + 1:i + 4]:
            c = re.search(r"تعليق\s*:?\s*([^}\)\n]+)", l2)
            if c:
                comm = c.group(1).strip(" {}")
                break
            if l2 is not l and (time_re.match(l2) or "🆚" in l2):
                break
        start = to_utc(day, cur[0], cur[1], wrap.day_add(cur[0], cur[1]))
        for n in dict.fromkeys(auds):  # بلا تكرار وبالترتيب
            rows.append({
                "title": f"{home} vs {away}", "channel": f"Anis Max {n}", "category": "",
                "startDate": iso(start), "endDate": iso(start + dt.timedelta(minutes=MATCH_MIN)),
                "commentator": comm,
            })
        tail = body[first_aud.start():] if first_aud else ""
        extra = []
        for rx, names in TAG_AUDIOS:
            if rx.search(tail):
                extra += names
        for ch in dict.fromkeys(extra):
            rows.append({
                "title": f"{home} vs {away}", "channel": ch, "category": "",
                "startDate": iso(start), "endDate": iso(start + dt.timedelta(minutes=MATCH_MIN)),
                "commentator": "",
            })
    return ("anis|" + day.isoformat(), rows) if rows else None


def parse_fox(text, when):
    if not re.search(r"fox\s*fm\s*live|لايف", text, re.I):
        return None
    day = header_date(text, when)
    if not day:
        return None
    rows, wrap = [], Wrap()
    for blk in re.split(r"\n\s*[━═─—_=\-]{3,}\s*\n", text):
        audio = re.search(r"fox\s*fm\s*live\s*(\d+)|لايف\s*(\d+)", blk, re.I)
        tm = re.search(r"(\d{1,2})\s*[:.]\s*(\d{2})\s*(AM|PM|ص|م|صباحا|صباحًا|مساء|مساءً)?", blk, re.I)
        tl = None
        for l in blk.split("\n"):
            if re.search(r"[×✕🆚]|\bvs\b|\bx\b", l, re.I) and not re.search(r"fox\s*fm", l, re.I):
                tl = l
                break
        if not (audio and tm and tl):
            continue
        parts = re.split(r"\s*(?:×|✕|🆚|\bvs\.?\b|\bx\b)\s*", tl.split(":", 1)[-1] if tl.count(":") == 1 and not re.search(r"\d:\d", tl) else tl, flags=re.I)
        parts = [clean_name(p) for p in parts if clean_name(p)]
        if len(parts) < 2:
            continue
        hh, mm, mark = int(tm.group(1)), int(tm.group(2)), (tm.group(3) or "").lower()
        if mark in ("pm", "م", "مساء", "مساءً") and hh < 12:
            hh += 12
        if mark in ("am", "ص", "صباحا", "صباحًا") and hh == 12:
            hh = 0
        cat = ""
        for l in blk.split("\n"):
            lc = clean_name(l)
            if lc and l is not tl and not re.search(r"\d{1,2}\s*[:.]\s*\d{2}|fox\s*fm", l, re.I) and not re.search(r"[×✕🆚]", l):
                cat = lc
                break
        start = to_utc(day, hh, mm, wrap.day_add(hh, mm))
        rows.append({
            "title": f"{parts[0]} vs {parts[1]}", "channel": f"FoX FM Live {audio.group(1) or audio.group(2)}", "category": cat,
            "startDate": iso(start), "endDate": iso(start + dt.timedelta(minutes=MATCH_MIN)), "commentator": "",
        })
    return ("fox|" + day.isoformat(), rows) if rows else None


PARSERS = {"anis": parse_anis, "fox": parse_fox}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default="epg/audio_schedule.json")
    ap.add_argument("--html-anis")
    ap.add_argument("--html-fox")
    ap.add_argument("--now", help="للاختبار: وقت مفترض ISO")
    a = ap.parse_args()
    now = dt.datetime.fromisoformat(a.now) if a.now else dt.datetime.now(dt.timezone.utc)

    old = []
    if os.path.exists(a.out):
        try:
            old = json.load(open(a.out, encoding="utf-8")).get("rows", [])
        except Exception as e:
            print("old file unreadable:", e)

    fresh = {}  # مفتاح المنشور (مصدر|تاريخ) ← صفوفه؛ الأحدث يغلب
    for src, url in SOURCES.items():
        try:
            page = open(getattr(a, "html_" + src), encoding="utf-8").read() if getattr(a, "html_" + src) else fetch(url)
        except Exception as e:
            print(f"[{src}] fetch failed: {e}")
            continue
        msgs = sorted(messages(page))
        n = 0
        for mid, when, text in msgs:
            r = PARSERS[src](text, when)
            if r:
                fresh[r[0]] = r[1]
                n += 1
        print(f"[{src}] messages={len(msgs)} schedule_posts={n}")

    rows = [r for r in old if r.get("post") not in fresh]
    for key, rs in fresh.items():
        for r in rs:
            r["post"] = key
            rows.append(r)
    cutoff = iso(now - dt.timedelta(hours=12))
    rows = [r for r in rows if r["endDate"] >= cutoff]
    seen, uniq = set(), []
    for r in sorted(rows, key=lambda r: (r["startDate"], r["channel"])):
        k = (r["channel"], r["startDate"], r["title"])
        if k not in seen:
            seen.add(k)
            uniq.append(r)
    out = {"rows": uniq}
    new_text = json.dumps(out, ensure_ascii=False, indent=1)
    if os.path.exists(a.out) and open(a.out, encoding="utf-8").read() == new_text + "\n":
        print("unchanged")
        return
    os.makedirs(os.path.dirname(a.out) or ".", exist_ok=True)
    open(a.out, "w", encoding="utf-8").write(new_text + "\n")
    print(f"wrote {len(uniq)} rows")


if __name__ == "__main__":
    main()
