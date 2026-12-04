#!/bin/bash
worktree_cli="$(dirname "${BASH_SOURCE[0]}")/../skills/worktree/bin/worktree"
[[ -f "$worktree_cli" ]] || exit 0
exec python3 -I "$worktree_cli" hook
