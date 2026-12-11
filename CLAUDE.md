# Repository working guide

## Confirmed build and test commands
- Source: .github/workflows/build.yml; replace VERSION with a supported matrix value.
- `./gradlew build -Pminecraft_version=VERSION`
- `./gradlew -p legacy build -Pminecraft_version=VERSION`
- No separate test command confirmed; build success is not in-game verification.

## Verification
- Run the smallest relevant test first; expand only when needed.
- Important fixes require a real in-game test for game-related work.
- Repeatedly reported game bugs require a real in-game repro and retest.
- For non-game work, use a real end-to-end test of the affected user flow.
- Never claim a pass without an observed result.
- Distinguish build success, automated tests, and in-game verification.
- Report unrun tests and environmental blockers explicitly.
- Keep full build/test output in a log, not in conversation context.
- Preserve pipeline failure status (set -o pipefail when using tee).
- Report the command, exit status, failures, and log path.
- Do not run expensive full suites repeatedly without a reason.

## Safety and scope
- Never deploy to live Warthogs without Burak's explicit approval.
- Never touch happysrv (159.195.196.73), including for benchmarks.
- Do not restart services while anyone is online.
- Do not print secrets or access unrelated credentials.
- No unrelated cleanup, refactoring, or dependency upgrades.
- Preserve other sessions' edits; do not reset or overwrite their work.
- Do not send external messages, publish, or delete without approval.
- Stay within the assigned repository and task.

## Context efficiency
- Search symbols with LSP/Grep/Glob before reading whole files.
- Read only the relevant definitions and call sites first.
- Prefer existing build scripts and confirmed commands above.
- Use the lookup helper for narrow read-only questions.
- Choose Sonnet for routine tasks; explicitly pick Opus for hard tasks.
- Keep one unrelated task per fresh session.
- Report results, decisions, and blockers concisely; no narration.
- Do not re-read unchanged files or re-run finished steps needlessly.

## Compact instructions
When compacting, preserve:
- The current task, acceptance criteria, and safety constraints.
- Edited files and what changed in each.
- Current failures, exact errors, and relevant log locations.
- Exact test commands, exit statuses, observed results, and unrun tests.
- Reproduction steps and the last observed behavior.
- Working hypotheses, supporting evidence, and rejected hypotheses.
- The next concrete action and any pending approval.
