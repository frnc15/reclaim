# Reclaim

**Earn your scroll. Build your future.** A native Android app that measures screen time on the device,
lets you cap the apps that take it, and gives the extra minutes back only in exchange for a completed
challenge.

This repository builds the Android app first, because enforcement is the hard part. Nothing is a stub:
the numbers on the screen come from `UsageStatsManager`, the wall that covers an app is a real
`TYPE_APPLICATION_OVERLAY`, and the ledger is a real Room database.

```
android/   Kotlin + Jetpack Compose app (the enforcement engine)
api/       ASP.NET Core + PostgreSQL — sync and AI only, not yet built
docs/      architecture, enforcement rules, permissions, this setup
```

## Read this first

- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) — module graph and why the phone is the authority
- [docs/ENFORCEMENT.md](docs/ENFORCEMENT.md) — detection ladder, clock tampering, **and what this cannot stop**
- [docs/DOMAIN.md](docs/DOMAIN.md) — the allowance arithmetic, stated as rules
- [docs/PERMISSIONS.md](docs/PERMISSIONS.md) — every permission, what breaks without it, Play notes
- [docs/CHALLENGES.md](docs/CHALLENGES.md) — the earn loop, what is graded vs attested, and what a user can
  still beat

## Requirements

| | |
| --- | --- |
| Device | Physical Android 10 (API 29) or newer. An emulator is enough to prove the whole enforcement loop — this build was verified on an Android 16 AVD against stock YouTube — but it has no real app population, so battery behaviour and honest usage patterns still need a phone |
| JDK | 21 (Temurin) to run Gradle; the app itself targets JVM 17 |
| Android SDK | Platform 36, build-tools 36.0.0 |
| Gradle | 8.14 via the wrapper |
| Stack | AGP 8.12.3 · Kotlin 2.2.21 · KSP 2.2.21-2.0.5 · Compose BOM 2025.12.00 · Room 2.7.2 · Hilt 2.57 · WorkManager 2.10.4 |

## Building

Point the build at an SDK (`android/local.properties`, already gitignored):

```properties
sdk.dir=/path/to/android-sdk
```

If you have no SDK, install one in userspace the way this workspace does:

```sh
TC=$HOME/.local/share/reclaim-toolchain && mkdir -p "$TC"
# JDK 21 (Temurin), Android command-line tools + sdkmanager, then:
sdkmanager --sdk_root="$TC/android-sdk" "platform-tools" "platforms;android-36" "build-tools;36.0.0"
```

Then:

```sh
cd android
export JAVA_HOME=$HOME/.local/share/reclaim-toolchain/jdk
export PATH="$JAVA_HOME/bin:$PATH"

./gradlew :core:domain:test     # 51 unit tests, pure JVM, no device needed
./gradlew :app:assembleDebug    # app/build/outputs/apk/debug/app-debug.apk (~64 MB debug)
```

Release builds run R8 (`isMinifyEnabled`, `isShrinkResources`) and need a keystore that is **not** in the
repo; `keystore.properties` is gitignored on purpose.

## Installing and enabling enforcement

