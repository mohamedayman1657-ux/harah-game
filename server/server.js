// سيرفر حرب الحارة أونلاين: بيوزّع حالة كل لاعب على الباقيين في نفس الأوضة
const http = require('http');
const { WebSocketServer } = require('ws');

const PORT = process.env.PORT || 8765;
const rooms = new Map(); // code -> {next, clients: Map(id -> ws)}

const server = http.createServer((req, res) => {
  res.writeHead(200, { 'content-type': 'text/plain; charset=utf-8' });
  let n = 0; for (const r of rooms.values()) n += r.clients.size;
  res.end('harb el hara server ok · players online: ' + n);
});

const wss = new WebSocketServer({ server, maxPayload: 64 * 1024 });

wss.on('connection', (ws, req) => {
  const m = /^\/r\/([a-z0-9]{1,20})\/?$/.exec((req.url || '').toLowerCase());
  if (!m) { ws.close(1008, 'bad room'); return; }
  const code = m[1];
  let room = rooms.get(code);
  if (!room) { room = { next: 1, clients: new Map() }; rooms.set(code, room); }
  if (room.clients.size >= 24) { ws.close(1008, 'room full'); return; }
  const id = room.next++;
  ws.last = null; ws.alive = true;
  room.clients.set(id, ws);
  ws.send(JSON.stringify({ you: id }));
  for (const [oid, o] of room.clients) if (oid !== id && o.last) ws.send('{"id":' + oid + ',"p":' + o.last + '}');

  ws.on('pong', () => { ws.alive = true; });
  ws.on('message', (data, isBinary) => {
    if (isBinary) return;
    const msg = data.toString();
    if (msg.length > 16000 || msg[0] !== '{' || msg[msg.length - 1] !== '}') return;
    try { JSON.parse(msg); } catch { return; }
    ws.last = msg;
    const out = '{"id":' + id + ',"p":' + msg + '}';
    for (const [oid, o] of room.clients) {
      if (oid === id || o.readyState !== 1) continue;
      if (o.bufferedAmount > 512 * 1024) continue; // موبايل بطيء: نسيب الرسالة دي
      o.send(out);
    }
  });
  ws.on('close', () => {
    room.clients.delete(id);
    const out = '{"id":' + id + ',"gone":1}';
    for (const o of room.clients.values()) if (o.readyState === 1) o.send(out);
    if (!room.clients.size) rooms.delete(code);
  });
  ws.on('error', () => {});
});

// نقفل الاتصالات الميتة
setInterval(() => {
  for (const ws of wss.clients) {
    if (!ws.alive) { ws.terminate(); continue; }
    ws.alive = false; try { ws.ping(); } catch {}
  }
}, 20000);

server.listen(PORT, () => console.log('harb el hara server on ' + PORT));
