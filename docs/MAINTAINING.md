# Maintaining this fork

This repository is a fork of
[Waenhancer-Dev/WaEnhancer](https://github.com/Waenhancer-Dev/WaEnhancer) with a
small set of local changes kept on top of upstream `master`.

## Remotes

| Remote | URL | Purpose |
| --- | --- | --- |
| `origin` | https://github.com/DanGLVK/WaEnhancer.git | This fork — push local changes here |
| `upstream` | https://github.com/Waenhancer-Dev/WaEnhancer.git | Upstream — read only |

## Local changes on top of upstream

List them at any time with:

```sh
git log --oneline upstream/master..HEAD
```

They are (as of the 1.7.2 rebase):

1. **`perf: startup optimizations and opt-in secure flag`** — see
   [OPTIMIZATIONS.md](OPTIMIZATIONS.md). Makes the `FLAG_SECURE` hook opt-in
   (`disable_secure_flag`), moves the bridge bind off the startup thread, adds
   `Feature.isEnabled()` gates, adds `block_updates`, defaults debug logs off,
   removes the eager resource-table parse.
2. **`fix(update-checker): compare version numbers instead of build hash`** —
   `UpdateVersion.isRemoteNewer()` in `UpdateChecker.kt`, used by both the
   in-WhatsApp update dialog and the Home update card.
3. **`feat(general): add predictive back animation toggle for WhatsApp`** —
   `PredictiveBack` feature, gated by `predictive_back` (default off).

## Syncing with upstream

```sh
git fetch upstream
git rebase upstream/master
```

The local commits are ordinary commits on top of upstream `master`; `git rebase`
keeps them there. If a rebase conflict happens, resolve it, `git add` the files,
`git rebase --continue`, rebuild, and push with `git push --force-with-lease`
(rebasing rewrites history).

## Building a release APK with the debug signature

Prerequisites not tracked in git:

1. Native submodules must be checked out:
   `git submodule update --init --recursive`
2. `local.properties` with `sdk.dir=/home/dan2/Android/Sdk` (ignored by git).
3. NDK `28.2.13676358` — Gradle downloads it if missing.
4. Use JDK 21; the system default JDK 27 is too new for this Gradle/AGP pair.

```sh
./gradlew -Dorg.gradle.java.home=/usr/lib/jvm/java-21-temurin-jdk \
    :app:assembleWhatsappRelease --console=plain --no-scan
```

Output: `app/build/outputs/apk/whatsapp/release/WaEnhancer-<versionName>.apk`.
With no release signing config present, the release APK is signed with the
Android debug key (`CN=Android Debug`, SHA-256
`b8f3834d3330abb1f76ffd66bd3c474be704db9ac9d80ec02fc225e01740025e`).

Verify the signature:

```sh
/home/dan2/Android/Sdk/build-tools/37.0.0/apksigner verify --print-certs \
    "app/build/outputs/apk/whatsapp/release/WaEnhancer-<versionName>.apk"
```

## Verification status

The fork's changes are build-verified only until they are tested on a device.
See the verification section in [OPTIMIZATIONS.md](OPTIMIZATIONS.md).
