/**
 * Automatic owner payout engine.
 *
 * Safety model:
 *  - At most one payout is in flight. A payout row is reserved inside a SQLite transaction
 *    that re-checks distributable profit, so concurrent or repeated runs cannot double pay.
 *  - The transfer is signed first and the raw transaction is persisted BEFORE broadcast.
 *    After a crash or restart, the same raw transaction (same nonce, same hash) is rebroadcast,
 *    so recovery can never create a second transfer.
 *  - Every refusal is audited with the check that failed.
 */
import type { ChainClient } from "./chain.js";
import type { Ledger, PayoutRow } from "./ledger.js";
import { promoteDestination, emergencyStop, validateDestination, type SettingsContext } from "./settings.js";
import { NETWORKS, fmtUsdc, type FinanceNetwork } from "./types.js";

export interface PayoutConfig {
  network: FinanceNetwork;
  usdc: string;
  treasury: string;
  /** Confirmations before a payout is considered final. */
  confirmations: number;
  /** Consecutive failed payouts before the engine trips the emergency stop. */
  maxConsecutiveFailures: number;
  /** Base backoff after a failed payout; doubles per failure. */
  retryBackoffMs: number;
  /** Treat a signed-but-unmined payout as stuck (alert only) after this long. */
  stuckAfterMs: number;
  blockedDestinations: string[];
  /** Env-level emergency stop (FINANCE_EMERGENCY_STOP). */
  envEmergencyStop?: () => boolean;
}

export type PayoutOutcome =
  | { status: "skipped"; reason: string }
  | { status: "paid"; payoutId: number; txHash: string; amountMicro: number }
  | { status: "pending"; payoutId: number; txHash: string | null }
  | { status: "failed"; payoutId: number; error: string };

export class PayoutEngine {
  private running = false;
  constructor(
    private chain: ChainClient,
    private ledger: Ledger,
    private cfg: PayoutConfig,
    private settingsCtx: SettingsContext,
    private now: () => number = Date.now,
  ) {}

  /** One scheduled cycle: reconcile anything in flight, otherwise attempt a new payout. */
  async runOnce(): Promise<PayoutOutcome> {
    if (this.running) return { status: "skipped", reason: "previous cycle still running" };
    this.running = true;
    try {
      return await this.cycle();
    } catch (e: any) {
      const msg = this.ledger.redact(String(e?.message ?? e));
      this.ledger.audit("payout-engine", "cycle.error", { error: msg });
      return { status: "skipped", reason: `error: ${msg}` };
    } finally {
      this.running = false;
    }
  }

  private skip(reason: string, audit = true): PayoutOutcome {
    if (audit) this.ledger.audit("payout-engine", "payout.skipped", { reason });
    return { status: "skipped", reason };
  }

  private async cycle(): Promise<PayoutOutcome> {
    if (this.cfg.envEmergencyStop?.()) return this.skip("FINANCE_EMERGENCY_STOP is set", false);
    const settings = promoteDestination(this.settingsCtx);
    if (settings.emergencyStop) return this.skip("emergency stop active", false);

    // Recovery of an in-flight payout is allowed even when auto payouts are off,
    // because an already signed transfer must be resolved either way — but never while paused.
    if (settings.paused) return this.skip("financial operations paused", false);
    const inFlight = this.ledger.inFlightPayout();
    if (inFlight) return this.reconcile(inFlight);

    if (!settings.autoPayoutEnabled) return this.skip("automatic payouts disabled", false);

    // ── Check 0: failure circuit breaker + retry backoff
    const fails = this.ledger.consecutiveFailedPayouts();
    if (fails >= this.cfg.maxConsecutiveFailures) {
      emergencyStop(this.ledger, "payout-engine", `${fails} consecutive failed payouts`);
      return this.skip(`${fails} consecutive failures; emergency stop engaged`);
    }
    if (fails > 0 && this.now() < this.ledger.lastFailedPayoutAt() + this.cfg.retryBackoffMs * 2 ** (fails - 1)) {
      return this.skip("backing off after failed payout", false);
    }

    // ── Check 1: threshold and caps
    const summary = this.ledger.summary();
    let amount = Math.min(summary.distributableMicro, settings.maxSinglePayoutMicro);
    const remainingToday = settings.dailyPayoutLimitMicro - this.ledger.paidInWindow(24 * 3600_000);
    amount = Math.min(amount, remainingToday);
    if (summary.distributableMicro < settings.minPayoutMicro) return this.skip("distributable profit below minimum payout", false);
    if (amount < settings.minPayoutMicro) return this.skip(`daily payout limit leaves ${fmtUsdc(Math.max(0, remainingToday))} USDC, below minimum`);

    // ── Check 2: network and token contract
    const netInfo = NETWORKS[this.cfg.network];
    if ((await this.chain.chainId()) !== netInfo.chainId) return this.skip("RPC chain id does not match configured network");
    if (this.cfg.network === "base" && this.cfg.usdc.toLowerCase() !== netInfo.usdc.toLowerCase()) return this.skip("USDC address is not the canonical Base USDC");
    const code = await this.chain.getCode(this.cfg.usdc);
    if (!code || code === "0x") return this.skip("USDC contract has no code on this network");
    const meta = await this.chain.tokenMeta(this.cfg.usdc);
    if (meta.symbol !== "USDC" || meta.decimals !== 6) return this.skip(`token metadata mismatch (${meta.symbol}/${meta.decimals})`);

    // ── Check 3: destination
    if (settings.pendingDestination) return this.skip("destination change pending; payouts held until it activates or is cancelled");
    if (!settings.approvedDestination) return this.skip("no approved payout destination", false);
    let destination: string;
    try {
      destination = validateDestination(settings.approvedDestination, this.cfg.network, this.cfg.treasury, this.cfg.blockedDestinations);
    } catch (e: any) {
      return this.skip(`destination invalid: ${e.message}`);
    }

    // ── Check 4: treasury balance, keeping reserve + liabilities + operating minimum
    const balance = await this.chain.tokenBalance(this.cfg.usdc, this.cfg.treasury);
    const mustRemain = BigInt(settings.minOperatingBalanceMicro + summary.businessReserveMicro + summary.openLiabilitiesMicro);
    if (balance < BigInt(amount) + mustRemain) return this.skip(`insufficient treasury balance (${fmtUsdc(Number(balance))} USDC)`);

    // ── Check 5: gas
    const fee = await this.chain.estimateTransferFee(this.cfg.usdc, this.cfg.treasury, destination, BigInt(amount));
    const eth = await this.chain.nativeBalance(this.cfg.treasury);
    if (eth < fee * 2n) return this.skip("insufficient ETH for gas");

    // ── Reserve (atomic) → sign → persist → broadcast
    const row = this.ledger.reservePayout(amount, destination, "payout-engine");
    if (!row) return this.skip("payout already in flight or profit no longer available");
    return this.sendRow(row);
  }

