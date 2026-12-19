import { initializeApp } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";
import { getFirestore } from "firebase-admin/firestore";
import { maintain } from "./maintenance.js";

const projectId = "demo-photo-mitra-auth";
if (process.env.FIREBASE_AUTH_EMULATOR_HOST !== "127.0.0.1:9099" ||
    process.env.FIRESTORE_EMULATOR_HOST !== "127.0.0.1:8080" || process.env.GCLOUD_PROJECT !== projectId) {
  throw new Error("The maintenance worker requires the exact demo emulator environment.");
}
const app = initializeApp({ projectId });
const repeat = process.argv.includes("--watch");
do {
  try {
    const result = await maintain(getFirestore(app), getAuth(app));
    if (result.inspected) console.log("Deletion maintenance", result);
  } catch {
    console.error("Maintenance deferred; retry the local worker.");
    if (!repeat) process.exitCode = 1;
  }
  if (repeat) await new Promise(resolve => setTimeout(resolve, 30000));
} while (repeat);
