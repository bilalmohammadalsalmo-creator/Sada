#!/usr/bin/env python3
"""يجلب جدول beIN من واجهة الموقع ويكتبه في epg/Bien.json (يعمل داخل GitHub Actions)."""
import json, re, sys, urllib.parse, urllib.request
from datetime import datetime, timedelta, timezone

BASE = "https://www.beinsports.com/api/opta/"
UA = {"User-Agent": "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/124 Safari/537.36",
      "Accept": "application/json", "Accept-Language": "ar"}
FALLBACK_IDS = """7836FEA9-6B39-4A1A-8352-DC5FCB97A16C FD1DD7DD-1E7B-4AA2-8682-BFA17338E653 8AEA2426-D451-4BA5-BF48-114A1F04B1A8
DB9361E8-B3EB-4D6F-9A82-75B5F09E2F92 964E6246-CA95-410B-82C4-EA75DD979435 E24D9C11-A8B4-4C7F-AD3E-B3364FB6D5A2 A892063B-A5D9-4199-95AC-6A214515FA6B
0F8D20A4-D46C-4B18-9242-8E7B3E978FF8 5C08D9D3-C713-4F1F-947E-87C761428B9B 7B558284-F996-4123-9584-1E5D01844270 84F7E0C1-D47A-4444-BBA8-C50BB8D2C5A8
67DD49E9-E3A2-4B3A-94B8-88C620A4DFB1 E3B37FA0-E582-45B2-BB8E-516E1A714EF6 27E67022-B943-4913-9AF3-AFD3DAC9854B CDF1A4C8-26DD-4C33-A239-F729A3B09295
7A8040D9-7BAF-477E-B9F7-8BAB88F677E8 51D28C47-7B79-4007-81A3-BFDF9BC65A3B 9ABD32F9-C6D9-4DD5-B936-2C7E6546292E 1752F091-A114-4629-BED4-46E0BB488A24
CD634732-20D1-4137-94E7-939DE93D056D 522050CE-EBD3-43EA-B636-42B034FDC05C 8C1EC4FC-35E6-4866-A75D-37FCFAE18839 846C79D6-18F8-4A4D-ACFA-2C18DCCB6398
93000494-0DF8-4107-AF0E-1C99D3DBB2EC 9B969275-E59C-4DD1-8FCA-8B01EAE04909 2FB43094-3598-43C1-A3BA-44BFB40092E0 008F0EA9-FCD9-4E8C-849A-913979E7450A
7783DC02-4527-4094-9EE3-CDA8E093E4EB 5B15611A-5F9D-4EF0-89A6-677C9CA2BD5D F7215920-CCF9-4DBB-8B9D-152E232FA549 DC04009D-7E18-4D1C-BA7F-7269B8F8D065""".split()

def get(url):
    req = urllib.request.Request(url, headers=UA)
    with urllib.request.urlopen(req, timeout=60) as r:
        return json.loads(r.read().decode("utf-8"))

def channel_ids():
    try:
        d = get(BASE + "tv-channel?region=ar-mena")
        rows = d if isinstance(d, list) else d.get("rows", [])
        ids = [r["id"] for r in rows if isinstance(r, dict) and re.fullmatch(r"[0-9A-Fa-f-]{36}", str(r.get("id", "")))]
        if len(ids) >= 10:
            return ids
    except Exception as e:
        print("tv-channel failed:", e, file=sys.stderr)
    return FALLBACK_IDS

def iso(t):
    return t.strftime("%Y-%m-%dT%H:%M:%S.") + "%03dZ" % (t.microsecond // 1000)

now = datetime.now(timezone.utc)
q = [("searchKey", ""), ("startBefore", iso(now + timedelta(days=3))), ("endAfter", iso(now - timedelta(days=1))), ("limit", "3000")]
q += [("channelIds", i) for i in channel_ids()]
data = get(BASE + "tv-event?" + urllib.parse.urlencode(q))
rows = data.get("rows", []) if isinstance(data, dict) else data
if len(rows) < 20:
    sys.exit(f"too few rows ({len(rows)}), keeping old file")
with open("epg/Bien.json", "w", encoding="utf-8") as f:
    json.dump({"count": len(rows), "rows": rows}, f, ensure_ascii=False, separators=(",", ":"))
print("rows:", len(rows))
