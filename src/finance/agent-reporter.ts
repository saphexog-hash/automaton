/**
 * Optional status reporter for the Automaton agent process.
 *
 * Sends non-sensitive operational status (state, name, public address, credits, turn count)
 * to the finance worker so the owner dashboard can show it. It carries no keys and receives
 * nothing that can move funds. Disabled unless FINANCE_API_URL and AGENT_API_TOKEN are set.
 */
import { createLogger } from "../observability/logger.js";

const logger = createLogger("finance-reporter");

export interface AgentStatusSnapshot {
  state: string;
  name: string;
  address: string;
  creditsCents: number;
  turns: number;
  version: string;
}

export function startFinanceReporter(
  getStatus: () => Promise<AgentStatusSnapshot> | AgentStatusSnapshot,
  env: NodeJS.ProcessEnv = process.env,
  intervalMs = 60_000,
): { stop(): void } | null {
  const base = env.FINANCE_API_URL;
  const token = env.AGENT_API_TOKEN;
  if (!base || !token) return null;
  let url: string;
  try {
    url = new URL("/api/agent/status", base).toString();
  } catch {
    logger.warn("FINANCE_API_URL is not a valid URL; finance reporting disabled");
    return null;
  }

  let stopped = false;
  let timer: ReturnType<typeof setTimeout> | undefined;
  const tick = async () => {
    try {
      const body = JSON.stringify(await getStatus());
      const res = await fetch(url, {
        method: "POST",
        headers: { "content-type": "application/json", authorization: `Bearer ${token}` },
        body,
        signal: AbortSignal.timeout(10_000),
      });
      if (!res.ok) logger.warn(`finance status report rejected: HTTP ${res.status}`);
    } catch (e: any) {
      logger.warn(`finance status report failed: ${e?.message ?? e}`);
    } finally {
      if (!stopped) {
        timer = setTimeout(tick, intervalMs);
        timer.unref?.();
      }
    }
  };
  timer = setTimeout(tick, 5_000);
  timer.unref?.();
  return { stop() { stopped = true; if (timer) clearTimeout(timer); } };
}
