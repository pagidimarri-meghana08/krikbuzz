'use strict';
const $ = id => document.getElementById(id);
// every piece of user or model text goes through textContent, so it can never run as HTML
const el = (tag, text, cls) => { const e = document.createElement(tag); if (text != null) e.textContent = text; if (cls) e.className = cls; return e; };
const save = (k, v) => { try { v == null ? localStorage.removeItem(k) : localStorage.setItem(k, JSON.stringify(v)); } catch {} };
const read = k => { try { return JSON.parse(localStorage.getItem(k)); } catch { return null; } };

let matchId = 'demo', session = read('kb.session'), ws, lastSeq = 0, generation = 0;
let balls = new Map(), score = {}, retry = 0, lastHeard = 0, reconnecting = false, missed = [], dropped = false;

async function api(path, body) {
  const headers = {};
  if (body) headers['Content-Type'] = 'application/json';
  if (session) headers.Authorization = 'Bearer ' + session.token;
  const res = await fetch('/api' + path, { method: body ? 'POST' : 'GET', headers, body: body && JSON.stringify(body) });
  const data = await res.json().catch(() => ({}));
  if (!res.ok) {
    if (res.status === 401 && session && !path.startsWith('/auth')) setSession(null);
    throw new Error(data.error || 'Something went wrong (' + res.status + ')');
  }
  return data;
}
const match = p => '/matches/' + matchId + p;

/* ---------- scoreboard and feed ---------- */
function symbol(b) {
  if (b.wicket) return 'W';
  if (b.extraType === 'wide') return 'Wd';
  if (b.extraType === 'noball') return 'Nb' + (b.runsBat || '');
  if (b.extraType) return b.runs + 'lb';
  return String(b.runs);
}
const beadClass = b => 'bead' + (b.wicket ? ' w' : b.runsBat === 4 ? ' b4' : b.runsBat === 6 ? ' b6' : '');

function renderBoard() {
  const s = score;
  if (!s.team) { $('team').textContent = 'Waiting for the first ball'; $('runs').textContent = '0/0'; return; }
  $('team').textContent = s.team + (s.innings === 2 ? ' · 2nd innings' : ' · 1st innings');
  $('runs').textContent = s.runs + '/' + s.wickets;
  $('overs').textContent = s.overs + ' ov';
  $('rates').textContent = 'CRR ' + s.runRate + (s.requiredRate != null ? ' · RRR ' + s.requiredRate : '');
  $('chase').hidden = !(s.result || s.need != null);
  $('chase').textContent = s.result || (s.need != null ? 'Need ' + s.need + ' from ' + s.ballsLeft + ' balls' : '');
  $('crease').textContent = s.striker + '* · ' + s.nonStriker + ' · bowling: ' + s.bowler;
  const latest = balls.get(lastSeq);
  $('beads').replaceChildren(...(latest ? [...balls.values()].filter(b => b.game === latest.game && b.innings === latest.innings && b.over === latest.over)
    .sort((a, b) => a.seq - b.seq).map(b => el('li', symbol(b), beadClass(b))) : []));
  if (s.open) {
    const label = 'Innings ' + s.open.innings + ', over ' + s.open.over;
    if ($('openOver').textContent !== label) {
      $('openOver').textContent = label;
      document.querySelectorAll('[data-bucket]').forEach(b => b.removeAttribute('aria-pressed'));
      $('predictMsg').textContent = '';
      if (!$('p-predict').hidden) loadLeaders();
    }
  }
}

function feedItem(b) {
  const li = el('li'); li.id = 'ball-' + b.seq;
  const body = el('div');
  body.append(el('p', b.commentary || b.bowler + ' to ' + b.batter + (b.wicket ? ': OUT' : ': ' + b.runs + ' run(s)')),
    el('p', 'Innings ' + b.innings + ' · ' + (b.over - 1) + '.' + b.ball + (b.commentarySource === 'ai' ? ' · AI commentary' : ''), 'meta'));
  li.append(el('span', symbol(b), beadClass(b)), body);
  return li;
}

function addBall(b) {
  balls.set(b.seq, b);
  if (balls.size > 150) balls.delete(Math.min(...balls.keys()));
  lastSeq = Math.max(lastSeq, b.seq);
  $('feed').prepend(feedItem(b));
  while ($('feed').children.length > 100) $('feed').lastChild.remove();
  $('feedState').hidden = true;
}

