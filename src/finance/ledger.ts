/**
 * Persistent revenue ledger (SQLite, WAL).
 *
 * Own database file, never the agent's state.db. Every mutation that touches
 * money writes an audit row; the audit log is hash-chained so tampering is detectable.
 */
import Database from "better-sqlite3";
import type BetterSqlite3 from "better-sqlite3";
import crypto from "crypto";
import fs from "fs";
import path from "path";
import { computeSummary } from "./accounting.js";
import {
  DEFAULT_SETTINGS,
  FinanceError,
  type FinanceSettings,
  type FinanceSummary,
  type InboundStatus,
  type PayoutStatus,
} from "./types.js";

const SCHEMA = `
CREATE TABLE IF NOT EXISTS kv (key TEXT PRIMARY KEY, value TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS inbound (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  tx_hash TEXT NOT NULL, log_index INTEGER NOT NULL, block_number INTEGER NOT NULL,
  from_addr TEXT NOT NULL, to_addr TEXT NOT NULL, amount_micro INTEGER NOT NULL CHECK (amount_micro > 0),
  status TEXT NOT NULL DEFAULT 'unclassified', order_id TEXT, classified_by TEXT,
  recorded_at INTEGER NOT NULL,
  UNIQUE (tx_hash, log_index)
);
CREATE TABLE IF NOT EXISTS failed_payments (
  id INTEGER PRIMARY KEY AUTOINCREMENT, tx_hash TEXT, order_id TEXT, reason TEXT NOT NULL, created_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS orders (
  id TEXT PRIMARY KEY, description TEXT NOT NULL, amount_due_micro INTEGER NOT NULL CHECK (amount_due_micro > 0),
  customer_address TEXT, status TEXT NOT NULL DEFAULT 'open', created_by TEXT NOT NULL, created_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS expenses (
  id INTEGER PRIMARY KEY AUTOINCREMENT, amount_micro INTEGER NOT NULL CHECK (amount_micro > 0),
  category TEXT NOT NULL, description TEXT NOT NULL, source TEXT NOT NULL, voided INTEGER NOT NULL DEFAULT 0,
  created_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS refunds (
  id INTEGER PRIMARY KEY AUTOINCREMENT, amount_micro INTEGER NOT NULL CHECK (amount_micro > 0),
  order_id TEXT, tx_hash TEXT, status TEXT NOT NULL DEFAULT 'pending', note TEXT, created_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS liabilities (
  id INTEGER PRIMARY KEY AUTOINCREMENT, amount_micro INTEGER NOT NULL CHECK (amount_micro > 0),
  description TEXT NOT NULL, status TEXT NOT NULL DEFAULT 'open', created_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS payouts (
  id INTEGER PRIMARY KEY AUTOINCREMENT, idempotency_key TEXT NOT NULL UNIQUE,
  amount_micro INTEGER NOT NULL CHECK (amount_micro > 0), destination TEXT NOT NULL,
  status TEXT NOT NULL, tx_hash TEXT, raw_tx TEXT, nonce INTEGER, attempts INTEGER NOT NULL DEFAULT 0,
  error TEXT, next_attempt_at INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS audit (
  id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER NOT NULL, actor TEXT NOT NULL, action TEXT NOT NULL,
  detail TEXT NOT NULL, prev_hash TEXT NOT NULL, hash TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_inbound_status ON inbound(status);
CREATE INDEX IF NOT EXISTS idx_payouts_status ON payouts(status);
`;

export interface InboundRow {
  id: number; tx_hash: string; log_index: number; block_number: number; from_addr: string; to_addr: string;
  amount_micro: number; status: InboundStatus; order_id: string | null; classified_by: string | null; recorded_at: number;
}
export interface PayoutRow {
  id: number; idempotency_key: string; amount_micro: number; destination: string; status: PayoutStatus;
  tx_hash: string | null; raw_tx: string | null; nonce: number | null; attempts: number; error: string | null;
  next_attempt_at: number; created_at: number; updated_at: number;
}
export interface OrderRow {
  id: string; description: string; amount_due_micro: number; customer_address: string | null;
  status: "open" | "partial" | "paid" | "cancelled"; created_by: string; created_at: number;
}

