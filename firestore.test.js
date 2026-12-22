const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_123";
const BOB_UID = "bob_456";
const CHARLIE_UID = "charlie_789";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("Unauthenticated user cannot read or write users, sessions, or papers", async () => {
  const unauth = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauth.collection("users").doc(ALICE_UID).get());
  await assertFails(unauth.collection("sessions").get());
  await assertFails(unauth.collection("sessions").doc("SP-TEST-1001").get());
  await assertFails(
    unauth.collection("sessions").doc("SP-TEST-1001").collection("papers").doc("p1").get()
  );
});

test("User settings: owner CRUD succeeds, cross-user fails", async () => {
  const alice = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bob = testEnv.authenticatedContext(BOB_UID).firestore();
  const ts = new Date(Date.now() - 2000);

  await assertSucceeds(
    alice.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      deviceLabel: "Galaxy Tab A7",
      activeSessionId: "SP-TEST-1001",
      preferredLanguage: "AUTO",
      createdAt: ts,
      updatedAt: ts,
    })
  );

  await assertSucceeds(
    alice.collection("users").doc(ALICE_UID).update({
      deviceLabel: "Galaxy A11",
      activeSessionId: "SP-TEST-1001",
      preferredLanguage: "ARABIC",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  await assertFails(bob.collection("users").doc(ALICE_UID).get());
  await assertFails(
    bob.collection("users").doc(ALICE_UID).update({
      deviceLabel: "Hijack",
      updatedAt: new Date(Date.now() - 500),
    })
  );
});

test("Study session: create, filtered list, PIN join, and unauthorized denial", async () => {
  const alice = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bob = testEnv.authenticatedContext(BOB_UID).firestore();
  const charlie = testEnv.authenticatedContext(CHARLIE_UID).firestore();
  const ts = new Date(Date.now() - 3000);

  // Alice creates session
  await assertSucceeds(
    alice.collection("sessions").doc("SP-MATH-4821").set({
      ownerUid: ALICE_UID,
      name: "Physics Lab",
      joinPin: "4821",
      memberUids: [ALICE_UID],
      paperCount: 0,
      createdAt: ts,
      updatedAt: ts,
    })
  );

  // Filtered query matching Kotlin repository succeeds
  await assertSucceeds(
    alice.collection("sessions").where("memberUids", "array-contains", ALICE_UID).get()
  );

  // Unfiltered query rejected
  await assertFails(alice.collection("sessions").get());

  // Bob cannot read before joining
  await assertFails(bob.collection("sessions").doc("SP-MATH-4821").get());

  // Bob fails with wrong PIN
  await assertFails(
    bob.collection("sessions").doc("SP-MATH-4821").update({
      memberUids: [ALICE_UID, BOB_UID],
      lastJoinPin: "0000",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Bob joins with matching PIN
  await assertSucceeds(
    bob.collection("sessions").doc("SP-MATH-4821").update({
      memberUids: [ALICE_UID, BOB_UID],
      lastJoinPin: "4821",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Now Bob can read; Charlie still cannot
  await assertSucceeds(bob.collection("sessions").doc("SP-MATH-4821").get());
  await assertFails(charlie.collection("sessions").doc("SP-MATH-4821").get());

  // Alice rejects invalid future timestamp or ghost field
  await assertFails(
    alice.collection("sessions").doc("SP-BAD-9999").set({
      ownerUid: ALICE_UID,
      name: "Future",
      joinPin: "1234",
      memberUids: [ALICE_UID],
      paperCount: 0,
      createdAt: new Date(Date.now() + 60000),
      updatedAt: ts,
    })
  );
});

test("Papers: create, solve update, filtered query, member sync, and shadow-field rejection", async () => {
  const alice = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bob = testEnv.authenticatedContext(BOB_UID).firestore();
  const charlie = testEnv.authenticatedContext(CHARLIE_UID).firestore();
  const ts = new Date(Date.now() - 5000);

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("sessions").doc("SP-EXAM-1234").set({
      ownerUid: ALICE_UID,
      name: "Exam Prep",
      joinPin: "9988",
      memberUids: [ALICE_UID, BOB_UID],
      paperCount: 0,
      createdAt: ts,
      updatedAt: ts,
    });
  });

  // Valid Kotlin create payload (no `id` field!)
  await assertSucceeds(
    alice.collection("sessions").doc("SP-EXAM-1234").collection("papers").doc("paper_1").set({
      sessionId: "SP-EXAM-1234",
      authorUid: ALICE_UID,
      deviceLabel: "Galaxy Tab A7",
      memberUids: [ALICE_UID, BOB_UID],
      imageHash: "A1B2C3D4E5F60718",
      source: "CAMERA_AUTO",
      status: "SOLVING",
      subject: "Analyzing",
      language: "AUTO",
      title: "Captured paper…",
      sharpnessScore: 142.5,
      questions: [],
      localImagePath: "/data/user/0/app/files/captures/p1.jpg",
      createdAt: ts,
      updatedAt: ts,
    })
  );

  // Reject ghost `id` field matching @DocumentId trap
  await assertFails(
    alice.collection("sessions").doc("SP-EXAM-1234").collection("papers").doc("paper_bad").set({
      id: "paper_bad",
      sessionId: "SP-EXAM-1234",
      authorUid: ALICE_UID,
      deviceLabel: "Galaxy Tab A7",
      memberUids: [ALICE_UID, BOB_UID],
      imageHash: "A1B2C3D4E5F60718",
      source: "CAMERA_AUTO",
      status: "SOLVING",
      subject: "Analyzing",
      language: "AUTO",
      title: "Bad paper",
      sharpnessScore: 100.0,
      questions: [],
      createdAt: ts,
      updatedAt: ts,
    })
  );

  // Author updates with solved Arabic/English questions
  await assertSucceeds(
    alice.collection("sessions").doc("SP-EXAM-1234").collection("papers").doc("paper_1").update({
      status: "SOLVED",
      title: "Quadratic Equation Practice",
      subject: "Mathematics",
      language: "ENGLISH",
      questions: [
        {
          number: "Q1",
          questionText: "Solve x^2 - 5x + 6 = 0",
          finalAnswer: "x = 2 or x = 3",
          steps: ["Factor (x - 2)(x - 3) = 0", "Set each factor to zero"],
          confidenceNote: "",
        },
      ],
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Bob can query papers in shared session
  await assertSucceeds(
    bob
      .collection("sessions")
      .doc("SP-EXAM-1234")
      .collection("papers")
      .where("memberUids", "array-contains", BOB_UID)
      .get()
  );

  // Charlie cannot list unfiltered, spoof Alice's UID, or get Alice's paper directly
  await assertFails(
    charlie.collection("sessions").doc("SP-EXAM-1234").collection("papers").get()
  );
  await assertFails(
    charlie
      .collection("sessions")
      .doc("SP-EXAM-1234")
      .collection("papers")
      .where("memberUids", "array-contains", ALICE_UID)
      .get()
  );
  await assertFails(
    charlie.collection("sessions").doc("SP-EXAM-1234").collection("papers").doc("paper_1").get()
  );
  const charlieSnap = await assertSucceeds(
    charlie
      .collection("sessions")
      .doc("SP-EXAM-1234")
      .collection("papers")
      .where("memberUids", "array-contains", CHARLIE_UID)
      .get()
  );
  if (charlieSnap.size !== 0) {
    throw new Error(`Expected 0 papers for non-member Charlie, got ${charlieSnap.size}`);
  }

  // Bob cannot overwrite Alice's solved answer
  await assertFails(
    bob.collection("sessions").doc("SP-EXAM-1234").collection("papers").doc("paper_1").update({
      title: "Tampered",
      updatedAt: new Date(Date.now() - 500),
    })
  );
});
