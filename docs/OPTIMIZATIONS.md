# Startup Optimizations & Forced-Hook Cleanup

This document describes the changes made to WaEnhancer to reduce the time the module
adds to WhatsApp's cold start, and to stop installing hooks for features the user
never enabled.

Base revision: `master` @ `88f9e7d` (v1.7.0), merged onto upstream v1.7.1
(`63808526`) as `ab33313f`.
Status: **built and packaged, not yet verified on a device.** No runtime measurements
are claimed below; see [Verification status](#verification-status).

---

## 1. Measured baseline

A cold-start log taken on a rooted device (WhatsApp `2.26.48.74`) shows roughly
**5.5 s** from module load to "Loading Plugins" completing. Segmenting it by which
component is responsible:

| Time | Phase | Cost | Module-owned? |
| --- | --- | --- | --- |
| `08.543` → `09.262` | Framework loading `WppXposed_YukiHookXposedInit` | ~719 ms | No |
| `09.959` → `11.114` | Secure-flag hook, then waiting for host `Application.onCreate` | ~1.15 s | Partly |
| `11.114` → `12.001` | Unobfuscator init, components, DexKit resolution | ~887 ms | Yes |
| `12.001` → `13.264` | **Bridge bind (`BridgeClientKt` connect)** | **~1.26 s** | **Yes** |
| `13.273` → `~14.06` | 75 plugins, one thread, each with DexKit lookups | ~800 ms | Yes |

The two biggest module-owned costs are the **synchronous bridge bind** and the
**serial plugin pass**, which ran even for plugins that do nothing with the
current preferences.

---

## 2. Changes

### 2.1 Secure-flag hook is now opt-in

**Before:** `WppXposed.onHook()` unconditionally hooked `Window.setFlags()` and
`Window.addFlags()` to strip `FLAG_SECURE` for every WhatsApp and WhatsApp Business
process. There was no setting for it.

**After:** the hook lives in `FeatureLoader` and only runs when the user turns it on.

- `WppXposed.kt` — `disableSecureFlag()` removed; `onHook()` now only installs
  `GlobalResourceHooker` and the `Instrumentation` hook that starts `FeatureLoader`.
- `FeatureLoader.kt` — `hookSecureFlag()` (line 135) contains the same hooks, called
  only when `disable_secure_flag` is `true` (line 99). Default is **false**.
- `res/xml/preference_general_home.xml` — new `MaterialSwitchPreference`
  `disable_secure_flag`.
- `res/values/strings.xml` — `disable_secure_flag`, `disable_secure_flag_sum`.
- `utils/FeatureCatalog.kt` — searchable entry under General → Home.

Effect: WhatsApp's screenshot/screen-recording protection is no longer removed by
default. Users who want screenshots can enable **General → Allow Screenshots and
Screen Recording**.

The hook is still installed before `Application.onCreate`, so enabling it has no
timing regression.

### 2.2 Bridge connect removed from the startup critical path

**Before:** `WppCore.initBridge()` bound `BridgeService` (or queried the provider)
synchronously with `runBlocking`, inside `WppCore.initialize()`. If the module app
was not running, WhatsApp waited for the whole bind (≈1.26 s in the baseline log).

**After:** `WppCore.initBridge()` (line 253) assigns the preferred client and starts
a daemon thread (`WAE-BridgeConnect`) that performs the same primary → fallback
connect and updates the cached `preferredOrder`. Nothing blocks the caller.

`WppCore.getClientBridge()` (line 739) now connects **on demand** with
`runBlocking { client.connect() }` when the bridge is not alive, instead of the old
fire-and-forget `tryReconnect()` that returned before the connection existed.

Effect: the bind no longer appears in the startup window. It may still overlap with
the rest of startup, but it no longer adds to it. Callers that need the bridge
(file saves, call recording, custom views) block only on their own first use, and
usually find it already connected.

### 2.3 Disabled features are skipped instead of hooked

**Before:** `FeatureLoader.loadFeatures()` instantiated every one of the 75 registered
features, called `loadHooker()` and `doHook()` on each, on a single
`WAE-HookInstaller` thread. Features that were off still ran their DexKit lookups,
class resolution and — worse — some installed hooks *before* checking their own
preference.

**After:** `Feature` gained `open fun isEnabled(): Boolean = true`
(`xposed/core/Feature.kt`, line 28), and `FeatureLoader` checks it before
`loadHooker()`/`doHook()` (`FeatureLoader.kt`, line 295). When it returns `false` the
plugin is not hooked at all; in verbose mode a `Skipped Plugin …` line is logged.

47 features now override `isEnabled()` using the same preference their `doHook()`
already used as a guard. Because the gate and the guard agree, an enabled feature
behaves exactly as before.

Side effects of the old "hook first, check later" order that are **no longer forced**:

| Plugin | Forced side effect that ran even with its pref off |
| --- | --- |
| `SeparateGroup` | `getMaxItemCount` → 99 |
| `ChatLimit` | ephemeral-DB `epUpdateMethod` hook |
| `CustomThemeV2` | global `AssetManager.getResourceValue` hook |
| `CustomTime` | time-formatting hook |
| `TypingPrivacy`, `HideSeen`, `CallPrivacy` | read-receipt / call hooks |
| `SeenTick`, `AntiRevoke`, `CustomToolbar` | menu and tick hooks |

See [Feature gates](#feature-gates) for the full table.

### 2.4 `Others` sub-hooks are conditional

`xposed/features/general/Others.kt` is a bundle that installs several hooks
unconditionally. Two are now guarded:

- `animationList()` returns early when `animation_list` is `default` and no
  `home_list_animation` property exists — previously it resolved three classes
  regardless.
- `showOnline()` returns early unless the toast is enabled **or** Tasker is enabled,
  because it also feeds the `contact_online` Tasker event.

### 2.5 Update blocking is toggleable

**Before:** `AntiUpdater` hooked `PackageInstaller.createSession()` for every process
and always threw for WhatsApp / WhatsApp Business.

**After:** `AntiUpdater.kt` checks `RemotePrefs.instance?.getBoolean("block_updates", true)`
inside the `before` block. The check is lazy, because `RemotePrefs` is created later
in startup; while it is unset the behavior is unchanged (blocking, as before).

- `res/xml/preference_general_home.xml` — `block_updates`, default **true**.
- `res/values/strings.xml`, `utils/FeatureCatalog.kt` — strings and search entry.

### 2.6 Verbose logs default to off

- `FeatureLoader.kt` line 96: `enablelogs` now defaults to `false`.
- `res/xml/preference_general_home.xml`: `enablelogs` default flipped to `false`.

Users who never touched the setting stop emitting the per-plugin and per-hook debug
lines on every cold start. Devices that already have an explicit value keep it.

### 2.7 Resource table is parsed lazily

**Before:** `UnobfuscatorCache` called `initCacheStrings()` in its initializer, which
warm-started seven string IDs. The first of those triggered
`initializeReverseResourceMap()`, which parses WhatsApp's entire `resources.arsc`
with `ArscUtils` during startup — even for users who never use those strings.

**After:** `initCacheStrings()` is gone. `getOfuscateIDString()` still builds the
reverse map on first use, so the cost is paid only when a feature actually needs it,
and the file cache (`wae_reverse_strings.json`) still avoids repeating it.

---

## 3. New preference keys

| Key | Title | Default | Notes |
| --- | --- | --- | --- |
| `disable_secure_flag` | Allow Screenshots and Screen Recording | `false` | Opt-in `FLAG_SECURE` removal |
| `block_updates` | Block WhatsApp Updates | `true` | Preserves previous behavior |
| `enablelogs` | Enable Verbose Logs for Debugger | `false` | Default changed |

---

## 4. Feature gates

`isEnabled()` must only read preferences. Each gate mirrors the guard inside
`doHook()`, extended where the feature depends on related settings:

| Plugin | Gate | Default off |
| --- | --- | --- |
| `ContactVerify` | `verify_blocked_contact` | ✔ |
| `CustomThemeV2` | `changecolor` or `wallpaper` or Monet colors or CSS `change_colors`/`wallpaper` | ✔ |
| `CustomTime` | `segundos` or `ampm` or `text_in_hour` ≠ `[TIME]` | ✔ |
| `CustomToolbar` | `shownamehome` or `showbiohome` or `typearchive` ≠ `0` | ✔ |
| `CustomView` | `custom_filters` and any of `css_theme`/`folder_theme`/`custom_css` | ✔ |
| `FilterGroups` | `filtergroups` and not `separategroups` | ✔ |
| `FloatingBottomBar` | `floating_bottom_bar` | ✔ |
| `HideSeenView` | `hide_seen_view` | ✔ |
| `HideTabs` | non-empty `hidetabs` or `bottom_bar_mode` set | ✔ |
| `IGStatus` | `igstatus` and not `native_igstatus` | ✔ |
| `NativeFloatingNavigation` | `native_floating_navigation` and not `floating_bottom_bar` | ✔ |
| `SeparateGroup` | `separategroups` | ✔ |
| `AntiRevoke` | `antirevoke` or `antirevokestatus` ≠ `0`, or `toastdeleted` | ✔ |
| `CallType` | `calltype` | ✔ |
| `CaptureDevice` | `capture_device` | ✔ |
| `ChatLimit` | `antidisappearing` or `revokeallmessages` or `removeseemore` | ✔ |
| `DeletedBackupViewer` | `deleted_message_capture` | ✔ |
| `DeletedMessageCapture` | `deleted_message_capture` | ✔ |
| `NewChat` | `newchat` | ✘ (on) |
| `PinnedLimit` | `pinnedlimit` | ✔ |
| `SeenTick` | `seentick` ≠ `0` or `blueonreply` | ✔ |
| `ShareLimit` | `removeforwardlimit` | ✔ |
| `ShowEditMessage` | `antieditmessages` | ✔ |
| `Tasker` | `tasker` | ✔ |
| `AudioSpeedControl` | `audio_speed_control` or `voicenote_speed` ≠ `2.0` | ✘ (on) |
| `CallRecording` | `call_recording_enable` | ✔ |
| `DownloadViewOnce` | `downloadviewonce` | ✔ |
| `MediaPreview` | `media_preview` | ✘ (on) |
| `StatusDownload` | `downloadstatus` | ✔ |
| `AudioTranscript` | `audio_transcription` | ✔ |
| `BackupRestore` | `force_restore_backup_feature` | ✔ |
| `Channels` | `channels` or `removechannel_rec` | ✔ |
| `ChatFilters` | `separategroups` | ✔ |
| `CopySelectionMessage` | `copy_selection_message` | ✔ |
| `CopyStatus` | `copystatus` | ✔ |
| `GoogleTranslate` | `google_translate` | ✔ |
| `GroupAdmin` | `admin_grp` | ✔ |
| `JumpFirstMessage` | `jump_first_message_mode` ≠ `disabled` | ✔ |
| `TextStatusComposer` | `statuscomposer` | ✔ |
| `ToastViewer` | `toast_viewed_message` or `toast_viewed_status` | ✔ |
| `CallPrivacy` | `call_privacy` ≠ `0`, or `tasker`, or `custom_privacy_type` ≠ `0` | ✔ |
| `CustomPrivacy` | `custom_privacy_type` ≠ `0` | ✔ |
| `DndMode` | private `dndmode` | ✔ |
| `HideSeen` | any of the hide-receipt prefs, or ghost mode, or `custom_privacy_type` ≠ `0` | ✔ |
| `LockedChatsEnhancer` | `lockedchats_enhancer` | ✔ |
| `TypingPrivacy` | ghost mode, `ghostmode_t`, `ghostmode_r`, or `custom_privacy_type` ≠ `0` | ✔ |
| `ViewOnce` | `viewonce` | ✔ |

---

## 5. Intentional behavior changes

- Screenshots are blocked again unless `disable_secure_flag` is enabled.
- The "expiration date" line shown on the About screen (`CustomToolbar.hookExpirationInfo`)
  now only appears when the name/bio/archive options are on.
- WhatsApp's `getMaxItemCount` is no longer raised to 99 when separate groups are off.
- `CustomThemeV2`'s global resource hook is absent unless colors, wallpaper or a
  custom appearance CSS are configured.
- Verbose log spam is off by default.

---

## 6. Still forced (not addressed)

These still install without a toggle. Some are shared infrastructure; the rest are
candidates for a follow-up:

- `AntiWa` — root/`adb_enabled` hiding.
- `MinorFixes` — ML Kit metadata and document-picker init.
- `ActivityController` — contact-picker plumbing and locked-chat auth bypass.
- `DownloadProfile`, `DownloadCoverPhoto`, `AboutContactPicker`, `DeleteStatus`.
- `PropsHook`, `ContactItemListener`, `ConversationItemListener`,
  `MenuStatusProvider`, `MenuHome`, `ContextMenuActionProvider` — infrastructure other
  features depend on.
- The WhatsApp feature-flag overrides in `Others.kt` (`booleans[...]`,
  `integers[...]`) and the story media-quality hook in `MediaQuality.kt`.
- `Patch` and `ScopeHook` in the system process, which exist to make the module's
  provider and downgrade handling work at all.

---

## 7. Verification status

- `./gradlew :app:assembleWhatsappRelease` — **BUILD SUCCESSFUL**.
- `apksigner verify` — signed with `CN=Android Debug`.
- Shared to a paired device over KDE Connect.

**Unverified:** whether the module actually loads faster on a device, whether any
feature regressed when its gate changed, and whether the background bridge warm-up
always finishes before its first real use. Before trusting this on a daily driver,
compare a cold-start log before and after, and check the features whose behavior
changed in section 5.

To compare, enable **General → Enable Verbose Logs** and look for:

- `Loaded Hooks in <n>ms` in `FeatureLoader`
- `Skipped Plugin <name> (disabled)` for each gate hit
- absence of `Trying to connect to …` / `Service Connected` between the version line
  and `Loading Plugins`

---

## 8. Build notes for this checkout

The clone needed three things that are not committed to the repository:

1. `git submodule update --init --recursive` — `app/src/main/cpp/ogg`, `opus` and
   `libopusenc` were empty, which failed `configureCMakeRelWithDebInfo`.
2. `local.properties` with `sdk.dir=/home/dan2/Android/Sdk` — the checkout had none.
3. NDK `28.2.13676358` was not installed; Gradle downloaded it automatically.

Use JDK 21 (`-Dorg.gradle.java.home=/usr/lib/jvm/java-21-temurin-jdk`). The system
default JDK 27 is newer than this Gradle/AGP combination expects.