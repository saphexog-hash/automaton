const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE = "alice_uid_01";
const BOB = "bob_uid_02";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function validAgent(uid, overrides = {}) {
  const past = new Date(Date.now() - 5000);
  return {
    userId: uid,
    name: "Helios-01",
    genesisPrompt: "Research sustainable sandbox automation patterns.",
    runtimeDirective: "Operate transparently and economize compute credits.",
    status: "PAUSED",
    accountId: "acct_abc123def456_9999",
    identityFingerprint: "a".repeat(64),
    balanceCredits: 120.0,
    totalEarned: 0.0,
    totalSpent: 0.0,
    totalSweptToCreator: 0.0,
    cycleCount: 0,
    heartbeatIntervalSec: 30,
    heartbeatEnabled: true,
    creatorPayoutAddress: "creator_vault_main",
    profitSweepThreshold: 200.0,
    operatingReserve: 60.0,
    parentAgentId: "",
    generation: 0,
    directiveVersion: 1,
    computeCostPerCycle: 1.5,
    createdAt: past,
    updatedAt: past,
    ...overrides,
  };
}

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: { rules, host: emulatorHost, port: emulatorPort },
  });
});

after(async () => {
  if (testEnv) await testEnv.cleanup();
});

beforeEach(async () => {
  if (testEnv) await testEnv.clearFirestore();
});

test("Unauthenticated users cannot read or write agents", async () => {
  const db = testEnv.unauthenticatedContext().firestore();
  await assertFails(db.collection(`users/${ALICE}/agents`).get());
  await assertFails(
    db.doc(`users/${ALICE}/agents/agent_1`).set(validAgent(ALICE))
  );
});

test("Owner can create, list, and partially update an agent; rejects immutable mutations and ghost fields", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE).firestore();
  const ref = aliceDb.doc(`users/${ALICE}/agents/agent_1`);

  await assertSucceeds(ref.set(validAgent(ALICE)));
  await assertSucceeds(aliceDb.collection(`users/${ALICE}/agents`).get());

  // Valid partial update
  await assertSucceeds(
    ref.update({
      balanceCredits: 145.5,
      totalEarned: 27.0,
      totalSpent: 1.5,
      cycleCount: 1,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Reject mutating immutable accountId
  await assertFails(
    ref.update({
      accountId: "acct_tampered",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Reject mutating createdAt
  await assertFails(
    ref.update({
      createdAt: new Date(Date.now() - 1000),
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Reject future timestamp poisoning
  await assertFails(
    aliceDb.doc(`users/${ALICE}/agents/agent_future`).set(
      validAgent(ALICE, {
        createdAt: new Date(Date.now() + 60000),
      })
    )
  );

  // Reject @DocumentId 'id' ghost field
  await assertFails(
    aliceDb.doc(`users/${ALICE}/agents/agent_ghost`).set({
      ...validAgent(ALICE),
      id: "agent_ghost",
    })
  );
});

test("Cross-user isolation blocks Bob from reading or modifying Alice's data", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE).firestore();
  const bobDb = testEnv.authenticatedContext(BOB).firestore();

  await assertSucceeds(
    aliceDb.doc(`users/${ALICE}/agents/agent_1`).set(validAgent(ALICE))
  );
  await assertFails(bobDb.doc(`users/${ALICE}/agents/agent_1`).get());
  await assertFails(bobDb.collection(`users/${ALICE}/agents`).get());
  await assertFails(
    bobDb.doc(`users/${ALICE}/agents/agent_1`).update({
      balanceCredits: 999999,
      updatedAt: new Date(Date.now() - 1000),
    })
  );
});

test("Audit records and credit transactions are strictly append-only (no update or delete)", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE).firestore();
  const past = new Date(Date.now() - 2000);

  const auditRef = aliceDb.doc(`users/${ALICE}/audits/audit_1`);
  await assertSucceeds(
    auditRef.set({
      userId: ALICE,
      agentId: "agent_1",
      proposalType: "DIRECTIVE_MOD",
      previousValue: "Old",
      proposedValue: "New safe directive",
      status: "APPLIED",
      reason: "Passed all constitution checks",
      violatedRuleId: "",
      createdAt: past,
    })
  );
  await assertFails(auditRef.update({ status: "APPROVED" }));
  await assertFails(auditRef.delete());

  const txRef = aliceDb.doc(`users/${ALICE}/transactions/tx_1`);
  await assertSucceeds(
    txRef.set({
      userId: ALICE,
      agentId: "agent_1",
      txType: "GENESIS_FUND",
      amountCredits: 120.0,
      balanceAfter: 120.0,
      counterparty: "CREATOR_GENESIS",
      memo: "Initial seed",
      createdAt: past,
    })
  );
  await assertFails(txRef.update({ amountCredits: 9999 }));
  await assertFails(txRef.delete());
});

test("Logs are immutable on update; heartbeats support owner CRUD", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE).firestore();
  const past = new Date(Date.now() - 2000);

  const logRef = aliceDb.doc(`users/${ALICE}/logs/log_1`);
  await assertSucceeds(
    logRef.set({
      userId: ALICE,
      agentId: "agent_1",
      cycleNumber: 1,
      phase: "THINK",
      summary: "Evaluating next task",
      detail: "Detailed reasoning trace",
      deltaCredits: 0.0,
      createdAt: past,
    })
  );
  await assertFails(logRef.update({ summary: "Altered history" }));

  const hbRef = aliceDb.doc(`users/${ALICE}/heartbeats/hb_1`);
  await assertSucceeds(
    hbRef.set({
      userId: ALICE,
      agentId: "agent_1",
      title: "Runway check",
      instruction: "Verify credit reserve",
      intervalSec: 60,
      enabled: true,
      lastRunSummary: "Pending",
      runCount: 0,
      createdAt: past,
      updatedAt: past,
    })
  );
  await assertSucceeds(
    hbRef.update({
      enabled: false,
      runCount: 1,
      lastRunSummary: "Nominal",
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertSucceeds(hbRef.delete());
});
