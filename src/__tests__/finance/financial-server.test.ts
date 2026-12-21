import { describe, it, expect, beforeEach, afterEach } from "vitest";
import fs from "fs";
import os from "os";
import path from "path";
import { startFinanceWorker, type WorkerHandle } from "../../finance/worker.js";
import { startFinanceReporter } from "../../finance/agent-reporter.js";
import { MockChain } from "./mock-chain.js";

const KEY = "0x" + "ab".repeat(32);
const OWNER_TOKEN = "owner-token-" + "x".repeat(20);
const AGENT_TOKEN = "agent-token-" + "y".repeat(20);
const OWNER = "0x1111111111111111111111111111111111111111";
const CUSTOMER = "0x" + "c".repeat(40);

let dir: string, w: WorkerHandle | null = null, chain: MockChain;
const envFor = (over: Record<string, string> = {}) => ({
  FINANCE_DB_PATH: path.join(dir, "finance.db"), TREASURY_SIGNER_PRIVATE_KEY: KEY, OWNER_PAYOUT_ADDRESS: OWNER,
  OWNER_DASHBOARD_TOKEN: OWNER_TOKEN, AGENT_API_TOKEN: AGENT_TOKEN, FINANCE_DISABLE_TIMERS: "1", PORT: "0",
  FINANCE_CONFIRMATIONS: "10", ...over,
}) as NodeJS.ProcessEnv;
const boot = async (over: Record<string, string> = {}) => {
  w = await startFinanceWorker(envFor(over), chain);
  return `http://127.0.0.1:${w.port}`;
};
beforeEach(() => { dir = fs.mkdtempSync(path.join(os.tmpdir(), "finw-")); chain = new MockChain("0x0"); });
afterEach(async () => { await w?.stop(); w = null; fs.rmSync(dir, { recursive: true, force: true }); });

async function login(base: string) {
  const r = await fetch(base + "/api/login", { method: "POST", body: JSON.stringify({ token: OWNER_TOKEN }) });
  const j = await r.json() as any;
  return { cookie: r.headers.get("set-cookie")!.split(";")[0], csrf: j.csrf as string };
}
const post = (base: string, p: string, body: unknown, s?: { cookie: string; csrf: string }, headers: Record<string, string> = {}) =>
  fetch(base + p, { method: "POST", body: JSON.stringify(body), headers: { ...(s ? { cookie: s.cookie, "x-csrf-token": s.csrf } : {}), ...headers } });

