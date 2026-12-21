import { describe, it, expect, beforeEach } from "vitest";
import { Ledger } from "../../finance/ledger.js";
import { PayoutEngine, type PayoutConfig } from "../../finance/payout.js";
import { applySettingsPatch, emergencyStop, requestDestinationChange, validateDestination, type SettingsContext } from "../../finance/settings.js";
import { NETWORKS } from "../../finance/types.js";
import { MockChain } from "./mock-chain.js";

const TREASURY = "0x" + "7".repeat(40);
const OWNER = "0x1111111111111111111111111111111111111111";
const OWNER2 = "0x2222222222222222222222222222222222222222";
const U = (n: number) => n * 1_000_000;
const UB = (n: number) => BigInt(n) * 1_000_000n;

let clock = 1_700_000_000_000;
let chain: MockChain, ledger: Ledger, engine: PayoutEngine, ctx: SettingsContext, cfg: PayoutConfig;

function makeEngine() {
  return new PayoutEngine(chain, ledger, cfg, ctx, () => clock);
}
function revenue(amount: number, n = Math.random()) {
  ledger.recordInbound({ txHash: "0x" + Math.floor(n * 1e15).toString(16).padStart(64, "0"), logIndex: 0, blockNumber: 1, from: "0x" + "c".repeat(40), to: TREASURY, amountMicro: amount, status: "revenue", actor: "t" });
}
function enable() {
  applySettingsPatch(ctx, { autoPayoutEnabled: true }, "test");
}

beforeEach(() => {
  clock = 1_700_000_000_000;
  chain = new MockChain(TREASURY);
  chain.setUsdc(TREASURY, UB(10_000));
  chain.setEth(TREASURY, 10n ** 18n);
  ledger = new Ledger(":memory:", { now: () => clock });
  ctx = { ledger, network: "base", treasuryAddress: TREASURY, blockedDestinations: [], destinationDelayMs: 24 * 3600_000, now: () => clock };
  ledger.saveSettings({ ...ledger.getSettings(), approvedDestination: OWNER }, "t", {});
  cfg = { network: "base", usdc: NETWORKS.base.usdc, treasury: TREASURY, confirmations: 1, maxConsecutiveFailures: 3, retryBackoffMs: 300_000, stuckAfterMs: 1_800_000, blockedDestinations: [] };
  engine = makeEngine();
});

describe("financial: payout thresholds and execution", () => {
  it("does nothing while automatic payouts are disabled (default)", async () => {
    revenue(U(1000));
    expect(await engine.runOnce()).toMatchObject({ status: "skipped", reason: "automatic payouts disabled" });
    expect(chain.broadcasts).toHaveLength(0);
  });
  it("does not pay below the $25 minimum", async () => {
    enable();
    revenue(U(31)); // owner share 24.80
    expect(await engine.runOnce()).toMatchObject({ status: "skipped" });
    expect(chain.broadcasts).toHaveLength(0);
  });
  it("pays 80% once the owner share reaches the threshold, records the hash, and updates the ledger", async () => {
    enable();
    revenue(U(100));
    const r1 = await engine.runOnce();
    expect(r1.status).toBe("pending");
    expect(chain.transfersOut()).toBe(1);
    const r2 = await engine.runOnce();
    expect(r2).toMatchObject({ status: "paid", amountMicro: U(80) });
    const s = ledger.summary();
    expect(s.paidToOwnerMicro).toBe(U(80));
    expect(s.distributableMicro).toBe(0);
    expect(s.businessReserveMicro).toBe(U(20));
    const p = ledger.listPayouts()[0];
    expect(p.status).toBe("confirmed");
    expect(p.tx_hash).toMatch(/^0x[0-9a-f]{64}$/);
    expect(p.destination).toBe(OWNER.toLowerCase());
  });
  it("never pays the same profit twice across repeated cycles", async () => {
    enable();
    revenue(U(100));
    for (let i = 0; i < 6; i++) await engine.runOnce();
    expect(chain.transfersOut()).toBe(1);
    expect(ledger.listPayouts()).toHaveLength(1);
  });
  it("does not double pay when two cycles race", async () => {
    enable();
    revenue(U(100));
    await Promise.all([engine.runOnce(), engine.runOnce()]);
    expect(ledger.listPayouts()).toHaveLength(1);
  });
  it("pays only new profit on later cycles", async () => {
    enable();
    revenue(U(100));
    await engine.runOnce(); await engine.runOnce();
    revenue(U(50));
    await engine.runOnce(); await engine.runOnce();
    expect(ledger.summary().paidToOwnerMicro).toBe(U(120));
    expect(chain.transfersOut()).toBe(2);
  });
  it("honours the max single payout and daily limit", async () => {
    enable();
    applySettingsPatch(ctx, { maxSinglePayoutUsdc: "100", dailyPayoutLimitUsdc: "150" }, "t");
    revenue(U(1000)); // owner share 800
    await engine.runOnce(); await engine.runOnce();
    expect(ledger.summary().paidToOwnerMicro).toBe(U(100));
    await engine.runOnce(); await engine.runOnce();
    expect(ledger.summary().paidToOwnerMicro).toBe(U(150));
    await engine.runOnce(); // remaining today = 0
    expect(ledger.listPayouts()).toHaveLength(2);
    clock += 25 * 3600_000; // next day
    await engine.runOnce(); await engine.runOnce();
    expect(ledger.summary().paidToOwnerMicro).toBe(U(250));
  });
  it("deducts expenses and liabilities before computing the payout", async () => {
    enable();
    revenue(U(200));
    ledger.addExpense({ amountMicro: U(100), category: "infra", description: "d", source: "owner" });
    ledger.addLiability({ amountMicro: U(20), description: "owed", actor: "o" });
    await engine.runOnce(); await engine.runOnce();
    expect(ledger.summary().paidToOwnerMicro).toBe(U(64)); // (200-100-20)*0.8
  });
});

