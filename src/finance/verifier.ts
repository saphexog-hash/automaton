/**
 * On-chain USDC verification.
 *
 * Revenue is never believed from a claim: every credit comes from a Transfer event
 * emitted by the canonical USDC contract, to the treasury address, in a successful
 * transaction with enough confirmations, and is deduplicated on (txHash, logIndex).
 */
import type { ChainClient, TransferLog } from "./chain.js";
import type { Ledger } from "./ledger.js";
import { NETWORKS, type FinanceNetwork } from "./types.js";

export interface VerifierConfig {
  network: FinanceNetwork;
  usdc: string;
  treasury: string;
  confirmations: number;
  /** Max blocks per eth_getLogs request (public RPCs cap this). */
  scanChunk?: number;
  maxScanBlocksPerRun?: number;
  /** Addresses (agent wallet, owner wallets) whose transfers are capital deposits, never revenue. */
  capitalSources?: string[];
}

export type ClaimResult =
  | { ok: true; recorded: number; duplicates: number; creditedMicro: number }
  | { ok: false; reason: string };

const TX_HASH = /^0x[0-9a-fA-F]{64}$/;

export class UsdcVerifier {
  constructor(private chain: ChainClient, private ledger: Ledger, private cfg: VerifierConfig) {}

  private isCapitalSource(from: string): boolean {
    return (this.cfg.capitalSources ?? []).some((a) => a.toLowerCase() === from.toLowerCase());
  }

  /** Verify a customer-claimed transaction hash and record any USDC sent to the treasury. */
  async claim(txHash: string, orderId?: string): Promise<ClaimResult> {
    const s = this.ledger.getSettings();
    if (s.paused || s.emergencyStop) return { ok: false, reason: "financial operations are paused" };
    if (!TX_HASH.test(txHash)) return this.fail(txHash, orderId, "malformed transaction hash");
    const order = orderId ? this.ledger.getOrder(orderId) : undefined;
    if (orderId && (!order || order.status === "cancelled")) return this.fail(txHash, orderId, "unknown or cancelled order");

    let receipt;
    try {
      receipt = await this.chain.getReceipt(txHash, this.cfg.usdc);
    } catch (e: any) {
      return { ok: false, reason: "rpc error, try again later" };
    }
    if (!receipt) return { ok: false, reason: "transaction not found yet" };
    if (receipt.status !== "success") return this.fail(txHash, orderId, "transaction reverted");
    const head = await this.chain.blockNumber();
    const confs = head - receipt.blockNumber + 1;
    if (confs < this.cfg.confirmations) return { ok: false, reason: `needs ${this.cfg.confirmations} confirmations, has ${confs}` };

    const mine = receipt.transfers.filter((t) => t.to.toLowerCase() === this.cfg.treasury.toLowerCase());
    if (mine.length === 0) return this.fail(txHash, orderId, "no USDC transfer to the treasury in this transaction");

    let recorded = 0, duplicates = 0, credited = 0;
    for (const t of mine) {
      if (order?.customer_address && t.from.toLowerCase() !== order.customer_address) {
        this.ledger.recordFailedPayment(txHash, orderId ?? null, "payer does not match order customer address");
        continue;
      }
      const amount = toMicroSafe(t.value);
      if (amount === null) continue;
      const inserted = this.ledger.recordInbound({
        txHash: t.txHash, logIndex: t.logIndex, blockNumber: t.blockNumber, from: t.from, to: t.to, amountMicro: amount,
        status: this.isCapitalSource(t.from) ? "capital" : orderId ? "revenue" : "unclassified", orderId: orderId ?? null, actor: "verifier",
      });
      if (inserted) { recorded++; credited += amount; }
      else if (orderId && !this.isCapitalSource(t.from) && this.ledger.attachInboundToOrder(t.txHash, t.logIndex, orderId, "verifier")) { recorded++; credited += amount; }
      else duplicates++;
    }
    if (recorded === 0 && duplicates === 0) return this.fail(txHash, orderId, "payer does not match order customer address");
    return { ok: true, recorded, duplicates, creditedMicro: credited };
  }

  /** Scan new finalized blocks for USDC sent to the treasury. Idempotent; resumes from a persisted cursor. */
  async scan(): Promise<{ scanned: number; recorded: number }> {
    const head = await this.chain.blockNumber();
    const finalized = head - this.cfg.confirmations + 1;
    let cursor = Number(this.ledger.getKV("scan_cursor") ?? "0");
    if (!cursor) {
      const start = process.env.FINANCE_START_BLOCK ? Number(process.env.FINANCE_START_BLOCK) : finalized;
      cursor = Math.max(0, start - 1);
      this.ledger.setKV("scan_cursor", String(cursor));
      this.ledger.audit("system", "scan.initialized", { cursor });
    }
    const chunk = this.cfg.scanChunk ?? 2000;
    const maxBlocks = this.cfg.maxScanBlocksPerRun ?? 20_000;
    let scanned = 0, recorded = 0;
    while (cursor < finalized && scanned < maxBlocks) {
      const from = cursor + 1;
      const to = Math.min(finalized, from + chunk - 1);
      const logs: TransferLog[] = await this.chain.getTransferLogs(this.cfg.usdc, this.cfg.treasury, from, to);
      for (const t of logs) {
        const amount = toMicroSafe(t.value);
        if (amount === null) continue;
        if (this.ledger.recordInbound({
          txHash: t.txHash, logIndex: t.logIndex, blockNumber: t.blockNumber, from: t.from, to: t.to, amountMicro: amount,
          status: this.isCapitalSource(t.from) ? "capital" : "unclassified", actor: "scanner",
        })) recorded++;
      }
      cursor = to;
      scanned += to - from + 1;
      this.ledger.setKV("scan_cursor", String(cursor));
    }
    return { scanned, recorded };
  }

  private fail(txHash: string, orderId: string | undefined, reason: string): ClaimResult {
    this.ledger.recordFailedPayment(TX_HASH.test(txHash) ? txHash : null, orderId ?? null, reason);
    return { ok: false, reason };
  }
}

function toMicroSafe(v: bigint): number | null {
  if (v <= 0n || v > BigInt(Number.MAX_SAFE_INTEGER)) return null;
  return Number(v);
}

export function canonicalUsdc(network: FinanceNetwork): string {
  return NETWORKS[network].usdc;
}
