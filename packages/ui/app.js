// Local test client UI. No framework, no CDN, no inline script, no browser storage (nothing is persisted by the page).
// Message text is only ever written with textContent. The page never learns a deletion time, so it cannot show one.
const $ = (id) => document.getElementById(id);
const state = { lang: 'en', strings: {}, contacts: [], chats: new Map(), current: null, filter: 'all', replyTo: null, safety: null, qr: '' };

const token = new URLSearchParams(location.hash.slice(1)).get('t');
history.replaceState(null, '', location.pathname); // the token never stays in the address bar or history
const ws = new WebSocket('ws://' + location.host);

const t = (key, vars) => {
  let s = state.strings[key] ?? key;
  if (vars) for (const [k, v] of Object.entries(vars)) s = s.replace('{' + k + '}', String(v));
  return s;
};
async function loadLang(lang) {
  const r = await fetch('/i18n/' + lang + '.json', { cache: 'no-store' });
  state.strings = await r.json();
  state.lang = lang;
  document.documentElement.lang = lang;
  $('lang').textContent = lang === 'en' ? 'ES' : 'EN';
  for (const el of document.querySelectorAll('[data-i18n]')) el.textContent = t(el.dataset.i18n);
  for (const el of document.querySelectorAll('[data-i18n-ph]')) el.placeholder = t(el.dataset.i18nPh);
  renderAll();
}

function toast(msg) {
  const el = $('toast');
  el.textContent = msg;
  el.hidden = false;
  setTimeout(() => { el.hidden = true; }, 5000);
}
const errText = (code) => state.strings['err_' + String(code).replace(/:.*$/, '')] ? t('err_' + String(code).replace(/:.*$/, '')) : t('err_generic', { code });

function showTab(name) {
  for (const s of document.querySelectorAll('.tab')) s.hidden = true;
  $('tab-' + name).hidden = false;
  for (const b of document.querySelectorAll('.tabbtn')) b.classList.toggle('active', b.dataset.tab === name || (name === 'conv' && b.dataset.tab === 'chats'));
}

function renderList() {
  const list = $('chat-list');
  list.replaceChildren();
  $('phase2').hidden = state.filter !== 'groups';
  if (state.filter === 'groups') return;
  if (state.contacts.length === 0) { const p = document.createElement('p'); p.className = 'muted'; p.textContent = t('no_contacts'); list.append(p); return; }
  for (const c of state.contacts) {
    const b = document.createElement('button');
    b.type = 'button'; b.className = 'chat-row';
    const name = document.createElement('span'); name.className = 'name'; name.textContent = c.alias;
    const prev = document.createElement('div'); prev.className = 'prev'; prev.textContent = t('preview_' + c.preview);
    if (c.unread > 0) { const bd = document.createElement('span'); bd.className = 'badge'; bd.textContent = String(c.unread); b.append(bd); }
    b.append(name, prev);
    b.addEventListener('click', () => openChat(c.uuid));
    list.append(b);
  }
}
function renderMembers() {
  const box = $('members-list');
  box.replaceChildren();
  for (const c of state.contacts) { const d = document.createElement('div'); d.textContent = c.alias; box.append(d); }
}
function renderSafetySelect() {
  const sel = $('safety-who');
  const keep = sel.value;
  sel.replaceChildren();
  for (const c of state.contacts) { const o = document.createElement('option'); o.value = c.uuid; o.textContent = c.alias; sel.append(o); }
  if (keep) sel.value = keep;
}
function renderChat() {
  const box = $('messages');
  box.replaceChildren();
  const items = state.chats.get(state.current) ?? [];
  for (const it of items) {
    if (it.kind === 'peerwiped') {
      const p = document.createElement('div'); p.className = 'placeholder'; p.textContent = t('peer_wiped'); box.append(p); continue;
    }
    if (it.kind === 'gone' || it.kind === 'expired') {
      const p = document.createElement('div'); p.className = 'placeholder';
      p.textContent = it.count === 1 ? t(it.kind + '_one') : t(it.kind + '_many', { n: it.count });
      box.append(p); continue;
    }
    const d = document.createElement('div');
    d.className = 'bubble ' + it.dir;
    if (it.status === 'new') {
      d.classList.add('new');
      d.textContent = t('tap_open');
      const sub = document.createElement('span'); sub.className = 'sub'; sub.textContent = t('expires_3h'); d.append(sub);
      d.addEventListener('click', () => ws.send(JSON.stringify({ t: 'open', mid: it.mid })));
    } else {
      if (it.quote) { const q = document.createElement('span'); q.className = 'q'; q.textContent = it.quote; d.append(q); }
      const body = document.createElement('span'); body.textContent = it.text ?? ''; d.append(body);
      if (it.dir === 'in') {
        const r = document.createElement('button'); r.type = 'button'; r.className = 'reply'; r.textContent = t('reply');
        r.addEventListener('click', () => { state.replyTo = it.mid; $('quote-text').textContent = it.text ?? ''; $('quote-bar').hidden = false; $('input').focus(); });
        d.append(document.createElement('br'), r);
      }
    }
    box.append(d);
  }
  box.scrollTop = box.scrollHeight;
}
function renderAll() {
  renderList(); renderMembers(); renderSafetySelect();
  if (state.current) { const c = state.contacts.find((x) => x.uuid === state.current); $('conv-title').textContent = c ? c.alias : ''; renderChat(); }
  $('qr-text').value = state.qr;
}

