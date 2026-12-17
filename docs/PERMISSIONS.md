# Permissions

Every permission Reclaim requests, why it is needed, what breaks without it, and how a user grants it.
Nothing here is optional-but-declared: if a permission is in the manifest, a feature fails without it and
the status screen says which one.

## Requested at runtime

### `android.permission.PACKAGE_USAGE_STATS` (app-op `OPSTR_GET_USAGE_STATS`)
- **Why:** the only API that reports foreground time per app —
  `UsageStatsManager.queryEvents` gives the session boundaries the ledger is built from.
- **Without it:** no minutes can be counted, so no allowance exists and nothing can be enforced. This is
  the single hard requirement; `EnforcementStatusProbe.hasUsageAccess()` reads AppOps rather than
  trusting a saved flag, and `UsageStatsGateway.hasPermission()` probes with a real query.
- **Grant:** Settings → Apps → Special app access → Usage access → Reclaim. The status screen's
  "Usage access" row deep-links there (`Settings.ACTION_USAGE_ACCESS_SETTINGS`).
- **Play:** declared as a normal "usage access" requirement for a digital-wellbeing app; not restricted.

### `android.permission.SYSTEM_ALERT_WINDOW`
- **Why:** the intervention wall is a `TYPE_APPLICATION_OVERLAY` window. Android has no other way to
  cover another app's UI from a normal application.
- **Without it:** `BLOCK` mode silently degrades to `NOTIFY` — the engine converts an `INTERVENE`
  verdict into a `NUDGE` rather than pretending. Reporting still works.
- **Grant:** Settings → Display over other apps (opened with
  `ACTION_MANAGE_OVERLAY_PERMISSION` + `package:` URI).
- **Play:** needs a declared justification; Reclaim's is exactly what the policy text describes —
  intervention on self-imposed screen-time limits.

### Accessibility service (`BIND_ACCESSIBILITY_SERVICE`)
- **Why:** instant knowledge of which app came to the front. Without it a wall can only appear on the
  next 15-minute poll, which is late enough to be useless.
- **Scope, deliberately narrow:** `accessibilityEventTypes = typeWindowStateChanged`,
  `notificationTypes = typeStateChanged`, `canRetrieveWindowContent = "false"`. Reclaim reads the package
  name of the window that gained focus and nothing else — no text, no view tree, no screen content, no
  input events.
- **Without it:** tier-3 fallback. The collector compares its own read of the last foregrounded package
  against the ledger and posts a notification.
- **Grant:** Settings → Accessibility → Downloaded services → Reclaim. `EnforcementService` starts itself
  from `onServiceConnected`, so there is no separate switch to forget.
- **Play:** accessibility must serve the app's stated core function and cannot be used for data
  collection. Restricting one's own foreground app for wellbeing is the stated function; the config
  resource states it to the user before they enable it.

### `android.permission.POST_NOTIFICATIONS` (Android 13+)
- **Why:** grace taps, low-time warnings, and the entire notify-only path.
- **Without it:** notifications are dropped silently by the OS, so `NOTIFY` mode becomes a no-op. The
  status screen has a Notifications row that triggers `RequestPermission`.
- **Play:** standard runtime permission prompt.

## Declared in the manifest, granted by the system

| Permission | Why | Notes |
| --- | --- | --- |
| `FOREGROUND_SERVICE` | The overlay loop needs a process that survives the app being backgrounded | Required on all supported API levels |
| `FOREGROUND_SERVICE_SPECIAL_USE` | Android 14+ requires a *type*; the service is neither media, location, nor a call | Declared with `android:foregroundServiceType="specialUse"` plus `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`. Play review requires the written justification |
| `RECEIVE_BOOT_COMPLETED` | Restrictions must survive a reboot, not quietly stop existing | Fires `EnforcementRestartReceiver`, which only re-arms when the user has at least one managed app |
| `WAKE_LOCK` | Short holds while the collector writes rows | No alarms or wakelocks held across polls |
| `ACCESS_NETWORK_STATE` | Reporting sync health | Cosmetic |

`INTERNET` is **not declared yet**. The sync and AI clients come with the backend milestone, and when
they land they must not be on the enforcement path: a build with no network at all has to keep blocking,
which is a test rather than a claim.


## Not requested, on purpose

- **`QUERY_ALL_PACKAGES`** — replaced by a `<queries>` element for `MAIN`/`LAUNCHER`. Reclaim sees the
  apps a person can actually open, not every installed package including system plumbing. This is also
  a Play-policy restriction.
- **`PACKAGE_USAGE_STATS` is not the same as reading app content** — no screenshot, no notifications
  listener, no clipboard, no input injection.
- **Device Owner / DPM** — would allow restrictions a user cannot remove, which requires
  `adb shell dpm set-device-owner` or an MDM enrolment. Out of scope for a self-use product; see
  [ENFORCEMENT.md](ENFORCEMENT.md#hard-mode-not-implemented).
- **Usage access on other profiles** — work-profile and child-profile apps are not visible to a normal
  app and Reclaim does not pretend otherwise.

## Data safety summary (for the Play listing)

| Data | Stored | Location | Sent off-device |
| --- | --- | --- | --- |
| Per-app foreground minutes (5-min buckets, 120 days) | yes | Room `reclaim.db`, app-private | only if the user enables sync |
| Which apps are managed and their rules | yes | Room | only if sync is on |
| Challenges, grants, grace taps, interventions | yes | Room | only if sync is on |
| Clock anomalies | yes | Room | only if sync is on |
| Screen content, text, notifications, input events | **no** | — | never |
| Contacts, location, camera, microphone | **no** | — | never |

Retention is a privacy feature, not housekeeping: `pruneHistory(oldestDayKey)` deletes usage detail older
than 120 days on every collector run, so the phone does not accumulate a permanent diary.