  private async sendRow(row: PayoutRow): Promise<PayoutOutcome> {
    try {
      let current = row;
      if (!current.raw_tx) {
        const prepared = await this.chain.prepareTransfer(this.cfg.usdc, current.destination, BigInt(current.amount_micro));
        this.ledger.updatePayout(current.id, { status: "signed", raw_tx: prepared.raw, tx_hash: prepared.hash, nonce: prepared.nonce, attempts: current.attempts + 1 }, "payout.signed");
        current = this.ledger.getPayout(current.id)!;
      }
      await this.chain.broadcast(current.raw_tx!);
      this.ledger.audit("payout-engine", "payout.broadcast", { id: current.id, txHash: current.tx_hash });
      return { status: "pending", payoutId: current.id, txHash: current.tx_hash };
    } catch (e: any) {
      // Not signed => nothing can have been sent; safe to fail the row. Signed => leave it for reconcile.
      const cur = this.ledger.getPayout(row.id)!;
      const msg = this.ledger.redact(String(e?.message ?? e));
      if (!cur.raw_tx) {
        this.ledger.updatePayout(row.id, { status: "failed", error: msg }, "payout.failed");
        return { status: "failed", payoutId: row.id, error: msg };
      }
      this.ledger.updatePayout(row.id, { error: msg }, "payout.broadcast_error");
      return { status: "pending", payoutId: row.id, txHash: cur.tx_hash };
    }
  }

  /** Resolve an in-flight payout: rebroadcast if unmined, confirm or fail on receipt. */
  private async reconcile(row: PayoutRow): Promise<PayoutOutcome> {
    if (!row.raw_tx) {
      // Reserved but never signed (crash between reserve and sign): nothing was sent.
      return this.sendRow(row);
    }
    const receipt = await this.chain.getReceipt(row.tx_hash!, this.cfg.usdc);
    if (!receipt) {
      if (this.now() - row.created_at > this.cfg.stuckAfterMs) {
        this.ledger.audit("payout-engine", "payout.stuck", { id: row.id, txHash: row.tx_hash });
      }
      try { await this.chain.broadcast(row.raw_tx); } catch { /* retried next cycle */ }
      return { status: "pending", payoutId: row.id, txHash: row.tx_hash };
    }
    if (receipt.status === "reverted") {
      this.ledger.updatePayout(row.id, { status: "failed", error: "transaction reverted" }, "payout.failed");
      return { status: "failed", payoutId: row.id, error: "transaction reverted" };
    }
    const head = await this.chain.blockNumber();
    if (head - receipt.blockNumber + 1 < this.cfg.confirmations) return { status: "pending", payoutId: row.id, txHash: row.tx_hash };
    const paidToDest = receipt.transfers.some(
      (t) => t.to.toLowerCase() === row.destination.toLowerCase() && t.value === BigInt(row.amount_micro) && t.from.toLowerCase() === this.cfg.treasury.toLowerCase(),
    );
    if (!paidToDest) {
      this.ledger.updatePayout(row.id, { status: "failed", error: "receipt does not contain the expected transfer" }, "payout.failed");
      emergencyStop(this.ledger, "payout-engine", "payout receipt did not match the ledger");
      return { status: "failed", payoutId: row.id, error: "receipt mismatch" };
    }
    this.ledger.updatePayout(row.id, { status: "confirmed", error: null as any }, "payout.confirmed");
    return { status: "paid", payoutId: row.id, txHash: row.tx_hash!, amountMicro: row.amount_micro };
  }
}
