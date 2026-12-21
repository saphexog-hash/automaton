/**
 * Pure profit math. No I/O so it can be tested exhaustively.
 *
 * Rules:
 *  - Only revenue classified as "revenue" (on-chain verified) counts.
 *  - net profit = revenue - refunds - expenses - open liabilities, floored at 0.
 *  - owner entitlement = floor(net * ownerBps / 10000); reserve = net - entitlement.
 *  - distributable = entitlement - already paid - in flight, floored at 0.
 */
import type { FinanceSummary } from "./types.js";

export interface ProfitInputs {
  revenueMicro: number;
  verifiedReceivedMicro: number;
  unclassifiedMicro: number;
  refundsMicro: number;
  expensesMicro: number;
  openLiabilitiesMicro: number;
  paidToOwnerMicro: number;
  pendingPayoutsMicro: number;
  failedPayoutsCount: number;
  failedPaymentsCount: number;
  ownerAllocationBps: number;
}

export function computeSummary(i: ProfitInputs): FinanceSummary {
  if (!Number.isInteger(i.ownerAllocationBps) || i.ownerAllocationBps < 0 || i.ownerAllocationBps > 10_000) {
    throw new Error("ownerAllocationBps must be an integer between 0 and 10000");
  }
  const net = Math.max(0, i.revenueMicro - i.refundsMicro - i.expensesMicro - i.openLiabilitiesMicro);
  const entitlement = Math.floor((net * i.ownerAllocationBps) / 10_000);
  const reserve = net - entitlement;
  const distributable = Math.max(0, entitlement - i.paidToOwnerMicro - i.pendingPayoutsMicro);
  return {
    grossRevenueMicro: i.revenueMicro,
    verifiedUsdcReceivedMicro: i.verifiedReceivedMicro,
    unclassifiedMicro: i.unclassifiedMicro,
    refundsMicro: i.refundsMicro,
    expensesMicro: i.expensesMicro,
    openLiabilitiesMicro: i.openLiabilitiesMicro,
    netProfitMicro: net,
    ownerEntitlementMicro: entitlement,
    businessReserveMicro: reserve,
    paidToOwnerMicro: i.paidToOwnerMicro,
    pendingPayoutsMicro: i.pendingPayoutsMicro,
    failedPayoutsCount: i.failedPayoutsCount,
    failedPaymentsCount: i.failedPaymentsCount,
    distributableMicro: distributable,
    ownerProfitBalanceMicro: distributable,
  };
}
