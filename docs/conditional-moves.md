# Conditional moves — design (December 2026)

Status: **designed, not built.** Revised on 6 December 2026, the day it was written. The
first version relied on the servers keeping conditional moves. The owner's decision: no
server Turnzen talks to supports them in a usable form, so **Turnzen keeps the condition
itself and the phone plays the answer**.

A conditional move is an answer prepared in advance: "I play O15; if they answer N15, play
N16 for me." In correspondence Go, where each move can take days, it saves a round trip in
forced sequences (atari → extend, the obvious reply in a joseki, a ladder).

## What the servers offer, and why it is not used

- **DGS:** the server stores conditional moves somewhere. The QuickSuite spec
  (`specs/quick_suite.txt`, server 1.20.5) gives `sgf.php` a `cm=` parameter that merges
  "used & unused conditional-moves" into the SGF. But **QuickSuite has no command to set
  them**, the release notes never mention them, and the feature request about them
  (`features/vote_feature.php?fid=14`) is still being voted on. For Turnzen they do not
  exist.
- **OGS** has server-side conditional moves (websocket `game/conditional_moves/set`). Using
  them would make the feature behave differently on the two servers. One mechanism serves
  both, and switching OGS games over to the server's own is a possible later improvement
  (see "Later").

## How it behaves

### The setting

- **Settings › Playing › Conditional moves**, a switch, **off by default** (mockup `10c`).
  The text under it says who plays the answer and how late it can be: "Send a move with your
  answer to the reply you expect. Your phone plays the answer when it next checks, within
  about 15 min while it is on and online."
- Off, the board is exactly what it is today: Send sends one stone whatever the trial
  holds.
- Switching it off with answers still waiting cancels them. The line under the switch says
  so beforehand when there are any ("Cancels 2 waiting answers").

### Sending: what the Send button says

The user reads ahead in the trial variation as now: O15 (theirs), N15 (the reply they
expect), N16 (their answer). **What Send sends is decided by where the cursor stands in the
trial**, and the button names it (mockup `10`):

| Cursor in the trial | Send button |
|---|---|
| On the 1st stone (or any line of one stone) | **Send O15**, as today |
| On the 2nd stone, the opponent's | **Send O15**, as today: no answer to send |
| On the 3rd stone, the user's answer | **Send O15**, with a second, smaller line **then N16 if N15** |
| On the 5th, 7th, … stone | **Send O15** / **then N16 if N15, +1 more** |
| On a later opponent stone (4th, 6th, …) | The same as the user's stone before it |

- **Everything in the trial up to the cursor** goes, and nothing after it. Stepping back one
  stone is how a player sends only the move after reading a long line. Because the second
  line states the answer, a reading line never becomes a condition by surprise. With the
  setting on and a long line read out, the button is the place to look before tapping.
- Still one tap, no confirmation, as now.
- Pass does not take an answer. A trial that branches in the past is not sendable at all,
  as now.
- **The comment** goes with the move sent now. The answer goes without one.
- **Several pairs (5th stone and on)**: after the phone plays N16, it waits for the next
  expected reply in the same way, and so on down the line. Only one line per game: no
  branches ("if N15 then N16, but if N14 then M14"). Branches would need a way to keep
  several lines, which the trial variation does not have, and the one-line case covers the
  forced sequences this is for.

### While the opponent is to move

- **The board** (mockup `10b`) shows the expected reply and the ready answer as ghosts: the
  stone at 32% opacity (as dead stones are drawn when scoring) inside a dashed `accent` ring.
  Under the move navigation, in place of "Add a comment", one line: **"If N15, your phone
  plays N16"** with **Cancel** on the right. With more pairs: "If N15, your phone plays N16,
  then 1 more". Cancel takes effect at once, with no confirmation, because cancelling sends
  nothing.
- **The games list**: the row's second line gains "N16 ready" ("19x19, move 88, N16
  ready"), so a game with an answer waiting is visible without opening it.
- Changing the answer means cancelling it. A new one can be set only with the next move.
  Setting an answer on the opponent's turn would need a third kind of Send; left out until
  someone misses it.

### When the expected reply comes

The phone sends the answer without being asked, and says so afterwards:

- **A quiet notification** on its own channel, "Answers played" (low importance: no sound,
  no pop-up), on whenever the setting is on: "N16 played against mkvtl, your answer to N15".
  Tapping it opens the game. It never stands alone: a move made in the user's name must not
  pass unnoticed, but it is not news that needs acting on. If notifications are blocked it
  is not posted, and the answer is played all the same; Settings says so under the switch.
- **No "Your move" notification** for that game: by the time the check finishes, it is the
  opponent's move again.
- **On the board**, the event line at N16 reads **"Played by your phone"** whenever the
  game is replayed. It is stored locally per game and move: neither server records why a
  move was made.
- If it is the user's move again after that (an answer further down the line is waiting),
  the next check does the same.

### When the opponent plays something else

- The answer is dropped. The game is the user's move as usual, with the usual "Your move"
  notification.
