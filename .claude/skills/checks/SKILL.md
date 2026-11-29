---
name: checks
description: Run the repo's frontend, e2e and backend checks (the checks a change reaches before a commit, typecheck, lint, format, vitest, playwright, gradle test/check/checkstyle/pitest, the PR Gate frontend steps, the skill CLI and git-hook test suites) through one local CLI that takes the test lock, writes a dated log and prints PASS/FAIL. Use before a commit (`checks changed`), for any test, typecheck, lint, build or format run, when the Bash hook refuses a hand-assembled check, or when a check's tools or node_modules look stale.
---

# checks

Every repeated local check runs as `checks <lane> <check> [args]` (ADR 509). The CLI takes
`<main checkout>/.claude/.test.lock`, writes the tool's whole output to
`.claude/reports/logs/checks-<lane>-<check>-<YYYYMMDD-HHMMSS>.log`, and prints `PASS <log>` or
`FAIL <log>` with the tool's own summary; the exit code is the tool's. Read the log, never re-run
to see output again. The `check-output-redirect.sh` hook refuses direct vitest, tsc, oxlint,
oxfmt, playwright, gradlew and the matching yarn scripts, and names the `checks` command instead.
CI does not call this CLI.

The CLI checks the checkout it lives in, whatever the shell's directory: from a worktree run
`<worktree>/.claude/skills/checks/bin/checks`; `--root <path>` points it elsewhere. Do not wrap it
in `flock`: it takes the lock itself.

| Command | Use |
|---------|-----|
| `changed` | Before a commit: the checks the change set reaches (ADR 515). The change set is every path that differs from the merge-base with `origin/main`, in the working tree and untracked. A frontend/src source, an oxlint input (`.oxlintrc.json`, `frontend/lint/`), `tsconfig.app.json`, `package.json` or `yarn.lock` runs `fe lint`, an oxlint input also runs the vitest files under `frontend/src` that call `node_modules/.bin/oxlint`, the validation config (`.oxlintrc.validation.json`), `package.json`, `yarn.lock` or a source under `frontend/src/pages/planner/lib/` runs `fe lint-validation`, an ast-grep input (`frontend/sgconfig.yml`, its rule and test directories) runs `fe rules`, and a typed frontend file or an ast-grep input runs `fe fp`. PR Gate runs the rest on the pull request |
| `doctor` | First, before any run: lock holder, static link, node_modules against each lockfile, oxlint/oxfmt/vitest/playwright versions, Docker, JDK; each problem names its fix |
| `list` | Every command with its purpose |
| `fe <check>` | `typecheck`, `lint`, `lint-validation`, `fmt [path...]`, `fmt-check`, `fp`, `rules`, `bailouts`, `build`, `budget`, `test [vitest args]` |
| `fe gate` | The PR Gate `test-frontend` steps, read from `pr-gate.yml`, under one lock, one line per step |
| `e2e <check>` | `typecheck`, `fmt`, `fmt-check`, `run [spec...] [--base-url URL] [--repeat N] [--jobs N] [--project NAME] [-- playwright args]` |
| `be <check>` | `check`, `test [--tests PATTERN] [--exclude-tags containerized]`, `checkstyle`, `lint` (every checkstyle, cpd and ast-grep task of `gradle check`), `pit`, `freeze-branches` (rewrites `backend/config/shell-branches.txt` and prints every count that moved) |
| `tools test` | Every `.claude/skills/*/tests/` directory, `scripts/ops/tests` and `.github/scripts/tests` (pytest), every `.githooks/tests/*.sh`, `.claude/hooks/tests/*.sh` and `scripts/ops/provision/tests/*.sh` script, and the no-real-time check over the tooling tests (`.github/scripts/no-real-time-in-tooling-tests.py`), through `.github/scripts/tooling-tests.sh`, the script PR Gate's `check-keep-list` job runs, with a `sleep` first on PATH that fails the suite; one line per suite |
| `--print` | Show a run's directory, environment and command line without running it |
| `--full REASON` | Required for a whole run that PR Gate already runs: `fe test` or `e2e run` with no file, `be test` with no `--tests`, `be check`, `be pit`, `fe gate`. The full-run-guard hook refuses it in a session; the user starts a whole run from their own prompt. |

The CLI's own tests run with the other tooling suites: `checks tools test`.

Flags, log location and messages: `checks help`.
