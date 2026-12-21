/**
 * Validated settings mutations. Every change goes through here so limits are enforced
 * identically for the dashboard, the worker bootstrap and tests.
 */
import { getAddress, isAddress } from "viem";
import type { Ledger } from "./ledger.js";
import { FinanceError, NETWORKS, toMicro, type FinanceNetwork, type FinanceSettings } from "./types.js";

export { FinanceError };

/** Throws unless `addr` is a well-formed, non-zero, non-protocol address. Returns the checksummed form. */
export function validateDestination(addr: unknown, network: FinanceNetwork, treasury: string, extraBlocked: string[] = []): string {
  if (typeof addr !== "string" || !isAddress(addr, { strict: false })) throw new FinanceError("invalid address");
  const checksummed = getAddress(addr.toLowerCase());
  const lower = checksummed.toLowerCase();
  if (lower === "0x0000000000000000000000000000000000000000" || lower === "0x000000000000000000000000000000000000dead") {
    throw new FinanceError("burn address not allowed");
  }
  if (lower === NETWORKS[network].usdc.toLowerCase()) throw new FinanceError("destination cannot be the USDC contract");
  if (lower === treasury.toLowerCase()) throw new FinanceError("destination cannot be the treasury itself");
  if (extraBlocked.some((b) => b.toLowerCase() === lower)) throw new FinanceError("destination is a blocked address");
  return checksummed;
}

export interface SettingsContext {
  ledger: Ledger;
  network: FinanceNetwork;
  treasuryAddress: string;
  blockedDestinations: string[];
  destinationDelayMs: number;
  now?: () => number;
}

export type SettingsPatch = Partial<{
  autoPayoutEnabled: boolean;
  ownerAllocationBps: number;
  minPayoutUsdc: string | number;
  maxSinglePayoutUsdc: string | number;
  dailyPayoutLimitUsdc: string | number;
  minOperatingBalanceUsdc: string | number;
  autoClassifyRevenue: boolean;
  agentExpenseDailyCapUsdc: string | number;
}>;

export function applySettingsPatch(ctx: SettingsContext, patch: SettingsPatch, actor: string): FinanceSettings {
  const cur = ctx.ledger.getSettings();
  const next: FinanceSettings = { ...cur };
  if (cur.emergencyStop && patch.autoPayoutEnabled === true) throw new FinanceError("emergency stop is active; clear it first", 409);
  if (patch.autoPayoutEnabled !== undefined) next.autoPayoutEnabled = patch.autoPayoutEnabled === true;
  if (patch.ownerAllocationBps !== undefined) {
    const bps = patch.ownerAllocationBps;
    if (!Number.isInteger(bps) || bps < 0 || bps > 10_000) throw new FinanceError("ownerAllocationBps must be an integer 0-10000");
    next.ownerAllocationBps = bps;
  }
  const money = (v: string | number, name: string, min: number) => {
    let m: number;
    try { m = toMicro(v); } catch { throw new FinanceError(`${name} is not a valid USDC amount`); }
    if (m < min) throw new FinanceError(`${name} is too small`);
    return m;
  };
  if (patch.minPayoutUsdc !== undefined) next.minPayoutMicro = money(patch.minPayoutUsdc, "minPayout", 10_000);
  if (patch.maxSinglePayoutUsdc !== undefined) next.maxSinglePayoutMicro = money(patch.maxSinglePayoutUsdc, "maxSinglePayout", 10_000);
  if (patch.dailyPayoutLimitUsdc !== undefined) next.dailyPayoutLimitMicro = money(patch.dailyPayoutLimitUsdc, "dailyPayoutLimit", 10_000);
  if (patch.minOperatingBalanceUsdc !== undefined) next.minOperatingBalanceMicro = money(patch.minOperatingBalanceUsdc, "minOperatingBalance", 0);
  if (patch.agentExpenseDailyCapUsdc !== undefined) next.agentExpenseDailyCapMicro = money(patch.agentExpenseDailyCapUsdc, "agentExpenseDailyCap", 0);
  if (patch.autoClassifyRevenue !== undefined) next.autoClassifyRevenue = patch.autoClassifyRevenue === true;
  if (next.minPayoutMicro > next.maxSinglePayoutMicro) throw new FinanceError("minPayout cannot exceed maxSinglePayout");
  if (next.maxSinglePayoutMicro > next.dailyPayoutLimitMicro) throw new FinanceError("maxSinglePayout cannot exceed dailyPayoutLimit");
  ctx.ledger.saveSettings(next, actor, { patch });
  return next;
}