/* ---------- realtime ---------- */
function connect() {
  const gen = generation;
  ws = new WebSocket((location.protocol === 'https:' ? 'wss://' : 'ws://') + location.host + '/ws?matchId=' + matchId + '&since=' + lastSeq);
  ws.onopen = () => { retry = 0; lastHeard = Date.now(); setConn(true); };
  ws.onmessage = e => { if (gen === generation) onMessage(JSON.parse(e.data)); };
  ws.onclose = () => {
    if (gen !== generation) return;
    setConn(false); reconnecting = true; missed = [];
    // jittered backoff, so 100k phones do not all return in the same millisecond
    const wait = dropped ? 8000 : Math.min(8000, 500 * 2 ** retry++) * (0.5 + Math.random());
    dropped = false;
    setTimeout(() => { if (gen === generation) connect(); }, wait);
  };
}
function setConn(on) { $('conn').textContent = on ? 'live' : 'reconnecting…'; $('conn').className = 'pill ' + (on ? 'on' : 'off'); }

function onMessage(m) {
  lastHeard = Date.now();
  if (m.type === 'ball') {
    if (m.seq <= lastSeq) return;
    addBall(m);
    if (m.score) { score = m.score; renderBoard(); $('announce').textContent = (m.wicket ? 'Wicket! ' : '') + score.runs + ' for ' + score.wickets + ' after ' + score.overs; }
    else if (reconnecting) missed.push(m);
    if (!$('p-card').hidden) loadCardSoon();
  } else if (m.type === 'sync') {
    if (reconnecting && missed.length) showRecap(missed);
    reconnecting = false;
    refreshScore();
  } else if (m.type === 'commentary') {
    const b = balls.get(m.seq);
    if (b) { b.commentary = m.text; b.commentarySource = m.source; const old = $('ball-' + m.seq); if (old) old.replaceWith(feedItem(b)); }
  } else if (m.type === 'chat') addChat(m);
  else if (m.type === 'summary') showSummary(m);
}

function showRecap(list) {
  const runs = list.reduce((n, b) => n + b.runs, 0), wk = list.filter(b => b.wicket).length, six = list.filter(b => b.runsBat === 6).length;
  $('recap').textContent = 'While you were away: ' + list.length + ' balls, ' + runs + ' runs, ' + wk + ' wicket(s), ' + six + ' six(es). Nothing missed.';
  $('recap').hidden = false;
  setTimeout(() => { $('recap').hidden = true; }, 9000);
}

setInterval(() => {
  if (ws?.readyState !== 1) return;
  if (Date.now() - lastHeard > 25000) ws.close(); else ws.send('ping');
}, 10000);
addEventListener('online', () => ws?.readyState > 1 && connect());

async function refreshScore() {
  const gen = generation;
  try {
    const c = await api(match('/scorecard'));
    if (gen !== generation || c.lastSeq < lastSeq) return;
    score = { ...c.summary, open: c.open }; renderBoard();
  } catch {}
}

async function openMatch(id) {
  const gen = ++generation;
  matchId = id; ws?.close();
  balls = new Map(); lastSeq = 0; score = {}; reconnecting = false;
  $('feed').replaceChildren(); $('chat').replaceChildren(); $('summary').hidden = true; $('answer').replaceChildren();
  $('feedState').hidden = false; $('feedState').textContent = 'Loading balls…';
  adminButton();
  try {
    const card = await api(match('/scorecard'));
    const { balls: list } = await api(match('/balls?since=' + Math.max(0, card.lastSeq - 40)));
    if (gen !== generation) return;
    list.forEach(addBall);
    score = { ...card.summary, open: card.open }; renderBoard();
    if (!list.length) $('feedState').textContent = 'No balls yet. The feed starts as soon as play does.';
    connect();
    loadChat(); loadSummary();
    if (!$('p-card').hidden) loadCard();
    if (!$('p-predict').hidden) loadLeaders();
  } catch (e) {
    if (gen !== generation) return;
    $('feedState').textContent = 'Could not load the match (' + e.message + '). Retrying…';
    setConn(false);
    setTimeout(() => { if (gen === generation) openMatch(id); }, 4000);
  }
}

