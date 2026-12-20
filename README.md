# Photo Mitra

[![Download for Android](https://img.shields.io/badge/Download%20for%20Android-238636?style=for-the-badge)](https://github.com/JeelNandaniya8/photo-mitra/releases/download/v0.1-preview.2/PhotoMitra-0.1-preview.2-arm64.apk)

**Android Preview 2 · Test build · Android 10+ (ARM64)**  
This repository is private. Sign in to GitHub with repository access to download.

**Find the photos your friends are in. Choose which ones to share.**

After a trip, you might have hundreds of photos on your phone. Mira wants the ones she's in. With her permission, Photo Mitra finds likely matches on your Android device and puts them in a queue for you to review. If the photos are in someone else's ZIP archive, you can search that too.

**Android 10+ · Native Kotlin · Internal preview**

[![Android APK downloads on GitHub Releases](docs/assets/android-download.svg)](https://github.com/JeelNandaniya8/photo-mitra/releases)

**Preview pending.** The button opens GitHub Releases. The Android 10+ ARM64 test APK is awaiting upload. Only people with access to this private repository can view its releases.

You can try the sample gallery without an account, a wallet or access to your photos. Live account services and connected face-reference exchange are disabled in the default build.

| Photos | People | Photo Finder |
| :---: | :---: | :---: |
| ![Sample gallery with a mountain landscape and a grid of trip photos](docs/screenshots/album/after/07-photos.png) | ![Fictional friends with suggested and uncertain photo counts](docs/screenshots/album/after/13-design-people.png) | ![Dark mode with folder, individual photo, ZIP and Drive options](docs/screenshots/album/after/35-dark-finder.png) |

Android emulator screenshots with sample photos and fictional profiles. [Watch the 24-second demo](docs/screenshots/album/photo-mitra.mp4) · [Sample photography credits](docs/SAMPLE_PHOTOGRAPHY.md)

## Try it

### Browse without granting gallery access

Choose **Explore sample gallery** on the welcome screen. Open a photo, swipe to the next one and swipe down to return. The five bundled photos illustrate the gallery layout. They have no connection to anyone in People.

### Find yourself in an album

1. Open **Finder**. Choose individual photos, a folder or a ZIP you have permission to search. ZIPs are read directly without unpacking the whole archive.
2. Choose who to look for. A guest can agree in person to use a portrait for this search only. Confirm permission for the album and start the search.
3. Review possible matches as they appear. **Uncertain** photos start unchecked. Preview the originals before saving or sharing your selection.

Have a **Google Drive folder link**? In **Finder → Google Drive**, paste the link and choose **Open link in another app**. Pick a trusted app, download permitted photos or a ZIP, then return to **Choose photos** or **Open ZIP**. You can also select individual files in Android’s Drive provider if available. Downloads may use mobile data. [Photo Finder](docs/PHOTO_FINDER.md) searches only the files you select. Direct Drive API scanning stays disabled.

### Share with a friend offline

1. On the phone with the group photos, open **People → Connect a friend**. Save an invitation file and give it to your friend.
2. Your friend opens it, compares the code with you, chooses a portrait of themselves and returns an encrypted reply.
3. Open the reply, compare the second code together and choose **Add friend**. This gives permission in one direction. Reverse the roles if you both want to find each other.
4. Open your friend's queue. Check **Suggested** and **Uncertain**, review the total selection, then tap **Send**. Choose the app and recipient in Android's share menu.

A group photo can remain pending for several friends independently. Opening the share menu records a local handoff. Photo Mitra cannot confirm delivery. If you cancel, **Undo last share** restores the pending items. It cannot recall a copy another app received.

## Privacy and limits

- Face detection and comparison run on the device using OpenCV YuNet and SFace. A match can be wrong, especially with small faces, poor lighting or similar appearances. Always review the photo and recipient.
- You control gallery access. Offline pairing sends an encrypted face reference to the friend you approve. Photo Mitra does not upload the gallery for recognition. Revocation cannot recover copies someone already made.
- People scans up to 20,000 listed rows per pass and keeps up to 4,096 match decisions in memory. A partial scan can miss photos. Finder has [separate limits](docs/PHOTO_FINDER.md).
- Send rechecks the reviewed revision and stages temporary read-only snapshots. A selection can contain up to 100 photos, subject to 16 MiB per photo and 64 MiB total. Original files may contain location metadata.

Read about [local enrollment](docs/LOCAL_FACE_REFERENCE.md), [privacy boundaries](docs/PRIVACY_EVALUATION.md) and [optional wallet verification](docs/ETHEREUM.md). A wallet proves control of an address and grants no photo access.

## Build locally

Use JDK 17, Android SDK Platform 37 and Build Tools 36.0.0. Set `JAVA_HOME` and `ANDROID_HOME` for your installation. The Gradle wrapper pins Gradle 9.4.1. The debug build targets **arm64-v8a**. Use an isolated ARM64 Android emulator with fictional data.

Run from the directory containing `gradlew` and `androidApp/`.

```sh
./gradlew --dependency-verification strict :androidApp:assembleDebug
```

Open the project in Android Studio and run `androidApp` on the dedicated emulator. The debug APK is written to `androidApp/build/outputs/apk/debug/androidApp-debug.apk`. The offline build needs no Firebase credentials.

<details>
<summary>Local checks and emulator preview</summary>

```sh
./gradlew --dependency-verification strict :core:test :androidApp:lintDebug
./gradlew --dependency-verification strict :androidApp:assembleDebugAndroidTest
python3 scripts/source_preflight.py
```

The second command builds the instrumentation package. Running device tests is a separate step. Never use a personal gallery for fixtures.

For the optional live preview, create an ARM64 AVD named `PhotoFriends_UI` using `system-images;android-36;default;arm64-v8a`. Start it in one terminal.

```sh
"$ANDROID_HOME/emulator/emulator" -avd PhotoFriends_UI -port 5580 -cores 2 -memory 2048 -no-audio
```

After Android starts, run these commands in another terminal with the same SDK environment.

```sh
python3 scripts/live_native_preview.py --refresh --sample-preview
python3 scripts/live_native_preview.py --watch --sample-preview
```

Interact in the emulator. The [browser viewer](http://127.0.0.1:8765/) is read-only. Refresh installs the existing debug APK. Watch mode builds changes while the viewer is visible. Pause updates with `touch .preview-build-paused` before manual builds or device work. Remove the marker to resume if you created it. The separate `scripts/capture_native_ui.py` script clears test app data on the dedicated emulator.

For the standalone workflow, see [Contributing](CONTRIBUTING.md). With Node 22, Python 3 and the Android tools installed, `sh scripts/verify-local.sh --install-locked` installs locked dependencies and runs local checks. The [Firebase emulator checks](docs/RELEASE_REVIEW.md#18-december-follow-up) use JRE 21 and Firebase CLI 15.30.0 separately.

</details>

## Project status

The offline app is an internal engineering build. The connected implementation has been exercised locally with fictional accounts. Production use still requires a supported non-exportable-key HPKE implementation, independent hardware attestation, physical-device and spoken TalkBack testing, consented recognition evaluation, independent security and privacy review, hosted validation and deployment approval.

| For | Start here |
| --- | --- |
| Android and backend design | [Connected architecture](docs/CONNECTED_ARCHITECTURE.md) · [Local containers](hosting/README.md) · [Pilot operations](docs/PRODUCTION_PILOT.md) |
| Verification evidence | [Completion tracker](docs/FINAL_COMPLETION_TRACKER.md) · [Progress log](docs/OFFLINE_PROGRESS.md) · [Release review](docs/RELEASE_REVIEW.md) |
| Contributors | [Handover](docs/FINAL_PROJECT_HANDOVER.md) · [Contributing](CONTRIBUTING.md) · [Security policy](SECURITY.md) · [Code of conduct](CODE_OF_CONDUCT.md) |

## Credits and licensing

Directed by **Jeel Unbound** and developed with AI assistance. Photo Mitra is a provisional name.

This checkout includes the [Apache 2.0 text](LICENSE) and [NOTICE](NOTICE). Final public licensing and asset redistribution approval are pending. The [recognition models and third-party components](docs/third-party/README.md) and [sample photos](docs/SAMPLE_PHOTOGRAPHY.md) have separate terms.