describe("financial: owner authentication and dashboard API", () => {
  it("serves health and the dashboard page without auth, and state only with a session", async () => {
    const base = await boot();
    expect((await fetch(base + "/healthz")).status).toBe(200);
    const page = await fetch(base + "/");
    expect(page.status).toBe(200);
    expect(page.headers.get("content-security-policy")).toContain("default-src 'none'");
    expect((await fetch(base + "/api/state")).status).toBe(401);
    const s = await login(base);
    const st = await (await fetch(base + "/api/state", { headers: { cookie: s.cookie } })).json() as any;
    expect(st.settings.approvedDestination).toBe(OWNER);
    expect(st.settings.autoPayoutEnabled).toBe(false);
    expect(JSON.stringify(st)).not.toContain(KEY.slice(2, 20));
  });
  it("rejects a wrong token and locks out after repeated failures", async () => {
    const base = await boot();
    for (let i = 0; i < 5; i++) expect((await post(base, "/api/login", { token: "wrong" })).status).toBe(401);
    expect((await post(base, "/api/login", { token: OWNER_TOKEN })).status).toBe(429);
  });
  it("disables owner login when no strong token is configured", async () => {
    const base = await boot({ OWNER_DASHBOARD_TOKEN: "short" });
    expect((await post(base, "/api/login", { token: "short" })).status).toBe(503);
  });
  it("requires CSRF for mutations and the token again for sensitive settings", async () => {
    const base = await boot();
    const s = await login(base);
    expect((await post(base, "/api/pause", {}, { ...s, csrf: "bad" })).status).toBe(403);
    expect((await post(base, "/api/settings", { patch: { autoPayoutEnabled: true } }, s)).status).toBe(403);
    expect(w!.ledger.getSettings().autoPayoutEnabled).toBe(false);
    expect((await post(base, "/api/settings", { patch: { autoPayoutEnabled: true }, stepUpToken: OWNER_TOKEN }, s)).status).toBe(200);
    expect(w!.ledger.getSettings().autoPayoutEnabled).toBe(true);
    expect((await post(base, "/api/settings", { patch: { minPayoutUsdc: "50", ownerAllocationBps: 7000 }, stepUpToken: OWNER_TOKEN }, s)).status).toBe(200);
    expect(w!.ledger.getSettings()).toMatchObject({ minPayoutMicro: 50_000_000, ownerAllocationBps: 7000 });
    expect((await post(base, "/api/settings", { patch: { ownerAllocationBps: 12000 }, stepUpToken: OWNER_TOKEN }, s)).status).toBe(400);
  });
  it("pause, resume and emergency stop work and persist", async () => {
    const base = await boot();
    const s = await login(base);
    await post(base, "/api/pause", {}, s);
    expect(w!.ledger.getSettings().paused).toBe(true);
    expect((await post(base, "/api/resume", {}, s)).status).toBe(403); // needs step-up
    await post(base, "/api/resume", { stepUpToken: OWNER_TOKEN }, s);
    expect(w!.ledger.getSettings().paused).toBe(false);
    await post(base, "/api/emergency-stop", {}, s);
    expect(w!.ledger.getSettings()).toMatchObject({ emergencyStop: true, paused: true, autoPayoutEnabled: false });
    expect((await post(base, "/api/resume", { stepUpToken: OWNER_TOKEN }, s)).status).toBe(409);
    await post(base, "/api/emergency-clear", { stepUpToken: OWNER_TOKEN }, s);
    expect(w!.ledger.getSettings()).toMatchObject({ emergencyStop: false, paused: true, autoPayoutEnabled: false });
  });
  it("stages a payout destination change behind step-up auth and a delay", async () => {
    const base = await boot();
    const s = await login(base);
    const new1 = "0x3333333333333333333333333333333333333333";
    expect((await post(base, "/api/destination", { address: new1 }, s)).status).toBe(403);
    expect((await post(base, "/api/destination", { address: "nope", stepUpToken: OWNER_TOKEN }, s)).status).toBe(400);
    expect((await post(base, "/api/destination", { address: new1, stepUpToken: OWNER_TOKEN }, s)).status).toBe(200);
    const st = w!.ledger.getSettings();
    expect(st.approvedDestination).toBe(OWNER);
    expect(st.pendingDestination).toBe(new1);
    await post(base, "/api/destination/cancel", {}, s);
    expect(w!.ledger.getSettings().pendingDestination).toBeNull();
  });
});

describe("financial: customer claims and agent API", () => {
  it("verifies a customer's payment on-chain through the public claim endpoint", async () => {
    chain = new MockChain((await import("../../finance/chain.js")).addressForKey(KEY));
    const base = await boot();
    const s = await login(base);
    const o = await (await post(base, "/api/orders", { amountUsdc: "40", description: "landing page" }, s)).json() as any;
    const tx = chain.incoming(CUSTOMER, 40_000_000n);
    const r = await post(base, "/api/payments/claim", { txHash: tx, orderId: o.id });
    expect(r.status).toBe(200);
    expect(w!.ledger.summary().grossRevenueMicro).toBe(40_000_000);
    const bad = await post(base, "/api/payments/claim", { txHash: "0x" + "9".repeat(64), orderId: o.id });
    expect(bad.status).toBe(422);
  });
  it("agent token can post status, orders and capped expenses but cannot change settings or payouts", async () => {
    const base = await boot();
    const H = { authorization: `Bearer ${AGENT_TOKEN}` };
    expect((await post(base, "/api/agent/status", { state: "running" })).status).toBe(401);
    expect((await post(base, "/api/agent/status", { state: "running", name: "bot", creditsCents: 500, turns: 3 }, undefined, H)).status).toBe(200);
    expect((await post(base, "/api/agent/orders", { amountUsdc: "10", description: "bot job" }, undefined, H)).status).toBe(200);
    expect((await post(base, "/api/agent/expenses", { amountUsdc: "15", category: "api", description: "x" }, undefined, H)).status).toBe(200);
    expect((await post(base, "/api/agent/expenses", { amountUsdc: "10", category: "api", description: "x" }, undefined, H)).status).toBe(409);
    expect((await post(base, "/api/settings", { patch: { autoPayoutEnabled: true } }, undefined, H)).status).toBe(401);
    expect((await post(base, "/api/destination", { address: OWNER }, undefined, H)).status).toBe(401);
    const s = await login(base);
    const st = await (await fetch(base + "/api/state", { headers: { cookie: s.cookie } })).json() as any;
    expect(st.agent).toMatchObject({ state: "running", name: "bot" });
  });
  it("agent writes are refused while paused", async () => {
    const base = await boot();
    const s = await login(base);
    await post(base, "/api/pause", {}, s);
    const H = { authorization: `Bearer ${AGENT_TOKEN}` };
    expect((await post(base, "/api/agent/orders", { amountUsdc: "10", description: "x" }, undefined, H)).status).toBe(409);
  });
  it("agent reporter is disabled without configuration and posts status when configured", async () => {
    expect(startFinanceReporter(() => ({} as any), {} as any)).toBeNull();
    const base = await boot();
    const rep = startFinanceReporter(() => ({ state: "sleeping", name: "n", address: "0xabc", creditsCents: 1, turns: 2, version: "t" }), { FINANCE_API_URL: base, AGENT_API_TOKEN: AGENT_TOKEN } as any, 50);
    await new Promise((r) => setTimeout(r, 5_500));
    rep!.stop();
    expect(JSON.parse(w!.ledger.getKV("agent_status")!).state).toBe("sleeping");
  }, 15_000);
});

