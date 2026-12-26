# AGENTS.md

All project text, comments, commits and PRs in English.
Refer to any external assistant generically and configurably; no specific
assistant branding in code, docs or workflows.

## Lanes
Owner talks only to the main agent. Main agent: requirements, architecture,
review, merge/delivery decision. Everything else delegated.
1. Implementer: one repo, one task, reads only named files.
2. Testing: tests, CI failures, emulator/screenshots.
3. Research: web/docs, returns verdict + links only.
4. GitHub Actions: build/test/emulator/coverage/artifacts. Hard gate.
5. Free external agents (Copilot Free / Gemini CLI / OpenCode, when mounted):
   small edits, test generation, CI fixes via PR. Main reviews diff summary.

## Token rules
- Briefs <=150 words: goal, files, constraints, acceptance, output format.
- Reports <=300 words: done, files, tests, links, blockers. No logs/code dumps.
- Never paste full files/logs into main chat; grep/head/tail only.
- One task per agent; parallel only independent repos/files.
- Reuse repo docs instead of re-explaining; cache decisions once, reference them.
- Main agent reviews summary + diff stat, not delegated code.
- Stop after 2 failed CI rounds in a lane; escalate with exact error.

## Pipeline
Implement -> unit/integration -> CI build (+emulator if mobile) -> artifact ->
main review -> deliver only if green. Each owner-reported failure becomes a
regression test. No delivery on red CI.

## External free agents
No payment. Minimal permissions, turn cap, secrets in GitHub only, main review
before merge. Verify current free quotas at mount time; do not assume.
