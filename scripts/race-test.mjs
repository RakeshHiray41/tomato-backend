import crypto from "node:crypto";
const BASE = process.env.BASE_URL || "http://localhost:8080";
const SECRET = "whsec_aiopen_r2_test";
const sleep = ms => new Promise(r => setTimeout(r, ms));

async function call(method, path, { token, body, headers = {} } = {}) {
  const h = { ...headers };
  if (token) h.Authorization = "Bearer " + token;
  if (body !== undefined) h["Content-Type"] = "application/json";
  const res = await fetch(BASE + path, { method, headers: h,
    body: typeof body === "string" ? body : body && JSON.stringify(body) });
  return { status: res.status, data: await res.json().catch(() => null) };
}
async function ok(method, path, opts) {
  const r = await call(method, path, opts);
  if (r.status >= 300) throw new Error(`${method} ${path} -> ${r.status} ${JSON.stringify(r.data)}`);
  return r.data;
}
async function setup(riders) {
  const near = { lat: +(Math.random() * 100 - 50).toFixed(4), lng: +(Math.random() * 300 - 150).toFixed(4) };
  const a = await ok("POST", "/api/eval/actors",
    { body: { riders, restaurants: 1, customers: 1, near, rider_capacity: 2 } });
  const ping = () => Promise.all(a.riders.map(r =>
    ok("POST", `/api/riders/${r.id}/location`, { token: r.token, body: near })));
  await ping();
  return { ...a, ping };
}
async function readyOrder(a) {
  const rest = a.restaurants[0], cust = a.customers[0];
  const o = await ok("POST", "/api/orders", { token: cust.token,
    headers: { "Idempotency-Key": crypto.randomUUID() },
    body: { restaurantId: rest.id, items: [{ name: "Thali", quantity: 1, price: 100 }] } });
  const body = JSON.stringify({ id: crypto.randomUUID(), type: "payment.succeeded",
    data: { order_id: o.id, amount: 100 } });
  const t = Math.floor(Date.now() / 1000);
  const sig = crypto.createHmac("sha256", SECRET).update(`${t}.${body}`).digest("hex");
  await ok("POST", "/api/payments/webhook", { body, headers: { "X-Signature": `t=${t},v1=${sig}` } });
  for (const status of ["ACCEPTED", "READY"])
    await ok("POST", `/api/orders/${o.id}/status`, { token: rest.token, body: { status } });
  return o.id;
}
const offersOf = async r => (await ok("GET", `/api/riders/${r.id}/offers`, { token: r.token })).offers;
const accept = (r, offer) =>
  call("POST", `/api/riders/${r.id}/offers/${offer}/accept`, { token: r.token });

let failed = 0;
function check(name, pass, info = "") {
  console.log(`${pass ? "PASS" : "FAIL"}  ${name} ${info}`);
  if (!pass) failed++;
}

async function raceTest() {
  console.log("Race test: 5 riders x capacity 2, 15 orders");
  const a = await setup(5);
  const ids = [];
  for (let i = 0; i < 15; i += 5)
    ids.push(...await Promise.all(Array.from({ length: 5 }, () => readyOrder(a))));

  const serverErrors = [];
  const end = Date.now() + 90_000;
  let lastPing = Date.now(), fullAt = null;
  while (Date.now() < end && !(fullAt && Date.now() - fullAt > 10_000)) {
    if (Date.now() - lastPing > 5000) { await a.ping(); lastPing = Date.now(); }
    await Promise.all(a.riders.map(async r => {
      const offers = await offersOf(r);
      // every offer is accepted twice at the same moment
      const results = await Promise.all(offers.flatMap(o => [accept(r, o.offer_id), accept(r, o.offer_id)]));
      serverErrors.push(...results.filter(x => x.status >= 500));
    }));
    const orders = await Promise.all(ids.map(id =>
      ok("GET", `/api/orders/${id}`, { token: a.customers[0].token })));
    const assigned = orders.filter(o => o.riderId);
    if (assigned.length >= 10 && !fullAt) fullAt = Date.now();
    await sleep(500);
  }

  const orders = await Promise.all(ids.map(id =>
    ok("GET", `/api/orders/${id}`, { token: a.customers[0].token })));
  const load = {};
  orders.filter(o => o.riderId).forEach(o => load[o.riderId] = (load[o.riderId] || 0) + 1);
  const total = Object.values(load).reduce((x, y) => x + y, 0);
  check("10 orders assigned", total === 10, `(got ${total})`);
  check("no rider over capacity", Object.values(load).every(n => n <= 2), JSON.stringify(Object.values(load)));
  check("no server errors", serverErrors.length === 0, `(${serverErrors.length})`);
}

async function lateAcceptTest() {
  console.log("Late accept test (about 35 seconds)");
  const a = await setup(1);
  const rider = a.riders[0];
  const id = await readyOrder(a);
  let offers = [];
  for (let i = 0; i < 20 && !offers.length; i++) { await sleep(500); offers = await offersOf(rider); }
  check("offer received", offers.length === 1);
  if (!offers.length) return;
  await sleep(31_000);
  const r = await accept(rider, offers[0].offer_id);
  check("late accept rejected", r.status === 409, `(status ${r.status})`);
  const o = await ok("GET", `/api/orders/${id}`, { token: a.customers[0].token });
  check("order still unassigned", !o.riderId);
}

await raceTest();
await lateAcceptTest();
console.log(failed ? `${failed} check(s) FAILED` : "ALL PASSED");
process.exit(failed ? 1 : 0);
