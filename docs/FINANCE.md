# Finance worker: revenue ledger, owner payouts, owner dashboard

The finance worker is an **optional, separate process** that sits next to the Conway Automaton.
The agent runtime (`node dist/index.js --run`) is unchanged. The only agent-side change is an
opt-in status reporter that sends non-sensitive status (state, name, public address, credits,
turn count) to the worker when `FINANCE_API_URL` and `AGENT_API_TOKEN` are set.

```
 customers ──USDC on Base──▶ treasury address (held by the finance worker's signer key)
                                  │ verified on-chain, recorded in the ledger
                                  ▼
 finance worker (own service, own volume, own key) ──80% USDC──▶ approved owner address
        ▲ status / orders / capped expenses (bearer token, no signing power)
 Automaton agent (own wallet, own volume, never sees the treasury key)
```

Entry point: `node dist/finance/worker.js` (after `pnpm run build`). Health check: `GET /healthz`.

## Money boundaries

| Boundary | Where it lives | Who can move it |
|---|---|---|
| Automaton operating funds | the agent's own wallet (`~/.automaton/wallet.json`) | the agent, within the existing `TreasuryPolicy` limits |
| Business revenue and reserve | the treasury address (the finance worker's signer) | only the finance worker, only via the payout engine |
| Owner payouts | the approved destination address | receives only; never signs |

The reserve is a **logical** reserve: it is the 20% of net profit that the payout engine refuses
to spend (the balance check requires `reserve + open liabilities + minimum operating balance` to
remain after every payout). It is not a separate wallet.

## Accounting rules

- Only USDC verified on-chain counts. A transfer is credited from the USDC contract's `Transfer`
  event, to the treasury, in a successful transaction with `FINANCE_CONFIRMATIONS` confirmations,
  deduplicated on `(txHash, logIndex)`.
- Transfers the scanner finds on its own are **unclassified** and are not profit. They become
  revenue when a customer claims them against an order (`POST /api/payments/claim`) or when the
  owner marks them as revenue. Transfers from `AGENT_WALLET_ADDRESS` are always **capital**
  (so the agent cannot create revenue by paying itself). Owner can move revenue down to capital, never up from capital.
- `net profit = revenue − refunds paid − expenses − open liabilities − pending refunds` (floor 0)
- `owner entitlement = floor(net × owner%)`, `reserve = net − entitlement`
- `distributable = entitlement − paid − in-flight payouts` (floor 0)
- Agent-submitted expenses are capped per day (`agentExpenseDailyCap`, default $20) and can be voided by the owner.

## Payout engine (every 5 minutes)

1. Skip unless automatic payouts are enabled, nothing is paused, and no emergency stop is set.
2. If a payout is in flight, reconcile it (rebroadcast the same signed transaction, confirm on receipt). Never start another.
3. Distributable ≥ minimum payout; amount = min(distributable, max single payout, remaining daily limit).
4. RPC chain id matches, USDC address is the canonical Circle contract for the network, the contract has code, `symbol()=USDC`, `decimals()=6`.
5. Destination is the approved address, valid, not zero/burn/USDC contract/treasury/agent wallet, and no destination change is pending.
6. Treasury USDC ≥ amount + reserve + open liabilities + minimum operating balance.
7. Treasury ETH ≥ 2× estimated gas.
8. Reserve the payout in one SQLite transaction (re-checks distributable), sign, **persist the signed raw transaction**, then broadcast. A crash at any point is recovered by rebroadcasting the stored transaction (same nonce and hash), so a restart cannot pay twice.
9. On receipt: confirmed → ledger updated; reverted → failed (amount becomes distributable again, retried with backoff). Three consecutive failures, or a receipt that does not match the ledger, engages the emergency stop.

Every refusal and state change is written to a hash-chained audit log. The signer key is redacted from audit entries and stored errors.

## Environment variables

Finance worker service:

| Variable | Required | Default | Purpose |
|---|---|---|---|
| `TREASURY_SIGNER_PRIVATE_KEY` | for payouts | – | Dedicated key (0x + 64 hex). Its address is the revenue address. **Seal it.** |
| `FINANCE_TREASURY_ADDRESS` | watch-only | – | Used only when no signer key is set (no payouts) |
| `OWNER_PAYOUT_ADDRESS` | yes | – | First approved payout destination (seed on first boot) |
| `OWNER_DASHBOARD_TOKEN` | yes | – | ≥ 24 random chars. Dashboard login and step-up confirmation |
| `AGENT_API_TOKEN` | for agent | – | ≥ 24 random chars. Bearer token for `/api/agent/*` |
| `AGENT_WALLET_ADDRESS` | recommended | – | Agent wallet: its transfers are capital, and it can never be a payout destination |
| `FINANCE_NETWORK` | no | `base` | `base` (mainnet) or `base-sepolia` (testnet) |
| `FINANCE_RPC_URL` | recommended | public RPC | Use a dedicated Base RPC; public RPCs rate-limit log scans |
| `FINANCE_DB_PATH` | no | `$HOME/.automaton/finance.db` | Put on the mounted volume |
| `FINANCE_CONFIRMATIONS` | no | `10` | Confirmations before revenue counts |
| `FINANCE_PAYOUT_INTERVAL_MS` | no | `300000` | Payout check period |
| `FINANCE_SCAN_INTERVAL_MS` | no | `60000` | Incoming transfer scan period |
| `FINANCE_DESTINATION_DELAY_HOURS` | no | `24` | Delay before a changed destination activates |
| `FINANCE_START_BLOCK` | no | current block | First block the scanner reads |
| `FINANCE_EMERGENCY_STOP` | no | unset | `1`/`true` blocks all payouts at boot and while set |
| `PORT` | no | `8080` | HTTP port (Railway sets it) |

Agent service (optional): `FINANCE_API_URL` (the worker's private URL) and the same `AGENT_API_TOKEN`.

## Configure the treasury signer securely

1. Generate a **new** key used for nothing else, for example `node -e "console.log(require('viem/accounts').generatePrivateKey())"`. Never reuse the owner's wallet or the agent's wallet.
2. Put it only in the finance worker service's variables, as a sealed variable. Do not put it in the agent service, the repo, `.env` files that are committed, or chat.
3. Fund the treasury address with a small amount of ETH on Base for gas. Revenue arrives as USDC.
4. Keep the owner's own wallet out of it: only its public address goes in `OWNER_PAYOUT_ADDRESS`.
5. Run the worker with its own Railway volume mounted at `/data` and `HOME=/data` (or set `FINANCE_DB_PATH`).

## Activate automatic payouts

Payouts ship **off**. After the worker is up and the dashboard shows your treasury and destination:

1. Test on `FINANCE_NETWORK=base-sepolia` first with testnet funds.
2. Sign in to the dashboard, enter the owner token in the confirmation field, tick *Automatic payouts*, Apply.
3. Defaults: owner 80%, reserve 20%, minimum payout $25, max single $500, daily limit $1000, minimum operating balance $5. Change them in *Controls*.

To stop: *Pause* (reversible), *Emergency stop* (pauses everything and turns payouts off; clearing it needs the owner token and leaves payouts off), or set `FINANCE_EMERGENCY_STOP=1`.

## Orders and payments

`POST /api/orders` (owner session) or `POST /api/agent/orders` (agent token) creates an order with `amountUsdc`,
`description` and optional `customerAddress`. The customer sends USDC to the treasury address on Base and submits
`POST /api/payments/claim {"txHash": "0x…", "orderId": "…"}`. The worker verifies it on-chain before crediting anything.
If an order has a `customerAddress`, only transfers from that address are credited.

## Tests

`pnpm test` runs everything. The finance tests are in `src/__tests__/finance/` (names start with `financial:` so
`pnpm run test:financial` selects them) and use an in-memory chain; no network, no funds.

## Known limits

- Reserve is logical, not a separate wallet.
- A payout that is signed but never mined is rebroadcast and reported as stuck; it is not replaced with a higher-fee transaction automatically.
- The agent has no built-in tool for the finance API yet; it can call the HTTP endpoints with the bearer token.
- Log scanning and live broadcasting have been exercised against mocks and a read-only mainnet RPC, not with real funds. Run a Base Sepolia end-to-end test before enabling mainnet payouts.
