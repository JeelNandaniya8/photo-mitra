"""Create a CycloneDX runtime inventory from offline Gradle, lock and image evidence."""
import base64, hashlib, json, os, zipfile, sys

if not __debug__:
    sys.exit("SBOM assertions must be enabled")
from pathlib import Path
from check import inputs, validate, npm
from urllib.parse import quote
from xml.etree import ElementTree as ET

root = Path(__file__).resolve().parents[2]
cache = Path(os.environ["D"])
data = cache / "sbom"
items, edges = {}, {}


def read(path):
    return json.loads(path.read_text())


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def add(ref, name, version=None, kind="library", license=None, digest=None, **props):
    row = {"type": kind, "bom-ref": ref, "name": name}
    if ref.startswith("pkg:"):
        row["purl"] = ref
    if version:
        row["version"] = version
    if license:
        row["licenses"] = [{"license": {"name": license}}]
    if digest:
        row["hashes"] = [{"alg": "SHA-256", "content": digest}]
    if props:
        row["properties"] = [{"name": "pm:" + k, "value": str(v)} for k, v in props.items()]
    if ref in items and items[ref] != row:
        raise ValueError("Conflicting inventory for " + ref)
    items[ref] = row
    edges.setdefault(ref, set())
    return ref


def maven(key):
    if key.startswith("project "):
        return key.split(":")[-1]
    group, artifact, version = key.split(":")
    return f"pkg:maven/{group}/{artifact}@{version}"


jars = {}
for module in ("androidApp", "device-attestation"):
    report = read(data / (module + ".json"))
    files = {v["id"]: Path(v["file"]) for v in report["files"]}
    for entry in report["graph"]:
        key = entry["id"]
        ref = maven(key)
        if key.startswith("project "):
            add(ref, ref, kind="application" if ref == "androidApp" else "library")
        else:
            group, name, version = key.split(":")
            pom = cache / "repo" / group.replace(".", "/") / name / version / f"{name}-{version}.pom"
            licenses = []
            if pom.exists():
                licenses = [e.text.strip() for e in ET.parse(pom).findall("./{*}licenses/{*}license/{*}name") if e.text]
                if not licenses:
                    parent = ET.parse(pom).find("./{*}parent")
                    if parent is not None:
                        g,a,v = [parent.findtext("{*}"+k) for k in ("groupId","artifactId","version")]
                        inherited = cache / "repo" / g.replace(".", "/") / a / v / f"{a}-{v}.pom"
                        if inherited.exists():
                            licenses = [e.text.strip() for e in ET.parse(inherited).findall("./{*}licenses/{*}license/{*}name") if e.text]
            if key == "org.slf4j:slf4j-api:2.0.13" and not licenses:
                licenses = ["MIT"]
            f = files.get(key)
            add(ref, name, version, license=licenses[0] if len(licenses)==1 else None,
                digest=sha(f) if f else None, artifact=f.name if f else "metadata", declared=" | ".join(licenses) or "review")
            if f and f.suffix == ".aar":
                with zipfile.ZipFile(f) as archive:
                    for path in archive.namelist():
                        if path.startswith("jni/") and path.endswith(".so"):
                            native = add("native-"+key+"-"+path, path, version, "file",
                                         digest=hashlib.sha256(archive.read(path)).hexdigest())
                            edges[ref].add(native)
            if module == "device-attestation" and f:
                jars[f.name] = ref
        edges[ref].update(map(maven, entry["deps"]))

assets = root / "androidApp/src/main/assets"
manifest = read(root / "docs/third-party/opencv-model-manifest.json")
assert items[maven(manifest["sdk"]["maven"])]["hashes"][0]["content"] == manifest["sdk"]["sha256"]
for model in manifest["models"]:
    filename = model["asset"]
    assert sha(assets / "models" / filename) == model["sha256"]
    ref = add("model-"+filename, filename, model["repository_commit"], "machine-learning-model",
              "MIT" if "yunet" in filename else "Apache-2.0", model["sha256"], source=model["source_path"])
    edges["androidApp"].add(ref)
