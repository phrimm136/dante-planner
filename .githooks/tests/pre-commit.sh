#!/usr/bin/env bash
# Scenarios for the account-id and ADR number checks in .githooks/pre-commit, run in a throwaway repo under $TMPDIR.
set -uo pipefail

HOOK=$(realpath "$(dirname "$0")/../pre-commit")
export GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_NOSYSTEM=1
export GIT_AUTHOR_NAME=t GIT_AUTHOR_EMAIL=t@t GIT_COMMITTER_NAME=t GIT_COMMITTER_EMAIL=t@t

TMP=$(mktemp -d "${TMPDIR:-/tmp}/precommit.XXXXXX")
trap 'rm -rf "$TMP"' EXIT
R=$TMP/repo
ERR=$TMP/stderr
CONFIG=$TMP/aws-config
FAKE_ID=444455556666
fail=0

g() { git -C "$R" "$@"; }
check() {  # check <name> <condition...>
  local name=$1; shift
  if "$@"; then printf 'ok    %s\n' "$name"; else printf 'FAIL  %s\n' "$name"; sed 's/^/        /' "$ERR"; fail=1; fi
}
has() { grep -qF -- "$1" "$ERR"; }
lacks() { ! grep -qF -- "$1" "$ERR"; }
eq() { [ "$1" = "$2" ]; }
run_hook() {  # run_hook <config path>; sets rc
  (cd "$R" && HOME=$TMP/home AWS_CONFIG_FILE=$1 bash "$HOOK") 2>"$ERR"; rc=$?
}

git init -q -b main "$R"
mkdir -p "$TMP/home" "$R/.claude/skills/debt-ledger/bin"
cp "$(dirname "$HOOK")/../.claude/skills/debt-ledger/bin/debt" "$R/.claude/skills/debt-ledger/bin/debt"
printf '[profile prod]\nsso_session = s\nsso_account_id = %s\n' "$FAKE_ID" > "$CONFIG"
printf 'first\n' > "$R/notes.txt"
g add notes.txt .claude
g commit -q -m 'chore: root' --no-verify

printf 'owner %s\n' "$FAKE_ID" >> "$R/notes.txt"
g add notes.txt
run_hook "$CONFIG"
check 'staged id: refused' [ "$rc" -ne 0 ]
check 'staged id: names file and line' has '  notes.txt:2'
check 'staged id: never prints the id' lacks "$FAKE_ID"
check 'staged id: names the fix' has 'Replace it with <account:PROFILE>'

run_hook "$TMP/absent-config"
check 'no config file: passes' eq "$rc" 0
check 'no config file: silent' eq "$(wc -c < "$ERR" | tr -d ' ')" 0

g reset -q
printf 'first\nowner <account:prod>\n' > "$R/notes.txt"
g add notes.txt
run_hook "$CONFIG"
check 'same file without the id: passes' eq "$rc" 0

g commit -q -m 'chore: redacted owner' --no-verify
printf 'owner %s\n' "$FAKE_ID" > "$R/legacy.txt"
g add legacy.txt
g commit -q -m 'chore: legacy line' --no-verify
g rm -q legacy.txt
run_hook "$CONFIG"
check 'deleting a line that holds the id: passes' eq "$rc" 0

mkdir -p "$R/docs/adr"
printf '# 001 x\n\n## Decisions\n- @x account 999988887777 here\n\n## Takeaway\n- takeaway: x\n' > "$R/docs/adr/001-x.md"
g add docs/adr/001-x.md
run_hook "$TMP/absent-config"
check 'ADR 12-digit check still refuses' eq "$((rc != 0))" 1
check 'ADR 12-digit check names the rule' has 'account id'

write_adr() {  # write_adr <file name>
  mkdir -p "$R/docs/adr"
  printf '# %s x\n\n## Decisions\n- @x — A decision.\n\n## Takeaway\n- takeaway: x\n' "${1%%-*}" > "$R/docs/adr/$1"
}
branch_holding() {  # branch_holding <branch> <adr file name>
  g checkout -q -b "$1" main
  write_adr "$2"
  g add "docs/adr/$2"
  g commit -q -m "docs: $2" --no-verify
  g checkout -q main
}
clean_main() { g checkout -q main; g reset -q --hard; g clean -qfd docs; }

clean_main
branch_holding feature/sibling 580-y.md
write_adr 590-z.md
g add docs/adr/590-z.md
run_hook "$TMP/absent-config"
check 'unheld ADR number: passes' eq "$rc" 0

clean_main
write_adr 580-x.md
g add docs/adr/580-x.md
run_hook "$TMP/absent-config"
check 'number held by a sibling branch: refused' [ "$rc" -ne 0 ]
check 'number held by a sibling branch: names number, file and branch' has 'docs/adr/580-x.md — number 580 is docs/adr/580-y.md on feature/sibling'
check 'number held by a sibling branch: names the next free number' has 'on feature/sibling; next free number 581'
check 'number held by a sibling branch: names the fetch' has 'run git fetch origin if'

g checkout -q --detach main
run_hook "$TMP/absent-config"
check 'detached HEAD: a branch holding the number refuses' has 'docs/adr/580-x.md — number 580 is docs/adr/580-y.md on feature/sibling'

clean_main
g update-ref refs/remotes/origin/main feature/sibling
g branch -q -D feature/sibling
g checkout -q -b feature/claim main
write_adr 580-x.md
g add docs/adr/580-x.md
run_hook "$TMP/absent-config"
check 'number held by origin/main: refused' [ "$rc" -ne 0 ]
check 'number held by origin/main: names origin/main' has 'docs/adr/580-x.md — number 580 is docs/adr/580-y.md on origin/main'

