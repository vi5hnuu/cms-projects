// A minimal editor client for the README walkthrough: join d-runbook, send updates one at a time
// (each after the previous ack or reject), print every frame, then stay a moment to see others' updates.
// Usage: node client.mjs <user> <client_id> <have_seq> [<cid> <body-json>]...
// Env: APP (default app:8080), DOC (default d-runbook), LINGER seconds (default 3).
const [user, clientId, haveSeq = "0", ...rest] = process.argv.slice(2);
const doc = process.env.DOC ?? "d-runbook";
const sends = [];
for (let i = 0; i + 1 < rest.length; i += 2) sends.push({ cid: rest[i], body: JSON.parse(rest[i + 1]) });

const ws = new WebSocket(`ws://${process.env.APP ?? "app:8080"}/v1/socket`);
const next = () => {
  const s = sends.shift();
  if (s) ws.send(JSON.stringify({ type: "update", doc, ...s }));
  else setTimeout(() => ws.close(), Number(process.env.LINGER ?? 3) * 1000);
};
ws.onopen = () => ws.send(JSON.stringify({ type: "join", doc, user, client_id: clientId, have_seq: Number(haveSeq) }));
ws.onmessage = (e) => {
  const f = JSON.parse(e.data);
  if (f.type === "reject" && !f.cid) { console.log(`${user} <- ${e.data}`); ws.close(); return; }
  if (f.type === "joined" && f.state) {
    // The whole CRDT state: print its visible text instead of every character ID.
    const text = f.state.chars.filter((c) => !c[3]).map((c) => c[2]).join("");
    console.log(`${user} <- joined role=${f.role} seq=${f.seq} text=${JSON.stringify(text)}`);
  } else {
    console.log(`${user} <- ${e.data}`);
  }
  if (f.type === "joined" || f.type === "ack" || f.type === "reject") next();
};
ws.onclose = (e) => {
  if (e.code !== 1000 && e.code !== 1005) console.log(`${user} closed ${e.code} ${e.reason}`);
  process.exit(0);
};
