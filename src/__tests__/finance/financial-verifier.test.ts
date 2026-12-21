import { describe, it, expect, beforeEach } from "vitest";
import { Ledger } from "../../finance/ledger.js";
import { UsdcVerifier } from "../../finance/verifier.js";
import { NETWORKS } from "../../finance/types.js";
import { MockChain } from "./mock-chain.js";

const TREASURY = "0x" + "7".repeat(40);
const CUSTOMER = "0x" + "c".repeat(40);
const AGENT = "0x" + "a".repeat(40);
const U = (n: number) => BigInt(n) * 1_000_000n;

let chain: MockChain, ledger: Ledger, v: UsdcVerifier;
beforeEach(() => {
  chain = new MockChain(TREASURY);
  ledger = new Ledger(":memory:");
  v = new UsdcVerifier(chain, ledger, { network: "base", usdc: NETWORKS.base.usdc, treasury: TREASURY, confirmations: 10, capitalSources: [AGENT] });
});

describe("financial: USDC transaction verification", () => {
  it("credits a confirmed transfer to the treasury against an order as revenue", async () => {
    ledger.createOrder({ id: "ord1", description: "site", amountDueMicro: 100_000_000, createdBy: "owner" });
    const tx = chain.incoming(CUSTOMER, U(100));
    const r = await v.claim(tx, "ord1");
    expect(r).toMatchObject({ ok: true, recorded: 1, creditedMicro: 100_000_000 });
    expect(ledger.summary().grossRevenueMicro).toBe(100_000_000);
    expect(ledger.getOrder("ord1")!.status).toBe("paid");
  });
  it("is idempotent: claiming the same hash twice never double counts", async () => {
    ledger.createOrder({ id: "o", description: "d", amountDueMicro: 1_000_000, createdBy: "owner" });
    const tx = chain.incoming(CUSTOMER, U(5));
    await v.claim(tx, "o");
    const again = await v.claim(tx, "o");
    expect(again).toMatchObject({ ok: true, recorded: 0, duplicates: 1 });
    expect(ledger.summary().grossRevenueMicro).toBe(5_000_000);
  });
  it("rejects reverted transactions and records a failed payment", async () => {
    const tx = chain.incoming(CUSTOMER, U(50), { status: "reverted" });
    expect(await v.claim(tx)).toMatchObject({ ok: false, reason: "transaction reverted" });
    expect(ledger.summary().failedPaymentsCount).toBe(1);
    expect(ledger.summary().grossRevenueMicro).toBe(0);
  });
  it("rejects transfers to a different address", async () => {
    const tx = chain.incoming(CUSTOMER, U(50), { to: "0x" + "9".repeat(40) });
    const r = await v.claim(tx);
    expect(r.ok).toBe(false);
    expect(ledger.summary().verifiedUsdcReceivedMicro).toBe(0);
  });
  it("waits for confirmations", async () => {
    const tx = chain.incoming(CUSTOMER, U(50), { block: chain.head - 2 });
    const r = await v.claim(tx);
    expect(r).toMatchObject({ ok: false });
    expect((r as any).reason).toMatch(/confirmations/);
    expect(ledger.summary().verifiedUsdcReceivedMicro).toBe(0);
  });
  it("rejects malformed hashes, unknown orders and unknown transactions", async () => {
    expect((await v.claim("nope")).ok).toBe(false);
    expect((await v.claim("0x" + "1".repeat(64), "missing")).ok).toBe(false);
    expect(await v.claim("0x" + "1".repeat(64))).toMatchObject({ ok: false, reason: "transaction not found yet" });
  });
  it("rejects a payer that does not match the order's customer address", async () => {
    ledger.createOrder({ id: "o", description: "d", amountDueMicro: 1_000_000, customerAddress: CUSTOMER, createdBy: "owner" });
    const tx = chain.incoming("0x" + "d".repeat(40), U(5));
    expect((await v.claim(tx, "o")).ok).toBe(false);
    expect(ledger.summary().grossRevenueMicro).toBe(0);
  });
  it("treats transfers from the agent wallet as capital, never revenue (no wash revenue)", async () => {
    ledger.createOrder({ id: "o", description: "d", amountDueMicro: 1_000_000, createdBy: "agent" });
    const tx = chain.incoming(AGENT, U(500));
    await v.claim(tx, "o");
    const s = ledger.summary();
    expect(s.grossRevenueMicro).toBe(0);
    expect(s.distributableMicro).toBe(0);
    expect(ledger.listInbound()[0].status).toBe("capital");
  });
  it("is blocked while financial operations are paused", async () => {
    ledger.saveSettings({ ...ledger.getSettings(), paused: true }, "o", {});
    expect((await v.claim(chain.incoming(CUSTOMER, U(5)))).ok).toBe(false);
  });
});

describe("financial: incoming transfer scanner", () => {
  it("records unclassified transfers once, resumes from its cursor and never counts them as profit", async () => {
    process.env.FINANCE_START_BLOCK = "1";
    chain.incoming(CUSTOMER, U(30), { block: 900 });
    chain.incoming(CUSTOMER, U(20), { block: 950 });
    expect((await v.scan()).recorded).toBe(2);
    expect((await v.scan()).recorded).toBe(0);
    expect(Number(ledger.getKV("scan_cursor"))).toBe(chain.head - 9);
    const s = ledger.summary();
    expect(s.verifiedUsdcReceivedMicro).toBe(50_000_000);
    expect(s.unclassifiedMicro).toBe(50_000_000);
    expect(s.distributableMicro).toBe(0);
    delete process.env.FINANCE_START_BLOCK;
  });
  it("lets a later claim attach a scanned transfer to its order exactly once", async () => {
    process.env.FINANCE_START_BLOCK = "1";
    ledger.createOrder({ id: "o", description: "d", amountDueMicro: 1_000_000, createdBy: "owner" });
    const tx = chain.incoming(CUSTOMER, U(10), { block: 900 });
    await v.scan();
    expect(ledger.summary().grossRevenueMicro).toBe(0);
    expect(await v.claim(tx, "o")).toMatchObject({ ok: true, recorded: 1 });
    expect(await v.claim(tx, "o")).toMatchObject({ ok: true, recorded: 0 });
    expect(ledger.summary().grossRevenueMicro).toBe(10_000_000);
    delete process.env.FINANCE_START_BLOCK;
  });
});
