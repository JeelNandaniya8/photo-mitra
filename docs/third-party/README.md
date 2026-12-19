# On-device vision components

OpenCV Android is pinned to `org.opencv:opencv:4.13.0` for the first YuNet-2023/SFace adapter. This is an intentional compatibility pin, not a claim that it is the newest SDK. The actual resolved AAR was checked against Maven Central's SHA-256 and against the independently downloaded AAR. See `opencv-model-manifest.json`.

Models are pinned to the exact OpenCV Zoo repository commit recorded in that manifest. The actual binary byte counts and SHA-256 values were verified against the repository's Git-LFS pointer OIDs. The runtime verifies model bytes before loading them from private no-backup storage.

- YuNet 2023mar: declared MIT licence, retained in `face_detection_yunet-LICENSE`.
- SFace 2021dec FP32: declared Apache-2.0 licence, retained in `face_recognition_sface-LICENSE`.
- OpenCV SDK: Apache-2.0. Upstream notices and the third-party components it distributes keep their respective terms.

Official references: [OpenCV SDK](https://central.sonatype.com/artifact/org.opencv/opencv/4.13.0), [detector API](https://docs.opencv.org/4.13.0/javadoc/org/opencv/objdetect/FaceDetectorYN.html), [recognizer API](https://docs.opencv.org/4.13.0/javadoc/org/opencv/objdetect/FaceRecognizerSF.html), [Zoo](https://github.com/opencv/opencv_zoo).

The selected arm64 SDK's `libopencv_java4.so` and `libc++_shared.so` PT_LOAD segments were inspected and have 16,384-byte alignment. This does not replace APK ZIP alignment checks or a 16KB-page physical-device test. The internal debug build targets the isolated arm64 AVD; release ABI support has not been narrowed.

Declared model licences are not independent training-data/provenance clearance. The previously recorded SFace provenance questions remain separate release-review work. No message or issue was sent to upstream maintainers.

The generated two-portrait fixture exists in `androidApp/src/androidTest/assets/fictional_faces.png` only. It was created using the built-in imagegen tool for this project, with a prompt asking for two different fictional adults in separated front-facing studio portraits. It is not a real-user dataset and is not part of the production app assets. Its use validates native inference wiring, not accuracy, demographic performance, identity verification or liveness.

## Publication evidence

The Node lock omits the licence field for limiter 1.1.5. Its installed [MIT notice](limiter-LICENSE.txt) is preserved byte-for-byte. The offline source preflight compares the notice, model files, model notice pairs, sample manifest hashes and Gradle wrapper with recorded values. Verify wrapper updates against [Gradle release checksums](https://gradle.org/release-checksums/). Check the final transitive dependency and image inventories independently. Model training rights and redistribution of the five [sample photographs](../SAMPLE_PHOTOGRAPHY.md) remain subject to approval. Existing project licence files are unchanged.

## Runtime inventory and release decisions

[Runtime SBOM](runtime.cdx.json) uses CycloneDX 1.6 JSON. Its 611 distinct records cover the resolved Android release and verifier graphs, including metadata-only coordinates, JNI libraries by ABI, the two recognition models, five samples, the Functions lock, both local image IDs, installed Debian packages, Node, npm, Yarn, Temurin and verifier JARs. Membership edges link images to included runtimes and packages. npm SHA-512 values describe locked archives. The image inventory checks the installed versions and lock hash. Native files describe AAR inputs before packaging. The OpenCV prefab copies are not counted as separate JNI libraries.

This is a runtime inventory, not an inspection of a final signed APK. It excludes development-only tools and does not reconstruct statically linked code, dependencies embedded inside bundled JS, OS file ownership or exact post-shrinking contents. The graph checker tests inputs, references and reachability. No independent CycloneDX schema certification or vulnerability clearance. Regenerate against actual distribution artifacts before signing. Compare image IDs again after rebuilding even when inputs have not changed.

The registration image embeds its own snapshot of core.jar. Only registration-core carries that binary digest. The Android core project changed since that image was built. Cached inventory generation reproduced identical JSON. CI checks the two models, sample images, all 241 npm archive digests and dependency reachability.

The four OpenCV JNI libraries each match a prefab copy byte for byte. These eight compressed entries account for 118,136,242 bytes of the AAR. The remaining 3,559,448 bytes still differ from the published module size. This observation cannot establish publisher identity or reconcile the two artifacts.

### Reproduce locally

Use the child root and [durable environment](../FINAL_COMPLETION_TRACKER.md#files-and-restart). The two existing local review images must match the checked lock. Select the isolated JDK and wrapper cache, then run the following with no registry pulls.

```sh
export D="$PWD/.tooling/durable"
export JAVA_HOME="$D/jdk/Contents/Home" GRADLE_USER_HOME="$D/ci-home"
export ANDROID_HOME="$PWD/.tooling/preview-sdk" ANDROID_USER_HOME="$D/ci-android"
mkdir -p "$D/sbom"
./gradlew --offline --dependency-verification strict -I scripts/sbom/components.gradle inventory
sh scripts/sbom/images.sh
python3 -B scripts/sbom/generate.py
python3 -B scripts/sbom/check.py
```

### Upstream evidence

The [OpenCV release](https://opencv.org/release/opencv-4-13-0/), [Android distribution guide](https://opencv.org/opencv4android-usage-models/) and [Maven publication](https://central.sonatype.com/artifact/org.opencv/opencv/4.13.0) establish the release and channel. In the [tagged packaging script](https://github.com/opencv/opencv/blob/4.13.0/platforms/android/build_java_shared_aar.py#L127-L158), the first publication includes project metadata. A second publication overlays a modified archive containing native libraries. This is consistent with the stale size and digest in the [module](https://repo.maven.apache.org/maven2/org/opencv/opencv/4.13.0/opencv-4.13.0.module). It does not establish the exact provenance of the published bytes. See [hashes and scope](../RELEASE_REVIEW.md#restored-integration-evidence).

The [detached signature](https://repo.maven.apache.org/maven2/org/opencv/opencv/4.13.0/opencv-4.13.0.aar.asc) states issuer fingerprint `72D1 FA7F 942F 5D76 2BD1 790E AED1 E410 00A2 67FC`. No independently authenticated publisher binding for that fingerprint was found. The signature itself cannot establish this binding. Obtain an independently verified OpenCV maintainer statement or authenticated key policy, check signing subkey authority, validity and revocation at signing, and verify the exact 121,695,690-byte AAR with the trusted key. Retain signed evidence or use an independently reviewed reproducible build. No keyserver-only trust or silent checksum substitution.

### Redistribution review

- YuNet and SFace notices match the pinned Zoo [YuNet MIT](https://github.com/opencv/opencv_zoo/blob/48b10fa505aeb51fbd127fc60a5c660040e823b7/models/face_detection_yunet/LICENSE) and [SFace Apache](https://github.com/opencv/opencv_zoo/blob/48b10fa505aeb51fbd127fc60a5c660040e823b7/models/face_recognition_sface/LICENSE) declarations. Retain notices. Require independent review of training source, rights, consent and intended use before distribution.
- All five [sample pages and hashes](../SAMPLE_PHOTOGRAPHY.md) were rechecked. Each page identifies its image under the [Unsplash License](https://unsplash.com/license). The bundled, labelled preview is consistent with the stated distribution permission. Keep attribution and acquisition evidence. Check the [terms](https://unsplash.com/terms) for separate brand, artwork, property and person rights, restrictions on standalone sale and competing image collections. The page labels do not prove uploader ownership or clear standalone resale.
- Both JVM and Android graphs resolve ConnId framework and framework-internal 1.3.2 via tuweni-bytes. The [parent POM](https://repo.maven.apache.org/maven2/org/connid/connid/1.3.2/connid-1.3.2.pom) declares CDDL 1.0. Have counsel check the [covered source availability and notice provisions](https://opensource.org/license/cddl-1-0) against actual distribution. Preserve source access for covered files as required. Verify Google Android SDK, Play Core and Play Integrity terms separately. [SLF4J](https://www.slf4j.org/license.html) declares MIT.
- Check image-only redistribution separately. Debian copyright labels can cover multiple files and are not concluded package licences. Retain actual copyright texts, source offers where required, the JRE legal directory, Node and bundled tool notices. qrcode-terminal in the image npm installation lacks a licence declaration in its package manifest. Confirm the precise vendored files before distributing an image. The SBOM does not replace a notice bundle or final project licence decision.
