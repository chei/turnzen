# Conditional moves — design (December 2026)

Status: **built** (December 2026). Revised on 6 December 2026, the day it was written. The
first version relied on the servers keeping conditional moves. The owner's decision: DGS
offers nothing to set them, so **on DGS Turnzen keeps the condition itself and the phone
plays the answer**. On OGS, which has them, **the server keeps and plays them**; the phone
takes over only if OGS refuses the line.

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
- **OGS** has server-side conditional moves, in its web client (the conditional move
  planner in the game view, a tree of replies) and in its realtime API. As OGS's own board
  library declares it (`goban` on npm, Apache-2.0, `engine/protocol/ClientToServer.d.ts`,
  read 6 December 2026): `game/conditional_moves/set` takes `game_id`, `move_number` (the
  move the tree is rooted at) and `conditional_moves`, a nested
  `[answer | null, { "<reply>": [answer, { … }] }]` with coordinates in SGF letters and a
  `null` root. The server announces the current tree as `game/<id>/conditional_moves`.
  **OGS's move call takes no move number**: `game/move` is `{game_id, move}` plus clock
  hints. So the phone's answer cannot be guarded against a stale position the way DGS's
  `move_id` guards it (see "OGS's one open race"), while the server's own conditional moves
  need no guard. **Decided and built (December 2026):** on OGS, Send hands the line to the
  server (`game/move`, then `game/conditional_moves/set` rooted after it, waiting up to
  5 s for the `game/<id>/conditional_moves` echo; silence counts as taken). The UI stays
  the same, and only the waiting line says "the server plays N16" instead of "your phone".
  If OGS answers the set with an error, the phone keeps the line as on DGS, so what the
  Send button promised still happens. The phone mechanism is DGS's, which offers nothing
  to set.

## How it behaves

### The setting

- **Settings › Playing › Conditional moves**, a switch, **off by default** (mockup `10c`).
  The text under it says what it does, who plays the answer and how late it can be: "With
  the cursor on your answer in a trial line, Send also arms it for the reply you expect. On
  OGS the server plays it. On DGS your phone does, when it next checks: within about 15 min
  while it is on and online. Switching this off cancels the answers waiting."
- Off, the board is exactly what it is today: Send sends one stone whatever the trial
  holds.
- Switching it off with answers still waiting cancels them (on OGS too: the server's tree is
  cleared). The text under the switch says so.

### Sending: what the Send button says

The user reads ahead in the trial variation as now: O15 (theirs), N15 (the reply they
expect), N16 (their answer). **What Send sends is decided by where the cursor stands in the
trial**, and the button names it (mockup `10`):

| Cursor in the trial | Send button |
|---|---|
| On the 1st stone (or any line of one stone) | **Send O15**, as today |
| On the 2nd stone, the opponent's | **Send**, disabled, as today: no answer to send |
| On the 3rd stone, the user's answer | **Send O15**, with a second, smaller line **then N16 if N15** |
| On the 5th, 7th, … stone | **Send O15** / **then N16 if N15, +1 more** |
| On a later opponent stone (4th, 6th, …) | **Send**, disabled: step back or on to an own stone |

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
  plays N16"** (on OGS: "If N15, the server plays N16") with **Cancel** on the right.
  Cancel takes effect at once, with no confirmation. On DGS cancelling sends nothing; on OGS
  it clears the server's tree, and if that fails the answer stays and the board says why.
- **The games list**: the row's second line gains "N16 ready" ("19x19, move 88, N16
  ready"), so a game with an answer waiting is visible without opening it.
- Changing the answer means cancelling it. A new one can be set only with the next move.
  Setting an answer on the opponent's turn would need a third kind of Send; left out until
  someone misses it.

### When the expected reply comes

The phone sends the answer without being asked, and says so afterwards:

- **A quiet notification** on its own channel, "Answers played" (low importance: no sound,
  no pop-up), whenever the phone has played one in the background: "N16 played against
  mkvtl", "Your answer to N15". Tapping it opens the game. A move made in the user's name
  must not pass unnoticed, but it is not news that needs acting on. If notifications are
  blocked it is not posted, and the answer is played all the same. An answer OGS plays is
  OGS's own move and gets no notification from Turnzen.
- **No "Your move" notification** for that game: by the time the check finishes, it is the
  opponent's move again.
- **On the board**, the event line at N16 reads **"Played from your conditional move"**
  whenever the game is replayed (also for an answer OGS played, once the board has seen it). It is stored locally per game and move: neither server records why a
  move was made.
- If it is the user's move again after that (an answer further down the line is waiting),
  the next check does the same.

### When the opponent plays something else

- The answer is dropped. The game is the user's move as usual, with the usual "Your move"
  notification.
- At the opponent's move the event line reads **"Not the reply you expected: your
  conditional move was dropped"**, so the user does not wonder why the answer did not go.
- A pass, a resignation, the scoring phase, a game that ended, or a move the user made on
  the website all drop it too.

## How the phone decides: the safety rules

This is the first time Turnzen sends without a tap, so the rules are strict and live in
plain Kotlin, tested on the JVM: `ConditionalLine.resolve` in `:core-game` reads a game's
moves against the line, and `ConditionalAnswers` in the app plays what it says.

A pending answer stores the server, the game, **the move number it is armed for** (the
move number after the user's own move, in the record's count and in the games list's,
which may differ by handicap stones), the expected reply's point, the answer, and the later
pairs. Each check compares the list's move number with the armed one, and reads the game
only when it is exactly one more:

- **Equal, and the opponent to move**: nothing has happened yet. **Wait.**
- **Exactly one more, and the user to move**: the opponent has made exactly one move.
  **Play** the answer if all of these hold, otherwise **drop** it:
  1. The game is in play (not scoring, not finished).
  2. That move is a stone, and its point is the expected reply.
  3. The answer is legal on the resulting position (checked with `Rules` on the game's
     record).
- **Anything else** (two or more moves on, fewer than armed, the game over, or
  not found): someone else moved, or a move was taken back. **Drop.**

A network error or an unanswered server is neither: the answer waits for the next check.
The send carries the move token of the game just read: DGS's `move_id`. **DGS refuses a
move whose `move_id` is not the current one**, so a game that changed between the read and
the send cannot take a wrong move. The game is read **immediately before sending** (the
recorded list fixtures do not carry `move_last`, so the list alone does not say which move
was played). That costs one request per game, and only when the list says exactly one move
came.

A failed send (network, server error) is retried at the next check while the rules still
say Play. A refusal (stale move, illegal) drops the answer and leaves the game as the
user's move, with the usual notification.

## Other clients playing the same game

Pending answers live **only on the device that armed them**. No server knows about them, so
nothing else can see them. Case by case:

- **The user moves on the website (or in another client) after the expected reply,
  before the phone's check.** The game is two moves on, so the rule says Drop. If the two
  meet head-on (the check has read the list, the web move lands, then the phone sends),
  DGS refuses the phone's stale `move_id`, and the answer is dropped. **Safe.** The user's
  own move always wins, because it is either first or the only one.
- **The opening of the board in this same app after the reply has come**, before a
  background check: the board load runs the decision first, so the answer is played then.
  The board shows "Playing N16…" on the line where Cancel stood, with the board locked to
  the server position until the send returns. This is what was armed, and Cancel was there
  until the reply came. A user who has changed their mind after the reply is too late, as
  they would be with server-side conditional moves.