export interface LedgerOptions {
  now?: () => number;
  /** Strings that must never reach the audit log or error messages (e.g. the signer key). */
  secrets?: string[];
}

export class Ledger {
  readonly db: BetterSqlite3.Database;
  private now: () => number;
  private secrets: string[];

  constructor(dbPath: string, opts: LedgerOptions = {}) {
    if (dbPath !== ":memory:") fs.mkdirSync(path.dirname(dbPath), { recursive: true, mode: 0o700 });
    this.db = new Database(dbPath);
    this.db.pragma("journal_mode = WAL");
    this.db.pragma("synchronous = FULL");
    this.db.pragma("foreign_keys = ON");
    this.db.exec(SCHEMA);
    this.now = opts.now ?? Date.now;
    this.secrets = (opts.secrets ?? []).filter((s) => s && s.length >= 8);
  }

  close(): void {
    this.db.close();
  }

  redact(text: string): string {
    let out = text;
    for (const s of this.secrets) {
      out = out.split(s).join("[REDACTED]");
      if (s.startsWith("0x")) out = out.split(s.slice(2)).join("[REDACTED]");
    }
    return out;
  }

  // ── Settings ────────────────────────────────────────────────

  getSettings(): FinanceSettings {
    const row = this.db.prepare("SELECT value FROM kv WHERE key='settings'").get() as { value: string } | undefined;
    return { ...DEFAULT_SETTINGS, ...(row ? JSON.parse(row.value) : {}) };
  }

  /** Persist settings. Callers are responsible for validation (see settings.ts). */
  saveSettings(next: FinanceSettings, actor: string, detail: Record<string, unknown>): void {
    this.db.transaction(() => {
      this.db.prepare("INSERT INTO kv(key,value) VALUES('settings',?) ON CONFLICT(key) DO UPDATE SET value=excluded.value").run(JSON.stringify(next));
      this.audit(actor, "settings.update", detail);
    })();
  }

  getKV(key: string): string | undefined {
    return (this.db.prepare("SELECT value FROM kv WHERE key=?").get(key) as { value: string } | undefined)?.value;
  }
  setKV(key: string, value: string): void {
    this.db.prepare("INSERT INTO kv(key,value) VALUES(?,?) ON CONFLICT(key) DO UPDATE SET value=excluded.value").run(key, value);
  }

  // ── Audit (hash chained, append only) ───────────────────────

  audit(actor: string, action: string, detail: Record<string, unknown> | string = {}): void {
    const text = this.redact(typeof detail === "string" ? detail : JSON.stringify(detail));
    const last = this.db.prepare("SELECT hash FROM audit ORDER BY id DESC LIMIT 1").get() as { hash: string } | undefined;
    const prev = last?.hash ?? "GENESIS";
    const ts = this.now();
    const hash = crypto.createHash("sha256").update(`${prev}|${ts}|${actor}|${action}|${text}`).digest("hex");
    this.db.prepare("INSERT INTO audit(ts,actor,action,detail,prev_hash,hash) VALUES(?,?,?,?,?,?)").run(ts, actor, action, text, prev, hash);
  }

  verifyAuditChain(): { ok: boolean; brokenAt?: number } {
    const rows = this.db.prepare("SELECT * FROM audit ORDER BY id ASC").all() as any[];
    let prev = "GENESIS";
    for (const r of rows) {
      const expect = crypto.createHash("sha256").update(`${prev}|${r.ts}|${r.actor}|${r.action}|${r.detail}`).digest("hex");
      if (r.prev_hash !== prev || r.hash !== expect) return { ok: false, brokenAt: r.id };
      prev = r.hash;
    }
    return { ok: true };
  }

