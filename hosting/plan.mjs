// Offline renderer. No cloud client, credentials, network operations or deploy commands.
import { readFileSync } from "node:fs";
import { pathToFileURL } from "node:url";
import { runtime, roles } from "../local-friend-network/hosted.js";

export function plan(input) {
  const { stage, staging, production, appId, number, trustVersion, approval, images, refreshUrl } = input;
  const project = stage === "production" ? production : staging;
  const account = name => name + "@" + project + ".iam.gserviceaccount.com";
  const region = "us-central1";
  if (typeof number !== "string" || !/^[1-9][0-9]{4,18}$/.test(number) || !appId?.startsWith("1:" + number + ":android:") ||
      !Number.isSafeInteger(trustVersion) || trustVersion < 1) throw Error("Review project and trust version");
  const base = { FIREBASE_CONFIG: JSON.stringify({ projectId: project }), PM_ENVIRONMENT: stage,
    PM_STAGING_PROJECT: staging, PM_PRODUCTION_PROJECT: production, PM_ANDROID_APP_ID: appId,
    PM_CALLER_SERVICE_ACCOUNT: account("pm-friend-api"), PM_MAINTENANCE_SERVICE_ACCOUNT: account("pm-friend-maintenance"),
    PM_TRUST_SHA256: approval, PM_PRIVATE_ENABLED: "false" };
  const services = {}, invokers = {};
  for (const [name, role] of Object.entries(roles)) {
    const refresh = name === "pm-trust-refresh";
    const image = images[name];
    const prefix = region + "-docker.pkg.dev/" + project + "/pm-authority/" + name + "@sha256:";
    if (!image?.startsWith(prefix) || !/^[a-f0-9]{64}$/.test(image.slice(prefix.length))) throw Error("Review image digest");
    runtime({ ...base, K_SERVICE: name, K_REVISION: "validation", PM_PRIVATE_ENABLED: "true" }, account(role));
    services[name] = { apiVersion: "serving.knative.dev/v1", kind: "Service",
      metadata: { name, annotations: { "run.googleapis.com/ingress": refresh ? "internal" : "all",
        "run.googleapis.com/invoker-iam-disabled": "false" } },
      spec: { template: { metadata: { annotations: { "autoscaling.knative.dev/minScale": "0",
        "autoscaling.knative.dev/maxScale": refresh ? "1" : "2", "run.googleapis.com/cpu-throttling": "true" } },
        spec: { serviceAccountName: account(role), containerConcurrency: 1, timeoutSeconds: 30,
          volumes: [{ name: "policy", secret: { secretName: "pm-android-trust",
            items: [{ key: String(trustVersion), path: "policy.json" }] } }],
          containers: [{ image, startupProbe: { httpGet: { path: "/healthz", port: 8080 },
              periodSeconds: 3, timeoutSeconds: 2, failureThreshold: 10 }, env: Object.entries(base).map(([name,value]) => ({ name, value })),
            volumeMounts: [{ name: "policy", mountPath: "/etc/pm" }],
            resources: { limits: { cpu: "1", memory: refresh ? "512Mi" : "1Gi" } } }] } } } };
    invokers[name] = { role: "roles/run.invoker", members: ["serviceAccount:" +
      account(refresh ? "pm-refresh-trigger" : "pm-friend-api")] };
  }
  const db = ["datastore.databases.get", "datastore.entities.get", "datastore.entities.update"];
  const dbRoles = Object.fromEntries(Object.entries({
    "pm-refresh": db, "pm-register": [...db, "datastore.entities.create", "datastore.entities.delete"]
  }).map(([id, includedPermissions]) => [id, { customRole: { title: id, stage: "GA", includedPermissions },
    binding: { role: "projects/" + project + "/roles/" + id.replace("-", "_"), members: ["serviceAccount:" + account(id)],
      condition: { title: "DefaultDatabase", expression: 'resource.name == "projects/' + project + '/databases/(default)"' } } }]));
  const iam = { dbRoles, invokers,
    authLookup: { customRole: { title: "Registration Auth lookup", stage: "GA", includedPermissions: ["firebaseauth.users.get"] },
      binding: { role: "projects/" + project + "/roles/pm_register_auth", members: ["serviceAccount:" + account("pm-register")] } },
    trustSecret: { role: "roles/secretmanager.secretAccessor", members: Object.values(roles).map(id => "serviceAccount:" + account(id)) } };
  // Only the deterministic service URL, obtained after a separately authorized rollout.
  const uri = "https://pm-trust-refresh-" + number + "." + region + ".run.app";
  if (refreshUrl != null && refreshUrl !== uri) throw Error("Review Scheduler audience");
  const scheduler = refreshUrl == null ? null : {
    name: "projects/" + project + "/locations/" + region + "/jobs/pm-trust-refresh",
    schedule: "*/15 * * * *", timeZone: "Etc/UTC", attemptDeadline: "40s",
    retryConfig: { retryCount: 2, minBackoffDuration: "30s", maxBackoffDuration: "120s", maxDoublings: 1 },
    httpTarget: { uri, httpMethod: "POST", oidcToken: { serviceAccountEmail: account("pm-refresh-trigger"), audience: uri } } };
  const alert = { displayName: "Photo Mitra private authority failure", combiner: "OR", enabled: false,
    conditions: [{ displayName: "Private service failed", conditionMatchedLog: {
      filter: 'resource.type="cloud_run_revision" AND (resource.labels.service_name="pm-trust-refresh" OR resource.labels.service_name="pm-registration") AND (severity>=ERROR OR httpRequest.status>=500)' } }],
    alertStrategy: { notificationRateLimit: { period: "300s" } }, notificationChannels: [] };
  const heartbeat = { name: "pm_refresh_success",
    filter: 'resource.type="cloud_run_revision" AND resource.labels.service_name="pm-trust-refresh" AND jsonPayload.event="trust_refresh" AND jsonPayload.status=204' };
  const absence = { displayName: "Photo Mitra refresh missing", combiner: "OR", enabled: false, notificationChannels: [],
    conditions: [{ displayName: "No trust publication for 35 minutes", conditionAbsent: {
      filter: 'resource.type="cloud_run_revision" AND metric.type="logging.googleapis.com/user/pm_refresh_success"',
      duration: "2100s", aggregations: [{ alignmentPeriod: "60s", perSeriesAligner: "ALIGN_SUM", crossSeriesReducer: "REDUCE_SUM" }]
    } }] };
  return { project, region, services, iam, scheduler, alert, heartbeat, absence };
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href)
  console.log(JSON.stringify(plan(JSON.parse(readFileSync(process.argv[2]))), null, 2));