describe("financial: payout safety checks", () => {
  it("handles insufficient treasury balance without sending", async () => {
    enable();
    revenue(U(100));
    chain.setUsdc(TREASURY, UB(70)); // needs 80 + reserve 20 + operating min 5
    const r = await engine.runOnce();
    expect(r).toMatchObject({ status: "skipped" });
    expect((r as any).reason).toMatch(/insufficient treasury balance/);
    expect(chain.broadcasts).toHaveLength(0);
    expect(ledger.listPayouts()).toHaveLength(0);
  });
  it("handles insufficient gas without sending", async () => {
    enable();
    revenue(U(100));
    chain.setEth(TREASURY, 1n);
    expect(await engine.runOnce()).toMatchObject({ status: "skipped", reason: "insufficient ETH for gas" });
    expect(chain.broadcasts).toHaveLength(0);
  });
  it("refuses a wrong chain id, a non-canonical USDC address, missing contract code and wrong token metadata", async () => {
    enable(); revenue(U(100));
    chain.chain = 1;
    expect((await engine.runOnce() as any).reason).toMatch(/chain id/);
    chain.chain = 8453; chain.code = undefined;
    expect((await engine.runOnce() as any).reason).toMatch(/no code/);
    chain.code = "0x60"; chain.meta = { symbol: "FAKE", decimals: 6 };
    expect((await engine.runOnce() as any).reason).toMatch(/metadata/);
    chain.meta = { symbol: "USDC", decimals: 6 };
    const bad = new PayoutEngine(chain, ledger, { ...cfg, usdc: "0x" + "e".repeat(40) }, ctx, () => clock);
    expect((await bad.runOnce() as any).reason).toMatch(/canonical/);
    expect(chain.broadcasts).toHaveLength(0);
  });
  it("validates destination addresses", () => {
    expect(() => validateDestination("0x123", "base", TREASURY)).toThrow();
    expect(() => validateDestination("0x" + "0".repeat(40), "base", TREASURY)).toThrow(/burn/);
    expect(() => validateDestination(NETWORKS.base.usdc, "base", TREASURY)).toThrow(/USDC contract/);
    expect(() => validateDestination(TREASURY, "base", TREASURY)).toThrow(/treasury/);
    expect(() => validateDestination(OWNER, "base", TREASURY, [OWNER])).toThrow(/blocked/);
    expect(validateDestination(OWNER, "base", TREASURY)).toBe(OWNER);
  });
  it("refuses to pay when no destination is approved", async () => {
    enable(); revenue(U(100));
    ledger.saveSettings({ ...ledger.getSettings(), approvedDestination: null }, "t", {});
    expect(await engine.runOnce()).toMatchObject({ status: "skipped" });
    expect(chain.broadcasts).toHaveLength(0);
  });
  it("holds payouts during a destination change delay and then switches", async () => {
    enable(); revenue(U(100));
    requestDestinationChange(ctx, OWNER2, "owner");
    expect(ledger.getSettings().approvedDestination).toBe(OWNER); // not yet
    expect((await engine.runOnce() as any).reason).toMatch(/destination change pending/);
    clock += 25 * 3600_000;
    await engine.runOnce(); await engine.runOnce();
    expect(ledger.listPayouts()[0].destination).toBe(OWNER2.toLowerCase());
  });
  it("blocks payouts when paused or emergency-stopped, including via env", async () => {
    enable(); revenue(U(100));
    ledger.saveSettings({ ...ledger.getSettings(), paused: true }, "t", {});
    expect(await engine.runOnce()).toMatchObject({ status: "skipped" });
    ledger.saveSettings({ ...ledger.getSettings(), paused: false }, "t", {});
    emergencyStop(ledger, "owner", "test");
    expect(ledger.getSettings().autoPayoutEnabled).toBe(false);
    expect(() => applySettingsPatch(ctx, { autoPayoutEnabled: true }, "owner")).toThrow(/emergency/);
    expect(chain.broadcasts).toHaveLength(0);
    const envStop = new PayoutEngine(chain, ledger, { ...cfg, envEmergencyStop: () => true }, ctx, () => clock);
    expect(await envStop.runOnce()).toMatchObject({ status: "skipped" });
  });
});

