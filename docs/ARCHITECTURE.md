# Architecture

## The one decision everything else follows from

**The phone is the enforcement engine.** Screen-time counting, allowance arithmetic, reward grants and
application blocking all happen inside the Android app, against a local Room database. The backend
never decides whether an app may open.

Consequences that shaped the design:

| Constraint | Design response |
| --- | --- |
| Android kills or delays background work | Enforcement runs in a `specialUse` foreground service; the collector is a `PeriodicWorkRequest` with **no network constraint** |
| Airplane mode, dead API, captive portal | Not one code path in `core:enforcement` or `core:data` touches the network |
| The user is the adversary at 11 PM | The day-advance guard compares the wall clock against `elapsedRealtime`, not against the previous reading |
| A crash must not silently disable restrictions | Ledger state is derived from append-only rows on every read; nothing is cached in memory |

## Module graph

```
:app ──────────────┐
:core:enforcement ─┼─► :core:data ─► :core:domain ─► :core:common
:core:designsystem ┘                                   (pure JVM)
```

`:core:enforcement` depends on `:core:data` as `api`, so the app sees repository types without naming
Room. `:core:domain` is a JVM-only module: **no Android imports**, which is why its 51 unit tests run
in milliseconds with no Robolectric.

### `:core:common`
`TimeReading` (wall epoch millis, `elapsedRealtime`, zone id) and the `ReclaimClock` port. Every clock
read in the app goes through one implementation, so there is exactly one place a time source can be
wrong.

### `:core:domain`
The rules. No storage, no Android.

| File | Responsibility |
| --- | --- |
| `model/` | `AppPolicy`, `AppCategory`, `EnforcementSettings`, `DayLedger`, `UsageBucket`, `AllowanceGrant`, `GraceUse`, `AllowanceStatus`, `EnforcementEvent`, `DayKey` |
| `engine/AllowanceLedger.kt` | Turns a day's rows into per-app `AppAllowanceStatus`, and a completion into a `GrantDecision` |
| `engine/EnforcementEvaluator.kt` | Decides `ALLOW` / `NUDGE` / `INTERVENE` / `LOCKED_OUT` for a foreground package |
| `engine/DayAdvanceGuard.kt` | Pins the enforcement day against clock editing; emits `ClockEvent`s |
| `engine/ReclaimedTimeCalculator.kt` | Turns a challenge's difficulty into minutes of screen time |
| `engine/EnforcementCoordinator.kt` | The single read path: clock → day guard → ledger → status; and the write path for `redeem` / `takeGrace` |
| `repository/EnforcementStore.kt` | The only storage port the decision path needs |

`EnforcementStore` exists so the rules can be tested against a fake store. Its shape is deliberately
small: `settings`, `policies`, `clockState`, `dayLedger`, `recordBuckets`, `recordGrant`,
`recordGraceUse`, `logEvent`, `recentEvents`, `pruneHistory`.

### `:core:data`
Room + `UsageStatsManager` + PackageManager.

| File | Responsibility |
| --- | --- |
| `local/Entities.kt`, `local/Daos.kt`, `local/ReclaimDatabase.kt` | Schema v1 (8 tables), exported to `core/data/schemas/…/1.json` |
| `local/Mappers.kt` | Enum columns are read back defensively: an unknown value degrades to a safe default instead of crashing the enforcement loop |
| `repository/RoomEnforcementStore.kt` | Implements `EnforcementStore`. **No cache layer** |
| `repository/CatalogRepository.kt` | Read model for the UI: policy + today's totals + today's grants, one row per app |
| `usage/UsageStatsGateway.kt` | `queryEvents` → 5-minute buckets, closing dangling session resumes |
| `inventory/AppInventory.kt` | Launcher enumeration and install/uninstall diffing |
| `time/AndroidTimeSource.kt` | `System.currentTimeMillis()` + `SystemClock.elapsedRealtime()` + `ZoneId.systemDefault()` |

### `:core:enforcement`
The Android machinery that acts on domain decisions.

| File | Responsibility |
| --- | --- |
| `EnforcementEngine.kt` | Publishes `StateFlow<EnforcementUiState>`; de-duplicates walls; downgrades `INTERVENE` → `NUDGE` when the overlay permission is missing |
| `overlay/InterventionOverlay.kt` | `TYPE_APPLICATION_OVERLAY` window, focusable and touchable so taps cannot fall through |
| `service/EnforcementService.kt` | Foreground service (`specialUse`) that owns the engine and the notification channel |
| `service/ReclaimAccessibilityService.kt` | `TYPE_WINDOW_STATE_CHANGED` only; starts the service when the user enables it |
| `usage/UsageCollectionWorker.kt` | 15-minute poll, inventory refresh, 120-day retention, notification fallback |
| `boot/EnforcementRestartReceiver.kt` | Re-arms worker and service after reboot or app update |
| `EnforcementStatusProbe.kt` | Single source of truth for "what is actually granted right now" |

### `:app`
Compose screens on top of the above. Nothing enforces in `:app`: a screen can change settings and
start or stop the service, but the numbers come from the domain.

## Data flow, one evaluation

```
UsageStatsManager.queryEvents          AccessibilityService.onAccessibilityEvent
            │ (every 15 min, WorkManager)          │ (instant, per window change)
            ▼                                      ▼
   UsageStatsGateway.collect              EnforcementEngine.onForegroundPackage
            │ 5-min aligned upsert                  │
            ▼                                       ▼
      usage_buckets ────────► RoomEnforcementStore ◄─────── clock_state
                                        │
                                        ▼  recompute, never cache
                              EnforcementCoordinator.snapshot()
                                        │
                        AllowanceLedger ─┴─ EnforcementEvaluator
                                        ▼
                              ALLOW / NUDGE / INTERVENE
```

## Why the ledger is derived, never stored

Counters go wrong: a write can be lost between two processes, a retry can double-count a poll, a crash
between "subtract minutes" and "write total" leaves a number no row can explain. Here the rows
(`usage_buckets`, `allowance_grants`, `grace_uses`) are append-only and every status is recomputed from
them, so the worst a bug can do is mis-report a query that is visible in the same table. Writes are
made idempotent instead: usage rows are keyed by `(packageName, bucketStartWallMillis)` and grants by a
unique `completionId`.

## Backend role (planned, not yet built)

`api/` will be ASP.NET Core + PostgreSQL, and it will be limited to:
account and device sync, challenge generation and evaluation, coach conversations, cross-device
analytics, subscription state. **No endpoint may be on the path that decides whether an app opens.**
If the API is down, restrictions must still fire — that is a test, not a aspiration.