for fn in sorted((assets / "samples").glob("*.jpg")):
    edges["androidApp"].add(add("sample-"+fn.name, fn.name, kind="file", license="Unsplash License", digest=sha(fn)))

lock = read(root / "local-friend-network/package-lock.json")["packages"]
backend = add("authority", lock[""]["name"], kind="application")
refs = {"": backend}
for path, pkg in lock.items():
    if not path:
        continue
    name = pkg.get("name", path.split("node_modules/")[-1])
    version = pkg["version"]
    ref = npm(name,version)
    refs[path] = ref
    if ref not in items:
        add(ref,name,version,license=pkg.get("license") or ("MIT" if name=="limiter" else None))
    alg, encoded = pkg["integrity"].split("-",1)
    assert alg == "sha512"
    hashes = [{"alg":"SHA-512","content":base64.b64decode(encoded).hex()}]
    assert items[ref].get("hashes",hashes)==hashes
    items[ref]["hashes"] = hashes
for path, pkg in lock.items():
    for name in set(pkg.get("dependencies",{})) | set(pkg.get("optionalDependencies",{})) | set(pkg.get("peerDependencies",{})):
        parent = path
        while True:
            child = (parent + "/" if parent else "")+"node_modules/"+name
            if child in refs:
                edges[refs[path]].add(refs[child])
                break
            if not parent:
                if name in pkg.get("dependencies",{}):
                    raise ValueError(name)
                break
            parent = parent.rpartition("node_modules/")[0].rstrip("/")


for target in ("registration","refresh"):
    img = read(data/(target+".json"))
    copyrights = img["copyrights"]
    identity = (data/(target+".id")).read_text().strip()
    group = add("image-"+target,"pm-private-"+target,identity,"container",platform="linux/amd64")
    edges[group].add(backend)
    edges[group].add(add("node","Node.js",img["node"],"application",digest=img["sha"]))
    assert img["lock"] == sha(root/"local-friend-network/package-lock.json")
    for name,version,arch in img["dpkg"]:
        edges[group].add(add(f"pkg:deb/debian/{name}@{quote(version,safe='.-_')}?arch={arch}",name,version,
                             copyright_labels=" | ".join(copyrights.get(name,[])) or "review"))
    installed = set()
    for name,version,license,path in img["packages"]:
        if path.startswith("/app/"):
            key = path[5:-len("/package.json")]
            if key in refs:
                assert refs[key]==npm(name,version)
                installed.add(key)
            continue
        ref = npm(name,version)
        if ref not in items:
            add(ref,name,version,license=license)
        edges[group].add(ref)
    assert installed == set(lock)-{""}
    if img["jre"]:
        edges[group].add(add("temurin","Eclipse Temurin",img["jre"],"application"))
        assert set(img["jars"])==set(jars)|{"core.jar","device-attestation.jar"}
        # A reviewed container can predate the Android sources. Never assign
        # the container's core.jar digest to the current Android project.
        embedded = add("registration-core", "core.jar", kind="library", artifact="registration image")
        edges[embedded].update(edges["core"])
        edges["device-attestation"].remove("core")
        edges["device-attestation"].add(embedded)
        for fn,h in img["jars"].items():
            ref = embedded if fn == "core.jar" else jars.get(fn,fn[:-4])
            assert items[ref].get("hashes",[{"content":h}])[0]["content"]==h
            items[ref]["hashes"]=[{"alg":"SHA-256","content":h}]
            edges[group].add(ref)
assert all(v <= items.keys() for v in edges.values())
bom={"bomFormat":"CycloneDX","specVersion":"1.6","version":1,"metadata":{"properties":inputs()},
     "components":[items[k] for k in sorted(items)],
     "dependencies":[{"ref":k,"dependsOn":sorted(edges[k])} for k in sorted(edges)]}
validate(bom)
(root/"docs/third-party/runtime.cdx.json").write_text(json.dumps(bom,indent=2,ensure_ascii=False)+"\n")
print(len(items),"unique components",len(lock)-1,"locked entries")
