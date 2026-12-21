/**
 * Finance worker: ledger + on-chain verification + automatic owner payouts + owner dashboard.
 *
 * Runs as its OWN process/service, separate from the Automaton agent, so the treasury signer
 * key never exists in the agent's environment or filesystem. Entry: `node dist/finance/worker.js`.
 */
import path from "path";
import { pathToFileURL } from "url";
import type http from "http";
import { addressForKey, createViemChainClient, type ChainClient } from "./chain.js";
import { OwnerAuth } from "./auth.js";
import { Ledger } from "./ledger.js";
import { PayoutEngine } from "./payout.js";
import { createFinanceServer } from "./server.js";
import { promoteDestination, seedDestination, type SettingsContext } from "./settings.js";
import { NETWORKS, type FinanceNetwork } from "./types.js";
import { UsdcVerifier } from "./verifier.js";
import { createLogger } from "../observability/logger.js";

const logger = createLogger("finance");

export interface WorkerHandle {
  server: http.Server;
  ledger: Ledger;
  engine: PayoutEngine | null;
  verifier: UsdcVerifier;
  port: number;
  runPayoutCycle(): Promise<unknown>;
  runScanCycle(): Promise<unknown>;
  stop(): Promise<void>;
}

const num = (v: string | undefined, d: number) => {
  const n = v === undefined || v === "" ? d : Number(v);
  if (!Number.isFinite(n) || n < 0) throw new Error(`invalid numeric env value: ${v}`);
  return n;
};

export async function startFinanceWorker(env: NodeJS.ProcessEnv = process.env, chainOverride?: ChainClient): Promise<WorkerHandle> {
  const network = (env.FINANCE_NETWORK ?? "base") as FinanceNetwork;
  if (!NETWORKS[network]) throw new Error(`FINANCE_NETWORK must be one of: ${Object.keys(NETWORKS).join(", ")}`);
  const info = NETWORKS[network];
  const signerKey = env.TREASURY_SIGNER_PRIVATE_KEY || undefined;
  if (signerKey && !/^0x[0-9a-fA-F]{64}$/.test(signerKey)) throw new Error("TREASURY_SIGNER_PRIVATE_KEY must be 0x + 64 hex chars");
  const treasury = signerKey ? addressForKey(signerKey) : env.FINANCE_TREASURY_ADDRESS;
  if (!treasury) throw new Error("Set TREASURY_SIGNER_PRIVATE_KEY (payouts) or FINANCE_TREASURY_ADDRESS (watch-only)");

  const dbPath = env.FINANCE_DB_PATH || path.join(env.HOME || "/root", ".automaton", "finance.db");
  const ledger = new Ledger(dbPath, { secrets: signerKey ? [signerKey] : [] });
  const chain = chainOverride ?? createViemChainClient({ network, rpcUrl: env.FINANCE_RPC_URL, signerKey });

  const blocked = [env.AGENT_WALLET_ADDRESS].filter((x): x is string => !!x);
  const settingsCtx: SettingsContext = {
    ledger, network, treasuryAddress: treasury, blockedDestinations: blocked,
    destinationDelayMs: num(env.FINANCE_DESTINATION_DELAY_HOURS, 24) * 3600_000,
  };
  if (env.OWNER_PAYOUT_ADDRESS) {
    try { seedDestination(settingsCtx, env.OWNER_PAYOUT_ADDRESS); }
    catch (e: any) { logger.error(`OWNER_PAYOUT_ADDRESS rejected: ${e.message}`); }
  }

  const confirmations = num(env.FINANCE_CONFIRMATIONS, 10);
  const verifier = new UsdcVerifier(chain, ledger, { network, usdc: info.usdc, treasury, confirmations, capitalSources: blocked });
  const engine = signerKey
    ? new PayoutEngine(chain, ledger, {
        network, usdc: info.usdc, treasury, confirmations: Math.max(1, Math.min(confirmations, 3)),
        maxConsecutiveFailures: 3, retryBackoffMs: 5 * 60_000, stuckAfterMs: 30 * 60_000, blockedDestinations: blocked,
        envEmergencyStop: () => /^(1|true|yes)$/i.test(env.FINANCE_EMERGENCY_STOP ?? ""),
      }, settingsCtx)
    : null;

  const server = createFinanceServer({
    ledger, verifier, settingsCtx, network, treasury, chain,
    auth: new OwnerAuth(env.OWNER_DASHBOARD_TOKEN),
    agentToken: env.AGENT_API_TOKEN, startedAt: Date.now(),
  });
  const port = await new Promise<number>((resolve, reject) => {
    server.once("error", reject);
    server.listen(Number(env.PORT ?? 8080), "0.0.0.0", () => resolve((server.address() as any).port));
  });

  let stopped = false;
  const inFlight = new Set<Promise<unknown>>();
  const guarded = <T>(name: string, fn: () => Promise<T>) => async () => {
    const p = fn().catch((e: any) => { logger.error(`${name} failed: ${ledger.redact(String(e?.message ?? e))}`); });
    inFlight.add(p);
    try { return await p; } finally { inFlight.delete(p); }
  };
  const payoutCycle = guarded("payout cycle", async () => {
    promoteDestination(settingsCtx);
    if (!engine) return { status: "skipped", reason: "watch-only (no signer)" };
    const r = await engine.runOnce();
    if (r.status !== "skipped") logger.info(`payout: ${r.status}`);
    return r;
  });
  const scanCycle = guarded("scan cycle", () => verifier.scan());

  const timers: NodeJS.Timeout[] = [];
  const every = (fn: () => Promise<unknown>, ms: number) => {
    const tick = () => { if (stopped) return; void fn().finally(() => { if (!stopped) timers.push(setTimeout(tick, ms)); }); };
    timers.push(setTimeout(tick, 5_000));
  };
  if (env.FINANCE_DISABLE_TIMERS !== "1") {
    every(scanCycle, num(env.FINANCE_SCAN_INTERVAL_MS, 60_000));
    every(payoutCycle, num(env.FINANCE_PAYOUT_INTERVAL_MS, 5 * 60_000));
  }

  logger.info(`finance worker up on :${port} network=${network} treasury=${treasury} payouts=${engine ? "capable" : "watch-only"} db=${dbPath}`);

  return {
    server, ledger, engine, verifier, port,
    runPayoutCycle: payoutCycle,
    runScanCycle: scanCycle,
    async stop() {
      stopped = true;
      timers.forEach(clearTimeout);
      await new Promise<void>((r) => server.close(() => r()));
      await Promise.allSettled([...inFlight]);
      ledger.close();
    },
  };
}

const isMain = process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href;
if (isMain) {
  startFinanceWorker()
    .then((w) => {
      const shutdown = (sig: string) => {
        logger.info(`${sig} received, shutting down finance worker`);
        w.stop().then(() => process.exit(0), () => process.exit(1));
      };
      process.on("SIGTERM", () => shutdown("SIGTERM"));
      process.on("SIGINT", () => shutdown("SIGINT"));
    })
    .catch((e) => {
      logger.error(`finance worker failed to start: ${e.message}`);
      process.exit(1);
    });
}
