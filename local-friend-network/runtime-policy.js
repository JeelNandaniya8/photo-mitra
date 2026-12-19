export const DEMO = "demo-photo-mitra-auth";
export const REGION = "us-central1";
const projectId = /^[a-z][a-z0-9-]{4,28}[a-z0-9]$/;
const appId = /^1:[0-9]+:android:[a-f0-9]+$/;
const cloudOperations = new Set(["profileSave", "find", "list", "change", "deleteBegin"]);

function isLoopbackEndpoint(value) {
  const port = /^127\.0\.0\.1:(\d{1,5})$/.exec(value ?? "")?.[1];
  return port !== undefined && Number(port) >= 1 && Number(port) <= 65535;
}

export function localRuntime(env) {
  // The v2 Firebase emulator supplies Cloud Run-compatible variables with revision "1".
  const emulatorCallable = env.K_SERVICE === "friendNetwork" && env.K_REVISION === "1" &&
    env.FUNCTION_TARGET === "friendNetwork" && env.FIREBASE_DEBUG_MODE === "true";
  return env.FUNCTIONS_EMULATOR === "true" && env.GCLOUD_PROJECT === DEMO &&
    !env.K_CONFIGURATION && (!env.K_SERVICE || emulatorCallable) && !env.PM_ENVIRONMENT &&
    isLoopbackEndpoint(env.FIREBASE_AUTH_EMULATOR_HOST) &&
    isLoopbackEndpoint(env.FIRESTORE_EMULATOR_HOST);
}

export function cloudRuntime(env) {
  if (!env.K_SERVICE || Object.keys(env).some(k => /EMULATOR|^PM_LOCAL_|^FIREBASE_DEBUG|^FIREBASE_AUTH_HOST|^FIRESTORE_HOST/.test(k)) ||
      env.GOOGLE_APPLICATION_CREDENTIALS ||
      !["staging", "production"].includes(env.PM_ENVIRONMENT)) return null;
  const staging = env.PM_STAGING_PROJECT ?? "";
  const production = env.PM_PRODUCTION_PROJECT ?? "";
  if (!projectId.test(staging) || !projectId.test(production) || staging === production ||
      [staging, production].some(id => id.startsWith("demo-"))) return null;
  const project = env.PM_ENVIRONMENT === "staging" ? staging : production;
  try {
    if (JSON.parse(env.FIREBASE_CONFIG ?? "{}")?.projectId !== project ||
        (env.GCLOUD_PROJECT && env.GCLOUD_PROJECT !== project) ||
        (env.GOOGLE_CLOUD_PROJECT && env.GOOGLE_CLOUD_PROJECT !== project)) return null;
  } catch { return null; }
  if (env.PM_CALLER_SERVICE_ACCOUNT !== 'pm-friend-api@' + project + '.iam.gserviceaccount.com' ||
      env.PM_MAINTENANCE_SERVICE_ACCOUNT !== 'pm-friend-maintenance@' + project + '.iam.gserviceaccount.com') return null;
  return {
    project,
    appId: appId.test(env.PM_ANDROID_APP_ID ?? "") ? env.PM_ANDROID_APP_ID : null,
    metadata: env.PM_METADATA_ENABLED === "true",
    deletion: env.PM_DELETION_ENABLED === "true" && env.PM_MAINTENANCE_ENABLED === "true",
    maintenance: env.PM_MAINTENANCE_ENABLED === "true",
  };
}

export const isMetadataOperation = op => cloudOperations.has(op);

export function cloudAllows(runtime, operation, callingApp) {
  return !!runtime?.appId && runtime.appId === callingApp && cloudOperations.has(operation) &&
    (operation === "deleteBegin" ? runtime.deletion : runtime.metadata);
}

// Admission switches reject new requests independently of cleanup already accepted.
export function cloudControlAllows(operation, control, member) {
  if (!cloudOperations.has(operation)) return false;
  return operation === "deleteBegin" ? control?.deletion === true :
    control?.metadata === true && member?.active === true;
}

export async function verifiedCloudCaller(project, claimedAuth, authorization, verify) {
  const verifiedEmail = token => token?.aud === project && token.email_verified === true &&
    token.firebase?.sign_in_provider === "password";
  if (!verifiedEmail(claimedAuth?.token) || typeof claimedAuth?.uid !== "string" ||
      !/^[A-Za-z0-9_-]{1,128}$/.test(claimedAuth.uid)) return null;
  const bearer = authorization?.match(/^Bearer ([A-Za-z0-9_.-]+)$/i);
  if (!bearer) return null;
  const live = await verify(bearer[1], true).catch(() => null);
  return live?.uid === claimedAuth.uid && verifiedEmail(live) ? live : null;
}
