/**
 * Finance module shared types and constants.
 *
 * All money amounts are integer micro-USDC (6 decimals) stored as JS numbers.
 * Number.isSafeInteger bounds them at ~9e9 USDC, far above any real balance.
 */

/** Error safe to show to API callers (message is user-facing). */
export class FinanceError extends Error {
  constructor(message: string, readonly status = 400) {
    super(message);
  }
}

export type FinanceNetwork = "base" | "base-sepolia";

export interface NetworkInfo {
  network: FinanceNetwork;
  chainId: number;
  /** Canonical Circle USDC contract on this network. */
  usdc: string;
  explorer: string;
  defaultRpc: string;
}

export const NETWORKS: Record<FinanceNetwork, NetworkInfo> = {
  base: {
    network: "base",
    chainId: 8453,
    usdc: "0x833589fCD6eDb6E08f4c7C32D4f71b54bdA02913",
    explorer: "https://basescan.org",
    defaultRpc: "https://mainnet.base.org",
  },
  "base-sepolia": {
    network: "base-sepolia",
    chainId: 84532,
    usdc: "0x036CbD53842c5426634e7929541eC2318f3dCF7d",
    explorer: "https://sepolia.basescan.org",
    defaultRpc: "https://sepolia.base.org",
  },
};

export const USDC_DECIMALS = 6;
export const MICRO = 1_000_000;

export type InboundStatus = "unclassified" | "revenue" | "capital" | "rejected";
export type PayoutStatus = "pending" | "signed" | "confirmed" | "failed";

export interface FinanceSettings {
  autoPayoutEnabled: boolean;
  paused: boolean;
  emergencyStop: boolean;
  /** Owner share of net profit in basis points (8000 = 80%). Reserve is the remainder. */
  ownerAllocationBps: number;
  minPayoutMicro: number;
  maxSinglePayoutMicro: number;
  dailyPayoutLimitMicro: number;
  /** Treasury USDC that must always remain after a payout (on top of reserve + liabilities). */
  minOperatingBalanceMicro: number;
  approvedDestination: string | null;
  pendingDestination: string | null;
  pendingDestinationActivatesAt: number | null;
  /** Count every unclassified inbound USDC transfer as revenue. Off by default. */
  autoClassifyRevenue: boolean;
  agentExpenseDailyCapMicro: number;
}

export const DEFAULT_SETTINGS: FinanceSettings = {
  autoPayoutEnabled: false,
  paused: false,
  emergencyStop: false,
  ownerAllocationBps: 8000,
  minPayoutMicro: 25 * MICRO,
  maxSinglePayoutMicro: 500 * MICRO,
  dailyPayoutLimitMicro: 1000 * MICRO,
  minOperatingBalanceMicro: 5 * MICRO,
  approvedDestination: null,
  pendingDestination: null,
  pendingDestinationActivatesAt: null,
  autoClassifyRevenue: false,
  agentExpenseDailyCapMicro: 20 * MICRO,
};

export interface FinanceSummary {
  /** All verified revenue before refunds. */
  grossRevenueMicro: number;
  /** Everything verified on-chain as received, including unclassified and capital. */
  verifiedUsdcReceivedMicro: number;
  unclassifiedMicro: number;
  refundsMicro: number;
  expensesMicro: number;
  openLiabilitiesMicro: number;
  netProfitMicro: number;
  ownerEntitlementMicro: number;
  businessReserveMicro: number;
  paidToOwnerMicro: number;
  pendingPayoutsMicro: number;
  failedPayoutsCount: number;
  failedPaymentsCount: number;
  distributableMicro: number;
  /** Owner share still owed minus nothing in flight; same as distributable but shown as "owner profit balance". */
  ownerProfitBalanceMicro: number;
}

export function toMicro(usdc: number | string): number {
  const s = typeof usdc === "number" ? usdc.toFixed(6) : usdc.trim();
  if (!/^\d+(\.\d{1,6})?$/.test(s)) throw new Error(`Invalid USDC amount: ${usdc}`);
  const [whole, frac = ""] = s.split(".");
  const v = Number(whole) * MICRO + Number((frac + "000000").slice(0, 6));
  if (!Number.isSafeInteger(v)) throw new Error("USDC amount out of range");
  return v;
}

export function fmtUsdc(micro: number): string {
  const sign = micro < 0 ? "-" : "";
  const abs = Math.abs(micro);
  const whole = Math.floor(abs / MICRO);
  const frac = String(abs % MICRO).padStart(6, "0");
  return `${sign}${whole}.${frac}`;
}