```sh
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

Open Reclaim. The status screen lists four switches and each one opens the right system page; grant them
in this order, because the app cannot start counting before the first:

1. **Usage access** — without this, no minutes exist and nothing else matters.
2. **Notifications** — Android 13+; this is the fallback path when the overlay is off.
3. **Accessibility → Reclaim** — instant launch detection. The service only watches window-state changes
   and cannot read screen content (`canRetrieveWindowContent="false"`).
4. **Display over other apps** — needed only for `BLOCK` mode.
5. **Ignore battery optimisation** — recommended. Doze will otherwise delay the 15-minute collector, and
   OEM skins (Xiaomi, Huawei) can stop the foreground service outright.

Then press **Rescan apps**, pick two or three apps, set the mode to **Block**. The status screen reports
what is granted, what the collector last did, and every intervention that has fired.

**Reinstalling (`adb install -r`) or force-stopping the app drops the accessibility grant**, and Android
leaves `enabled_accessibility_services` empty without saying so. The status screen will show it as not
granted; re-enable it in Settings, or headlessly:

```sh
PKG=com.reclaim.debug
SVC=$PKG/com.reclaim.core.enforcement.service.ReclaimAccessibilityService
adb shell appops set $PKG android:get_usage_stats allow
adb shell appops set $PKG android:system_alert_window allow
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS
adb shell settings put secure enabled_accessibility_services "$SVC"
adb shell settings put secure accessibility_enabled 1
```

### Proving it works on-device

```sh
adb shell dumpsys deviceidle whitelist +com.reclaim.debug     # during testing
adb shell dumpsys activity services $PKG | grep -A3 EnforcementService
adb shell dumpsys window windows | grep "u0 $PKG}"            # the wall is a real overlay window
adb shell dumpsys usagestats | head -40                       # what the OS itself recorded
adb logcat -v brief | grep "Reclaim ("                        # decisions, walls, collector output
```

The ledger is readable on a debug build, which is how each claim below was checked:

```sh
adb shell run-as $PKG sqlite3 databases/reclaim.db 'SELECT type, detail FROM enforcement_events ORDER BY rowid DESC LIMIT 10'
```

Set the system clock forward past midnight with **Block** on and no challenge completed: the day must not
roll, and the enforcement log must show a forward-jump anomaly. That is the single behaviour most
screen-time apps get wrong.

## Current state

Done:
- Room schema v1 with idempotent, cheat-resistant usage attribution
- `AllowanceLedger` / `EnforcementEvaluator` / `DayAdvanceGuard` / `EnforcementCoordinator`, 51 unit tests
  (78 across the project as of the challenge engine)
- UsageStats collector (WorkManager, 15 min, no network constraint), app inventory, 120-day retention
- Accessibility foreground detection + overlay intervention service + notification fallback
- Enforcement status screen: permission checklist, today's ledger, per-app rules, day rules, event log
- Challenge engine: 72-entry offline bank + per-day generators, on-device grading, `challenge_attempts`
  (Room v2), earn board, runner with choice/written/timed inputs, and the redeem flow behind the wall's
  **Earn** button — see [docs/CHALLENGES.md](docs/CHALLENGES.md)
- Debug APK builds and packages with all three enforcement components merged

Verified on an Android 16 emulator (API 36, KVM, `com.reclaim.debug`), not just in unit tests:
- Collector wrote real buckets from `UsageStatsManager` (`tracked=18`, `wrote 6 buckets`) and the screen
  showed 6 min used on YouTube against a zero allowance
- Launching YouTube fired an intervention within one window event; the wall covered the app, took the
  taps, and its buttons worked — **Earn** opened Reclaim, **Home** sent the launcher to the front
- **Grace** wrote a `grace_uses` row, lifted the entitlement to 3 min, and the wall re-rendered with the
  smaller overrun instead of disappearing
- Clock +2 days: the day stayed pinned to 2026-12-16, the log recorded
  `clock claims 2908min since the day opened, real time only 28min; day … refused`, and the next grace
  attempt was refused with `CLOCK_SUSPECT`
- Challenge loop, end to end: YouTube 88 min over → wall → **Earn** → board headed *each pays into YouTube*
  → correct MCQ → `+8 minutes granted` and an `allowance_grants` row for `app:com.google.android.youtube` →
  wall re-rendered at 80 min over. A wrong answer paid nothing, named the right option, and retired that
  question for the day; a 20-minute timed task survived a +2 h clock jump with its countdown 17 s down; an
  edited clock closed earning with a sentence instead of an empty list. Details in
  [docs/CHALLENGES.md](docs/CHALLENGES.md#verification).

Not done (next milestones, in order):
1. **Onboarding** — first-run assessment that establishes the baseline `ReclaimedTimeCalculator` needs
2. **Reports/analytics** — charts over the existing buckets, including reclaimed time and attempt history
3. **Goals + gamification** — streaks, levels, badges over the grant log
4. **`api/`** — ASP.NET Core + PostgreSQL for sync, AI challenges and coaching; JWT auth. Must never be
   on the enforcement path. The challenge bank is already behind `ChallengeSource`, so an LLM source is an
   addition rather than a rewrite
5. **Instrumented tests** — `UsageStatsGateway` slot attribution and overlay behaviour need a device
