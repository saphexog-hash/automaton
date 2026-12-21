/**
 * Owner dashboard + finance HTTP API (node:http, no new dependencies).
 *
 * Three audiences:
 *  - public:  GET /healthz, POST /api/payments/claim (verified on-chain, rate limited)
 *  - owner:   session cookie + CSRF header; sensitive changes also need the token again
 *  - agent:   Bearer AGENT_API_TOKEN, limited to status, orders and capped expenses
 */
import http from "http";
import crypto from "crypto";
import { OwnerAuth, RateLimiter, safeEqual } from "./auth.js";
import { DASHBOARD_HTML } from "./dashboard.js";
import type { Ledger } from "./ledger.js";
import {
  FinanceError, applySettingsPatch, cancelDestinationChange, clearEmergencyStop, emergencyStop,
  requestDestinationChange, setPaused, type SettingsContext, type SettingsPatch,
} from "./settings.js";
import { NETWORKS, toMicro, type FinanceNetwork } from "./types.js";
import type { UsdcVerifier } from "./verifier.js";
import type { ChainClient } from "./chain.js";

export interface ServerDeps {
  ledger: Ledger;
  verifier: UsdcVerifier;
  settingsCtx: SettingsContext;
  auth: OwnerAuth;
  agentToken?: string;
  network: FinanceNetwork;
  treasury: string;
  chain?: ChainClient;
  startedAt?: number;
}

const MAX_BODY = 32 * 1024;
const SENSITIVE_PATCH_KEYS = ["autoPayoutEnabled", "ownerAllocationBps", "autoClassifyRevenue", "maxSinglePayoutUsdc", "dailyPayoutLimitUsdc", "minOperatingBalanceUsdc"];

