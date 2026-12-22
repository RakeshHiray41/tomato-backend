import crypto from "node:crypto";
const BASE = process.env.BASE_URL || "http://localhost:8080";
async function call(method, path, token, body, extra = {}) {
  const headers = { "Content-Type": "application/json", ...extra };
  if (token) headers.Authorization = "Bearer " + token;
  const res = await fetch(BASE + path, { method, headers, body: body && JSON.stringify(body) });
  return { status: res.status, data: await res.json().catch(() => null) };
}
let failed = 0;
const check = (n, p) => { console.log(`${p ? "PASS" : "FAIL"}  ${n}`); if (!p) failed++; };

const { data: a } = await call("POST", "/api/eval/actors", null,
  { riders: 0, restaurants: 1, customers: 2, near: { lat: 18.5, lng: 73.8 } });
const [cust, other] = a.customers;
const { data: order } = await call("POST", "/api/orders", cust.token,
  { restaurantId: a.restaurants[0].id, items: [{ name: "Idli", quantity: 1, price: 50 }] },
  { "Idempotency-Key": crypto.randomUUID() });

for (const question of ["Where is my order?", "Why is it late?"]) {
  const r = await call("POST", "/api/support/ask", cust.token, { question });
  console.log(`\nQ: ${question}\nsource: ${r.data?.source}\nA: ${r.data?.answer}`);
  check("status 200", r.status === 200);
  check("real status from database", r.data?.orders?.[0]?.status === "PLACED");
  check("delay reason present", Boolean(r.data?.orders?.[0]?.delay_reason));
}
const blocked = await call("POST", "/api/support/ask", other.token,
  { question: "Where is it?", orderId: order.id });
check("other customer blocked", blocked.status === 403);
console.log(failed ? `${failed} check(s) FAILED` : "ALL PASSED");
process.exit(failed ? 1 : 0);