g config remote.origin.url "$TMP/no-remote"
g config remote.origin.fetch '+refs/heads/*:refs/remotes/origin/*'
g config branch.feature/claim.remote origin
g config branch.feature/claim.merge refs/heads/main
run_hook "$TMP/absent-config"
check 'number held by origin/main as the upstream: refused' has 'docs/adr/580-x.md — number 580 is docs/adr/580-y.md on origin/main'

clean_main
write_adr 580-x.md
g add docs/adr/580-x.md
run_hook "$TMP/absent-config"
check 'number held by origin/main, staged on main: refused' has 'docs/adr/580-x.md — number 580 is docs/adr/580-y.md on origin/main'

clean_main
g update-ref -d refs/remotes/origin/main
branch_holding feature/same 580-x.md
write_adr 580-x.md
g add docs/adr/580-x.md
run_hook "$TMP/absent-config"
check 'same file name on another branch: passes' eq "$rc" 0

clean_main
write_adr 576-a.md
g add docs/adr/576-a.md
g commit -q -m 'docs: 576' --no-verify
branch_holding feature/other 577-b.md
g mv docs/adr/576-a.md docs/adr/577-a.md
run_hook "$TMP/absent-config"
check 'rename onto a held number: refused' [ "$rc" -ne 0 ]
check 'rename onto a held number: names the new path' has 'docs/adr/577-a.md — number 577 is docs/adr/577-b.md on feature/other'

clean_main
write_adr 578-c.md
g add docs/adr/578-c.md
g commit -q -m 'docs: 578' --no-verify
g mv docs/adr/578-c.md docs/adr/579-c.md
run_hook "$TMP/absent-config"
check 'rename keeping a stale title: refused' [ "$rc" -ne 0 ]
check 'rename keeping a stale title: names the title rule' has "docs/adr/579-c.md — first line must be '# 579 <kebab-title>'"

clean_main
write_adr 610-a.md
g add docs/adr/610-a.md
g commit -q -m 'docs: 610' --no-verify
g branch feature/fork
g mv docs/adr/610-a.md docs/adr/610-b.md
run_hook "$TMP/absent-config"
check 'retitle keeping the number HEAD holds: passes' eq "$rc" 0

clean_main
g checkout -q -b feature/pair main
write_adr 620-a.md
write_adr 621-b.md
g add docs/adr
g commit -q -m 'docs: 620 621' --no-verify
g checkout -q main
write_adr 620-x.md
write_adr 621-y.md
g add docs/adr
run_hook "$TMP/absent-config"
check 'two colliding claims: refused' [ "$rc" -ne 0 ]
check 'two colliding claims: the first gets one free number' has 'next free number 622'
check 'two colliding claims: the second gets the next' has 'next free number 623'

clean_main
branch_holding scratch/remote 650-a.md
g update-ref refs/remotes/origin/feat/other scratch/remote
g branch -q -D scratch/remote
write_adr 650-x.md
g add docs/adr/650-x.md
run_hook "$TMP/absent-config"
check 'number held by another origin branch: refused' [ "$rc" -ne 0 ]
check 'number held by another origin branch: names it' has 'docs/adr/650-x.md — number 650 is docs/adr/650-a.md on origin/feat/other'

clean_main
branch_holding scratch/pushed 660-a.md
g update-ref refs/remotes/origin/feature/mine scratch/pushed
branch_holding scratch/upstream 670-a.md
g update-ref refs/remotes/origin/published scratch/upstream
g branch -q -D scratch/pushed scratch/upstream
g checkout -q -b feature/mine main
write_adr 660-b.md
g add docs/adr/660-b.md
run_hook "$TMP/absent-config"
check 'number held by the current branch'"'"'s origin namesake: passes' eq "$rc" 0

g reset -q --hard
g config remote.origin.url "$TMP/no-remote"
g config remote.origin.fetch '+refs/heads/*:refs/remotes/origin/*'
g config branch.feature/mine.remote origin
g config branch.feature/mine.merge refs/heads/published
write_adr 670-b.md
g add docs/adr/670-b.md
run_hook "$TMP/absent-config"
check 'number held by the current branch'"'"'s upstream: passes' eq "$rc" 0

clean_main
mkdir -p "$TMP/bin"
printf '#!/bin/sh\necho "$*" >> "%s"\nexec "%s" "$@"\n' "$TMP/git-calls" "$(command -v git)" > "$TMP/bin/git"
chmod +x "$TMP/bin/git"
printf 'third\n' >> "$R/notes.txt"
g add notes.txt
(cd "$R" && PATH=$TMP/bin:$PATH HOME=$TMP/home AWS_CONFIG_FILE=$TMP/absent-config bash "$HOOK") 2>"$ERR"; rc=$?
check 'commit with no ADR: passes' eq "$rc" 0
check 'commit with no ADR: the wrapper saw the hook' [ -s "$TMP/git-calls" ]
check 'commit with no ADR: lists no refs' eq "$(awk '/for-each-ref|ls-tree/' "$TMP/git-calls" | wc -l | tr -d ' ')" 0

[ "$fail" = 0 ] && echo "PASS pre-commit account-id and ADR number scenarios" || echo "FAIL pre-commit account-id and ADR number scenarios"
exit $fail