function clearReply() { state.replyTo = null; $('quote-text').textContent = ''; $('quote-bar').hidden = true; }
function openChat(uuid) {
  state.current = uuid; clearReply(); $('wipe-bar').hidden = true;
  ws.send(JSON.stringify({ t: 'select', uuid }));
  showTab('conv'); renderAll();
}

ws.addEventListener('open', () => ws.send(JSON.stringify({ t: 'auth', token })));
ws.addEventListener('close', () => toast('Disconnected'));
ws.addEventListener('message', (ev) => {
  const m = JSON.parse(ev.data);
  switch (m.t) {
    case 'auth_ok': ws.send(JSON.stringify({ t: 'get_state' })); break;
    case 'state':
      state.contacts = m.contacts; state.qr = m.qr;
      $('me').textContent = m.alias; $('qr-img').src = 'data:image/svg+xml;charset=utf-8,' + encodeURIComponent(m.qr_svg);
      $('ttl').value = String(m.ttl); renderAll(); break;
    case 'contacts': state.contacts = m.contacts; renderList(); renderMembers(); renderSafetySelect(); break;
    case 'chat':
      state.chats.set(m.uuid, m.items);
      if (m.uuid === state.current) {
        if (state.replyTo && !m.items.some((x) => x.mid === state.replyTo && x.text != null)) clearReply(); // the quoted message is gone
        renderChat();
      }
      break;
    case 'wiped':
      state.chats.set(m.uuid, []);
      if (m.uuid === state.current) { clearReply(); $('input').value = ''; $('wipe-bar').hidden = true; renderChat(); }
      toast(t(m.requested ? 'wipe_done' : 'wipe_done_local'));
      break;
    case 'safety': if (m.uuid === $('safety-who').value) { $('safety-classical').textContent = m.classical.replace(/(\d{5})(?=\d)/g, '$1 '); $('safety-hybrid').textContent = m.hybrid; } break;
    case 'added': $('qr-msg').textContent = t('added'); $('qr-paste').value = ''; break;
    case 'notice': toast(t(m.code === 'unknown_sender' ? 'notice_unknown_sender' : 'notice_generic')); break;
    case 'error': { const msg = errText(m.code); toast(msg); $('qr-msg').textContent = msg; break; }
    default: break;
  }
});

for (const b of document.querySelectorAll('.tabbtn')) b.addEventListener('click', () => { showTab(b.dataset.tab); if (b.dataset.tab === 'safety') requestSafety(); });
for (const b of document.querySelectorAll('.filter')) b.addEventListener('click', () => {
  state.filter = b.dataset.filter;
  for (const x of document.querySelectorAll('.filter')) x.classList.toggle('active', x === b);
  renderList();
});
$('back').addEventListener('click', () => { state.current = null; $('wipe-bar').hidden = true; showTab('chats'); });
$('wipe').addEventListener('click', () => { $('wipe-bar').hidden = false; });
$('wipe-cancel').addEventListener('click', () => { $('wipe-bar').hidden = true; });
$('wipe-yes').addEventListener('click', () => { if (state.current) ws.send(JSON.stringify({ t: 'wipe_chat', uuid: state.current })); $('wipe-bar').hidden = true; });
$('lang').addEventListener('click', () => loadLang(state.lang === 'en' ? 'es' : 'en'));
$('qr-btn').addEventListener('click', () => showTab('qr'));
$('qr-copy').addEventListener('click', async () => { try { await navigator.clipboard.writeText(state.qr); } catch { $('qr-text').select(); } });
$('qr-add').addEventListener('click', () => ws.send(JSON.stringify({ t: 'add_contact', qr: $('qr-paste').value })));
$('quote-clear').addEventListener('click', clearReply);
$('ttl').addEventListener('change', () => ws.send(JSON.stringify({ t: 'set_ttl', seconds: Number($('ttl').value) })));
$('safety-who').addEventListener('change', requestSafety);
function requestSafety() { const u = $('safety-who').value; if (u) ws.send(JSON.stringify({ t: 'select', uuid: u })); }
$('composer').addEventListener('submit', (e) => {
  e.preventDefault();
  const text = $('input').value;
  if (!text || !state.current) return;
  ws.send(JSON.stringify({ t: 'send', to: state.current, text, quote: state.replyTo }));
  $('input').value = ''; clearReply();
});

await loadLang('en');
