import crypto from "crypto";
import type { ChainClient, PreparedTransfer, ReceiptInfo, TransferLog } from "../../finance/chain.js";

export type BroadcastMode = "mine" | "revert" | "hold" | "throw";

/** In-memory chain: no network, no real funds. */
export class MockChain implements ChainClient {
  chain = 8453;
  head = 1_000;
  code: string | undefined = "0x6080";
  meta = { symbol: "USDC", decimals: 6 };
  balances = new Map<string, bigint>();
  eth = new Map<string, bigint>();
  fee = 10_000n;
  receipts = new Map<string, ReceiptInfo>();
  logs: TransferLog[] = [];
  mode: BroadcastMode = "mine";
  broadcasts: string[] = [];
  prepared = new Map<string, { to: string; amount: bigint; from: string }>();
  private n = 0;
  constructor(public treasury: string) {}

  setUsdc(addr: string, v: bigint) { this.balances.set(addr.toLowerCase(), v); }
  setEth(addr: string, v: bigint) { this.eth.set(addr.toLowerCase(), v); }

  /** Simulate a customer paying the treasury. Returns the tx hash. */
  incoming(from: string, amount: bigint, opts: { block?: number; status?: "success" | "reverted"; to?: string } = {}): string {
    const hash = "0x" + crypto.createHash("sha256").update(`in${this.n++}`).digest("hex");
    const to = opts.to ?? this.treasury;
    const block = opts.block ?? this.head - 50;
    const t: TransferLog = { txHash: hash, logIndex: 3, blockNumber: block, from, to, value: amount };
    this.receipts.set(hash, { status: opts.status ?? "success", blockNumber: block, transfers: [t] });
    if ((opts.status ?? "success") === "success") this.logs.push(t);
    return hash;
  }

  async chainId() { return this.chain; }
  async blockNumber() { return this.head; }
  async getCode() { return this.code; }
  async tokenMeta() { return this.meta; }
  async tokenBalance(_t: string, o: string) { return this.balances.get(o.toLowerCase()) ?? 0n; }
  async nativeBalance(a: string) { return this.eth.get(a.toLowerCase()) ?? 0n; }
  async getReceipt(hash: string) { return this.receipts.get(hash) ?? null; }
  async getTransferLogs(_t: string, to: string, from: number, toBlock: number) {
    return this.logs.filter((l) => l.to.toLowerCase() === to.toLowerCase() && l.blockNumber >= from && l.blockNumber <= toBlock);
  }
  async estimateTransferFee() { return this.fee; }
  async prepareTransfer(_t: string, to: string, amount: bigint): Promise<PreparedTransfer> {
    const nonce = this.n++;
    const raw = "0x" + crypto.createHash("sha256").update(`raw${nonce}${to}${amount}`).digest("hex");
    const hash = "0x" + crypto.createHash("sha256").update(raw).digest("hex");
    this.prepared.set(raw, { to, amount, from: this.treasury });
    return { hash, raw, nonce };
  }
  async broadcast(raw: string) {
    this.broadcasts.push(raw);
    const p = this.prepared.get(raw)!;
    const hash = "0x" + crypto.createHash("sha256").update(raw).digest("hex");
    if (this.mode === "throw") throw new Error("rpc down");
    if (this.mode === "hold" || this.receipts.has(hash)) return hash;
    const block = this.head;
    const status = this.mode === "revert" ? "reverted" : "success";
    this.receipts.set(hash, { status, blockNumber: block, transfers: status === "success" ? [{ txHash: hash, logIndex: 0, blockNumber: block, from: p.from, to: p.to, value: p.amount }] : [] });
    if (status === "success") {
      this.balances.set(p.from.toLowerCase(), (this.balances.get(p.from.toLowerCase()) ?? 0n) - p.amount);
      this.balances.set(p.to.toLowerCase(), (this.balances.get(p.to.toLowerCase()) ?? 0n) + p.amount);
    }
    return hash;
  }
  /** Number of distinct on-chain transfers out of the treasury. */
  transfersOut() { return [...this.receipts.values()].filter((r) => r.status === "success" && r.transfers.some((t) => t.from === this.treasury)).length; }
}
