// Checks the published contract on any running server:  node scripts/contract.mjs https://your-app.onrender.com
const base = (process.argv[2] || 'http://localhost:8080').replace(/\/$/, '');
let failed = 0;
const check = (ok, what) => { console.log((ok ? 'PASS ' : 'FAIL ') + what); if (!ok) failed++; };
async function call(method, path, body, token) {
  const headers = { 'Content-Type': 'application/json' };
  if (token) headers.Authorization = 'Bearer ' + token;
  const r = await fetch(base + path, { method, headers, body: body && JSON.stringify(body) });
  return { status: r.status, body: await r.json().catch(() => ({})) };
}
const wsBase = base.replace(/^http/, 'ws');
const listen = (since, ms) => new Promise((resolve, reject) => {
  const got = [], ws = new WebSocket(`${wsBase}/ws?matchId=demo&since=${since}`);
  ws.onmessage = e => got.push(JSON.parse(e.data));
  ws.onerror = () => reject(new Error('websocket failed'));
  setTimeout(() => { ws.close(); resolve(got.filter(m => m.type === 'ball').map(m => m.seq)); }, ms);
});

check((await call('GET', '/api/health')).body.status === 'ok', 'health');
const email = `t${Date.now()}@example.com`;
const signup = await call('POST', '/api/auth/signup', { email, password: 'secret123', name: 'Tester' });
check(signup.status === 200 && signup.body.token, 'signup returns a token');
const login = await call('POST', '/api/auth/login', { email, password: 'secret123' });
const token = login.body.token;
check(login.status === 200 && login.body.user.role === 'fan', 'login, role is fan');
check((await call('GET', '/api/matches')).body.matches?.some(m => m.id === 'demo'), 'demo match listed');
check((await call('POST', '/api/matches/demo/simulate', {}, token)).status === 403, 'fan cannot simulate');

const all = (await call('GET', '/api/matches/demo/balls?since=0')).body.balls;
const last = all.at(-1).seq;
const live = await listen(Math.max(0, last - 5), 7000);
check(live.length >= 7, `websocket replay plus live balls (${live.length})`);
check(live.every((s, i) => i === 0 || s === live[i - 1] + 1), 'sequence has no gaps or duplicates');

const open = (await call('GET', '/api/matches/demo/over')).body;
const pick = { innings: open.innings, over: open.over, bucket: '6-10' };
check((await call('POST', '/api/matches/demo/predictions', pick, token)).status === 200, 'prediction accepted');
check((await call('POST', '/api/matches/demo/predictions', pick, token)).status === 409, 'second prediction rejected');
check((await call('GET', '/api/matches/demo/leaderboard')).body.leaderboard?.length > 0, 'leaderboard');

check((await call('POST', '/api/matches/demo/chat', { text: 'what a game' }, token)).status === 200, 'chat accepted');
check((await call('POST', '/api/matches/demo/chat', { text: 'you idiot' }, token)).status === 422, 'abuse blocked with 422');
const codes = [];
for (let i = 0; i < 5; i++) codes.push((await call('POST', '/api/matches/demo/chat', { text: 'go team ' + i }, token)).status);
check(codes.includes(429), 'chat rate limit');

const top = await call('POST', '/api/matches/demo/ask', { question: 'who is the top scorer?' }, token);
check(typeof top.body.answer === 'string', 'ask: ' + top.body.answer);
const no = await call('POST', '/api/matches/demo/ask', { question: 'who will win the next world cup?' }, token);
check(no.body.intent === 'UNSUPPORTED', 'ask refuses what the data cannot answer');
console.log(failed ? `\n${failed} check(s) failed` : '\nAll checks passed');
process.exit(failed ? 1 : 0);