  recentAudit(limit = 100): any[] {
    return this.db.prepare("SELECT id,ts,actor,action,detail FROM audit ORDER BY id DESC LIMIT ?").all(limit);
  }

  // ── Inbound transfers ───────────────────────────────────────

  /** Insert a verified inbound transfer. Returns false when (txHash, logIndex) was already recorded. */
  recordInbound(t: {
    txHash: string; logIndex: number; blockNumber: number; from: string; to: string; amountMicro: number;
    status: InboundStatus; orderId?: string | null; actor: string;
  }): boolean {
    if (!Number.isSafeInteger(t.amountMicro) || t.amountMicro <= 0) throw new FinanceError("invalid amount");
    return this.db.transaction(() => {
      const res = this.db
        .prepare(
          "INSERT OR IGNORE INTO inbound(tx_hash,log_index,block_number,from_addr,to_addr,amount_micro,status,order_id,classified_by,recorded_at) VALUES(?,?,?,?,?,?,?,?,?,?)",
        )
        .run(t.txHash.toLowerCase(), t.logIndex, t.blockNumber, t.from.toLowerCase(), t.to.toLowerCase(), t.amountMicro, t.status, t.orderId ?? null, t.status === "unclassified" ? null : t.actor, this.now());
      if (res.changes === 0) return false;
      this.audit(t.actor, "inbound.recorded", { txHash: t.txHash, logIndex: t.logIndex, amountMicro: t.amountMicro, status: t.status, orderId: t.orderId ?? null });
      if (t.orderId) this.refreshOrderStatus(t.orderId);
      return true;
    })();
  }

  getInbound(txHash: string, logIndex: number): InboundRow | undefined {
    return this.db.prepare("SELECT * FROM inbound WHERE tx_hash=? AND log_index=?").get(txHash.toLowerCase(), logIndex) as InboundRow | undefined;
  }

  listInbound(limit = 200): InboundRow[] {
    return this.db.prepare("SELECT * FROM inbound ORDER BY id DESC LIMIT ?").all(limit) as InboundRow[];
  }

  /**
   * Owner classification. Unclassified/rejected can become anything; revenue can only be
   * moved DOWN to capital or rejected (never grows profit); capital is final.
   */
  classifyInbound(id: number, status: Exclude<InboundStatus, "unclassified">, actor: string): void {
    this.db.transaction(() => {
      const row = this.db.prepare("SELECT * FROM inbound WHERE id=?").get(id) as InboundRow | undefined;
      if (!row) throw new FinanceError("inbound transfer not found", 404);
      if (row.status === "capital") throw new FinanceError("capital deposits are final", 409);
      if (row.status === "revenue" && status === "revenue") throw new FinanceError("already revenue", 409);
      this.db.prepare("UPDATE inbound SET status=?, classified_by=? WHERE id=?").run(status, actor, id);
      this.audit(actor, "inbound.classified", { id, status, amountMicro: row.amount_micro });
      if (row.order_id) this.refreshOrderStatus(row.order_id);
    })();
  }

  /** Attach a previously unclassified transfer to an order (counts as revenue). */
  attachInboundToOrder(txHash: string, logIndex: number, orderId: string, actor: string): boolean {
    return this.db.transaction(() => {
      const r = this.db.prepare("UPDATE inbound SET status='revenue', order_id=?, classified_by=? WHERE tx_hash=? AND log_index=? AND status='unclassified'")
        .run(orderId, actor, txHash.toLowerCase(), logIndex);
      if (r.changes === 0) return false;
      this.audit(actor, "inbound.attached", { txHash, logIndex, orderId });
      this.refreshOrderStatus(orderId);
      return true;
    })();
  }

