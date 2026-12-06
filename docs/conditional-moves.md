# Conditional moves — design (December 2026)

Status: **designed, not built.** Two server facts, both for DGS, must be checked by
someone signed in before any code is written (see "To verify").

A conditional move is an answer prepared in advance: "I play O15; if they answer N15, play
N16 for me." In correspondence Go, where each move can take days, it saves both players a
round trip in forced sequences (atari → extend, ladders, the obvious reply in a joseki).

## What the servers offer

### Online Go Server

OGS has conditional moves, kept and played by the server: the websocket message
`game/conditional_moves/set` (already noted in the brief's OGS section). OGS's own web
client lets the player plan a **tree**: several possible replies, each with its own answer
and further branches. Because the server plays them, they work while the phone is off.
The exact payload (move number, how the tree is nested, whether the player's own move is
its root) is to be recorded from the OGS web client before building, like every other OGS
call.

### Dragon Go Server

- **The server already knows about conditional moves.** The QuickSuite spec
  (`specs/quick_suite.txt`, server 1.20.5, read 6 December 2026) gives `sgf.php` a
  `cm=<CONDMOVES>` parameter: `1` merges the game's moves with the player's own "used &
  unused conditional-moves", `2` the opponent's, `3` both. It also says "a players
  'private' conditional-moves can only be retrieved by the owner" and "opponents 'public'
  conditional-moves can only be retrieved for finished game". So DGS stores them per player,
  knows which were used, and lets a player choose private or public.
- **QuickSuite has no command to set them.** Section 3a (game) lists move, resign, score,
  status_score, delete, set_handicap and the like, and nothing that writes conditional
  moves. Section 8 ("Possible Future Enhancements") does not mention them either. If they can
  be entered, it is on the website's game page, which Turnzen would drive through its HTML
  client, as it already does for the ladder page.
- **Whether they are switched on at www.dragongoserver.net is not known.** The release
  notes (news.php, up to 1.20.x) never mention them, and the feature request about them,
  `features/vote_feature.php?fid=14`, is still in the voting list. Both that page and the
  forum search about it (`forum/search.php?…sf2=conditional`) need a signed-in browser, and
  were not read for this design. The DGS source would settle it, but its git repository on
  sourceforge.net was not reachable from the design session.

### Not done: playing the answer from the phone

Turnzen could keep the conditions itself and let the background check (the WorkManager job
behind notifications) send the answer when it sees the expected reply. **Rejected:**

- It works only while the phone is on, online and allowed to run background work. Deep
  sleep and the 15 min–3 h check interval would delay the answer by hours, and a phone left
  off for a weekend would not answer at all. The user could not tell which of these happened.
- It would send moves without a tap, from a job the user does not watch. That breaks the
  first non-negotiable in spirit, even if a tap once set it up.
- It would spend the user's DGS quota on polling while it waits.

So conditional moves exist in Turnzen exactly where the server keeps and plays them. Where a
server cannot, the feature is not offered for its games.

## Decisions

### The setting

- **Settings › Playing › Conditional moves**, a switch, **off by default** (mockup
  `10e`). One line under it says what it does: "Answer the replies you expect before they
  come. The server plays your answer."
- **Off, the board is exactly what it is today**: no "Keep as condition", no ghosts, Send
  sends one stone. Most moves are not part of a forced sequence, and a player who never
  uses this should not pay for it in screen space or in a Send button that can mean two
  things.
- **One exception, for safety:** conditions that already stand on the server (set on the
  website, or before the switch went off) are still shown on that game's board and can be
  removed (the "N conditions" text action, and the sheet). Hiding something the server is
  about to play for the user would be worse than the clutter.
- A server that cannot take conditions from Turnzen gets one quiet line under the switch,
  with its colour dot ("Dragon Go Server: on the website only", or "not available"), instead
  of a disabled control on every board. On such a server's games the board behaves as with
  the switch off.

### Making a condition: from the trial variation

The trial variation is already how a player reads ahead, so conditions are made from it.
Nothing new is tapped on the board itself.

1. The player plays out a line as now: O15 (theirs), N15 (the reply they expect), N16
   (their answer).
2. **While the cursor stands on one of the player's own stones after the first** (the 3rd,
   5th, … stone of the line), the text-action line under the move navigation shows
   **"Keep as condition"** on the right, opposite "Add a comment" (mockup `10`). It keeps
   the line **from the first stone up to the cursor**, so stepping back first keeps a
   shorter line. On an opponent's stone, or on the first stone, the action is not shown: a
   condition must end in the player's own answer.
3. After that, the right-hand action reads **"N conditions"** and opens the sheet.
4. **Several replies (branches):** the player steps back to O15 and plays another reply,
   N14, and its answer M14, then keeps that too. Kept lines form a tree under the first
   stone. A line that extends a kept one (N15 N16 M13 L13) replaces it, since it contains it.
5. **Seeing what is kept:** whenever the cursor is at a point where kept lines continue,
   each reply that has an answer ready is drawn as a **ghost of the opponent's stone inside
   a dashed accent ring** (32% opacity, as dead stones are drawn when scoring) (mockup
   `10b`). Tapping a ghost steps into that line, the same way tapping the point the game
   played next steps forward. The forward button follows the line on show.
6. **Kept lines survive leaving the line.** Returning to the current position abandons the
   trial as before, but not the kept tree. It belongs to the game until it is sent or
   removed, and it is stored like an unsent move's variation and comment, so it survives
   leaving the board and the app.
7. **A different first stone:** kept lines belong to their first stone. If the player then
   plays E5 instead of O15, Send says "Send E5" with no "+ conditions", and the O15 tree is
   dropped when E5 is sent. Stepping back to O15 brings it back until then.

