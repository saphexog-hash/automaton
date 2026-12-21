/**
 * Chain access for the finance module.
 *
 * `ChainClient` is the only thing the verifier and payout engine know about the chain,
 * so tests inject an in-memory implementation and never touch a network.
 */
import {
  createPublicClient,
  decodeEventLog,
  encodeFunctionData,
  getAddress,
  http,
  keccak256,
  parseAbi,
  type Hex,
} from "viem";
import { privateKeyToAccount } from "viem/accounts";
import { base, baseSepolia } from "viem/chains";
import { NETWORKS, type FinanceNetwork } from "./types.js";

export const ERC20_ABI = parseAbi([
  "function transfer(address to, uint256 value) returns (bool)",
  "function balanceOf(address owner) view returns (uint256)",
  "function symbol() view returns (string)",
  "function decimals() view returns (uint8)",
  "event Transfer(address indexed from, address indexed to, uint256 value)",
]);

export interface TransferLog {
  txHash: string;
  logIndex: number;
  blockNumber: number;
  from: string;
  to: string;
  value: bigint;
}

export interface ReceiptInfo {
  status: "success" | "reverted";
  blockNumber: number;
  /** Only logs emitted by the queried token contract, already decoded as Transfer events. */
  transfers: TransferLog[];
}

export interface PreparedTransfer {
  hash: string;
  raw: string;
  nonce: number;
}

export interface ChainClient {
  chainId(): Promise<number>;
  blockNumber(): Promise<number>;
  getCode(address: string): Promise<string | undefined>;
  tokenMeta(token: string): Promise<{ symbol: string; decimals: number }>;
  tokenBalance(token: string, owner: string): Promise<bigint>;
  nativeBalance(address: string): Promise<bigint>;
  getReceipt(txHash: string, token: string): Promise<ReceiptInfo | null>;
  getTransferLogs(token: string, to: string, fromBlock: number, toBlock: number): Promise<TransferLog[]>;
  /** Worst-case wei needed to send one token transfer from `from`. */
  estimateTransferFee(token: string, from: string, to: string, amount: bigint): Promise<bigint>;
  /** Build and sign (but do not broadcast) a token transfer. Deterministic hash lets us persist before broadcasting. */
  prepareTransfer(token: string, to: string, amount: bigint): Promise<PreparedTransfer>;
  broadcast(raw: string): Promise<string>;
}

export function createViemChainClient(opts: { network: FinanceNetwork; rpcUrl?: string; signerKey?: string; /** Test seam: replaces the viem public client. */ client?: any }): ChainClient {
  const info = NETWORKS[opts.network];
  const chain = opts.network === "base" ? base : baseSepolia;
  const pc: any = opts.client ?? createPublicClient({ chain, transport: http(opts.rpcUrl || info.defaultRpc, { retryCount: 3, timeout: 15_000 }) });
  const account = opts.signerKey ? privateKeyToAccount(opts.signerKey as Hex) : undefined;

  const decodeTransfers = (logs: readonly any[], token: string): TransferLog[] => {
    const out: TransferLog[] = [];
    for (const l of logs) {
      if (l.address.toLowerCase() !== token.toLowerCase()) continue;
      try {
        const ev = decodeEventLog({ abi: ERC20_ABI, data: l.data, topics: l.topics });
        if (ev.eventName !== "Transfer") continue;
        const a = ev.args as { from: string; to: string; value: bigint };
        out.push({ txHash: l.transactionHash, logIndex: Number(l.logIndex), blockNumber: Number(l.blockNumber), from: a.from, to: a.to, value: a.value });
      } catch {
        /* not a Transfer event */
      }
    }
    return out;
  };

  return {
    chainId: () => pc.getChainId(),
    blockNumber: async () => Number(await pc.getBlockNumber()),
    getCode: async (a) => (await pc.getCode({ address: getAddress(a) })) ?? undefined,
    tokenMeta: async (t) => {
      const address = getAddress(t);
      const [symbol, decimals] = await Promise.all([
        pc.readContract({ address, abi: ERC20_ABI, functionName: "symbol" }),
        pc.readContract({ address, abi: ERC20_ABI, functionName: "decimals" }),
      ]);
      return { symbol: String(symbol), decimals: Number(decimals) };
    },
    tokenBalance: (t, o) => pc.readContract({ address: getAddress(t), abi: ERC20_ABI, functionName: "balanceOf", args: [getAddress(o)] }) as Promise<bigint>,
    nativeBalance: (a) => pc.getBalance({ address: getAddress(a) }),
    getReceipt: async (txHash, token) => {
      let r;
      try {
        r = await pc.getTransactionReceipt({ hash: txHash as Hex });
      } catch (e: any) {
        if (e?.name === "TransactionReceiptNotFoundError") return null;
        throw e;
      }
      return { status: r.status, blockNumber: Number(r.blockNumber), transfers: decodeTransfers(r.logs, token) };
    },
    getTransferLogs: async (token, to, fromBlock, toBlock) => {
      const logs = await pc.getLogs({
        address: getAddress(token),
        event: ERC20_ABI[4] as any,
        args: { to: getAddress(to) },
        fromBlock: BigInt(fromBlock),
        toBlock: BigInt(toBlock),
      });
      return decodeTransfers(logs, token);
    },
    estimateTransferFee: async (token, from, to, amount) => {
      const data = encodeFunctionData({ abi: ERC20_ABI, functionName: "transfer", args: [getAddress(to), amount] });
      const gas = await pc.estimateGas({ account: getAddress(from), to: getAddress(token), data });
      const fees = await pc.estimateFeesPerGas();
      return (gas * 12n * (fees.maxFeePerGas ?? 0n)) / 10n;
    },
    prepareTransfer: async (token, to, amount) => {
      if (!account) throw new Error("treasury signer not configured");
      const data = encodeFunctionData({ abi: ERC20_ABI, functionName: "transfer", args: [getAddress(to), amount] });
      const nonce = await pc.getTransactionCount({ address: account.address, blockTag: "pending" });
      const gas = await pc.estimateGas({ account: account.address, to: getAddress(token), data });
      const fees = await pc.estimateFeesPerGas();
      const raw = await account.signTransaction({
        type: "eip1559",
        chainId: chain.id,
        to: getAddress(token),
        data,
        value: 0n,
        nonce,
        gas: (gas * 12n) / 10n,
        maxFeePerGas: fees.maxFeePerGas,
        maxPriorityFeePerGas: fees.maxPriorityFeePerGas,
      });
      return { hash: keccak256(raw), raw, nonce };
    },
    broadcast: async (raw) => {
      try {
        return await pc.sendRawTransaction({ serializedTransaction: raw as Hex });
      } catch (e: any) {
        // Re-broadcasting an already-known transaction is expected during recovery.
        if (/already known|known transaction|nonce too low/i.test(String(e?.message))) return keccak256(raw as Hex);
        throw e;
      }
    },
  };
}

/** Address of the treasury signer for a private key, without exposing the key. */
export function addressForKey(key: string): string {
  return privateKeyToAccount(key as Hex).address;
}