/* ---------- scorecard, summary, leaderboard ---------- */
function table(head, rows) {
  const t = el('table'), tr = el('tr');
  head.forEach(h => tr.append(el('th', h)));
  t.append(tr);
  rows.forEach(r => { const row = el('tr'); r.forEach(c => { const td = el('td'); td.append(c instanceof Node ? c : String(c)); row.append(td); }); t.append(row); });
  return t;
}
let cardTimer;
const loadCardSoon = () => { if (!cardTimer) cardTimer = setTimeout(() => { cardTimer = null; loadCard(); }, 1500); };
async function loadCard() {
  try {
    const c = await api(match('/scorecard'));
    const out = c.innings.flatMap(i => {
      const name = b => { const d = el('div', b.name); d.append(el('small', b.out || 'not out')); return d; };
      return [el('h2', i.team + ' ' + i.runs + '/' + i.wickets + ' (' + i.overs + ' ov, extras ' + i.extras + ')'),
        table(['Batter', 'R', 'B', '4s', '6s'], i.batting.map(b => [name(b), b.runs, b.balls, b.fours, b.sixes])),
        table(['Bowler', 'O', 'R', 'W'], i.bowling.map(b => [b.name, b.overs, b.runs, b.wickets]))];
    });
    $('card').className = out.length ? '' : 'state';
    $('card').replaceChildren(...(out.length ? out : ['No balls bowled yet.']));
  } catch (e) { $('card').className = 'state'; $('card').textContent = e.message; }
}
function showSummary(s) {
  const ul = el('ul'); s.highlights.forEach(h => ul.append(el('li', h)));
  $('summary').replaceChildren(el('summary', 'Last innings: ' + s.headline + ' · 3 highlights'), el('p', s.text), ul,
    el('p', s.source === 'ai' ? 'AI summary, numbers checked against the data' : 'Built from match data', 'meta'));
  $('summary').hidden = false;
}
async function loadSummary() { try { const { summaries } = await api(match('/summaries')); if (summaries[0]) showSummary(summaries[0]); } catch {} }
async function loadLeaders() {
  try {
    const { leaderboard } = await api(match('/leaderboard'));
    $('leaders').className = leaderboard.length ? '' : 'state';
    $('leaders').replaceChildren(leaderboard.length
      ? table(['Fan', 'Points', 'Exact', 'Picks'], leaderboard.map((r, i) => [(i + 1) + '. ' + r.name, r.points, r.correct, r.predictions]))
      : 'No predictions yet. Be the first.');
  } catch (e) { $('leaders').textContent = e.message; }
}

document.querySelectorAll('[data-bucket]').forEach(btn => btn.onclick = async () => {
  if (!session) return $('authDlg').showModal();
  const open = score.open; if (!open) return;
  try {
    await api(match('/predictions'), { innings: open.innings, over: open.over, bucket: btn.dataset.bucket });
    btn.setAttribute('aria-pressed', 'true');
    $('predictMsg').textContent = 'Locked in: ' + btn.dataset.bucket + ' for over ' + open.over;
    loadLeaders();
  } catch (e) { $('predictMsg').textContent = e.message; }
});

/* ---------- chat and ask ---------- */
function addChat(m) {
  if (document.querySelector('[data-chat="' + CSS.escape(m.id) + '"]')) return;
  const li = el('li'); li.dataset.chat = m.id; li.append(el('b', m.name), el('span', m.text));
  $('chat').append(li);
  while ($('chat').children.length > 100) $('chat').firstChild.remove();
  $('chat').scrollTop = $('chat').scrollHeight;
  $('chatState').hidden = true;
}
async function loadChat() {
  try {
    const { messages } = await api(match('/chat'));
    messages.forEach(addChat);
    $('chatState').hidden = messages.length > 0; $('chatState').textContent = 'Quiet in here. Say the first word.';
  } catch (e) { $('chatState').textContent = e.message; }
}
$('chatForm').onsubmit = async e => {
  e.preventDefault();
  if (!session) return $('authDlg').showModal();
  const text = $('chatText').value.trim(); if (!text) return;
  try { await api(match('/chat'), { text }); $('chatText').value = ''; $('chatMsg').textContent = ''; }
  catch (err) { $('chatMsg').textContent = err.message; }
};

