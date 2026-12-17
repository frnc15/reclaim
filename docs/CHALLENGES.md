# Challenge engine

How "Earn more with a challenge" turns effort into minutes, and exactly which parts the app can prove.

Everything here runs offline. The app declares no `INTERNET` permission, the bank ships in the APK, and the
reward path is local — a plane with a dead battery enforces just as well as a phone on wifi.

## Where the content comes from

| Source | What | Notes |
| --- | --- | --- |
| `core/data/src/main/assets/challenges/bank.json` | 72 authored challenges (v1) | Parsed by `ChallengeBankCodec` through the kotlinx-serialization element API, so no compiler plugin is needed. Rows that fail validation are reported in `rejected` rather than dropped silently, and a unit test asserts the list stays empty. |
| `ChallengeGenerators` | 12 knowledge questions per day | Seeded from the day key, so the same day always yields the same set. This is what stops a user running out of the bank mid-afternoon. |
| `ChallengeCatalogue.forDay(dayKey)` | bank + today's generated | The only thing the selector is allowed to offer from. |

`ChallengeSource` is the port. An LLM-backed source can be added later without touching the selector, the
grader or the ledger, and it would arrive as one more `suspend fun challenges(): List<Challenge>`.

## What is verified and what is attested

This is the honest split, and every screen states it rather than implying otherwise.

| Content | Input | Verdict | Verified by |
| --- | --- | --- | --- |
| `MultipleChoice` (programming, knowledge, productivity) | one option | exact index match | **the app**, instantly, on device |
| `WrittenTask` (creative, productivity) | text + self-ticked criteria | `minWords`, all criteria ticked, and the attempt outlasting a plausible typing speed (15–90 s floor derived from `minWords`) | length and timing only. The app cannot read a poem, and says so. |
| `TimedTask` (physical/offline, focus) | attestation after a countdown | elapsed monotonic time ≥ duration, plus an explicit claim | duration only. What happened away from the phone is trust-based. |

Programming is comprehension, not execution: "what does this print", "what is the bug". There is no
interpreter in the app, so nothing a challenge runs can touch the device.

## Caps, in the order they bite

1. per-app **Extra from challenges** (Managed apps → the app's sheet)
2. global **Maximum minutes earnable per day** (Day rules)
3. **Smallest grant worth issuing** — a 5-minute cap with a 10-minute minimum pays nothing, so no offer appears
4. **cooldown** between grants for that target
5. **duplicate claim** — the unique index on `completionId` in `allowance_grants` is the backstop, not the UI
6. **scheduled lockout** — cannot be bought out, by design
7. **suspect clock** — earning and grace both close

Headroom is computed *before* the offers are built, so a card cannot promise minutes the ledger will refuse.
When a reward is larger than what remains, the card shows the trimmed number and marks it `(trimmed)`.

## Anti-gaming rules that are actually implemented

- The timer anchors to `SystemClock.elapsedRealtime()` at open and is re-read at submission. Moving the
  wall clock forward does not finish a timed task; on the emulator a +2 h jump moved the countdown by
  17 seconds, which is the 17 seconds that had really passed.
- The attestation checkbox stays disabled until the countdown ends, and submission is refused without it.
- A multiple-choice question answered wrong is retired for the day: the failure screen shows the correct
  answer, so re-offering it would pay for a memory test. Timed and written failures stay retryable because
  nothing was given away.
- Passed challenges are never offered again the same day.
- A monotonic clock that runs backwards voids the attempt (`CLOCK_ANOMALY`) instead of paying it.
- Failed, refused and abandoned attempts are all written to `challenge_attempts`. "Opened four, finished
  one" is only reportable because the misses are kept.

## Where a user can still beat it

Stated plainly, because the alternative is a claim the app cannot keep:

- **Attested categories** are satisfiable by waiting out a real countdown and ticking one box. The caps and
  the cooldown are what bound that, not the grader.
- **Written work** passes on length and pace. Text typed slowly, or pasted in pieces, looks the same to the
  app as text composed. The criteria checklist is self-reported.
- **`pm clear`, a second user profile, or a rooted device** resets the ledger. Reclaim is a commitment
  device for the person holding it, not a lock against one.

## Verification

78 unit tests, 0 failures (`:core:domain:test`, `:core:data:testDebugUnitTest`, plus the enforcement and
ledger suites). The engine-specific ones that matter:

- `moving the wall clock forward does not finish a timed task`
- `written work has to outlast a plausible typing speed`
- `monotonic clock going backwards voids the attempt`
- `a question answered wrong is retired, a task that ran short is not`
- `a suspect clock closes earning with a reason rather than an empty list`
- `bank parses with no rejected entries`

On the Android 16 emulator (`com.reclaim.debug`, 2026-12-17):

- YouTube over by 88 min → wall → **Earn more with a challenge** → board titled *each pays into YouTube*
  with 45 min headroom → correct MCQ → `+8 minutes granted` → `allowance_grants` row
  `targetKey=app:com.google.android.youtube, minutes=8` → wall re-rendered at **80 min past your allowance**
- Wrong MCQ → `Not this time` naming the right option, `outcome=FAILED, grantedMinutes=0`, no grant row, and
  the question absent from the board afterwards
- Timed offer: countdown 19:56 → clock +2 h → 19:39 → attestation still disabled, claim refused
- Clock restored: `suspicionCount=1`, board replaced with *Earning is closed right now / Earning is paused
  while the clock looks edited*
- During cooldown the wall shows **Nothing to earn right now** (disabled) above *A grant just landed. The
  next one unlocks after the cooldown.* rather than a button that leads nowhere