  recordFailedPayment(txHash: string | null, orderId: string | null, reason: string): void {
    this.db.prepare("INSERT INTO failed_payments(tx_hash,order_id,reason,created_at) VALUES(?,?,?,?)").run(txHash?.toLowerCase() ?? null, orderId, this.redact(reason).slice(0, 500), this.now());
    this.audit("system", "payment.failed", { txHash, orderId, reason });
  }

  listFailedPayments(limit = 100): any[] {
    return this.db.prepare("SELECT * FROM failed_payments ORDER BY id DESC LIMIT ?").all(limit);
  }

  // ── Orders ──────────────────────────────────────────────────

  createOrder(o: { id: string; description: string; amountDueMicro: number; customerAddress?: string | null; createdBy: string }): void {
    this.db.transaction(() => {
      this.db.prepare("INSERT INTO orders(id,description,amount_due_micro,customer_address,created_by,created_at) VALUES(?,?,?,?,?,?)")
        .run(o.id, o.description.slice(0, 500), o.amountDueMicro, o.customerAddress?.toLowerCase() ?? null, o.createdBy, this.now());
      this.audit(o.createdBy, "order.created", { id: o.id, amountDueMicro: o.amountDueMicro });
    })();
  }

  getOrder(id: string): OrderRow | undefined {
    return this.db.prepare("SELECT * FROM orders WHERE id=?").get(id) as OrderRow | undefined;
  }

  listOrders(limit = 100): OrderRow[] {
    return this.db.prepare("SELECT * FROM orders ORDER BY created_at DESC LIMIT ?").all(limit) as OrderRow[];
  }

  private refreshOrderStatus(orderId: string): void {
    const o = this.getOrder(orderId);
    if (!o || o.status === "cancelled") return;
    const paid = (this.db.prepare("SELECT COALESCE(SUM(amount_micro),0) s FROM inbound WHERE order_id=? AND status='revenue'").get(orderId) as { s: number }).s;
    const status = paid >= o.amount_due_micro ? "paid" : paid > 0 ? "partial" : "open";
    this.db.prepare("UPDATE orders SET status=? WHERE id=?").run(status, orderId);
  }

  // ── Expenses, refunds, liabilities ──────────────────────────

  addExpense(e: { amountMicro: number; category: string; description: string; source: "owner" | "agent"; agentDailyCapMicro?: number }): number {
    return this.db.transaction(() => {
      if (e.source === "agent") {
        const since = this.now() - 24 * 3600_000;
        const used = (this.db.prepare("SELECT COALESCE(SUM(amount_micro),0) s FROM expenses WHERE source='agent' AND voided=0 AND created_at>=?").get(since) as { s: number }).s;
        if (used + e.amountMicro > (e.agentDailyCapMicro ?? 0)) throw new FinanceError("agent expense daily cap exceeded", 409);
      }
      const res = this.db.prepare("INSERT INTO expenses(amount_micro,category,description,source,created_at) VALUES(?,?,?,?,?)")
        .run(e.amountMicro, e.category.slice(0, 60), e.description.slice(0, 500), e.source, this.now());
      this.audit(e.source, "expense.added", { id: res.lastInsertRowid, amountMicro: e.amountMicro, category: e.category });
      return Number(res.lastInsertRowid);
    })();
  }

  voidExpense(id: number, actor: string): void {
    this.db.transaction(() => {
      const r = this.db.prepare("UPDATE expenses SET voided=1 WHERE id=? AND voided=0").run(id);
      if (r.changes === 0) throw new FinanceError("expense not found or already voided", 404);
      this.audit(actor, "expense.voided", { id });
    })();
  }

  listExpenses(limit = 100): any[] {
    return this.db.prepare("SELECT * FROM expenses ORDER BY id DESC LIMIT ?").all(limit);
  }

