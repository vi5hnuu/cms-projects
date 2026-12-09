// A minimal device app: connect to a gateway, say hello, send messages, print every frame received.
// Usage: node chat.mjs <gw1|gw2> <device> <seconds> [<conv> <client_msg_id> <text>]...
// Sends start after the sync answer (the "changes" frame) and go one at a time, each after its "accepted".
const [gateway, device, seconds = "5", ...rest] = process.argv.slice(2);
const sends = [];
for (let i = 0; i + 2 < rest.length; i += 3) sends.push({ conv: rest[i], client_msg_id: rest[i + 1], body: rest[i + 2] });

const ws = new WebSocket(`ws://${gateway}:8080/v1/socket`);
const next = () => {
  const s = sends.shift();
  if (s) ws.send(JSON.stringify({ type: "send", kind: "text", ...s }));
};
ws.onopen = () => ws.send(JSON.stringify({ type: "hello", device, synced_version: 0 }));
ws.onmessage = (e) => {
  console.log(`${device}@${gateway} <- ${e.data}`);
  const f = JSON.parse(e.data);
  if (f.type === "changes" || f.type === "accepted" || f.type === "rejected") next();
};
ws.onclose = (e) => console.log(`${device}@${gateway} closed ${e.code} ${e.reason}`);
setTimeout(() => { ws.close(); process.exit(0); }, Number(seconds) * 1000);
