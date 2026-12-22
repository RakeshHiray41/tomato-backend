import crypto from "node:crypto";
const BASE = process.env.BASE_URL || "http://localhost:8080";
const sleep = ms => new Promise(r => setTimeout(r, ms));
let failed = 0;
const check = (name, pass) => { console.log(`${pass ? "PASS" : "FAIL"}  ${name}`); if (!pass) failed++; };

async function call(method, path, token, body, headers = {}) {
  const h = { ...headers };
  if (token) h.Authorization = "Bearer " + token;
  if (body) h["Content-Type"] = "application/json";
  const res = await fetch(BASE + path, { method, headers: h,
    body: typeof body === "string" ? body : body && JSON.stringify(body) });
  const data = await res.json().catch(() => null);
  if (res.status >= 300) throw new Error(`${method} ${path} -> ${res.status} ${JSON.stringify(data)}`);
  return data;
}

const near = { lat: +(Math.random() * 100 - 50).toFixed(4), lng: +(Math.random() * 300 - 150).toFixed(4) };
const a = await call("POST", "/api/eval/actors", null,
  { riders: 1, restaurants: 1, customers: 2, near, rider_capacity: 2 });
const [rider] = a.riders, [rest] = a.restaurants, [cust, other] = a.customers;
const ping = d => call("POST", `/api/riders/${rider.id}/location`, rider.token,
  { lat: near.lat + d, lng: near.lng + d });
await ping(-0.01);

const order = await call("POST", "/api/orders", cust.token,
  { restaurantId: rest.id, items: [{ name: "Roll", quantity: 1, price: 100 }] },
  { "Idempotency-Key": crypto.randomUUID() });

const stranger = await fetch(`${BASE}/api/orders/${order.id}/track`,
  { headers: { Authorization: "Bearer " + other.token } });
check("other customer blocked", stranger.status === 403);
await stranger.body?.cancel();

const events = [];
let closed = false;
const res = await fetch(`${BASE}/api/orders/${order.id}/track`,
  { headers: { Authorization: "Bearer " + cust.token, Accept: "text/event-stream" },
    signal: AbortSignal.timeout(90_000) });
check("stream opened", res.status === 200);
const reading = (async () => {
  let buf = "";
  for await (const chunk of res.body.pipeThrough(new TextDecoderStream())) {
    buf += chunk;
    const parts = buf.split("\n\n");
    buf = parts.pop();
    for (const p of parts) {
      const line = p.split("\n").find(l => l.startsWith("data:"));
      if (line) events.push(JSON.parse(line.slice(5)));
    }
  }
  closed = true;
})().catch(e => console.log("stream error:", e.message));

const body = JSON.stringify({ id: crypto.randomUUID(), type: "payment.succeeded",
  data: { order_id: order.id, amount: 100 } });
const t = Math.floor(Date.now() / 1000);
const sig = crypto.createHmac("sha256", "whsec_aiopen_r2_test").update(`${t}.${body}`).digest("hex");
await call("POST", "/api/payments/webhook", null, body, { "X-Signature": `t=${t},v1=${sig}` });
const status = (tok, s) => call("POST", `/api/orders/${order.id}/status`, tok, { status: s });
await status(rest.token, "ACCEPTED");
await status(rest.token, "READY");

let offers = [];
for (let i = 0; i < 20 && !offers.length; i++) {
  await sleep(500);
  offers = (await call("GET", `/api/riders/${rider.id}/offers`, rider.token)).offers;
}
await call("POST", `/api/riders/${rider.id}/offers/${offers[0].offer_id}/accept`, rider.token);
await sleep(3000);
const farEta = events.at(-1)?.etaSeconds;
await ping(0);
await sleep(3000);
const nearEta = events.at(-1)?.etaSeconds;
await status(rider.token, "PICKED_UP");
await sleep(3000);
await status(rider.token, "DELIVERED");
await Promise.race([reading, sleep(6000)]);

const seen = new Set(events.map(e => e.status));
check("status events arrive", ["ACCEPTED", "PICKED_UP", "DELIVERED"].every(s => seen.has(s)) || seen.has("READY") && seen.has("DELIVERED"));
check("rider location sent", events.some(e => e.riderLocation));
check(`ETA drops as rider comes closer (${farEta} -> ${nearEta})`, nearEta < farEta);
check("stream closes after delivery", closed);
console.log(failed ? `${failed} check(s) FAILED` : "ALL PASSED");
process.exit(failed ? 1 : 0);