export function createFinanceServer(deps: ServerDeps): http.Server {
  const { ledger, auth } = deps;
  const loginLimiter = new RateLimiter(5, 15 * 60_000);
  const claimLimiter = new RateLimiter(20, 60_000);
  const agentLimiter = new RateLimiter(120, 60_000);
  const explorer = NETWORKS[deps.network].explorer;

  const send = (res: http.ServerResponse, status: number, body: unknown, headers: Record<string, string> = {}) => {
    const isHtml = typeof body === "string";
    res.writeHead(status, {
      "content-type": isHtml ? "text/html; charset=utf-8" : "application/json",
      "cache-control": "no-store",
      "x-content-type-options": "nosniff",
      "x-frame-options": "DENY",
      "referrer-policy": "no-referrer",
      "content-security-policy": "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; form-action 'none'; base-uri 'none'; frame-ancestors 'none'",
      ...headers,
    });
    res.end(isHtml ? body : JSON.stringify(body));
  };

  const readJson = (req: http.IncomingMessage): Promise<any> =>
    new Promise((resolve, reject) => {
      let size = 0;
      const chunks: Buffer[] = [];
      req.on("data", (c: Buffer) => {
        size += c.length;
        if (size > MAX_BODY) { reject(new FinanceError("body too large", 413)); req.destroy(); return; }
        chunks.push(c);
      });
      req.on("end", () => {
        if (chunks.length === 0) return resolve({});
        try { resolve(JSON.parse(Buffer.concat(chunks).toString("utf8"))); } catch { reject(new FinanceError("invalid JSON")); }
      });
      req.on("error", reject);
    });

  const ip = (req: http.IncomingMessage) => String(req.headers["x-forwarded-for"] ?? req.socket.remoteAddress ?? "?").split(",")[0].trim();

  const agentAuthorized = (req: http.IncomingMessage) => {
    const h = String(req.headers.authorization ?? "");
    return !!deps.agentToken && deps.agentToken.length >= 24 && h.startsWith("Bearer ") && safeEqual(h.slice(7), deps.agentToken);
  };

  const state = () => {
    const settings = ledger.getSettings();
    const agentRaw = ledger.getKV("agent_status");
    const agent = agentRaw ? JSON.parse(agentRaw) : null;
    return {
      network: deps.network, explorer, treasury: deps.treasury,
      settings, summary: ledger.summary(),
      inbound: ledger.listInbound(100), payouts: ledger.listPayouts(100), orders: ledger.listOrders(50),
      expenses: ledger.listExpenses(50), refunds: ledger.listRefunds(50), liabilities: ledger.listLiabilities(50),
      failedPayments: ledger.listFailedPayments(50), audit: ledger.recentAudit(50),
      lastScanBlock: Number(ledger.getKV("scan_cursor") ?? 0),
      auditChainOk: ledger.verifyAuditChain().ok,
      agent: agent ? { ...agent, stale: Date.now() - agent.receivedAt > 10 * 60_000 } : null,
    };
  };

  const server = http.createServer(async (req, res) => {
    try {
      const url = new URL(req.url ?? "/", "http://x");
      const route = `${req.method} ${url.pathname}`;

      if (route === "GET /healthz") {
        ledger.db.prepare("SELECT 1").get();
        return send(res, 200, { ok: true, uptimeSec: Math.round((Date.now() - (deps.startedAt ?? Date.now())) / 1000) });
      }
      if (route === "GET /") return send(res, 200, DASHBOARD_HTML);

      // ── Public: customer payment claim
      if (route === "POST /api/payments/claim") {
        if (!claimLimiter.take(ip(req))) throw new FinanceError("rate limited", 429);
        const b = await readJson(req);
        const result = await deps.verifier.claim(String(b.txHash ?? ""), b.orderId ? String(b.orderId) : undefined);
        return send(res, result.ok ? 200 : 422, result);
      }

      // ── Agent API
      if (url.pathname.startsWith("/api/agent/")) {
        if (!agentAuthorized(req)) throw new FinanceError("unauthorized", 401);
        if (!agentLimiter.take("agent")) throw new FinanceError("rate limited", 429);
        if (route === "GET /api/agent/summary") {
          const s = ledger.summary();
          return send(res, 200, { paused: ledger.getSettings().paused, grossRevenueMicro: s.grossRevenueMicro, expensesMicro: s.expensesMicro, netProfitMicro: s.netProfitMicro });
        }
        const b = await readJson(req);
        if (route === "POST /api/agent/status") {
          const clip = (v: unknown, n = 120) => String(v ?? "").slice(0, n);
          ledger.setKV("agent_status", JSON.stringify({ state: clip(b.state, 30), name: clip(b.name, 60), address: clip(b.address, 80), creditsCents: Number(b.creditsCents) || 0, turns: Number(b.turns) || 0, version: clip(b.version, 20), receivedAt: Date.now() }));
          return send(res, 200, { ok: true });
        }
        if (ledger.getSettings().paused) throw new FinanceError("financial operations paused", 409);
        if (route === "POST /api/agent/orders") return send(res, 200, { ok: true, id: createOrder(b, "agent") });
        if (route === "POST /api/agent/expenses") {
          const id = ledger.addExpense({ amountMicro: positive(b.amountUsdc, "amountUsdc"), category: str(b.category, "category"), description: str(b.description, "description"), source: "agent", agentDailyCapMicro: ledger.getSettings().agentExpenseDailyCapMicro });
          return send(res, 200, { ok: true, id });
        }
        throw new FinanceError("not found", 404);
      }

      // ── Owner login
      if (route === "POST /api/login") {
        const key = ip(req);
        if (loginLimiter.blocked(key)) throw new FinanceError("too many attempts, try again later", 429);
        if (!auth.enabled) throw new FinanceError("owner login disabled: OWNER_DASHBOARD_TOKEN not configured (min 24 chars)", 503);
        const b = await readJson(req);
        if (!auth.verifyToken(b.token)) {
          loginLimiter.take(key);
          ledger.audit("owner", "login.failed", { ip: key });
          throw new FinanceError("invalid token", 401);
        }
        loginLimiter.reset(key);
        const s = auth.createSession();
        ledger.audit("owner", "login.ok", { ip: key });
        const secure = String(req.headers["x-forwarded-proto"] ?? "") === "https" ? "; Secure" : "";
        return send(res, 200, { ok: true, csrf: s.csrf }, { "set-cookie": `fin_session=${s.cookieValue}; HttpOnly; SameSite=Strict; Path=/; Max-Age=28800${secure}` });
      }

      // ── Owner session required below
      if (!url.pathname.startsWith("/api/")) throw new FinanceError("not found", 404);
      const session = auth.getSession(req.headers.cookie);
      if (!session) throw new FinanceError("unauthorized", 401);
      if (route === "GET /api/state") return send(res, 200, { ...state(), csrf: session.csrf });
      if (req.method !== "POST") throw new FinanceError("not found", 404);
      if (!safeEqual(String(req.headers["x-csrf-token"] ?? ""), session.csrf)) throw new FinanceError("bad csrf token", 403);
      const b = await readJson(req);
      const stepUp = () => { if (!auth.verifyToken(b.stepUpToken)) { ledger.audit("owner", "stepup.failed", { route: url.pathname }); throw new FinanceError("re-enter the owner token to confirm this change", 403); } };

      switch (url.pathname) {
        case "/api/logout": auth.destroy(session.id); return send(res, 200, { ok: true });
        case "/api/settings": {
          const patch = (b.patch ?? {}) as SettingsPatch;
          if (SENSITIVE_PATCH_KEYS.some((k) => k in patch)) stepUp();
          return send(res, 200, { ok: true, settings: applySettingsPatch(deps.settingsCtx, patch, "owner") });
        }
        case "/api/destination": stepUp(); return send(res, 200, { ok: true, settings: requestDestinationChange(deps.settingsCtx, b.address, "owner") });
        case "/api/destination/cancel": return send(res, 200, { ok: true, settings: cancelDestinationChange(deps.settingsCtx, "owner") });
        case "/api/pause": return send(res, 200, { ok: true, settings: setPaused(ledger, true, "owner") });
        case "/api/resume": stepUp(); return send(res, 200, { ok: true, settings: setPaused(ledger, false, "owner") });
        case "/api/emergency-stop": return send(res, 200, { ok: true, settings: emergencyStop(ledger, "owner", "manual") });
        case "/api/emergency-clear": stepUp(); return send(res, 200, { ok: true, settings: clearEmergencyStop(ledger, "owner") });
        case "/api/inbound/classify": {
          if (ledger.getSettings().paused) throw new FinanceError("financial operations paused", 409);
          if (!["revenue", "capital", "rejected"].includes(b.status)) throw new FinanceError("invalid status");
          ledger.classifyInbound(Number(b.id), b.status, "owner");
          return send(res, 200, { ok: true });
        }
        case "/api/orders": return send(res, 200, { ok: true, id: createOrder(b, "owner") });
        case "/api/expenses": return send(res, 200, { ok: true, id: ledger.addExpense({ amountMicro: positive(b.amountUsdc, "amountUsdc"), category: str(b.category, "category"), description: str(b.description, "description"), source: "owner" }) });
        case "/api/expenses/void": ledger.voidExpense(Number(b.id), "owner"); return send(res, 200, { ok: true });
        case "/api/refunds": return send(res, 200, { ok: true, id: ledger.addRefund({ amountMicro: positive(b.amountUsdc, "amountUsdc"), orderId: b.orderId ? String(b.orderId) : undefined, status: "pending", note: b.note ? String(b.note) : undefined, actor: "owner" }) });
        case "/api/refunds/paid": ledger.markRefundPaid(Number(b.id), b.txHash ? String(b.txHash) : undefined, "owner"); return send(res, 200, { ok: true });
        case "/api/liabilities": return send(res, 200, { ok: true, id: ledger.addLiability({ amountMicro: positive(b.amountUsdc, "amountUsdc"), description: str(b.description, "description"), actor: "owner" }) });
        case "/api/liabilities/settle": ledger.settleLiability(Number(b.id), "owner"); return send(res, 200, { ok: true });
      }
      throw new FinanceError("not found", 404);
    } catch (e: any) {
      const status = e instanceof FinanceError ? e.status : /constraint|UNIQUE/i.test(String(e?.message)) ? 409 : 500;
      const message = status === 500 ? "internal error" : ledger.redact(String(e.message));
      if (status === 500) ledger.audit("system", "http.error", { error: String(e?.message) });
      if (!res.headersSent) send(res, status, { ok: false, error: message });
    }
  });

  function createOrder(b: any, actor: "owner" | "agent"): string {
    if (ledger.getSettings().paused) throw new FinanceError("financial operations paused", 409);
    const id = b.id ? String(b.id) : `ord_${crypto.randomBytes(6).toString("hex")}`;
    if (!/^[A-Za-z0-9_-]{3,64}$/.test(id)) throw new FinanceError("invalid order id");
    let customer: string | null = null;
    if (b.customerAddress) {
      if (!/^0x[0-9a-fA-F]{40}$/.test(String(b.customerAddress))) throw new FinanceError("invalid customer address");
      customer = String(b.customerAddress);
    }
    ledger.createOrder({ id, description: str(b.description, "description"), amountDueMicro: positive(b.amountUsdc, "amountUsdc"), customerAddress: customer, createdBy: actor });
    return id;
  }

  return server;
}

function str(v: unknown, name: string): string {
  if (typeof v !== "string" || v.trim().length === 0) throw new FinanceError(`${name} is required`);
  return v.trim().slice(0, 500);
}
function positive(v: unknown, name: string): number {
  try {
    const m = toMicro(typeof v === "number" ? v : String(v));
    if (m <= 0) throw new Error();
    return m;
  } catch { throw new FinanceError(`${name} must be a positive USDC amount with at most 6 decimals`); }
}