- **A second Turnzen (tablet and phone, both signed in).** The other device does not know
  about the answer: when the reply comes it shows the game as the user's move and may post
  a **"Your move" notification** for a move the first device will answer. That
  notification is wrong, and it is not dangerous. A move made there is safe as above, and
  the first device's later send is refused. If the first device plays first, the second
  one's next refresh takes the game out of "Your turn" and the notification goes with it.
  **Known limitation**, not fixed: fixing it needs somewhere both devices can read, and
  Turnzen has no server of its own. Each device could at least show its own answers. The
  waiting line says "your phone", meaning that device.
- **Two devices each arming an answer in the same game** cannot happen: an answer is armed
  only by sending a move, and only one move can be sent per turn. The other device's Send
  is refused as stale.
- **Server-side conditional moves set on the website** (OGS, or DGS if it ever enables
  them): the server plays its answer the moment the reply arrives, inside the same request.
  By the phone's check the game is two moves on, so the rule says Drop. A send already
  under way is refused (DGS: stale `move_id`; OGS: not the user's turn). The server's
  answer wins, and the phone's is quietly dropped. **Safe.**
- **OGS's undo** (a player asks to take back a move and the other agrees): if the
  user's own move is taken back, the move number falls below the armed one, and the answer
  is dropped. If the opponent's reply is taken back and then played again, the number and
  the point match once more, and the answer plays. That is correct, because it is the
  position the answer was made for.
- **OGS's one open race**, only where the phone plays the answer there (OGS refused the
  line). OGS's move call takes no move number (verified, see above). So there is a window
  of about a second, between the fetch just before sending and the send, in which "the
  user moved on the web and the opponent replied at once" would let the phone's answer land
  on a position it was not made for. It needs three moves inside one second in a
  correspondence game. OGS's own conditional moves, the normal case, close it.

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
  (A first draft refused to arm an answer with under 24 hours left on the clock; dropped
  when building, as the low-time notification already warns, and the user decides.)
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

CLAUDE.md and the brief carry this wording.

## Architecture (as built)

- `:core-game`: `ConditionalLine` (the armed move number and the (expected reply, answer)
  pairs; `fromTrial`, `resolve`, `advanced`) and `ConditionalResolution` (`WAITING`,
  `ANSWER_DUE`, `USED_UP`, `DEVIATED`, `GONE`). Pure, with tests.
- `:core-goserver`: `TurnBasedGoServerClient.conditionalKeeper` (`CLIENT` by default,
  `SERVER` for OGS) and `setConditionalMoves(id, line)` (null clears).
- `:core-ogs`: `setConditionalMoves` sends `game/conditional_moves/set`, the tree in SGF
  letters, rooted at the move after the user's; tested against the recorded socket frames.
- `:app-android`:
  - `ConditionalAnswers`: the pending answers, the "played from your conditional move"
    marks and the dropped-reply marks, kept as one JSON entry in private preferences.
    `playDue` (the background check and every list refresh) and `playNow` (the board)
    play what is due; `prune` drops the answers of games that ended.
  - `MoveOutbox` arms the line once the move is in: on the server where it keeps them,
    else (or if it refuses) here.
  - `TurnCheck` plays due answers before deciding notifications, so a played answer never
    also notifies "Your move". `CheckSchedule` keeps the check running every 15 minutes
    while an answer waits for the phone, whatever the notification switches say.
  - UI: the two-line Send (`PillButton`'s `subtext`), the ghosts (`GoBoard`'s `ghosts`),
    the waiting line with Cancel, the list row's "N16 ready", the event lines, the
    "Answers played" channel, Settings › Playing.

## To verify on a real game

- OGS: that a real `game/conditional_moves/set` is echoed as recorded from OGS's board
  library, and that the server plays the answer. The client treats a missing echo as
  accepted, and an error as refused (then the phone plays).

## Later (not in this design)

- Branches: several expected replies, each with its own answer.

## Mockups

`docs/mockups/10-conditional-send.svg` (sending with an answer),
`10b-conditional-waiting.svg` (the opponent's turn), and
`10c-settings-conditional-moves.svg`, all from `generate_mockups.py`.
