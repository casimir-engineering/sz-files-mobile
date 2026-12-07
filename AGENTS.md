# Rules for every agent on SZ Files (mobile)

The standing request (Raph, 2026-12-07) is in `docs/SPEC.md` § first paragraph; your brief names your part of it.
Any other new message you notice is handled elsewhere: work only on your brief.

- Read `/Users/raph/Projects/sz-files-mobile/docs/SPEC.md` first. If your brief and the spec disagree, the brief wins.
- Dev speed first: mature libraries over our own code; the smallest thing that fully works; then move on.
- **No tests**: no unit tests, test files, suites, fixtures or rigs. Check each feature once by running the real thing
  (install on the shared emulator, drive it with `adb shell input` / `uiautomator dump`, take screenshots and look at
  them). Keep checks short (10–15 s each). Throwaway scripts go in your scratchpad, never in the repo.
- Shared emulators: phone `emulator-5600`, tablet `emulator-5602`. Never kill, wipe or reboot them; never change their
  global settings except what your check needs, and put it back. Install your build with `-PidSuffix=<your name>` so it
  never replaces another agent's. The Boox Note Air 4C tablet (`3c497e37`, e-ink, Android 13) may be used for tablet checks: take it first with `/Users/raph/Projects/.worktrees/.device-locks/devlock.sh take 3c497e37 <your name>` and release it right after; install only your suffixed build there and uninstall it when done; never change its settings. Never use Raph's phone.
  `adb` = `~/Library/Android/sdk/platform-tools/adb`; always pass `-s emulator-5600` or `-s emulator-5602`.
- No sound of any kind (media volume 0 before playing anything).
- Never run `rm -rf $(...)` or any command that can raise a prompt; never use tools that show approval cards; if
  something needs Raph's approval, skip it and say so in your report.
- Commit small slices on your own branch in your own worktree. Do not push, do not merge to `main` (the lead does).
- No employer or client names anywhere. User-facing text: write for the reader and their question at that spot, never about the
  mechanism; if nothing needs saying, say nothing.
- Subagents you start: Opus (`model: "opus"`), effort medium unless the problem is hard; pass these rules on.
- Final report ≤ 300 words: what works (checked how), branch + head commit, what is left or broken, anything the lead
  must do. No transcripts or long logs.
