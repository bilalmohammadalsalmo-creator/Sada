// خادم تراخيص صدى — Cloudflare Worker (ملف واحد بلا اعتمادات) + قاعدة D1
//
// الإعداد في لوحة Cloudflare (انظر README-AR.md):
//   1) أنشئ Worker والصق هذا الملف فيه.
//   2) أنشئ قاعدة D1 واربطها بالاسم DB.
//   3) أضف متغيرًا سريًا (Secret) باسم ADMIN_KEY وقيمته كلمة سر طويلة.
//
// الفكرة: كل جهاز له سيريال (يظهر في التطبيق). التطبيق يسأل الخادم عن ترخيصه، والخادم يرد
// بترخيص موقّع (ECDSA P-256) فيه المدة المتبقية. من لوحة /admin تفعّل المدة لكل سيريال.
// المفتاح الخاص يُولَّد هنا ويبقى في قاعدتك فقط ولا يخرج منها. التطبيق يحمل المفتاح العام فقط.

const DAY = 86400000;
const SERIAL_RE = /^[A-Z0-9-]{8,24}$/;

let schemaReady = false;
let keyCache = null;

const json = (obj, status = 200) =>
  new Response(JSON.stringify(obj), {
    status,
    headers: { 'content-type': 'application/json; charset=utf-8', 'cache-control': 'no-store' },
  });

const clean = (v, max) =>
  String(v ?? '').replace(/[\u0000-\u001f\u007f]/g, ' ').trim().slice(0, max);

async function readJson(req) {
  try {
    const t = await req.text();
    if (t.length > 20000) return {};
    return JSON.parse(t || '{}');
  } catch {
    return {};
  }
}

// ---------- قاعدة البيانات ----------
async function ensureSchema(env) {
  if (schemaReady) return;
  await env.DB.batch([
    env.DB.prepare(
      'CREATE TABLE IF NOT EXISTS devices (serial TEXT PRIMARY KEY, model TEXT DEFAULT \'\', manufacturer TEXT DEFAULT \'\', app_ver INTEGER DEFAULT 0, first_seen INTEGER DEFAULT 0, last_seen INTEGER DEFAULT 0, trial_end INTEGER DEFAULT 0, paid_until INTEGER DEFAULT 0, revoked INTEGER DEFAULT 0, note TEXT DEFAULT \'\')'
    ),
    env.DB.prepare('CREATE TABLE IF NOT EXISTS settings (k TEXT PRIMARY KEY, v TEXT NOT NULL)'),
    env.DB.prepare('CREATE TABLE IF NOT EXISTS support (at INTEGER, body TEXT)'),
  ]);
  schemaReady = true;
}

async function getSetting(env, k) {
  const r = await env.DB.prepare('SELECT v FROM settings WHERE k = ?').bind(k).first();
  return r ? r.v : null;
}
async function putSetting(env, k, v) {
  await env.DB.prepare('INSERT INTO settings (k, v) VALUES (?, ?) ON CONFLICT(k) DO UPDATE SET v = excluded.v')
    .bind(k, v)
    .run();
}
async function trialDays(env) {
  const v = parseInt((await getSetting(env, 'trial_days')) ?? '3', 10);
  return Number.isFinite(v) && v >= 0 && v <= 365 ? v : 3;
}

// ---------- التوقيع ----------
const b64 = (buf) => {
  let s = '';
  const a = new Uint8Array(buf);
  for (let i = 0; i < a.length; i++) s += String.fromCharCode(a[i]);
  return btoa(s);
};

