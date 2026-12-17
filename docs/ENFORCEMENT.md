# Enforcement

How Reclaim knows what you used, what it lets you keep using, and what it cannot do about it.

## Detection ladder

Foreground detection is the part people assume is solved and is not. Android gives three usable
signals, so Reclaim uses all of them in this order:

| Tier | Mechanism | Latency | Requires |
| --- | --- | --- | --- |
| 1 | `AccessibilityService` on `TYPE_WINDOW_STATE_CHANGED` | instant | user-enabled accessibility |
| 2 | `UsageStatsManager.queryEvents` polling | up to 15 min behind | "Usage access" app-op |
| 3 | Notification-only intervention | up to 15 min behind | nothing beyond tier 2 |

Tier 1 decides *when* a wall appears. Tier 2 decides *how many minutes were spent* — the accessibility
stream is never the ledger, because events can be missed (a screen-off, a crash, a locked device) and a
missed event would be uncounted time. Tier 3 exists because a phone can grant usage access and not
accessibility; the collector compares the most recently foregrounded package against the ledger and
posts a notification instead of a wall (`UsageCollectionWorker.nudgeMostRecentBlock`).

The accessibility service subscribes to **window state changes only**
(`core/enforcement/src/main/res/xml/accessibility_service_config.xml`,
`canRetrieveWindowContent="false"`). Reclaim reads which package came to the front and nothing else:
no text, no node tree, no screen content. That is both the privacy claim and the Play-policy position
that keeps an intervention app in the store.

## The day

`DayKey` is a local date, rolled at `dayStartHour` (default **04:00**) rather than midnight, so
"Monday's allowance" still covers a late Monday. `EnforcementSettings.dayStartHour` is user-configurable
0–23 from the Day rules dialog.

Counters that matter:

| Value | Default | Where |
| --- | --- | --- |
| Usage bucket alignment | 5 minutes | `UsageStatsGateway.SLOT_MILLIS` |
| Collector interval | 15 minutes | `UsageCollectionWorker` |
| History retention | 120 days | `pruneHistory` |
| Per-app base allowance | 30 min | `AppPolicy.baseMinutes` |
| Per-app earn ceiling | 45 min/day | `AppPolicy.maxEarnedMinutes` |
| Global earn ceiling | 60 min/day | `EnforcementSettings.maxEarnedMinutesPerDay` |
| Smallest grant | 5 min | `minGrantMinutes` |
| Grant cooldown | 10 min (per app and pool) | `AppPolicy.cooldownMinutes`, `poolCooldownMinutes` |
| Grace | 3 min, 2 taps/day | `graceMinutes`, `graceUsesPerDay` |
| Low-time warning | 2 min remaining | `lowWarningMinutes` |
| Clock tolerance | 120 s | `clockToleranceMillis` |

Rounding is always against the user: partial minutes count as spent (`ceilMinutes`), so closing an app
at :59 does not bank a second.

## Clock tampering

`DayAdvanceGuard` anchors the enforcement day on **both** clocks at the moment it opens
(`dayStartedAtWallMillis`, `dayStartedAtElapsedMillis`) and then asks a single question when the day key
moves forward: *has the wall clock claimed more time since the day opened than `elapsedRealtime` can
account for?*

Rules:

- `elapsedRealtime` going backwards is only possible through a reboot → `RebootDetected`, and the day
  advances.
- A different `zoneId` with the same instant → `TimezoneChanged`; a new local day is legitimate (flying
  east). Daylight saving needs no special case because `wallMillis` is epoch UTC (`System.
  currentTimeMillis()`); a DST shift changes the day key without moving either delta.
- Wall clock behind by more than tolerance → `RollbackDetected`, flagged, and the day never moves
  backwards. A spent day stays spent.
- Wall clock ahead of monotonic by more than tolerance → `ForwardJumpSuspected`: the day is **pinned**
  and the state is flagged suspect.

The anchor (not the previous reading) is the important part. Comparing one reading to the next is
beatable by waiting: after someone sets the clock forward, the fake clock and `elapsedRealtime` advance
together, so a minute later the two look consistent and the day would roll.
`DayAdvanceGuardTest.a second reading that agrees with the jumped clock still cannot open the day`
locks that behaviour in.