/** First-boot seed from OWNER_PAYOUT_ADDRESS: trusted because it is set by whoever controls the deployment. */
export function seedDestination(ctx: SettingsContext, addr: string): void {
  const cur = ctx.ledger.getSettings();
  if (cur.approvedDestination) return;
  const valid = validateDestination(addr, ctx.network, ctx.treasuryAddress, ctx.blockedDestinations);
  ctx.ledger.saveSettings({ ...cur, approvedDestination: valid }, "bootstrap", { approvedDestination: valid, via: "env" });
}

/** Stage a destination change. It takes effect only after the delay, and payouts are held until then. */
export function requestDestinationChange(ctx: SettingsContext, addr: unknown, actor: string): FinanceSettings {
  const valid = validateDestination(addr, ctx.network, ctx.treasuryAddress, ctx.blockedDestinations);
  const cur = ctx.ledger.getSettings();
  const now = (ctx.now ?? Date.now)();
  const next = { ...cur, pendingDestination: valid, pendingDestinationActivatesAt: now + ctx.destinationDelayMs };
  ctx.ledger.saveSettings(next, actor, { pendingDestination: valid, activatesAt: next.pendingDestinationActivatesAt });
  return promoteDestination(ctx);
}

export function cancelDestinationChange(ctx: SettingsContext, actor: string): FinanceSettings {
  const cur = ctx.ledger.getSettings();
  const next = { ...cur, pendingDestination: null, pendingDestinationActivatesAt: null };
  ctx.ledger.saveSettings(next, actor, { cancelled: cur.pendingDestination });
  return next;
}

/** Promote a staged destination once its delay has passed. Safe to call every cycle. */
export function promoteDestination(ctx: SettingsContext): FinanceSettings {
  const cur = ctx.ledger.getSettings();
  const now = (ctx.now ?? Date.now)();
  if (cur.pendingDestination && cur.pendingDestinationActivatesAt !== null && now >= cur.pendingDestinationActivatesAt) {
    const next = { ...cur, approvedDestination: cur.pendingDestination, pendingDestination: null, pendingDestinationActivatesAt: null };
    ctx.ledger.saveSettings(next, "system", { approvedDestination: next.approvedDestination, via: "delay-elapsed" });
    return next;
  }
  return cur;
}

export function setPaused(ledger: Ledger, paused: boolean, actor: string): FinanceSettings {
  const cur = ledger.getSettings();
  if (!paused && cur.emergencyStop) throw new FinanceError("emergency stop is active; clear it first", 409);
  const next = { ...cur, paused };
  ledger.saveSettings(next, actor, { paused });
  return next;
}

/** Emergency stop: pauses everything and disables automatic payouts. Only clearAll via owner step-up resumes. */
export function emergencyStop(ledger: Ledger, actor: string, reason: string): FinanceSettings {
  const cur = ledger.getSettings();
  const next = { ...cur, emergencyStop: true, paused: true, autoPayoutEnabled: false };
  ledger.saveSettings(next, actor, { emergencyStop: true, reason });
  return next;
}

export function clearEmergencyStop(ledger: Ledger, actor: string): FinanceSettings {
  const cur = ledger.getSettings();
  const next = { ...cur, emergencyStop: false };
  ledger.saveSettings(next, actor, { emergencyStop: false, note: "paused and auto payouts stay off until re-enabled" });
  return next;
}
