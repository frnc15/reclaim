# The rules

What the product actually promises, stated as arithmetic. `AllowanceLedger` is the only file that
computes these; the screens and the overlay both consume its output.

## Vocabulary

| Term | Meaning |
| --- | --- |
| **enforcement day** | The local date that allowances reset on, rolled at `dayStartHour` (04:00 default) |
| **managed app** | An app the user opted into restricting. Everything else is only measured |
| **essential app** | Never blocked regardless of numbers — calls, maps, wallet, transit |
| **allowance** | `baseMinutes` + minutes earned for that app + grace taps taken |
| **shared bank** | Minutes earned without naming an app, drawable by any app that has run out of its own |
| **entertainment cap** | Optional aggregate ceiling across social + entertainment categories |
| **lockout window** | A scheduled block (e.g. 09:00–12:00 weekdays) where allowance does not matter |

## Access decision, in order

```
not managed                    → UNMANAGED     (measure only)
essential                      → ESSENTIAL     (never intervene)
inside a lockout window        → LOCKED_OUT    (no earning allowed either)
entertainment cap spent        → EXHAUSTED     (reason = ENTERTAINMENT_CAP)
own + earned + grace + bank ≤ 0→ EXHAUSTED     (reason = ALLOWANCE_SPENT)
otherwise                      → AVAILABLE     (NUDGE when within lowWarningMinutes)
```

Precedence is deliberate. Essential beats an exhausted allowance because blocking a dialer to enforce a
self-imposed rule is a worse product than an escapable one. Lockout beats allowance because the point of
a scheduled block is that grinding challenges cannot dissolve it.

## The shared bank

Minutes earned "for entertainment generally" are not attached to an app. When several managed apps are
over their own allowance, the bank is allocated by `PoolAllocator` in the order each app exceeded its
own entitlement — the app that ran out first spends first. Only apps that have exhausted their own
minutes can reach the bank, so a reward bought for Instagram cannot quietly top up YouTube while
Instagram still has minutes left.

Because one app is in the foreground at a time, the bank is not double-counted: `sharedMinutesAvailable`
is what is left for whoever is over budget right now.

## Earning limits

A challenge completion is refused, with a named reason, when any of these hold:

| Reason | Rule |
| --- | --- |
| `DUPLICATE_CLAIM` | That completion was already redeemed — enforced by a unique index, not by a UI flag |
| `COOLDOWN_ACTIVE` | The per-app (or pool) spacing has not elapsed, measured on `elapsedRealtime` |
| `PER_APP_CAP_REACHED` | Earned minutes for that app today ≥ `maxEarnedMinutes` |
| `GLOBAL_DAILY_CAP_REACHED` | Total granted today ≥ `maxEarnedMinutesPerDay` |
| `REWARD_BELOW_MINIMUM` | Grant < `minGrantMinutes` — a 2-minute reward is not worth a 10-minute challenge |
| `LOCKED_OUT_WINDOW` | A scheduled block is active |
| `NOT_MANAGED` / `ESSENTIAL_APP` | Nothing to buy time for |
| `CLOCK_SUSPECT` | Tampering flagged; earning is paused, usage keeps counting |
| `TARGET_HAS_NO_MANAGED_APPS` | A bank reward with nothing to spend it on |

A grant that would overshoot a ceiling is **trimmed to the headroom** rather than refused outright
(`trimmedFromRequested`), so a 20-minute reward at 12 minutes of headroom pays 12 and says so.

Cooldowns are anchored to monotonic time, so setting the clock back cannot shorten one.

## Grace

`graceMinutes` × `graceUsesPerDay` per app — a "just this once" extension that is recorded as a row, so
it cannot silently repeat and shows up in the log. Grace counts against the app's own entitlement, which
means the wall for the second overflow is honest about having already been extended.

## Measurement honesty

- Minutes come from `UsageStatsManager` session events, aligned to 5-minute buckets whose key is
  `(packageName, bucketStartWallMillis)`. A retried collector run replaces the same window instead of
  adding a second helping of screen time.
- Sessions that end in the future (a clock edit mid-session) are clamped to the pinned day, and a
  dangling resume is closed at the last known reading.
- Partial minutes round **up** against the user: closing an app at :59 does not bank 59 seconds.
- Usage of unmanaged apps is collected too, because "you spent 3 h 10 m today, here is where" is the
  information a person needs before deciding what to restrict.

## Reclaimed time

`ReclaimedTimeCalculator` measures against the user's own median from the first 14 days of data
(minimum 5 sample days). Until that baseline exists the product reports
`InsufficientData(daysObserved, daysRequired)` instead of inventing a target — a "you reclaimed 90
minutes" claim built on one day of history is not a number, it is marketing.
