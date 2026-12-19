import { HttpsError } from "firebase-functions/v2/https";

const PAGE = 20;
export async function advanceDeletion(db, auth, uid) {
  const account = db.collection("accounts").doc(uid);
  const task = db.collection("deletions").doc(uid);
  const profile = db.collection("profiles").doc(uid);
  const phase = await db.runTransaction(async tx => {
    const [state, job, owned] = await Promise.all([tx.get(account), tx.get(task), tx.get(profile)]);
    if (!job.exists || !["deleting", "deleted"].includes(state.data()?.status)) {
      throw new HttpsError("permission-denied", "Deletion unavailable.");
    }
    if (job.data().phase !== "pending") return job.data().phase;
    const groups = ["relationships", "pins", "grants", "relationshipOperations", "referenceRevisions", "relay", "deliveries"]
      .map(collection => db.collection(collection).where("members", "array-contains", uid).limit(PAGE));
    groups.push(db.collection("devices").where("uid", "==", uid).limit(PAGE));
    groups.push(db.collection("challenges").where("actor", "==", uid).limit(PAGE));
    const pages = await Promise.all(groups.map(query => tx.get(query)));
    const username = owned.data()?.username;
    const reservation = username ? await tx.get(db.collection("usernames").doc(username)) : null;
    if (reservation?.data()?.uid === uid) tx.delete(reservation.ref);
    if (owned.exists) tx.delete(profile);
    tx.delete(db.collection("attestationReservations").doc(uid));
    for (const name of ["lookupBudgets", "deviceBudgets", "relationshipBudgets", "relayStatusBudgets", "proofBudgets", "attestationBudgets", "cloudBudgets", "pilotMembers"]) tx.delete(db.collection(name).doc(uid));
    for (const page of pages) for (const entry of page.docs) tx.delete(entry.ref);
    if (pages.some(page => page.size === PAGE)) {
      tx.update(task, { nextAttempt: new Date() });
      return "pending";
    }
    tx.update(account, { status: "deleted" });
    tx.update(task, { phase: "auth" });
    return "auth";
  });
  if (phase !== "auth") return { phase };
  try {
    await auth.revokeRefreshTokens(uid);
    await auth.deleteUser(uid);
  } catch (failure) {
    if (failure.code !== "auth/user-not-found") throw new HttpsError("unavailable", "Deletion can be retried.");
  }
  await db.runTransaction(async tx => {
    const job = await tx.get(task);
    if (job.data()?.phase === "auth") tx.update(task, { phase: "complete", completedAt: new Date() });
  });
  return { phase: "complete" };
}

export async function maintain(db, auth) {
  const now = new Date();
  const expired = ["relay", "deliveries", "challenges", "lookupBudgets", "deviceBudgets", "relationshipBudgets", "relayStatusBudgets", "proofBudgets",
    "relationshipOperations", "cloudBudgets", "attestationReservations", "attestationBudgets"];
  for (const name of expired) {
    await db.runTransaction(async tx => {
      const page = await tx.get(db.collection(name).where("expiresAt", "<=", now).limit(PAGE));
      for (const entry of page.docs) tx.delete(entry.ref);
    });
  }
  const tasks = await db.collection("deletions").where("phase", "in", ["pending", "auth"]).orderBy("nextAttempt").limit(PAGE).get();
  const legacy = tasks.size < PAGE
    ? (await db.collection("deletions").where("phase", "in", ["pending", "auth"]).limit(PAGE).get())
      .docs.filter(task => !task.data().nextAttempt).slice(0, PAGE - tasks.size)
    : [];
  let deferred = 0;
  for (const task of [...tasks.docs, ...legacy]) {
    try { await advanceDeletion(db, auth, task.id); }
    catch {
      deferred++;
      // Rotate failed work behind the rest of the queue; retain the original request time.
      await db.runTransaction(async tx => {
        const current = await tx.get(task.ref);
        if (["pending", "auth"].includes(current.data()?.phase)) tx.update(task.ref, { nextAttempt: new Date() });
      });
    }
  }
  return { inspected: tasks.size + legacy.length, deferred };
}
