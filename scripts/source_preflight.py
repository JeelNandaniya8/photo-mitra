"""Offline checks for the isolated Android source candidate, before running build tools."""
import hashlib
import json
from pathlib import Path
import re
import subprocess

root = Path(__file__).resolve().parents[1]


def need(ok, label):
    if not ok:
        raise SystemExit("Source review required: " + label)


def digest(name):
    return hashlib.sha256((root / name).read_bytes()).hexdigest()


def read(name):
    return (root / name).read_text(encoding="utf-8")


def check():
    # In the parent workspace, restrict the inventory to the child and never stage it.
    raw = subprocess.check_output(["git", "ls-files", "-z", "--cached", "--others",
                                   "--exclude-standard", "--", "."], cwd=root)
    files = {s.decode() for s in raw.split(b"\0") if s}
    required = {"gradle/wrapper/gradle-wrapper.jar", "gradle/wrapper/gradle-wrapper.properties",
                "local-friend-network/package-lock.json", "docs/third-party/opencv-model-manifest.json",
                "SECURITY.md", "CONTRIBUTING.md", "LICENSE", "NOTICE", "gradlew", "gradle.properties",
                "gradle/verification-metadata.xml", "local-friend-network/registration.js"}
    need(required <= files, "incomplete candidate " + str(sorted(required - files)))
    for name in files:
        path = root / name
        need(path.is_file() and not path.is_symlink(), "missing file or symlink")
        need(not set(path.relative_to(root).parts) & {".tooling", "node_modules", "build", ".gradle",
             "consented-test-data", ".firebase"}, "generated or private directory")
        need(not re.search(r'(?i)(?:\.(?:jks|keystore|pem|p12|key|apk|aab|hprof|log)|(?:^|/)(?:\.env(?:\..+)?|\.secret\.local|(?:auth\.)?local\.properties|google-services\.json|[^/]*(?:firebase-adminsdk|service-account)[^/]*\.json))$', name)
             or path.name == ".env.example", "local configuration or generated artifact")

    # Gradle 9.4.1 published wrapper and bin checksums, independently pinned.
    need(digest("gradle/wrapper/gradle-wrapper.jar") ==
         "55243ef57851f12b070ad14f7f5bb8302daceeebc5bce5ece5fa6edb23e1145c", "Gradle wrapper")
    props = read("gradle/wrapper/gradle-wrapper.properties").splitlines()
    need([s for s in props if s.startswith("distributionUrl")] ==
         [r"distributionUrl=https\://services.gradle.org/distributions/gradle-9.4.1-bin.zip"] and
         [s for s in props if s.startswith("distributionSha256Sum")] ==
         ["distributionSha256Sum=2ab2958f2a1e51120c326cad6f385153bb11ee93b3c216c5fccebfdfbb7ec6cb"], "Gradle distribution")

    assets = "androidApp/src/main/assets/"
    models = json.loads(read("docs/third-party/opencv-model-manifest.json"))["models"]
    need(len(models) == 2 and {assets+"models/"+m["asset"] for m in models} ==
         {s for s in files if s.endswith(".onnx")}, "model inventory")
    for m in models:
        path = assets+"models/"+m["asset"]
        notice = m["source_path"].split("/")[1] + "-LICENSE"
        bundled, source = assets+"models/"+notice, "docs/third-party/"+notice
        need({bundled, source} <= files and digest(bundled) == digest(source), "model notices")
        need(re.fullmatch("[a-f0-9]{40}", m["repository_commit"]) and m["source_path"].endswith("/"+m["asset"])
             and (root/path).stat().st_size == m["bytes"] and digest(path) == m["sha256"], "model provenance")
    samples = dict(re.findall(r"^- (photo\d+\.jpg): .*?SHA-256: `([0-9a-f]{64})`", read("docs/SAMPLE_PHOTOGRAPHY.md"), re.M))
    need(len(samples) == 5 and {assets+"samples/"+s for s in samples} ==
         {s for s in files if s.startswith(assets+"samples/")}, "sample inventory")
    for name, expected in samples.items():
        need(digest(assets+"samples/"+name) == expected, "sample provenance")

    packages = json.loads(read("local-friend-network/package-lock.json"))["packages"]
    for name, pkg in packages.items():
        if name:
            need(pkg.get("integrity","").startswith("sha512-") and
                 pkg.get("resolved","").startswith("https://registry.npmjs.org/"), "locked npm source")
    overrides = json.loads(read("local-friend-network/package.json"))["overrides"]
    for name, version in [("@firebase/database-compat", "2.1.7"), ("@firebase/database", "1.1.5")]:
        need(overrides.get(name) == packages["node_modules/"+name]["version"] == version,
             "review Node 22 compatibility and lock for " + name)
    need(packages["node_modules/limiter"]["version"] == "1.1.5" and
         digest("docs/third-party/limiter-LICENSE.txt") ==
         "a3aebd11ea5598ef12949bf793311bf155ab7727181e3d373bd0b47813d41111", "limiter notice")
    allowed = set(read("hosting/Dockerfile.dockerignore").splitlines())
    for entry in ["index.js", "hosted.js"]:
        for dep in re.findall(r'from "\./([^"]+)"', read("local-friend-network/"+entry)):
            need("!local-friend-network/"+dep in allowed and "local-friend-network/"+dep in files,
                 "private image input " + dep)
    print("Child source candidate, wrapper, models, notices, samples, lock and runtime inputs OK")


if __name__ == "__main__":
    check()