async function getKeys(env) {
  if (keyCache) return keyCache;
  let priv = await getSetting(env, 'priv_jwk');
  let pub = await getSetting(env, 'pub_spki');
  if (!priv || !pub) {
    const kp = await crypto.subtle.generateKey({ name: 'ECDSA', namedCurve: 'P-256' }, true, ['sign', 'verify']);
    const jwk = JSON.stringify(await crypto.subtle.exportKey('jwk', kp.privateKey));
    const spki = b64(await crypto.subtle.exportKey('spki', kp.publicKey));
    // إن سبقنا طلب آخر نحتفظ بمفتاحه نحن أيضًا (INSERT OR IGNORE ثم إعادة القراءة)
    await env.DB.batch([
      env.DB.prepare('INSERT OR IGNORE INTO settings (k, v) VALUES (?, ?)').bind('priv_jwk', jwk),
      env.DB.prepare('INSERT OR IGNORE INTO settings (k, v) VALUES (?, ?)').bind('pub_spki', spki),
    ]);
    priv = await getSetting(env, 'priv_jwk');
    pub = await getSetting(env, 'pub_spki');
  }
  const signKey = await crypto.subtle.importKey(
    'jwk', JSON.parse(priv), { name: 'ECDSA', namedCurve: 'P-256' }, false, ['sign']
  );
  keyCache = { signKey, pub };
  return keyCache;
}

async function signLicense(env, serial, row, now) {
  const exp = row.revoked ? 0 : Math.max(row.trial_end || 0, row.paid_until || 0);
  const plan = row.revoked ? 'revoked' : (row.paid_until || 0) > now ? 'paid' : (row.trial_end || 0) > now ? 'trial' : 'none';
  const payload = JSON.stringify({ v: 1, serial, plan, exp: plan === 'paid' || plan === 'trial' ? exp : 0, now });
  const { signKey } = await getKeys(env);
  const sig = await crypto.subtle.sign({ name: 'ECDSA', hash: 'SHA-256' }, signKey, new TextEncoder().encode(payload));
  return { ok: true, payload, sig: b64(sig) };
}

// ---------- طلب الترخيص من التطبيق ----------
async function handleLicense(env, req) {
  const b = await readJson(req);
  const serial = clean(b.serial, 24).toUpperCase();
  if (!SERIAL_RE.test(serial)) return json({ ok: false, error: 'bad serial' }, 400);
  const now = Date.now();
  const model = clean(b.model, 60);
  const manufacturer = clean(b.manufacturer, 40);
  const appVer = Number.isFinite(b.appVer) ? Math.trunc(b.appVer) : 0;

  let row = await env.DB.prepare('SELECT * FROM devices WHERE serial = ?').bind(serial).first();
  if (!row) {
    const td = await trialDays(env);
    await env.DB.prepare(
      'INSERT OR IGNORE INTO devices (serial, model, manufacturer, app_ver, first_seen, last_seen, trial_end) VALUES (?, ?, ?, ?, ?, ?, ?)'
    ).bind(serial, model, manufacturer, appVer, now, now, td > 0 ? now + td * DAY : 0).run();
  } else {
    await env.DB.prepare('UPDATE devices SET model = COALESCE(NULLIF(?, \'\'), model), manufacturer = COALESCE(NULLIF(?, \'\'), manufacturer), app_ver = CASE WHEN ? > 0 THEN ? ELSE app_ver END, last_seen = ? WHERE serial = ?')
      .bind(model, manufacturer, appVer, appVer, now, serial).run();
  }
  row = await env.DB.prepare('SELECT * FROM devices WHERE serial = ?').bind(serial).first();
  return json(await signLicense(env, serial, row, now));
}

// ---------- الإدارة ----------
function constEq(a, b) {
  const x = new TextEncoder().encode(a), y = new TextEncoder().encode(b);
  let d = x.length ^ y.length;
  for (let i = 0; i < Math.max(x.length, y.length); i++) d |= (x[i] || 0) ^ (y[i] || 0);
  return d === 0;
}
const isAdmin = (env, req) => !!env.ADMIN_KEY && env.ADMIN_KEY.length >= 8 && constEq(req.headers.get('x-admin-key') || '', env.ADMIN_KEY);