describe("financial: restart recovery", () => {
  it("keeps ledger, settings and in-flight payout state across a worker restart", async () => {
    const treasury = (await import("../../finance/chain.js")).addressForKey(KEY);
    chain = new MockChain(treasury);
    chain.setUsdc(treasury, 10_000_000_000n);
    chain.setEth(treasury, 10n ** 18n);
    let base = await boot();
    let s = await login(base);
    await post(base, "/api/settings", { patch: { autoPayoutEnabled: true }, stepUpToken: OWNER_TOKEN }, s);
    const o = await (await post(base, "/api/orders", { amountUsdc: "100", description: "job" }, s)).json() as any;
    await post(base, "/api/payments/claim", { txHash: chain.incoming(CUSTOMER, 100_000_000n), orderId: o.id });
    chain.mode = "hold"; // payout is signed and broadcast but not yet mined when the process dies
    await w!.runPayoutCycle();
    expect(w!.ledger.listPayouts()[0].status).toBe("signed");
    await w!.stop(); w = null;

    chain.mode = "mine";
    base = await boot(); // new process, same volume
    expect(w!.ledger.summary().grossRevenueMicro).toBe(100_000_000);
    expect(w!.ledger.getSettings().autoPayoutEnabled).toBe(true);
    await w!.runPayoutCycle();
    chain.head += 5; // blocks pass: the rebroadcast transaction gets its confirmations
    await w!.runPayoutCycle();
    expect(w!.ledger.summary().paidToOwnerMicro).toBe(80_000_000);
    expect(new Set(chain.broadcasts).size).toBe(1);
    expect(chain.transfersOut()).toBe(1);
    s = await login(base);
    expect((await post(base, "/api/payments/claim", { txHash: [...chain.receipts.keys()][0], orderId: o.id })).status).toBe(200); // duplicate stays harmless
    expect(w!.ledger.summary().grossRevenueMicro).toBe(100_000_000);
  });
  it("starts watch-only without a signer and refuses to start without any treasury address", async () => {
    const base = await boot({ TREASURY_SIGNER_PRIVATE_KEY: "", FINANCE_TREASURY_ADDRESS: "0x" + "5".repeat(40) });
    expect(w!.engine).toBeNull();
    expect((await fetch(base + "/healthz")).status).toBe(200);
    await w!.stop(); w = null;
    await expect(startFinanceWorker(envFor({ TREASURY_SIGNER_PRIVATE_KEY: "" }), chain)).rejects.toThrow(/TREASURY/);
    await expect(startFinanceWorker(envFor({ TREASURY_SIGNER_PRIVATE_KEY: "0x1234" }), chain)).rejects.toThrow(/64 hex/);
  });
});
