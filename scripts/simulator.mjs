// Usage: node simulator.mjs   (env: BASE_URL, RIDERS, ORDERS, SPREAD_SECONDS, POLL_MS)
import crypto from "node:crypto";
const BASE = process.env.BASE_URL || "http://localhost:8080";
const RIDERS = +(process.env.RIDERS || 100), ORDERS = +(process.env.ORDERS || 300);
const SPREAD = +(process.env.SPREAD_SECONDS || 100), POLL = +(process.env.POLL_MS || 2000);
const CAPACITY = 2, SECRET = "whsec_aiopen_r2_test";
const sleep = ms => new Promise(r => setTimeout(r, ms));

let running = 0; const waiting = [];
async function limited(fn) {
  if (running >= 25) await new Promise(r => waiting.push(r));
  running++;
  try { return await fn(); } finally { running--; waiting.shift()?.(); }
}
async function call(method, path, token, body, headers = {}) {
  return limited(async () => {
    const h = { ...headers };
    if (token) h.Authorization = "Bearer " + token;
    if (body) h["Content-Type"] = "application/json";
    const res = await fetch(BASE + path, { method, headers: h,
      body: typeof body === "string" ? body : body && JSON.stringify(body) });
    return { status: res.status, data: await res.json().catch(() => null) };
  });
}
const must = async (...a) => {
  const r = await call(...a);
  if (r.status >= 300) throw new Error(`${a[0]} ${a[1]} -> ${r.status}`);
  return r.data;
};

const near = { lat: +(Math.random() * 100 - 50).toFixed(4), lng: +(Math.random() * 300 - 150).toFixed(4) };
const actors = await must("POST", "/api/eval/actors", null,
  { riders: RIDERS, restaurants: 5, customers: 20, near, rider_capacity: CAPACITY });
console.log(`Created ${RIDERS} riders. Sending ${ORDERS} orders over ${SPREAD}s...`);

const readyAt = new Map(), acceptedBy = new Map(), assignLatency = [];
const stats = { created: 0, ready: 0, accepted: 0, delivered: 0, flowErrors: 0, serverErrors: 0, peakLoad: 0 };
let stopRiders = false;

async function orderFlow() {
  try {
    const rest = actors.restaurants[Math.floor(Math.random() * 5)];
    const cust = actors.customers[Math.floor(Math.random() * 20)];
    const o = await must("POST", "/api/orders", cust.token,
      { restaurantId: rest.id, items: [{ name: "Meal", quantity: 1, price: 120 }] },
      { "Idempotency-Key": crypto.randomUUID() });
    stats.created++;
    const body = JSON.stringify({ id: crypto.randomUUID(), type: "payment.succeeded",
      data: { order_id: o.id, amount: 120 } });
    const t = Math.floor(Date.now() / 1000);
    const sig = crypto.createHmac("sha256", SECRET).update(`${t}.${body}`).digest("hex");
    await must("POST", "/api/payments/webhook", null, body, { "X-Signature": `t=${t},v1=${sig}` });
    await must("POST", `/api/orders/${o.id}/status`, rest.token, { status: "ACCEPTED" });
    await must("POST", `/api/orders/${o.id}/status`, rest.token, { status: "READY" });
    readyAt.set(o.id, Date.now());
    stats.ready++;
  } catch (e) { stats.flowErrors++; console.log("order flow error:", e.message); }
}

async function riderLoop(rider) {
  let lat = near.lat + (Math.random() - 0.5) * 0.04, lng = near.lng + (Math.random() - 0.5) * 0.04;
  let lastPing = 0, load = 0;
  await sleep(Math.random() * POLL);
  while (!stopRiders) {
    try {
      if (Date.now() - lastPing >= 5000) {
        lat += (Math.random() - 0.5) * 0.002; lng += (Math.random() - 0.5) * 0.002;
        lastPing = Date.now();
        const r = await call("POST", `/api/riders/${rider.id}/location`, rider.token, { lat, lng });
        if (r.status >= 500) stats.serverErrors++;
      }
      const list = await call("GET", `/api/riders/${rider.id}/offers`, rider.token);
      if (list.status >= 500) stats.serverErrors++;
      for (const offer of list.data?.offers || []) {
        const r = await call("POST", `/api/riders/${rider.id}/offers/${offer.offer_id}/accept`, rider.token);
        if (r.status >= 500) { stats.serverErrors++; continue; }
        if (r.status !== 200) continue;
        if (!acceptedBy.has(offer.order_id)) {
          acceptedBy.set(offer.order_id, new Set());
          assignLatency.push(Date.now() - readyAt.get(offer.order_id));
          stats.accepted++;
          load++;
          stats.peakLoad = Math.max(stats.peakLoad, load);
          const id = offer.order_id;
          (async () => { // simulate driving: pickup, then delivery
            await sleep(3000);
            await call("POST", `/api/orders/${id}/status`, rider.token, { status: "PICKED_UP" });
            await sleep(3000);
            const d = await call("POST", `/api/orders/${id}/status`, rider.token, { status: "DELIVERED" });
            if (d.status === 200) stats.delivered++;
            load--;
          })();
        }
        acceptedBy.get(offer.order_id).add(rider.id);
      }
    } catch (e) { stats.serverErrors++; }
    await sleep(POLL);
  }
}

const riders = actors.riders.map(riderLoop);
const flows = [];
for (let i = 0; i < ORDERS; i++) {
  flows.push(orderFlow());
  await sleep((SPREAD * 1000) / ORDERS);
}
await Promise.all(flows);
const deadline = Date.now() + 120_000;
while (stats.delivered + stats.flowErrors < ORDERS && Date.now() < deadline) {
  await sleep(2000);
  console.log(`  ready ${stats.ready}, assigned ${stats.accepted}, delivered ${stats.delivered}`);
}
stopRiders = true;
await Promise.allSettled(riders);

const doubles = [...acceptedBy.values()].filter(s => s.size > 1).length;
assignLatency.sort((a, b) => a - b);
const pct = p => assignLatency.length ? (assignLatency[Math.floor(assignLatency.length * p)] / 1000).toFixed(1) + "s" : "-";
console.log("\n=== Result ===");
console.log(`orders created   : ${stats.created}/${ORDERS}`);
console.log(`orders assigned  : ${stats.accepted}`);
console.log(`orders delivered : ${stats.delivered}`);
console.log(`assign time      : median ${pct(0.5)}, p95 ${pct(0.95)}`);
console.log(`peak load a rider carried: ${stats.peakLoad} (capacity ${CAPACITY})`);
console.log(`double assignments: ${doubles}`);
console.log(`server errors    : ${stats.serverErrors}, flow errors: ${stats.flowErrors}`);
const ok = doubles === 0 && stats.peakLoad <= CAPACITY && stats.serverErrors === 0;
console.log(ok ? "SAFETY CHECKS PASSED" : "SAFETY CHECKS FAILED");
process.exit(ok ? 0 : 1);
