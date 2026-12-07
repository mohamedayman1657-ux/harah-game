// سيرفر حرب الحارة أونلاين: بيوزّع حالة كل لاعب على الباقيين في نفس الأوضة
const http = require('http');
const { WebSocketServer } = require('ws');

const PORT = process.env.PORT || 8765;
const rooms = new Map(); // code -> {next, clients: Map(id -> ws)}

const server = http.createServer((req, res) => {
  res.writeHead(200, { 'content-type': 'text/plain; charset=utf-8' });
  let n = 0; for (const r of rooms.values()) n += r.clients.size;
  res.end('harb el hara server ok · players in rooms: ' + n + ' · users online: ' + users.size);
});

const wss = new WebSocketServer({ server, maxPayload: 64 * 1024 });

// ---------- الصحاب: مين أونلاين، والعزومات ----------
const users = new Map(); // id -> {id, name, ws, friends:Set, st, room}
const send = (ws, o) => { try { if (ws.readyState === 1) ws.send(JSON.stringify(o)); } catch {} };
const pub = u => ({ id: u.id, name: u.name, st: u.st, room: u.room || '' });
const clean = (v, n) => String(v || '').replace(/[\u0000-\u001f<>]/g, '').slice(0, n);
function notifyWatchers(id) {
  const u = users.get(id), info = u ? pub(u) : { id, st: 'off', name: '', room: '' };
  for (const w of users.values()) if (w.id !== id && w.friends.has(id)) send(w.ws, { t: 'f', f: info });
}
function friendList(u) { return [...u.friends].map(fid => users.has(fid) ? pub(users.get(fid)) : { id: fid, st: 'off', name: '', room: '' }); }
function userSocket(ws) {
  let me = null;
  ws.on('pong', () => { ws.alive = true; });
  ws.on('message', (data, isBinary) => {
    if (isBinary || data.length > 4000) return;
    let m; try { m = JSON.parse(data.toString()); } catch { return; }
    if (!m || typeof m !== 'object') return;
    if (m.t === 'hello') {
      const id = clean(m.id, 6); if (!/^[0-9]{6}$/.test(id)) return;
      const old = users.get(id); if (old && old.ws !== ws) { try { old.ws.close(4000, 'other device'); } catch {} }
      me = { id, name: clean(m.name, 12), ws, friends: new Set((Array.isArray(m.friends) ? m.friends : []).map(x => clean(x, 6)).filter(x => /^[0-9]{6}$/.test(x)).slice(0, 100)), st: 'lobby', room: '' };
      users.set(id, me); send(ws, { t: 'fs', list: friendList(me) }); notifyWatchers(id); return;
    }
    if (!me) return;
    if (m.t === 'st') { me.st = ['lobby', 'room', 'game'].includes(m.s) ? m.s : 'lobby'; me.room = clean(m.room, 20).toLowerCase().replace(/[^a-z0-9]/g, ''); if (m.name) me.name = clean(m.name, 12); notifyWatchers(me.id); }
    else if (m.t === 'friends') { me.friends = new Set((Array.isArray(m.friends) ? m.friends : []).map(x => clean(x, 6)).filter(x => /^[0-9]{6}$/.test(x)).slice(0, 100)); send(ws, { t: 'fs', list: friendList(me) }); }
    else if (m.t === 'add' || m.t === 'inv') {
      const to = users.get(clean(m.to, 6)); if (!to) { send(ws, { t: 'nf', id: clean(m.to, 6), what: m.t }); return; }
      if (m.t === 'add') send(to.ws, { t: 'req', from: pub(me) });
      else send(to.ws, { t: 'inv', from: pub(me), room: clean(m.room, 20).toLowerCase().replace(/[^a-z0-9]/g, '') });
    }
  });
  ws.on('close', () => { if (me && users.get(me.id) === me) { users.delete(me.id); notifyWatchers(me.id); } });
  ws.on('error', () => {});
}

wss.on('connection', (ws, req) => {
  ws.alive = true;
  if (/^\/u\/?$/.test(req.url || '')) { userSocket(ws); return; }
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