### How the Send button changes

Always one tap, no confirmation, as now. The button says exactly what is sent:

| Board | Right-hand slot of the action row |
|---|---|
| No trial stone | **Send**, disabled (unchanged) |
| Trial, nothing kept under its first stone | **Send O15** (unchanged) |
| Trial, conditions kept under its first stone | **Send O15** with a second, smaller line **+ 2 conditions** (mockup `10b`) |
| Opponent's turn, conditions unchanged | "Waiting for opponent" in `ink2`, no button (mockup `10d`) |
| Opponent's turn, conditions added or removed | **Save conditions**, primary |
| Opponent passed, Pass promoted | **Pass**: conditions do not go with a pass |

- The second line counts **kept lines**, not stones. The sheet shows the stones.
- **Sending:** the move first, then the conditions. If the move goes through and the
  conditions do not, the outbox line says "O15 sent · conditions weren't saved · Open", and
  opening the game shows the waiting board with the kept tree intact and **Save conditions**
  as the retry. A move that was not sent sends no conditions, and both come back as today's
  "wasn't sent".
- **Comments** go with the move that is sent now. A conditional answer carries no comment.

### The conditions sheet

A modal sheet like the game-info sheet, opened from "N conditions" (mockup `10c`):

- Title "Conditions with O15" (or "Your conditions" when the move is already sent).
- One line of explanation: "The server plays these for you. Any other reply comes back to
  you as usual." This is the one thing a first-time user must know.
- One row per kept line, in words: "If N15, play N16". Deeper steps go on a second `ink2`
  line, "then if M13, play L13". Tapping a row closes the sheet and shows that line on the
  board. A cross removes the line.
- "Remove all" as a text action at the bottom. It has no confirmation, because before
  sending nothing has left the phone, and after sending Save conditions is still a separate
  tap.

### While the opponent is to move

- The game sits in "All games" with its muted clock. Its row adds the count to the line
  under the name: "19x19, move 88, 2 conditions".
- Its board (mockup `10d`) shows the ghosts on the server position and "2 conditions"
  where "Add a comment" would be. Tapping an empty point starts a trial in the opponent's
  colour (TrialVariation already takes a first colour), so new replies are added the same
  way. **Save conditions** then replaces the whole tree on the server.

### When the server plays a condition

- The next list refresh shows the game moved on by two stones and still waiting on the
  opponent. This is not a "your move" event, so no notification sounds.
- The event line under the board, at the answer the server played, reads
  **"Played from your conditions"**, so a later look back through the game explains a move
  the player did not tap.
- If the opponent plays something else, the game is the player's move as usual (normal
  notification). If Turnzen knows conditions were pending for that game, the event line at
  the opponent's move reads **"Not one of your conditions"**. The server drops the
  remaining tree, and so does Turnzen.

### What this changes in the non-negotiables

"Tapping the board never sends anything" stands unchanged. "Send sends exactly the first
stone of the current trial variation" becomes: *Send sends the first stone of the current
trial variation, plus, only with Conditional moves switched on, the lines the player
explicitly kept as conditions under that stone, and the button names both.* CLAUDE.md and
the brief are updated with that wording when the feature is built, not before.

## Architecture

- `:core-game`: `ConditionalTree`, immutable and pure Kotlin. It holds the player's first
  move and a map from an opponent reply to (answer, subtree), with `keep(line)`,
  `remove(line)`, `prune(afterOpponent = point)` and the lines it contains for the sheet.
  Legality comes from the existing `Rules`. JVM tests cover keeping a prefix, replacing it
  with an extension, branches, and pruning after a played reply.
- `:core-goserver`: a capability flag on the client (`conditionalMoves: NONE | WEB_ONLY |
  SUPPORTED`) and `setConditionalMoves(gameId, moveNumber, tree)` /
  `conditionalMoves(gameId)`. `sendMove` stays as it is. The view model sends the move
  first, then the tree, so a partial failure can be reported precisely.
- `:core-ogs`: the websocket call, on the same short-lived realtime socket as scoring and
  chat. Reading back: from the game data if OGS includes the player's own conditional
  moves there (to verify), otherwise only what this device sent.
- `:core-dgs`: depends on "To verify". Reading back the player's own conditions is
  possible today through `sgf.php?…&cm=1`, already in the QuickSuite, and the app already
  downloads the SGF.
- `:app-android`: the setting, the text action, the ghosts (drawn by `BoardPaint`), the
  sheet, the two-line Send, the event lines. All of it is gated on the setting and the
  server's capability.

## To verify before building

1. **DGS, signed in:** open a running game on www.dragongoserver.net. Is there a control
   for conditional moves? If so, record the form it posts (fields, how a tree or a sequence
   is written, the private/public choice) into a `:core-dgs` fixture with the session
   scrubbed. If not, DGS is "not available" and only OGS games get the feature.
2. **DGS, signed in:** the two pages this design started from: feature #14 and the forum
   search. Do they say the feature is built but disabled, partly built, or planned?
3. **DGS:** does `sgf.php?gid=…&cm=1` on a running game return the player's own
   conditions (as SGF variations) or nothing?
4. **OGS:** record `game/conditional_moves/set` from the web client: payload shape, whether
   it may be sent on the opponent's turn, and how the game data reports pending and used
   conditional moves.

## Mockups

`docs/mockups/10-conditions-keep.svg`, `10b-conditions-send.svg`,
`10c-conditions-sheet.svg`, `10d-conditions-waiting.svg`,
`10e-settings-conditional-moves.svg` (all from `generate_mockups.py`).
