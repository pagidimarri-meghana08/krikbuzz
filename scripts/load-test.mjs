// The grading scenario: 50 sockets, every ball to every client within 1 s, then a reconnect replay.
//   node scripts/load-test.mjs https://your-app.onrender.com [clients] [seconds]
const base = (process.argv[2] || 'http://localhost:8080').replace(/\/$/, '').replace(/^http/, 'ws');
const clients = Number(process.argv[3] || 50), seconds = Number(process.argv[4] || 30);
const seen = Array.from({ length: clients }, () => new Map());

const open = (since, onBall) => new Promise((resolve, reject) => {
  const ws = new WebSocket(`${base}/ws?matchId=demo` + (since == null ? '' : `&since=${since}`));
  ws.onopen = () => resolve(ws);
  ws.onerror = () => reject(new Error('cannot connect'));
  ws.onmessage = e => { const m = JSON.parse(e.data); if (m.type === 'ball') onBall(m.seq); };
});

const sockets = await Promise.all(seen.map(map => open(null, seq => map.set(seq, performance.now()))));
console.log(`${clients} clients connected, listening for ${seconds}s`);
await new Promise(r => setTimeout(r, seconds * 1000));
sockets.forEach(s => s.close());

// only balls sent after everyone had joined and at least 1 s before the end
const first = Math.max(...seen.map(m => Math.min(...m.keys())));
const end = Math.min(...seen.map(m => Math.max(...m.keys())));
let missing = 0, worst = 0;
for (let seq = first; seq <= end; seq++) {
  const times = seen.map(m => m.get(seq)).filter(t => t !== undefined);
  missing += clients - times.length;
  worst = Math.max(worst, Math.max(...times) - Math.min(...times));
}
console.log(`balls ${first}..${end}, missing deliveries: ${missing}, worst first-to-last spread: ${worst.toFixed(0)} ms`);

const replay = [];
const ws = await open(first - 1, seq => replay.push(seq));
await new Promise(r => setTimeout(r, 4000));
ws.close();
const ordered = replay[0] === first && replay.every((s, i) => i === 0 || s === replay[i - 1] + 1);
console.log(`reconnect replay: ${replay.length} balls, in order with no gaps: ${ordered}`);
process.exit(missing === 0 && worst < 1000 && ordered ? 0 : 1);
