---
name: worktree
description: Find the linked worktrees whose branch has landed on origin/main and remove them with their branches, keeping open, fresh, dirty, locked and detached ones, or drop one worktree whose branch is abandoned. Use after a pull request merges, when worktrees under .claude/worktrees pile up, when a branch is given up, or before removing a worktree or its branch by hand.
---

# worktree

`<checkout or worktree>/.claude/skills/worktree/bin/worktree` sorts every linked worktree of the
repository into one state from `git worktree list`, `git cherry origin/main <branch>` and
`git status`. A branch has landed when every commit of it is on origin/main by patch-id, since this
repo merges by rebase. `--root <path>` names another checkout or worktree; the main checkout is
never listed.

| Command  | Use |
|----------|-----|
| `doctor` | First, before any run: state, path and branch of each worktree, with the changed files of a dirty one; reads only |
| `prune`  | Fetch origin main, remove each landed clean worktree and its branch (never `--force`), list the dirty ones it kept, then `git worktree prune`; exit 1 when a landed worktree stayed dirty |
| `drop <name>` | Abandon an open or unstarted worktree by directory name or path (an ambiguous name is refused): print its commits missing from origin/main, keep the tip as `refs/dropped/<branch>` (restore with `git branch <branch> refs/dropped/<branch>`), then remove it and the branch; refuses a dirty one (exit 1) and current, locked, detached or landed ones. `doctor` lists the `refs/dropped` entries |

States, flags and messages: `worktree help`.