- At the opponent's move the event line reads **"Not the reply you expected"** once, so the
  user does not wonder why the answer did not go.
- A pass, a resignation, the scoring phase, a game that ended, or a move the user made on
  the website all drop it too.

## How the phone decides: the safety rules

This is the first time Turnzen sends without a tap, so the rules are strict and live in
plain Kotlin, tested on the JVM like `TurnWatch` (`ConditionalAnswer.decide`).

A pending answer stores the server, the game, **the move number it is armed for** (the
move number after the user's own move), the expected reply's point, the answer, the later
pairs, and when it was set. A check plays the answer **only if all of these hold**:

1. The game is in play (not scoring, not finished), and it is the user's move.
2. Its move number is **exactly one more** than the armed number: the opponent has made
   exactly one move since.
3. That move is a stone, and its point is the expected reply.
4. The answer is legal on the resulting position (checked with `Rules` on the game's
   record).

Otherwise the answer is dropped (rules 1–3) or kept for a later check (a network error).
The send itself carries the move number: DGS's `move_id` and OGS's move number. **DGS
refuses a move whose `move_id` is not the current one**, so a game that changed between
the check and the send cannot take a wrong move. What DGS's game list already carries is
enough: `move_id` and `move_last` (the last move in SGF form, "" for a pass) are in every
entry of `view=status`. OGS's game list has the move number but not the last move, so for
an OGS game with an answer pending the check fetches that one game. That costs one request,
and only while an answer waits.

A failed send (network, server error) is retried at the next check while rules 1–4 still
hold. A refusal (stale move, illegal) drops the answer and leaves the game as the user's
move, with the usual notification.

## When the phone checks

- **In the foreground**: every list refresh and every board load runs the decision for the
  games it saw. With the app open, the answer goes within seconds of the refresh that sees
  the reply.
- **In the background**: the existing WorkManager check (the notifications' job) runs
  while **any answer is pending**, even with every notification switch off. While one is
  pending, its interval is **15 minutes**, Android's minimum, whatever "Check every" says.
  With nothing pending the job is back to the notification settings, or off.
- **What that means for the user**, which Settings says and the doc must not hide: the
  answer goes within about 15 minutes **if the phone is on and online**. Android's battery
  saving (Doze) can stretch that to an hour or more overnight. A phone that is off or
  offline plays the answer when it comes back, as long as it is still the user's move. The
  user's clock runs in the meantime. In a game with days per move, that is a small price.
  Near a timeout it is not, so **an answer is not armed when the user's own clock would
  have less than 24 hours left** at the moment it would be needed. Send's second line then
  says why nothing follows: "no answer: under 24 h left". This is the same 24-hour line as
  the "Time running low" notification.
- Permissions: nothing new. WorkManager's three, INTERNET and POST_NOTIFICATIONS are
  already declared.

## What this changes in the non-negotiables

- "Tapping the board never sends anything to the server" stands as it is.
- "The explicit Send action ... sends exactly the first stone of the current trial
  variation" becomes: **Send sends the first stone of the current trial variation. With
  Conditional moves switched on, it also arms the answers up to the cursor, and the button
  names them. An armed answer is the only thing Turnzen ever sends without a tap, and only
  under the rules in `docs/conditional-moves.md`.**
- "No network unless the user asked" (notifications): the background check also runs while
  an answer is pending. Arming it is the user asking.

CLAUDE.md and the brief take this wording in the change that builds the feature.

## Architecture

- `:core-game`: `ConditionalLine`: the armed move number and the list of (expected reply,
  answer) pairs, with `advance()` after a played pair. Built from a `TrialVariation` and a
  cursor index. Pure, with JVM tests.
- `:core-goserver`: `GameSummary` gains `lastMove: Move?` (a point, a pass, or unknown).
  `:core-dgs` fills it from `move_last`. `:core-ogs` leaves it unknown in the list and
  fills it in `game(id)`. No new server call: the answer is sent with the existing
  `sendMove` and its move number.
- `:app-android`:
  - `ConditionalAnswer.decide(pending, summary, record) -> Play | Drop(reason) | Wait`:
    plain Kotlin, the four rules above, tested like `TurnWatch`.
  - A store of pending answers and of "played by your phone" marks (DataStore, beside the
    unsent-move outbox). It survives restarts; WorkManager already survives reboots.
  - The worker runs `decide` before `TurnWatch`, so a played answer never also notifies
    "Your move".
  - UI: the two-line Send, the ghosts (`BoardPaint`), the board line with Cancel, the list
    row's "N16 ready", the event lines, the "Answers played" channel, the setting.

## Later (not in this design)

- Branches: several expected replies, each with its own answer.
- On OGS, handing the line to the server's own conditional moves, so it is played at once
  and with the phone off. The UI would stay the same and only the waiting line's wording
  would change.

## Mockups

`docs/mockups/10-conditional-send.svg` (sending with an answer),
`10b-conditional-waiting.svg` (the opponent's turn), and
`10c-settings-conditional-moves.svg`, all from `generate_mockups.py`.