async function handleAdmin(env, req, path, url) {
  if (!isAdmin(env, req)) return json({ error: 'unauthorized' }, 401);

  if (req.method === 'GET' && path === '/admin/devices') {
    const q = clean(url.searchParams.get('q'), 40).toUpperCase();
    const like = `%${q.replace(/[%_]/g, '')}%`;
    const rs = await env.DB.prepare(
      'SELECT * FROM devices WHERE (? = \'\' OR serial LIKE ? OR UPPER(note) LIKE ? OR UPPER(model) LIKE ?) ORDER BY last_seen DESC LIMIT 300'
    ).bind(q, like, like, like).all();
    return json({ now: Date.now(), trialDays: await trialDays(env), devices: rs.results || [] });
  }

  if (req.method === 'GET' && path === '/admin/setup') {
    const { pub } = await getKeys(env);
    return json({ apiBase: `${url.origin}/api`, publicKey: pub, trialDays: await trialDays(env) });
  }

  if (req.method !== 'POST') return json({ error: 'not found' }, 404);
  const b = await readJson(req);
  const serial = clean(b.serial, 24).toUpperCase();
  const needSerial = path !== '/admin/settings';
  if (needSerial && !SERIAL_RE.test(serial)) return json({ error: 'bad serial' }, 400);
  const now = Date.now();

  if (path === '/admin/grant') {
    const days = Math.trunc(Number(b.days));
    if (!(days >= 1 && days <= 3650)) return json({ error: 'bad days' }, 400);
    const row = await env.DB.prepare('SELECT paid_until FROM devices WHERE serial = ?').bind(serial).first();
    const base = Math.max(now, row?.paid_until || 0);
    const until = base + days * DAY;
    if (row) {
      await env.DB.prepare('UPDATE devices SET paid_until = ?, revoked = 0 WHERE serial = ?').bind(until, serial).run();
    } else {
      await env.DB.prepare('INSERT INTO devices (serial, first_seen, last_seen, paid_until) VALUES (?, ?, 0, ?)').bind(serial, now, until).run();
    }
    return json({ ok: true, paid_until: until });
  }
  if (path === '/admin/trial') {
    const days = Math.trunc(Number(b.days));
    if (!(days >= 1 && days <= 365)) return json({ error: 'bad days' }, 400);
    await env.DB.prepare('UPDATE devices SET trial_end = ? WHERE serial = ?').bind(now + days * DAY, serial).run();
    return json({ ok: true });
  }
  if (path === '/admin/revoke') {
    await env.DB.prepare('UPDATE devices SET revoked = ? WHERE serial = ?').bind(b.revoked ? 1 : 0, serial).run();
    return json({ ok: true });
  }
  if (path === '/admin/cancel') {
    // إنهاء المدة المدفوعة فورًا (مثلاً استرداد)
    await env.DB.prepare('UPDATE devices SET paid_until = 0 WHERE serial = ?').bind(serial).run();
    return json({ ok: true });
  }
  if (path === '/admin/note') {
    await env.DB.prepare('UPDATE devices SET note = ? WHERE serial = ?').bind(clean(b.note, 120), serial).run();
    return json({ ok: true });
  }
  if (path === '/admin/settings') {
    const td = Math.trunc(Number(b.trialDays));
    if (!(td >= 0 && td <= 365)) return json({ error: 'bad trialDays' }, 400);
    await putSetting(env, 'trial_days', String(td));
    return json({ ok: true });
  }
  return json({ error: 'not found' }, 404);
}