describe("financial: failures, retries and recovery", () => {
  it("a reverted payout is marked failed, not counted as paid, and retried after backoff", async () => {
    enable(); revenue(U(100));
    chain.mode = "revert";
    await engine.runOnce();
    expect(await engine.runOnce()).toMatchObject({ status: "failed" });
    expect(ledger.summary()).toMatchObject({ paidToOwnerMicro: 0, distributableMicro: U(80), failedPayoutsCount: 1 });
    chain.mode = "mine";
    expect((await engine.runOnce() as any).reason).toMatch(/backing off/);
    clock += 301_000;
    await engine.runOnce();
    expect(await engine.runOnce()).toMatchObject({ status: "paid" });
  });
  it("trips the emergency stop after repeated failed payouts", async () => {
    enable(); revenue(U(100));
    chain.mode = "revert";
    for (let i = 0; i < 3; i++) { await engine.runOnce(); await engine.runOnce(); clock += 3_600_000; }
    await engine.runOnce();
    const s = ledger.getSettings();
    expect(s.emergencyStop).toBe(true);
    expect(s.autoPayoutEnabled).toBe(false);
  });
  it("recovers after a crash between signing and broadcast without a second transfer", async () => {
    enable(); revenue(U(100));
    chain.mode = "throw"; // broadcast fails after the signed tx is persisted
    expect(await engine.runOnce()).toMatchObject({ status: "pending" });
    const [row] = ledger.listPayouts();
    expect(row.status).toBe("signed");
    expect(row.raw_tx).toBeTruthy();
    // "restart": brand-new engine instance on the same database
    chain.mode = "mine";
    const restarted = makeEngine();
    await restarted.runOnce();
    expect(await restarted.runOnce()).toMatchObject({ status: "paid" });
    expect(new Set(chain.broadcasts).size).toBe(1); // same raw tx rebroadcast, never a new one
    expect(chain.transfersOut()).toBe(1);
    expect(ledger.summary().paidToOwnerMicro).toBe(U(80));
  });
  it("resumes a reserved-but-unsigned payout after a crash", async () => {
    enable(); revenue(U(100));
    ledger.reservePayout(U(80), OWNER, "crashed-engine");
    const restarted = makeEngine();
    await restarted.runOnce();
    expect(await restarted.runOnce()).toMatchObject({ status: "paid" });
    expect(ledger.listPayouts()).toHaveLength(1);
    expect(chain.transfersOut()).toBe(1);
  });
  it("keeps an unmined payout pending and rebroadcasts the same transaction", async () => {
    enable(); revenue(U(100));
    chain.mode = "hold";
    await engine.runOnce(); await engine.runOnce(); await engine.runOnce();
    expect(ledger.listPayouts()).toHaveLength(1);
    expect(ledger.listPayouts()[0].status).toBe("signed");
    expect(new Set(chain.broadcasts).size).toBe(1);
    expect(ledger.summary().distributableMicro).toBe(0); // reserved while in flight
    expect(ledger.summary().pendingPayoutsMicro).toBe(U(80));
  });
  it("engages the emergency stop if a confirmed receipt does not match the ledger", async () => {
    enable(); revenue(U(100));
    await engine.runOnce();
    const p = ledger.listPayouts()[0];
    chain.receipts.get(p.tx_hash!)!.transfers[0].value = 1n;
    await engine.runOnce();
    expect(ledger.getSettings().emergencyStop).toBe(true);
    expect(ledger.summary().paidToOwnerMicro).toBe(0);
  });
  it("never writes the signer key into the audit log", async () => {
    const key = "0x" + "d".repeat(64);
    const l = new Ledger(":memory:", { secrets: [key], now: () => clock });
    l.audit("t", "x", `rpc error with ${key}`);
    expect(JSON.stringify(l.recentAudit())).not.toContain("dddddddddddddddd");
  });
});
