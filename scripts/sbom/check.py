"""Offline drift check for the reviewed runtime inventory. No toolchain execution."""
from pathlib import Path
import hashlib
import json
import base64
from urllib.parse import quote

ROOT = Path(__file__).resolve().parents[2]
BOM = ROOT / "docs/third-party/runtime.cdx.json"


def inputs():
    files = ["build.gradle.kts", "settings.gradle.kts", "gradle/libs.versions.toml",
             "gradle/verification-metadata.xml", "androidApp/build.gradle.kts",
             "core/build.gradle.kts", "tools/device-attestation/build.gradle.kts",
             "hosting/Dockerfile", "hosting/Dockerfile.dockerignore", "hosting/candidates.env.example",
             "local-friend-network/package.json", "local-friend-network/package-lock.json",
             "docs/third-party/opencv-model-manifest.json", "docs/SAMPLE_PHOTOGRAPHY.md"]
    return [{"name": "pm:sha256:"+path, "value": hashlib.sha256((ROOT/path).read_bytes()).hexdigest()}
            for path in files]


def npm(name, version):
    return "pkg:npm/" + quote(name, safe="/") + "@" + quote(version, safe=".-_")


def validate(bom):
    if bom["metadata"]["properties"] != inputs():
        raise ValueError("Dependency inputs changed. Regenerate and review runtime.cdx.json.")
    components = {v["bom-ref"]: v for v in bom["components"]}
    graph = {v["ref"]: set(v["dependsOn"]) for v in bom["dependencies"]}
    if (len(components) != len(bom["components"]) or len(graph) != len(bom["dependencies"])
            or graph.keys() != components.keys()):
        raise ValueError("Duplicate or missing SBOM component")
    if any(not children <= graph.keys() for children in graph.values()):
        raise ValueError("Unknown SBOM dependency")
    visited = set()
    pending = {"androidApp", "image-registration", "image-refresh"}
    while pending:
        ref = pending.pop()
        if ref in graph[ref]:
            raise ValueError("Self-reference in SBOM")
        visited.add(ref)
        pending.update(graph[ref] - visited)
    if visited != graph.keys():
        raise ValueError("Unreachable SBOM component")
    def require_hash(ref, algorithm, value):
        if components.get(ref, {}).get("hashes") != [{"alg": algorithm, "content": value}]:
            raise ValueError("Missing or incorrect digest for " + ref)

    manifest = json.loads((ROOT/"docs/third-party/opencv-model-manifest.json").read_text())
    sdk = manifest["sdk"]
    group, artifact, version = sdk["maven"].split(":")
    require_hash(f"pkg:maven/{group}/{artifact}@{version}", "SHA-256", sdk["sha256"])
    assets = ROOT / "androidApp/src/main/assets"
    for model in manifest["models"]:
        ref = "model-" + model["asset"]
        require_hash(ref, "SHA-256", model["sha256"])
        if (ref not in graph["androidApp"] or components[ref]["version"] != model["repository_commit"]
                or hashlib.sha256((assets / "models" / model["asset"]).read_bytes()).hexdigest() != model["sha256"]):
            raise ValueError("Model asset or revision mismatch")
    for sample in (assets / "samples").glob("*.jpg"):
        ref = "sample-" + sample.name
        require_hash(ref, "SHA-256", hashlib.sha256(sample.read_bytes()).hexdigest())
        if ref not in graph["androidApp"]:
            raise ValueError("Missing Android sample edge")

    if ("core" not in graph["androidApp"] or "hashes" in components["core"]
            or "registration-core" not in graph["device-attestation"]
            or "registration-core" not in graph["image-registration"]
            or "core" in graph["image-registration"] or "core" in graph["device-attestation"]
            or not components["registration-core"].get("hashes")):
        raise ValueError("Android and embedded verifier core identities must be separate")
    for image in ("image-registration","image-refresh"):
        if not {"authority","node"} <= graph[image]:
            raise ValueError("Missing image runtime")
    lock = json.loads((ROOT/"local-friend-network/package-lock.json").read_text())["packages"]
    backend = set()
    queue = {"authority"}
    while queue:
        ref = queue.pop()
        backend.add(ref)
        queue.update(graph[ref] - backend)
    for path, package in lock.items():
        if not path:
            continue
        name = package.get("name", path.split("node_modules/")[-1])
        ref = npm(name, package["version"])
        algorithm, encoded = package["integrity"].split("-",1)
        if ref not in backend or algorithm != "sha512":
            raise ValueError("Unlinked or unsupported lock entry " + ref)
        require_hash(ref, "SHA-512", base64.b64decode(encoded, validate=True).hex())



if __name__ == "__main__":
    validate(json.loads(BOM.read_text()))
    print("Runtime SBOM inputs, Android assets, npm integrity and dependency graph OK")
