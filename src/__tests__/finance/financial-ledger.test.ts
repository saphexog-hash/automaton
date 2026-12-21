import { describe, it, expect, afterEach } from "vitest";
import fs from "fs";
import os from "os";
import path from "path";
import { computeSummary } from "../../finance/accounting.js";
import { Ledger } from "../../finance/ledger.js";
import { toMicro, fmtUsdc } from "../../finance/types.js";

const U = (n: number) => n * 1_000_000;
const tmp: string[] = [];
const dbFile = () => { const d = fs.mkdtempSync(path.join(os.tmpdir(), "fin-")); tmp.push(d); return path.join(d, "finance.db"); };
afterEach(() => { tmp.splice(0).forEach((d) => fs.rmSync(d, { recursive: true, force: true })); });

const base = { revenueMicro: 0, verifiedReceivedMicro: 0, unclassifiedMicro: 0, refundsMicro: 0, expensesMicro: 0, openLiabilitiesMicro: 0, paidToOwnerMicro: 0, pendingPayoutsMicro: 0, failedPayoutsCount: 0, failedPaymentsCount: 0, ownerAllocationBps: 8000 };

describe("financial: profit calculation", () => {
  it("splits net profit 80/20 after expenses, refunds and liabilities", () => {
    const s = computeSummary({ ...base, revenueMicro: U(1000), expensesMicro: U(100), refundsMicro: U(50), openLiabilitiesMicro: U(50) });
    expect(s.netProfitMicro).toBe(U(800));
    expect(s.ownerEntitlementMicro).toBe(U(640));
    expect(s.businessReserveMicro).toBe(U(160));
    expect(s.distributableMicro).toBe(U(640));
  });
  it("never goes negative and deducts paid and pending payouts", () => {
    expect(computeSummary({ ...base, revenueMicro: U(10), expensesMicro: U(50) }).distributableMicro).toBe(0);
    const s = computeSummary({ ...base, revenueMicro: U(1000), paidToOwnerMicro: U(500), pendingPayoutsMicro: U(100) });
    expect(s.distributableMicro).toBe(U(200));
  });
  it("rounds the owner share down so the owner is never overpaid", () => {
    const s = computeSummary({ ...base, revenueMicro: 3 });
    expect(s.ownerEntitlementMicro).toBe(2);
    expect(s.businessReserveMicro).toBe(1);
  });
  it("rejects an invalid allocation", () => {
    expect(() => computeSummary({ ...base, ownerAllocationBps: 10_001 })).toThrow();
  });
  it("parses and formats USDC without float error", () => {
    expect(toMicro("0.1")).toBe(100_000);
    expect(toMicro("25")).toBe(25_000_000);
    expect(() => toMicro("1.0000001")).toThrow();
    expect(() => toMicro("-1")).toThrow();
    expect(fmtUsdc(25_000_001)).toBe("25.000001");
  });
});

describe("financial: revenue ledger", () => {
  const rec = (l: Ledger, over: any = {}) => l.recordInbound({ txHash: "0x" + "a".repeat(64), logIndex: 1, blockNumber: 5, from: "0x" + "1".repeat(40), to: "0x" + "2".repeat(40), amountMicro: U(10), status: "revenue", actor: "t", ...over });

  it("counts only verified revenue; unclassified inbound is not profit", () => {
    const l = new Ledger(":memory:");
    rec(l, { status: "unclassified", logIndex: 1 });
    rec(l, { status: "revenue", logIndex: 2, amountMicro: U(40) });
    const s = l.summary();
    expect(s.grossRevenueMicro).toBe(U(40));
    expect(s.unclassifiedMicro).toBe(U(10));
    expect(s.verifiedUsdcReceivedMicro).toBe(U(50));
    expect(s.distributableMicro).toBe(U(32));
  });
  it("prevents duplicate transaction processing", () => {
    const l = new Ledger(":memory:");
    expect(rec(l)).toBe(true);
    expect(rec(l)).toBe(false);
    expect(rec(l, { txHash: ("0x" + "A".repeat(64)) })).toBe(false); // case-insensitive
    expect(l.summary().grossRevenueMicro).toBe(U(10));
  });
  it("tracks expenses, voids, refunds and liabilities", () => {
    const l = new Ledger(":memory:");
    rec(l, { amountMicro: U(100) });
    const e = l.addExpense({ amountMicro: U(10), category: "infra", description: "x", source: "owner" });
    const r = l.addRefund({ amountMicro: U(20), status: "pending", actor: "o" });
    l.addLiability({ amountMicro: U(5), description: "y", actor: "o" });
    expect(l.summary().netProfitMicro).toBe(U(65)); // pending refund counts as liability
    l.markRefundPaid(r, undefined, "o");
    expect(l.summary().refundsMicro).toBe(U(20));
    l.voidExpense(e, "o");
    expect(l.summary().expensesMicro).toBe(0);
    expect(() => l.voidExpense(e, "o")).toThrow();
  });
  it("caps agent-submitted expenses per day", () => {
    const l = new Ledger(":memory:");
    l.addExpense({ amountMicro: U(15), category: "c", description: "d", source: "agent", agentDailyCapMicro: U(20) });
    expect(() => l.addExpense({ amountMicro: U(6), category: "c", description: "d", source: "agent", agentDailyCapMicro: U(20) })).toThrow(/cap/);
  });
  it("only ever lowers revenue on reclassification", () => {
    const l = new Ledger(":memory:");
    rec(l, { status: "unclassified" });
    const id = l.listInbound()[0].id;
    l.classifyInbound(id, "revenue", "o");
    expect(() => l.classifyInbound(id, "revenue", "o")).toThrow();
    l.classifyInbound(id, "capital", "o");
    expect(() => l.classifyInbound(id, "revenue", "o")).toThrow(/final/);
  });
});

describe("financial: database persistence and audit", () => {
  it("survives close and reopen (restart / redeploy on a volume)", () => {
    const f = dbFile();
    const a = new Ledger(f);
    a.recordInbound({ txHash: "0x" + "b".repeat(64), logIndex: 0, blockNumber: 1, from: "0x" + "1".repeat(40), to: "0x" + "2".repeat(40), amountMicro: U(77), status: "revenue", actor: "t" });
    a.saveSettings({ ...a.getSettings(), ownerAllocationBps: 7000 }, "o", {});
    a.close();
    const b = new Ledger(f);
    expect(b.summary().grossRevenueMicro).toBe(U(77));
    expect(b.getSettings().ownerAllocationBps).toBe(7000);
    expect(b.recordInbound({ txHash: "0x" + "b".repeat(64), logIndex: 0, blockNumber: 1, from: "0x" + "1".repeat(40), to: "0x" + "2".repeat(40), amountMicro: U(77), status: "revenue", actor: "t" })).toBe(false);
    b.close();
  });
  it("hash-chains the audit log and detects tampering", () => {
    const l = new Ledger(":memory:");
    l.audit("a", "x", { n: 1 }); l.audit("a", "y", { n: 2 });
    expect(l.verifyAuditChain().ok).toBe(true);
    l.db.prepare("UPDATE audit SET detail='{\"n\":99}' WHERE id=1").run();
    expect(l.verifyAuditChain().ok).toBe(false);
  });
  it("redacts secrets from audit entries and stored errors", () => {
    const key = "0x" + "c".repeat(64);
    const l = new Ledger(":memory:", { secrets: [key] });
    l.audit("a", "boom", `failed with key ${key} and ${key.slice(2)}`);
    const row = l.recentAudit(1)[0];
    expect(row.detail).not.toContain("cccccccc");
    expect(row.detail).toContain("[REDACTED]");
  });
});