// ---------- صفحة الإدارة ----------
const ADMIN_HTML = `<!doctype html>
<html lang="ar" dir="rtl"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>إدارة صدى</title>
<style>
:root{--bg:#08101c;--card:#0e1a2d;--line:#1d2c46;--tx:#e8eef9;--mut:#93a4c0;--ac:#2ec4b6;--bad:#ff6b6b;--warn:#f4b942}
*{box-sizing:border-box}body{margin:0;background:var(--bg);color:var(--tx);font:16px system-ui,sans-serif;padding:14px;max-width:760px;margin-inline:auto}
h1{font-size:22px;margin:6px 0 14px}input,button{font:inherit;border-radius:10px;border:1px solid var(--line);background:#12213a;color:var(--tx);padding:9px 12px}
button{cursor:pointer}button.p{background:var(--ac);color:#04201c;border-color:var(--ac);font-weight:700}button.d{border-color:var(--bad);color:var(--bad)}
.row{display:flex;gap:8px;flex-wrap:wrap;align-items:center}.row>input{flex:1;min-width:140px}
.card{background:var(--card);border:1px solid var(--line);border-radius:14px;padding:12px;margin:10px 0}
.ser{font:700 18px ui-monospace,monospace;direction:ltr;text-align:left;letter-spacing:.5px}
.b{display:inline-block;padding:2px 10px;border-radius:99px;font-size:13px;font-weight:700}
.paid{background:#143d36;color:#5eead4}.trial{background:#3b3314;color:var(--warn)}.none,.revoked{background:#3d1b1b;color:var(--bad)}
.m{color:var(--mut);font-size:14px;margin:4px 0}.hide{display:none}.setup{white-space:pre-wrap;word-break:break-all;direction:ltr;text-align:left;font:13px ui-monospace,monospace;background:#0a1424;padding:10px;border-radius:10px}
</style></head><body>
<h1>إدارة اشتراكات صدى</h1>
<div id="login" class="card"><div class="row"><input id="key" type="password" placeholder="كلمة سر الإدارة"><button class="p" id="go">دخول</button></div><div id="lerr" class="m"></div></div>
<div id="app" class="hide">
  <div class="card"><div class="row"><input id="q" placeholder="بحث: سيريال أو اسم أو موديل"><button id="reload">تحديث</button></div></div>
  <div class="card"><div class="row"><input id="ns" placeholder="تفعيل سيريال جديد مسبقًا (مثال SADA-ABCD-1234)" style="direction:ltr"><input id="nd" type="number" min="1" value="30" style="max-width:90px"><button class="p" id="addgrant">تفعيل</button></div></div>
  <div id="list"></div>
  <div class="card"><div class="m">عدد أيام التجربة المجانية للأجهزة الجديدة</div><div class="row"><input id="td" type="number" min="0" max="365" style="max-width:100px"><button id="savetd">حفظ</button></div></div>
  <div class="card"><div class="m">سطران تضعهما في app/build.gradle.kts مرة واحدة بعد النشر:</div><div id="setup" class="setup"></div></div>
</div>
<script>
const $=id=>document.getElementById(id);let KEY=sessionStorage.getItem('k')||'';
const DAY=86400000;
async function api(p,body){const r=await fetch('/api'+p,{method:body?'POST':'GET',headers:{'x-admin-key':KEY,'content-type':'application/json'},body:body?JSON.stringify(body):undefined});
 if(r.status===401){throw new Error('401')}return r.json()}
function el(t,props,...kids){const e=document.createElement(t);for(const k in props||{}){if(k==='class')e.className=props[k];else if(k==='on')for(const ev in props.on)e.addEventListener(ev,props.on[ev]);else e[k]=props[k]}
 for(const c of kids)e.append(c);return e}
const fmt=ms=>ms?new Date(ms).toLocaleString('ar',{dateStyle:'medium',timeStyle:'short'}):'—';
function plan(d,now){if(d.revoked)return['revoked','موقوف'];if(d.paid_until>now)return['paid','مدفوع'];if(d.trial_end>now)return['trial','تجربة'];return['none','منتهي']}
async function load(){
 let r;try{r=await api('/admin/devices?q='+encodeURIComponent($('q').value))}catch(e){sessionStorage.removeItem('k');KEY='';$('app').classList.add('hide');$('login').classList.remove('hide');$('lerr').textContent='كلمة السر غير صحيحة';return}
 $('login').classList.add('hide');$('app').classList.remove('hide');$('td').value=r.trialDays;
 const list=$('list');list.replaceChildren();
 for(const d of r.devices){
  const[p,t]=plan(d,r.now);const end=Math.max(d.paid_until,d.trial_end);
  const left=end>r.now&&!d.revoked?Math.ceil((end-r.now)/DAY)+' يوم':'';
  const note=el('input',{value:d.note||'',placeholder:'اسم المشترك / ملاحظة'});
  const act=(path,body)=>async()=>{await api(path,Object.assign({serial:d.serial},body));load()};
  const custom=el('input',{type:'number',min:1,placeholder:'أيام',style:'max-width:84px'});
  list.append(el('div',{class:'card'},
   el('div',{class:'row'},el('span',{class:'ser'},d.serial),el('span',{class:'b '+p},t),left?el('span',{class:'m'},left):''),
   el('div',{class:'m'},[d.manufacturer,d.model].filter(Boolean).join(' ')+(d.app_ver?' · v'+d.app_ver:'')),
   el('div',{class:'m'},'ينتهي: '+fmt(d.revoked?0:end)+' · آخر ظهور: '+fmt(d.last_seen)),
   el('div',{class:'row'},note,el('button',{on:{click:async()=>{await api('/admin/note',{serial:d.serial,note:note.value});load()}}},'حفظ الاسم')),
   el('div',{class:'row',style:'margin-top:8px'},
    ...[30,90,180,365].map(n=>el('button',{class:'p',on:{click:act('/admin/grant',{days:n})}},'+'+n+' يوم')),
    custom,el('button',{on:{click:()=>{const n=parseInt(custom.value,10);if(n>0)act('/admin/grant',{days:n})()}}},'تفعيل'),
   ),
   el('div',{class:'row',style:'margin-top:8px'},
    el('button',{on:{click:act('/admin/trial',{days:3})}},'تجربة 3 أيام'),
    d.revoked?el('button',{class:'p',on:{click:act('/admin/revoke',{revoked:false})}},'إلغاء الإيقاف'):el('button',{class:'d',on:{click:()=>{if(confirm('إيقاف هذا الجهاز؟'))act('/admin/revoke',{revoked:true})()}}},'إيقاف الجهاز'),
    d.paid_until>r.now?el('button',{class:'d',on:{click:()=>{if(confirm('إنهاء المدة المدفوعة الآن؟'))act('/admin/cancel',{})()}}},'إنهاء المدة'):'')
  ));
 }
 if(!r.devices.length)list.append(el('div',{class:'m'},'لا توجد أجهزة بعد'));
 const s=await api('/admin/setup');
 $('setup').textContent='buildConfigField("String", "API_BASE", "\\\\"'+s.apiBase+'\\\\"")\\nbuildConfigField("String", "LICENSE_PUBKEY", "\\\\"'+s.publicKey+'\\\\"")';
}
$('go').onclick=()=>{KEY=$('key').value;sessionStorage.setItem('k',KEY);load()};
$('key').addEventListener('keydown',e=>{if(e.key==='Enter')$('go').click()});
$('reload').onclick=load;$('q').addEventListener('input',()=>{clearTimeout(window.__t);window.__t=setTimeout(load,300)});
$('addgrant').onclick=async()=>{const s=$('ns').value.trim().toUpperCase(),n=parseInt($('nd').value,10);if(!s||!(n>0))return;
 const r=await api('/admin/grant',{serial:s,days:n});if(r.error){alert('تحقق من السيريال والأيام')}else{$('ns').value='';load()}};
$('savetd').onclick=async()=>{await api('/admin/settings',{trialDays:parseInt($('td').value,10)});load()};
if(KEY)load();
</script></body></html>`;