async function ask(question, speak) {
  $('answer').replaceChildren(el('p', 'Checking the ball-by-ball data…', 'state'));
  try {
    const r = await api(match('/ask'), { question });
    const box = el('div', null, 'ans');
    box.append(el('p', r.answer));
    if (r.evidence.length) box.append(el('p', 'Proof: the balls behind this answer', 'meta'));
    r.evidence.forEach(seq => {
      const b = balls.get(seq), btn = el('button', b ? (b.over - 1) + '.' + b.ball + ' ' + symbol(b) : 'ball #' + seq);
      btn.onclick = () => { selectTab($('t-live')); const li = $('ball-' + seq); if (li) { li.classList.add('hl'); li.scrollIntoView({ block: 'center' }); setTimeout(() => li.classList.remove('hl'), 3000); } };
      box.append(btn);
    });
    $('answer').replaceChildren(box);
    if (speak && window.speechSynthesis) speechSynthesis.speak(new SpeechSynthesisUtterance(r.answer));
  } catch (e) { $('answer').replaceChildren(el('p', e.message, 'state')); }
}
$('askForm').onsubmit = e => { e.preventDefault(); const q = $('askText').value.trim(); if (q) ask(q); };
['Who is the top scorer?', 'Best bowler?', 'What happened in the last over?', 'How many sixes?', 'What is the target?'].forEach(q => {
  const b = el('button', q); b.type = 'button'; b.onclick = () => { $('askText').value = q; ask(q); }; $('chips').append(b);
});
const Speech = window.SpeechRecognition || window.webkitSpeechRecognition;
$('micBtn').hidden = !Speech;
$('micBtn').onclick = () => {
  const r = new Speech(); r.lang = 'en-IN';
  r.onresult = e => { const q = e.results[0][0].transcript; $('askText').value = q; ask(q, true); };
  r.onerror = () => $('answer').replaceChildren(el('p', 'Could not hear you. Check microphone permission or type instead.', 'state'));
  r.start();
};

/* ---------- tabs, auth, tools ---------- */
const tabs = [...document.querySelectorAll('[role=tab]')];
function selectTab(tab) {
  tabs.forEach(t => { const on = t === tab; t.setAttribute('aria-selected', on); t.tabIndex = on ? 0 : -1; $(t.getAttribute('aria-controls')).hidden = !on; });
  if (tab.id === 't-card') loadCard();
  if (tab.id === 't-predict') loadLeaders();
}
tabs.forEach((t, i) => {
  t.onclick = () => selectTab(t);
  t.onkeydown = e => {
    const step = { ArrowRight: 1, ArrowLeft: -1 }[e.key];
    if (step) { const next = tabs[(i + step + tabs.length) % tabs.length]; next.focus(); selectTab(next); }
  };
});

let signingUp = false;
function setSession(s) { session = s; save('kb.session', s); $('authBtn').textContent = s ? 'Log out' : 'Log in'; adminButton(); }
function adminButton() { $('simBtn').hidden = !(session && session.user.role === 'admin'); }
$('authBtn').onclick = () => session ? setSession(null) : $('authDlg').showModal();
$('authClose').onclick = () => $('authDlg').close();
$('authSwitch').onclick = () => {
  signingUp = !signingUp;
  $('nameRow').hidden = !signingUp;
  $('authTitle').textContent = $('authSubmit').textContent = signingUp ? 'Create account' : 'Log in';
  $('authSwitch').textContent = signingUp ? 'Have an account? Log in' : 'New here? Create an account';
  $('authMsg').textContent = '';
};
$('authForm').onsubmit = async e => {
  e.preventDefault();
  const f = Object.fromEntries(new FormData(e.target));
  try { setSession(await api('/auth/' + (signingUp ? 'signup' : 'login'), f)); $('authDlg').close(); e.target.reset(); }
  catch (err) { $('authMsg').textContent = err.message; }
};

$('dropBtn').onclick = () => { dropped = true; ws?.close(); $('recap').textContent = 'Network dropped on purpose. Reconnecting in 8 seconds…'; $('recap').hidden = false; };
$('simBtn').onclick = () => api(match('/simulate'), { balls: 1 }).catch(e => alert(e.message));
$('pushBtn').onclick = async () => {
  if (!session) return $('authDlg').showModal();
  try {
    if (await Notification.requestPermission() !== 'granted') throw new Error('Notifications are blocked in this browser');
    const reg = await navigator.serviceWorker.ready;
    const { publicKey } = await api('/push/key');
    const key = Uint8Array.from(atob(publicKey.replace(/-/g, '+').replace(/_/g, '/')), c => c.charCodeAt(0));
    const sub = await reg.pushManager.subscribe({ userVisibleOnly: true, applicationServerKey: key });
    await api(match('/push'), { endpoint: sub.endpoint });
    $('pushBtn').textContent = 'Wicket alerts on';
  } catch (e) { alert('Alerts not enabled: ' + e.message); }
};
$('matchSel').onchange = e => openMatch(e.target.value);

if ('serviceWorker' in navigator) navigator.serviceWorker.register('/sw.js').catch(() => {});
setSession(session);
api('/matches').then(({ matches }) => $('matchSel').replaceChildren(...matches.map(m => { const o = el('option', m.title); o.value = m.id; return o; }))).catch(() => {});
openMatch('demo');
