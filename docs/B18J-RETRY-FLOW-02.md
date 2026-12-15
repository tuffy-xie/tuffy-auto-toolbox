# B18J-RETRY-FLOW-02

P1 starts from 0eb0953c in an isolated offline worktree. The LIMITED coverage fix is isolated from
the existing tomorrow scan, normal travel/Boost stage, daily ad recovery mechanics, and all alarm/ticket handling.

- Reproduced in the c221f8fc runs: main travel reused BIKE/CAR, but revisited WALK/MOV_ANY (~100 seconds).
  LIMITED checked its own pages after it (~175 seconds). Daily receipt verification at 14/25 took
  ~18 seconds without starting an ad. WALK remained unverified, old MOV_ANY 30 km remained 4/5, and
  3/4 LIMITED coverage with zero joined was not success.
- Today's LIMITED records pages attempted, prepared, and confirmed scanned, plus per-category holds.
  A stable non-loading end with recognized cards or an explicit official empty marker completes the page.
  A lost, exhausted, stuck, or exceptional scan retains any already identified candidates and leaves the
  unverified scope open. An unverified join remains partial even after a complete list scan. A partial
  LIMITED report does not block independently safe daily ads.
- RetryFlowPolicy is not wired. RoutineRetry.fire has a source run, but the current runtime entry loses
  that binding before deciding stage order. manual=false, the reason string, and the most recent day row
  are not authentication of the saved source. The owner of the new handoff must provide the validated
  source run, JST day, exact source terminal/report, incomplete official count, source/current scope
  identity, and an independently justified short safe window with no recoverable or expiring competing
  work. When any piece is unavailable, retain ordinary routing. The prior count is not a fresh read.
  Recheck daily ads without replay, reevaluate all preserved travel, official resume, deadlines and
  LIMITED work after safe handoff, and never mark deferred work done.
- Integration must prove true input order, no replay, preservation of new cards/resume and upcoming
  opportunities, fallback on expiry/scope/date change or manual entry, and a correct terminal report by
  the actual run ID. No APK build or device test belongs to this slice.

Integration still needs a machine-readable terminal hold and explicit daily-ad child-to-routine join;
do not parse localized progress text or presume the daily singleton's last report belongs to the alarm's source.