  addRefund(r: { amountMicro: number; orderId?: string; txHash?: string; status: "pending" | "paid"; note?: string; actor: string }): number {
    return this.db.transaction(() => {
      const res = this.db.prepare("INSERT INTO refunds(amount_micro,order_id,tx_hash,status,note,created_at) VALUES(?,?,?,?,?,?)")
        .run(r.amountMicro, r.orderId ?? null, r.txHash?.toLowerCase() ?? null, r.status, r.note?.slice(0, 300) ?? null, this.now());
      this.audit(r.actor, "refund.added", { id: res.lastInsertRowid, amountMicro: r.amountMicro, status: r.status });
      return Number(res.lastInsertRowid);
    })();
  }

  markRefundPaid(id: number, txHash: string | undefined, actor: string): void {
    this.db.transaction(() => {
      const r = this.db.prepare("UPDATE refunds SET status='paid', tx_hash=COALESCE(?,tx_hash) WHERE id=? AND status='pending'").run(txHash?.toLowerCase() ?? null, id);
      if (r.changes === 0) throw new FinanceError("refund not found or not pending", 404);
      this.audit(actor, "refund.paid", { id, txHash });
    })();
  }

  listRefunds(limit = 100): any[] {
    return this.db.prepare("SELECT * FROM refunds ORDER BY id DESC LIMIT ?").all(limit);
  }

  addLiability(l: { amountMicro: number; description: string; actor: string }): number {
    return this.db.transaction(() => {
      const res = this.db.prepare("INSERT INTO liabilities(amount_micro,description,created_at) VALUES(?,?,?)").run(l.amountMicro, l.description.slice(0, 300), this.now());
      this.audit(l.actor, "liability.added", { id: res.lastInsertRowid, amountMicro: l.amountMicro });
      return Number(res.lastInsertRowid);
    })();
  }

  settleLiability(id: number, actor: string): void {
    this.db.transaction(() => {
      const r = this.db.prepare("UPDATE liabilities SET status='settled' WHERE id=? AND status='open'").run(id);
      if (r.changes === 0) throw new FinanceError("liability not found or already settled", 404);
      this.audit(actor, "liability.settled", { id });
    })();
  }

  listLiabilities(limit = 100): any[] {
    return this.db.prepare("SELECT * FROM liabilities ORDER BY id DESC LIMIT ?").all(limit);
  }

  // ── Summary ─────────────────────────────────────────────────

  summary(): FinanceSummary {
    const settings = this.getSettings();
    const sum = (sql: string, ...args: unknown[]) => (this.db.prepare(sql).get(...args) as { s: number }).s;
    const cnt = (sql: string) => (this.db.prepare(sql).get() as { c: number }).c;
    const autoRevenue = settings.autoClassifyRevenue;
    const revenue = sum("SELECT COALESCE(SUM(amount_micro),0) s FROM inbound WHERE status='revenue'") +
      (autoRevenue ? sum("SELECT COALESCE(SUM(amount_micro),0) s FROM inbound WHERE status='unclassified'") : 0);
    return computeSummary({
      revenueMicro: revenue,
      verifiedReceivedMicro: sum("SELECT COALESCE(SUM(amount_micro),0) s FROM inbound WHERE status!='rejected'"),
      unclassifiedMicro: autoRevenue ? 0 : sum("SELECT COALESCE(SUM(amount_micro),0) s FROM inbound WHERE status='unclassified'"),
      refundsMicro: sum("SELECT COALESCE(SUM(amount_micro),0) s FROM refunds WHERE status='paid'"),
      expensesMicro: sum("SELECT COALESCE(SUM(amount_micro),0) s FROM expenses WHERE voided=0"),
      openLiabilitiesMicro:
        sum("SELECT COALESCE(SUM(amount_micro),0) s FROM liabilities WHERE status='open'") +
        sum("SELECT COALESCE(SUM(amount_micro),0) s FROM refunds WHERE status='pending'"),
      paidToOwnerMicro: sum("SELECT COALESCE(SUM(amount_micro),0) s FROM payouts WHERE status='confirmed'"),
      pendingPayoutsMicro: sum("SELECT COALESCE(SUM(amount_micro),0) s FROM payouts WHERE status IN ('pending','signed')"),
      failedPayoutsCount: cnt("SELECT COUNT(*) c FROM payouts WHERE status='failed'"),
      failedPaymentsCount: cnt("SELECT COUNT(*) c FROM failed_payments"),
      ownerAllocationBps: settings.ownerAllocationBps,
    });
  }