// ---------- التوجيه ----------
export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    const path = url.pathname.replace(/^\/api/, '');
    try {
      if (req.method === 'GET' && (url.pathname === '/admin' || url.pathname === '/admin/')) {
        return new Response(ADMIN_HTML, {
          headers: {
            'content-type': 'text/html; charset=utf-8',
            'cache-control': 'no-store',
            'content-security-policy': "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; base-uri 'none'; form-action 'none'",
            'x-frame-options': 'DENY',
          },
        });
      }
      if (!env.DB) return json({ error: 'DB binding missing' }, 500);
      await ensureSchema(env);

      if (req.method === 'POST' && path === '/license') return await handleLicense(env, req);
      if (path.startsWith('/admin/')) return await handleAdmin(env, req, path, url);

      // نقاط يستعملها التطبيق حاليًا عند ضبط API_BASE على هذا الخادم
      if (req.method === 'GET' && path === '/sources.json') {
        return new Response((await getSetting(env, 'sources')) || '[]', {
          headers: { 'content-type': 'application/json; charset=utf-8' },
        });
      }
      if (req.method === 'POST' && path === '/support') {
        const body = (await req.text()).slice(0, 8000);
        await env.DB.batch([
          env.DB.prepare('INSERT INTO support (at, body) VALUES (?, ?)').bind(Date.now(), body),
          env.DB.prepare('DELETE FROM support WHERE at < ?').bind(Date.now() - 30 * DAY),
        ]);
        return json({ ok: true });
      }
      return json({ error: 'not found' }, 404);
    } catch (e) {
      return json({ error: 'server error' }, 500);
    }
  },
};
