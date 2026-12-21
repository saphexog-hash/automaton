/**
 * Owner authentication: one high-entropy secret (OWNER_DASHBOARD_TOKEN).
 * Login yields an HMAC-signed, HttpOnly, SameSite=Strict session cookie plus a CSRF token.
 * Sensitive actions additionally require the token again (step-up).
 */
import crypto from "crypto";

const sha = (s: string) => crypto.createHash("sha256").update(s).digest();

export function safeEqual(a: string, b: string): boolean {
  return crypto.timingSafeEqual(sha(a), sha(b));
}

export class RateLimiter {
  private hits = new Map<string, number[]>();
  constructor(private max: number, private windowMs: number, private now: () => number = Date.now) {}
  /** Returns true when the call is allowed (and counts it). */
  take(key: string): boolean {
    const t = this.now();
    const arr = (this.hits.get(key) ?? []).filter((x) => t - x < this.windowMs);
    if (arr.length >= this.max) { this.hits.set(key, arr); return false; }
    arr.push(t);
    this.hits.set(key, arr);
    if (this.hits.size > 10_000) this.hits.clear();
    return true;
  }
  blocked(key: string): boolean {
    const t = this.now();
    return (this.hits.get(key) ?? []).filter((x) => t - x < this.windowMs).length >= this.max;
  }
  reset(key: string): void { this.hits.delete(key); }
}

export interface Session { csrf: string }

export class OwnerAuth {
  private key = crypto.randomBytes(32);
  private sessions = new Map<string, { csrf: string; expires: number }>();
  constructor(private ownerToken: string | undefined, private ttlMs = 8 * 3600_000, private now: () => number = Date.now) {}

  get enabled(): boolean { return !!this.ownerToken && this.ownerToken.length >= 24; }

  verifyToken(candidate: unknown): boolean {
    return this.enabled && typeof candidate === "string" && safeEqual(candidate, this.ownerToken!);
  }

  createSession(): { cookieValue: string; csrf: string } {
    const id = crypto.randomBytes(24).toString("hex");
    const csrf = crypto.randomBytes(24).toString("hex");
    this.sessions.set(id, { csrf, expires: this.now() + this.ttlMs });
    const sig = crypto.createHmac("sha256", this.key).update(id).digest("hex");
    return { cookieValue: `${id}.${sig}`, csrf };
  }

  getSession(cookieHeader: string | undefined): (Session & { id: string }) | null {
    const m = /(?:^|;\s*)fin_session=([a-f0-9]+)\.([a-f0-9]{64})/.exec(cookieHeader ?? "");
    if (!m) return null;
    const expect = crypto.createHmac("sha256", this.key).update(m[1]).digest("hex");
    if (!safeEqual(m[2], expect)) return null;
    const s = this.sessions.get(m[1]);
    if (!s || s.expires < this.now()) { this.sessions.delete(m[1]); return null; }
    return { id: m[1], csrf: s.csrf };
  }

  destroy(id: string): void { this.sessions.delete(id); }
}