While `isSuspect` is set, no minutes can be earned — `EarnLimit.CLOCK_SUSPECT` — but time already used
is still counted, and the flag clears on its own once the real day arrives
(`minimumDayLengthMillis` = 20 h of monotonic time since the day opened).

## Intervention

`InterventionMode`:

- **OFF** — count and report only.
- **NOTIFY** — post a notification when an allowance runs out.
- **BLOCK** — draw a full-screen overlay over the app.

The wall is a `TYPE_APPLICATION_OVERLAY` window owned by `EnforcementService`, focusable and touchable,
so taps cannot fall through to the app underneath. It offers: "Earn more with a challenge" (opens
Reclaim; the challenge list itself arrives with the Challenge Engine milestone), a grace tap when the day
still has one, and "Back to the home screen" (`ACTION_MAIN` + `CATEGORY_HOME`).
The engine de-duplicates by `package:reason:overrunMinutes`, so a re-entering app does not spam walls,
and it downgrades `INTERVENE` to `NUDGE` when `Settings.canDrawOverlays` is false — the UI says so
rather than pretending to block.

Drawing the wall generates a window-state change **under Reclaim's own package**, which looks exactly like
the user coming back to the app. Taking that at face value hides the wall the moment it appears, and the
add/remove pair then loops as a flicker. So the engine only accepts an event from its own package while an
activity is really resumed (`EnforcementRuntime.reclaimUiVisible`, set from `MainActivity.onResume` /
`onStop`), and `EnforcementService.render` keeps the whole draw inside `runCatching` — an uncaught throw
would end the state collection and leave a loop that decides correctly while the screen shows nothing.

Every decision, grant, grace tap and clock anomaly is written to `enforcement_events`, which the status
screen lists. An intervention that was refused is as visible as one that fired. The jump detail is measured
from the day opening rather than from the previous poll
(`clock claims 2908min since the day opened, real time only 28min; day 2026-12-18 refused`), because after a
jump both clocks advance together and a per-poll delta would read as honest.

## What this does **not** defeat

Stated plainly, because a digital-wellbeing app that oversells its own authority is not useful:

1. **A reboot clears the monotonic anchor.** `elapsedRealtime` restarts near zero, which the guard must
   treat as legitimate — refusing it would break every honest reboot. "Reboot, then set the clock
   forward" therefore does advance the day. The anomaly is logged and visible.
2. **Root or ADB can rewrite the database.** There is no attestation-based defence; `SafetyNet`/Play
   Integrity would still be bypassable on a rooted phone and would break the offline promise for
   everyone else.
3. **The user can turn the app off.** Removing accessibility, revoking usage access, force-stopping, or
   uninstalling all take seconds. Self-imposed limits are a contract with yourself; this app cannot be
   a warden over a phone its owner controls.
4. **Only launchable apps are visible.** The manifest uses a `<queries>` element for
   `MAIN`/`LAUNCHER`, not `QUERY_ALL_PACKAGES`. Instant apps, kernels, browsers in other profiles, and
   work-profile apps are outside Reclaim's view.
5. **Screen time on other devices is not counted**, and a phone used face-down with another app in the
   foreground shows what the system reports, which is what everyone else measures too.
6. **Some OEM skins (Xiaomi/Huawei especially) kill foreground services aggressively.** The status screen
   reports `serviceRunning` from the app's own view of reality and the battery-optimisation row is the
   mitigation; beyond that it is vendor behaviour.
7. **The wall disappears behind another app's permission dialog.** Since Android 12 the platform hides an
   app overlay while a system dialog belonging to another app is on screen, and restores it when the dialog
   is dismissed. Tapping "Allow" on a grant prompt therefore briefly uncovers the app underneath. This is
   platform behaviour, not a gap in the loop: the decision still stands and the wall reappears untouched.

### Hard mode (not implemented)

Device Owner / Android Enterprise (`setScreenTimeout`, `restrictBackup`, `addPersistentBlockedApp`) can
enforce against a willing adversary — a phone the user cannot uninstall from. That requires
`adb shell dpm set-device-owner` or an MDM QR enrolment and puts the whole device under policy, so it is
deliberately out of scope for a self-use app and would be a separate build flavour if pursued.
