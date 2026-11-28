const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_uid_123";
const BOB_UID = "bob_uid_456";
const EVE_UID = "eve_uid_789";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function pastDate(msOffset = 2000) {
  return new Date(Date.now() - msOffset);
}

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

test("Unauthenticated user: denied across all collections", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(
    unauthDb.collection("users_public").where("discoverable", "==", true).get()
  );
  await assertFails(unauthDb.collection("users_private").doc(ALICE_UID).get());
  await assertFails(
    unauthDb.collection("chats").where("memberUids", "array-contains", ALICE_UID).get()
  );
  await assertFails(
    unauthDb.collection("calls").where("memberUids", "array-contains", ALICE_UID).get()
  );
});

test("users_public & users_private: owner create/update, PII isolation, and query alignment", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = pastDate(5000);

  // Valid Kotlin-mirrored PublicUser create
  await assertSucceeds(
    aliceDb.collection("users_public").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Alice",
      bio: "Tersedia • Enkripsi ujung-ke-ujung",
      publicKeyBase64: "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEFakeKeyBase64Data==",
      keyFingerprint: "A1B2 C3D4 E5F6 0718",
      online: true,
      discoverable: true,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Valid PrivateUser create (PII)
  await assertSucceeds(
    aliceDb.collection("users_private").doc(ALICE_UID).set({
      userId: ALICE_UID,
      email: "alice@example.com",
      verifiedPeerIds: [],
      readReceiptsEnabled: true,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Bob can discover Alice via filtered discoverable query, NOT read Alice's PII
  await assertSucceeds(
    bobDb.collection("users_public").where("discoverable", "==", true).get()
  );
  await assertFails(bobDb.collection("users_public").get());
  await assertFails(bobDb.collection("users_private").doc(ALICE_UID).get());
  await assertFails(
    bobDb.collection("users_public").doc(ALICE_UID).update({ displayName: "Hacked" })
  );

  // Ghost field & future timestamp rejected
  await assertFails(
    aliceDb.collection("users_public").doc(ALICE_UID).update({
      isAdmin: true,
      updatedAt: pastDate(1000),
    })
  );
  await assertFails(
    aliceDb.collection("users_public").doc(ALICE_UID).update({
      displayName: "Alice 2",
      updatedAt: new Date(Date.now() + 60000),
    })
  );
});

test("chats & messages: member E2EE write/read, @DocumentId guard, and non-member isolation", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const chatId = `${ALICE_UID}_${BOB_UID}`;
  const members = [ALICE_UID, BOB_UID];
  const created = pastDate(5000);

  // Create chat
  await assertSucceeds(
    aliceDb.collection("chats").doc(chatId).set({
      memberUids: members,
      createdBy: ALICE_UID,
      lastMessageType: "NONE",
      createdAt: created,
      updatedAt: created,
    })
  );

  // Send encrypted message (NO `id` field)
  await assertSucceeds(
    aliceDb.collection("chats").doc(chatId).collection("messages").doc("msg1").set({
      chatId,
      senderId: ALICE_UID,
      memberUids: members,
      messageType: "TEXT",
      ciphertext: "U2FsdGVkX1+encryptedCiphertextPayload==",
      iv: "MTIzNDU2Nzg5MDEy",
      senderKeyFingerprint: "A1B2 C3D4 E5F6 0718",
      createdAt: created,
      updatedAt: created,
    })
  );

  // Update chat preview
  await assertSucceeds(
    aliceDb.collection("chats").doc(chatId).update({
      lastMessageCiphertext: "U2FsdGVkX1+preview==",
      lastMessageIv: "MTIzNDU2Nzg5MDEy",
      lastMessageSenderId: ALICE_UID,
      lastMessageType: "TEXT",
      lastMessageAt: pastDate(1000),
      updatedAt: pastDate(1000),
    })
  );

  // Reject @DocumentId `id` field & message updates
  await assertFails(
    aliceDb.collection("chats").doc(chatId).collection("messages").doc("msg_bad").set({
      id: "msg_bad",
      chatId,
      senderId: ALICE_UID,
      memberUids: members,
      messageType: "TEXT",
      ciphertext: "U2FsdGVkX1==",
      iv: "MTIzNDU2Nzg5MDEy",
      senderKeyFingerprint: "A1B2 C3D4 E5F6 0718",
      createdAt: created,
      updatedAt: created,
    })
  );
  await assertFails(
    aliceDb.collection("chats").doc(chatId).collection("messages").doc("msg1").update({
      ciphertext: "tampered",
    })
  );

  // Bob (member) filtered query succeeds; Eve (non-member) fails
  await assertSucceeds(
    bobDb
      .collection("chats")
      .doc(chatId)
      .collection("messages")
      .where("memberUids", "array-contains", BOB_UID)
      .get()
  );
  await assertFails(
    eveDb.collection("chats").doc(chatId).collection("messages").get()
  );
  await assertFails(
    eveDb
      .collection("chats")
      .doc(chatId)
      .collection("messages")
      .where("memberUids", "array-contains", ALICE_UID)
      .get()
  );
  await assertFails(
    eveDb.collection("chats").doc(chatId).collection("messages").doc("msg1").get()
  );
  await assertFails(eveDb.collection("chats").doc(chatId).get());
});

test("calls & audioFrames: state machine, terminal state lock, and member isolation", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const callId = "call_test_001";
  const members = [ALICE_UID, BOB_UID];
  const created = pastDate(5000);

  // Caller starts ringing call
  await assertSucceeds(
    aliceDb.collection("calls").doc(callId).set({
      callerId: ALICE_UID,
      calleeId: BOB_UID,
      memberUids: members,
      callerName: "Alice",
      calleeName: "Bob",
      status: "ringing",
      sasCode: "KILA-EMBU-4821",
      callerMuted: false,
      calleeMuted: false,
      durationSeconds: 0,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Callee answers call -> active
  await assertSucceeds(
    bobDb.collection("calls").doc(callId).update({
      status: "active",
      updatedAt: pastDate(3000),
    })
  );

  // Active call encrypted audio frame relay
  await assertSucceeds(
    aliceDb.collection("calls").doc(callId).collection("audioFrames").doc("frame_0").set({
      callId,
      senderId: ALICE_UID,
      memberUids: members,
      sequence: 0,
      ciphertext: "ZW5jcnlwdGVkX3BjbV9hdWRpb19mcmFtZQ==",
      iv: "MTIzNDU2Nzg5MDEy",
      createdAt: pastDate(2000),
    })
  );

  // Eve cannot read call or audio frames
  await assertFails(eveDb.collection("calls").doc(callId).get());
  await assertFails(
    eveDb.collection("calls").doc(callId).collection("audioFrames").get()
  );
  await assertFails(
    eveDb
      .collection("calls")
      .doc(callId)
      .collection("audioFrames")
      .where("memberUids", "array-contains", ALICE_UID)
      .get()
  );
  await assertFails(
    eveDb.collection("calls").doc(callId).collection("audioFrames").doc("frame_0").get()
  );

  // End call -> terminal state
  await assertSucceeds(
    aliceDb.collection("calls").doc(callId).update({
      status: "ended",
      durationSeconds: 42,
      updatedAt: pastDate(1000),
    })
  );

  // Terminal state lock: cannot reopen an ended call
  await assertFails(
    bobDb.collection("calls").doc(callId).update({
      status: "active",
      updatedAt: pastDate(500),
    })
  );
});