  // ── Payouts ─────────────────────────────────────────────────

  inFlightPayout(): PayoutRow | undefined {
    return this.db.prepare("SELECT * FROM payouts WHERE status IN ('pending','signed') ORDER BY id LIMIT 1").get() as PayoutRow | undefined;
  }

  listPayouts(limit = 100): PayoutRow[] {
    return this.db.prepare("SELECT * FROM payouts ORDER BY id DESC LIMIT ?").all(limit) as PayoutRow[];
  }

  paidInWindow(windowMs: number): number {
    const since = this.now() - windowMs;
    return (this.db.prepare("SELECT COALESCE(SUM(amount_micro),0) s FROM payouts WHERE status IN ('pending','signed','confirmed') AND created_at>=?").get(since) as { s: number }).s;
  }

  consecutiveFailedPayouts(): number {
    const rows = this.db.prepare("SELECT status FROM payouts WHERE status IN ('confirmed','failed') ORDER BY id DESC LIMIT 10").all() as { status: string }[];
    let n = 0;
    for (const r of rows) { if (r.status === "failed") n++; else break; }
    return n;
  }

  lastFailedPayoutAt(): number {
    return (this.db.prepare("SELECT COALESCE(MAX(updated_at),0) t FROM payouts WHERE status='failed'").get() as { t: number }).t;
  }

  /**
   * Atomically reserve a payout. Fails (returns null) when another payout is in flight
   * or when the amount exceeds the currently distributable profit — so two concurrent
   * callers can never both pay the same profit.
   */
  reservePayout(amountMicro: number, destination: string, actor: string): PayoutRow | null {
    return this.db.transaction(() => {
      if (this.inFlightPayout()) return null;
      if (amountMicro > this.summary().distributableMicro) return null;
      const seq = (this.db.prepare("SELECT COALESCE(MAX(id),0)+1 n FROM payouts").get() as { n: number }).n;
      const key = `payout-${seq}`;
      const t = this.now();
      this.db.prepare("INSERT INTO payouts(idempotency_key,amount_micro,destination,status,created_at,updated_at) VALUES(?,?,?,?,?,?)").run(key, amountMicro, destination.toLowerCase(), "pending", t, t);
      this.audit(actor, "payout.reserved", { key, amountMicro, destination });
      return this.db.prepare("SELECT * FROM payouts WHERE idempotency_key=?").get(key) as PayoutRow;
    })();
  }

  updatePayout(id: number, patch: Partial<Pick<PayoutRow, "status" | "tx_hash" | "raw_tx" | "nonce" | "attempts" | "error" | "next_attempt_at">>, auditAction?: string): void {
    const keys = Object.keys(patch) as (keyof typeof patch)[];
    const sets = keys.map((k) => `${k}=?`).join(",");
    const values = keys.map((k) => (k === "error" && typeof patch[k] === "string" ? this.redact(patch[k] as string).slice(0, 500) : patch[k]));
    this.db.transaction(() => {
      this.db.prepare(`UPDATE payouts SET ${sets}, updated_at=? WHERE id=?`).run(...values, this.now(), id);
      if (auditAction) this.audit("payout-engine", auditAction, { id, status: patch.status, txHash: patch.tx_hash ?? null, error: patch.error ?? null });
    })();
  }

  getPayout(id: number): PayoutRow | undefined {
    return this.db.prepare("SELECT * FROM payouts WHERE id=?").get(id) as PayoutRow | undefined;
  }
}
