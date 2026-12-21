import { describe, it, expect } from "vitest";
import { decodeFunctionData, parseTransaction, keccak256, type Hex } from "viem";
import { ERC20_ABI, addressForKey, createViemChainClient } from "../../finance/chain.js";
import { NETWORKS } from "../../finance/types.js";

const KEY = "0x" + "ab".repeat(32);
const DEST = "0x1111111111111111111111111111111111111111";

describe("financial: transaction signing (offline, no funds)", () => {
  it("signs an EIP-1559 USDC transfer to the canonical contract with the right calldata and a deterministic hash", async () => {
    const fake = {
      getTransactionCount: async () => 7,
      estimateGas: async () => 50_000n,
      estimateFeesPerGas: async () => ({ maxFeePerGas: 2_000_000n, maxPriorityFeePerGas: 1_000n }),
    };
    const c = createViemChainClient({ network: "base", signerKey: KEY, client: fake });
    const p = await c.prepareTransfer(NETWORKS.base.usdc, DEST, 80_000_000n);
    expect(p.nonce).toBe(7);
    expect(keccak256(p.raw as Hex)).toBe(p.hash);
    const tx = parseTransaction(p.raw as Hex);
    expect(tx.chainId).toBe(8453);
    expect(tx.to?.toLowerCase()).toBe(NETWORKS.base.usdc.toLowerCase());
    expect(tx.value ?? 0n).toBe(0n);
    expect(tx.gas).toBe(60_000n);
    const call = decodeFunctionData({ abi: ERC20_ABI, data: tx.data! });
    expect(call.functionName).toBe("transfer");
    expect((call.args![0] as string).toLowerCase()).toBe(DEST);
    expect(call.args![1]).toBe(80_000_000n);
    expect(addressForKey(KEY)).toMatch(/^0x[0-9a-fA-F]{40}$/);
  });
  it("refuses to sign without a configured signer", async () => {
    const c = createViemChainClient({ network: "base", client: {} });
    await expect(c.prepareTransfer(NETWORKS.base.usdc, DEST, 1n)).rejects.toThrow(/signer/);
  });
  it("treats re-broadcast of a known transaction as success", async () => {
    const c = createViemChainClient({ network: "base", signerKey: KEY, client: { sendRawTransaction: async () => { throw new Error("already known"); } } });
    expect(await c.broadcast("0x02")).toMatch(/^0x[0-9a-f]{64}$/);
  });
});
