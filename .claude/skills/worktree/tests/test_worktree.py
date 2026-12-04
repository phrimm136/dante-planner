import importlib.machinery
import importlib.util
import json
import subprocess
from pathlib import Path

import pytest

CLI_FILE = Path(__file__).resolve().parents[1] / "bin" / "worktree"
HOOK_FILE = Path(__file__).resolve().parents[4] / ".claude" / "hooks" / "worktree-redirect.sh"
loader = importlib.machinery.SourceFileLoader("worktree_cli", str(CLI_FILE))
worktree_cli = importlib.util.module_from_spec(importlib.util.spec_from_loader("worktree_cli", loader))
loader.exec_module(worktree_cli)


def git(repo_dir, *git_args):
    return subprocess.run(["git", "-C", str(repo_dir), *git_args], check=True, capture_output=True,
                          text=True).stdout


class RepoSet:
    def __init__(self, base_dir):
        self.base_dir = base_dir
        self.origin_dir = base_dir / "origin.git"
        self.main_dir = base_dir / "main"
        self.merger_dir = base_dir / "merger"
        git(base_dir, "init", "--quiet", "--bare", "-b", "main", str(self.origin_dir))
        git(base_dir, "clone", "--quiet", str(self.origin_dir), str(self.main_dir))
        (self.main_dir / ".gitignore").write_text("/static\n")
        git(self.main_dir, "add", ".gitignore")
        self.commit_file(self.main_dir, "README", "base\n")
        git(self.main_dir, "push", "--quiet", "origin", "main")
        git(base_dir, "clone", "--quiet", str(self.origin_dir), str(self.merger_dir))

    def commit_file(self, repo_dir, file_name, file_text):
        (repo_dir / file_name).write_text(file_text)
        git(repo_dir, "add", file_name)
        git(repo_dir, "commit", "--quiet", "-m", f"chore(test): write {file_name}")
        return git(repo_dir, "rev-parse", "HEAD").strip()

    def add_worktree(self, dir_name, branch_name):
        worktree_dir = self.base_dir / "trees" / dir_name
        git(self.main_dir, "worktree", "add", "--quiet", "-b", branch_name, str(worktree_dir), "origin/main")
        return worktree_dir

    def started_worktree(self, dir_name, branch_name):
        worktree_dir = self.add_worktree(dir_name, branch_name)
        self.commit_file(worktree_dir, f"{dir_name}.txt", f"{dir_name}\n")
        return worktree_dir

    def rebase_merge(self, branch_name, picked_commits=()):
        git(self.main_dir, "push", "--quiet", "origin", branch_name)
        git(self.merger_dir, "fetch", "--quiet", "origin")
        git(self.merger_dir, "reset", "--quiet", "--hard", "origin/main")
        self.commit_file(self.merger_dir, f"other-{branch_name.replace('/', '-')}.txt", "other\n")
        own_commits = picked_commits or git(self.merger_dir, "rev-list", "--reverse",
                                            f"origin/main..origin/{branch_name}").split()
        git(self.merger_dir, "cherry-pick", *own_commits)
        git(self.merger_dir, "push", "--quiet", "origin", "main")

    def advance_upstream(self, file_name):
        git(self.merger_dir, "fetch", "--quiet", "origin")
        git(self.merger_dir, "reset", "--quiet", "--hard", "origin/main")
        self.commit_file(self.merger_dir, file_name, "upstream\n")
        git(self.merger_dir, "push", "--quiet", "origin", "main")
        git(self.main_dir, "fetch", "--quiet", "origin")

    def move_ref_without_worktree(self, branch_name):
        old_tip = self.tip_of(branch_name)
        new_tip = git(self.main_dir, "commit-tree", f"{old_tip}^{{tree}}", "-p", old_tip, "-m",
                      "chore(test): late work").strip()
        git(self.main_dir, "update-ref", f"refs/heads/{branch_name}", new_tip)
        return new_tip

    def tip_of(self, branch_name):
        return git(self.main_dir, "rev-parse", f"refs/heads/{branch_name}").strip()

    def branch_names(self):
        return git(self.main_dir, "branch", "--format=%(refname:short)").split()

    def worktree_paths(self):
        return {Path(line_text.removeprefix("worktree ")) for line_text in
                git(self.main_dir, "worktree", "list", "--porcelain").splitlines()
                if line_text.startswith("worktree ")}


@pytest.fixture
def repo_set(tmp_path, monkeypatch):
    monkeypatch.setenv("GIT_CONFIG_GLOBAL", "/dev/null")
    monkeypatch.setenv("GIT_CONFIG_NOSYSTEM", "1")
    for role_name in ("AUTHOR", "COMMITTER"):
        monkeypatch.setenv(f"GIT_{role_name}_NAME", "Test")
        monkeypatch.setenv(f"GIT_{role_name}_EMAIL", "test@example.invalid")
    return RepoSet(tmp_path)


def run_cli(repo_set, capsys, command_name):
    exit_code = worktree_cli.main(["--root", str(repo_set.main_dir), command_name])
    captured = capsys.readouterr()
    return exit_code, captured.out.splitlines(), captured.err


def test_prune_removes_a_rebase_merged_worktree_and_its_slashed_branch(repo_set, capsys):
    landed_dir = repo_set.started_worktree("landed", "feat/landed")
    repo_set.rebase_merge("feat/landed")

    exit_code, out_lines, _ = run_cli(repo_set, capsys, "prune")

    assert exit_code == 0
    assert out_lines == [
        f"fetching origin main in {repo_set.main_dir}",
        f"removing {landed_dir}  feat/landed",
        "running git worktree prune",
    ]
    assert not landed_dir.exists()
    assert "feat/landed" not in repo_set.branch_names()


def test_prune_keeps_an_open_branch(repo_set, capsys):
    open_dir = repo_set.started_worktree("open", "feat/open")

    exit_code, out_lines, _ = run_cli(repo_set, capsys, "prune")

    assert exit_code == 0
    assert not any(out_line.startswith("removing") for out_line in out_lines)
    assert open_dir.exists()
    assert "feat/open" in repo_set.branch_names()


def test_prune_keeps_a_landed_worktree_with_an_untracked_file_and_exits_1(repo_set, capsys):
    dirty_dir = repo_set.started_worktree("dirty", "feat/dirty")
    repo_set.rebase_merge("feat/dirty")
    (dirty_dir / "prod.tfvars").write_text("copied\n")

    exit_code, out_lines, err_text = run_cli(repo_set, capsys, "prune")

    assert exit_code == 1
    assert out_lines == [
        f"fetching origin main in {repo_set.main_dir}",
        "kept, landed but dirty:",
        f"dirty      {dirty_dir}  feat/dirty",
        "    ?? prod.tfvars",
        "running git worktree prune",
    ]
    assert "commit, move or delete them, then run worktree prune again" in err_text
    assert (dirty_dir / "prod.tfvars").exists()
    assert "feat/dirty" in repo_set.branch_names()


def test_prune_removes_a_landed_worktree_with_an_ignored_static_link_and_keeps_its_target(repo_set, capsys, tmp_path):
    data_dir = tmp_path / "data"
    data_dir.mkdir()
    (data_dir / "kept.json").write_text("{}\n")
    linked_dir = repo_set.started_worktree("linked", "feat/linked")
    (linked_dir / "static").symlink_to(data_dir)
    repo_set.rebase_merge("feat/linked")

    exit_code, out_lines, _ = run_cli(repo_set, capsys, "prune")

    assert exit_code == 0
    assert f"removing {linked_dir}  feat/linked" in out_lines
    assert not linked_dir.exists()
    assert (data_dir / "kept.json").exists()


def test_prune_keeps_an_unstarted_worktree_whose_tip_is_on_origin_main(repo_set, capsys):
    fresh_dir = repo_set.add_worktree("fresh", "feat/fresh")

    exit_code, out_lines, _ = run_cli(repo_set, capsys, "prune")

    assert exit_code == 0
    assert fresh_dir.exists()
    assert "feat/fresh" in repo_set.branch_names()


def test_prune_leaves_locked_and_detached_worktrees_and_drops_a_deleted_directory(repo_set, capsys):
    locked_dir = repo_set.started_worktree("locked", "feat/locked")
    repo_set.rebase_merge("feat/locked")
    git(repo_set.main_dir, "worktree", "lock", "--reason", "in use", str(locked_dir))
    detached_dir = repo_set.base_dir / "trees" / "detached"
    git(repo_set.main_dir, "worktree", "add", "--quiet", "--detach", str(detached_dir), "origin/main")
    gone_dir = repo_set.started_worktree("gone", "feat/gone")
    subprocess.run(["rm", "-rf", str(gone_dir)], check=True)

    exit_code, out_lines, _ = run_cli(repo_set, capsys, "prune")

    assert exit_code == 0
    assert not any(out_line.startswith("removing") for out_line in out_lines)
    assert repo_set.worktree_paths() == {repo_set.main_dir, locked_dir, detached_dir}


def test_doctor_reads_only_and_reports_each_state(repo_set, capsys):
    landed_dir = repo_set.started_worktree("landed", "feat/landed")
    repo_set.rebase_merge("feat/landed")
    git(repo_set.main_dir, "fetch", "--quiet", "origin")
    dirty_dir = repo_set.started_worktree("dirty", "feat/dirty")
    repo_set.rebase_merge("feat/dirty")
    git(repo_set.main_dir, "fetch", "--quiet", "origin")
    (dirty_dir / "dirty.txt").write_text("changed\n")
    for file_index in range(6):
        (dirty_dir / f"extra-{file_index}.txt").write_text("x\n")
    unfetched_dir = repo_set.started_worktree("unfetched", "feat/unfetched")
    repo_set.rebase_merge("feat/unfetched")
    fresh_dir = repo_set.add_worktree("fresh", "feat/fresh")

    exit_code, out_lines, _ = run_cli(repo_set, capsys, "doctor")

    assert exit_code == 0
    assert out_lines == [
        "against origin/main as last fetched; worktree prune fetches first",
        f"dirty      {dirty_dir}  feat/dirty",
        "     M dirty.txt",
        "    ?? extra-0.txt",
        "    ?? extra-1.txt",
        "    ?? extra-2.txt",
        "    ?? extra-3.txt",
        "    and 2 more",
        f"unstarted  {fresh_dir}  feat/fresh",
        f"landed     {landed_dir}  feat/landed",
        f"open       {unfetched_dir}  feat/unfetched",
    ]
    assert landed_dir.exists()
    assert set(repo_set.branch_names()) == {"main", "feat/landed", "feat/dirty", "feat/unfetched", "feat/fresh"}


def test_doctor_marks_the_checkout_it_acts_on_as_current(repo_set, capsys):
    landed_dir = repo_set.started_worktree("landed", "feat/landed")
    repo_set.rebase_merge("feat/landed")
    git(repo_set.main_dir, "fetch", "--quiet", "origin")

    exit_code = worktree_cli.main(["--root", str(landed_dir), "doctor"])

    assert exit_code == 0
    assert capsys.readouterr().out.splitlines()[1] == f"current    {landed_dir}  feat/landed"


def test_parse_status_reads_renames_and_lists_every_entry():
    status_text = "R  new.txt\0old.txt\0?? static\0 M tracked.txt\0"

    assert worktree_cli.parse_status(status_text) == ("R  new.txt", "?? static", " M tracked.txt")


def test_prune_keeps_a_branch_that_moves_after_the_survey(repo_set, capsys, monkeypatch):
    moved_dir = repo_set.started_worktree("moved", "feat/moved")
    repo_set.rebase_merge("feat/moved")
    real_survey = worktree_cli.survey
    late_tips = []

    def survey_then_commit(acting_root):
        survey_result = real_survey(acting_root)
        late_tips.append(repo_set.commit_file(moved_dir, "late.txt", "late\n"))
        return survey_result
    monkeypatch.setattr(worktree_cli, "survey", survey_then_commit)

    exit_code, out_lines, _ = run_cli(repo_set, capsys, "prune")

    assert exit_code == 0
    assert f"skipped {moved_dir}  feat/moved: the branch moved since the survey; run worktree doctor" in out_lines
    assert moved_dir.exists()
    assert repo_set.tip_of("feat/moved") == late_tips[0]


def test_prune_keeps_a_branch_moved_after_its_worktree_went_and_names_a_user_step(repo_set, capsys, monkeypatch):
    raced_dir = repo_set.started_worktree("raced", "feat/raced")
    repo_set.rebase_merge("feat/raced")
    real_run = worktree_cli.run_git
    late_tips = []

    def run_then_move(git_args, cwd_path, *rest_args):
        git_output = real_run(git_args, cwd_path, *rest_args)
        if git_args[:2] == ["worktree", "remove"]:
            late_tips.append(repo_set.move_ref_without_worktree("feat/raced"))
        return git_output
    monkeypatch.setattr(worktree_cli, "run_git", run_then_move)

    with pytest.raises(worktree_cli.WorktreeError) as raised_error:
        run_cli(repo_set, capsys, "prune")

    assert not raced_dir.exists()
    assert repo_set.tip_of("feat/raced") == late_tips[0]
    assert "ask the user to type: ! git branch -D feat/raced" in str(raised_error.value)


def merged_main_worktree(repo_set):
    merging_dir = repo_set.started_worktree("merging", "feat/merging")
    own_commit = repo_set.tip_of("feat/merging")
    repo_set.advance_upstream("upstream.txt")
    git(merging_dir, "merge", "--quiet", "--no-ff", "--no-commit", "origin/main")
    (merging_dir / "resolution.txt").write_text("only in the merge\n")
    git(merging_dir, "add", "resolution.txt")
    git(merging_dir, "commit", "--quiet", "-m", "chore(test): merge main")
    repo_set.rebase_merge("feat/merging", [own_commit])
    return merging_dir


def test_prune_keeps_a_landed_branch_whose_merge_commit_carries_work(repo_set, capsys):
    merging_dir = merged_main_worktree(repo_set)

    exit_code, out_lines, _ = run_cli(repo_set, capsys, "prune")

    assert exit_code == 0
    assert not any(out_line.startswith("removing") for out_line in out_lines)
    assert merging_dir.exists()
    assert "feat/merging" in repo_set.branch_names()


def test_doctor_reads_a_branch_with_a_merge_commit_as_open(repo_set, capsys):
    merging_dir = merged_main_worktree(repo_set)
    git(repo_set.main_dir, "fetch", "--quiet", "origin")

    _, out_lines, _ = run_cli(repo_set, capsys, "doctor")

    assert out_lines[1] == f"open       {merging_dir}  feat/merging"


def run_drop(repo_set, capsys, worktree_name):
    exit_code = worktree_cli.main(["--root", str(repo_set.main_dir), "drop", worktree_name])
    captured = capsys.readouterr()
    return exit_code, captured.out.splitlines(), captured.err


def test_drop_removes_an_open_worktree_and_prints_its_commits_and_tip(repo_set, capsys):
    open_dir = repo_set.started_worktree("abandoned", "feat/abandoned")
    open_tip = repo_set.tip_of("feat/abandoned")
    commit_line = git(repo_set.main_dir, "log", "--oneline", "-1", open_tip).strip()

    exit_code, out_lines, _ = run_drop(repo_set, capsys, "abandoned")

    assert exit_code == 0
    assert out_lines == [
        f"dropping {open_dir}  feat/abandoned",
        "commits not on origin/main:",
        f"  {commit_line}",
        f"tip {open_tip} kept as refs/dropped/feat/abandoned; restore with: "
        f"git branch feat/abandoned refs/dropped/feat/abandoned",
    ]
    assert not open_dir.exists()
    assert "feat/abandoned" not in repo_set.branch_names()
    assert git(repo_set.main_dir, "rev-parse", "refs/dropped/feat/abandoned").strip() == open_tip


def test_doctor_lists_dropped_branches_last(repo_set, capsys):
    repo_set.started_worktree("abandoned", "feat/abandoned")
    open_tip = repo_set.tip_of("feat/abandoned")
    run_drop(repo_set, capsys, "abandoned")

    _, out_lines, _ = run_cli(repo_set, capsys, "doctor")

    assert out_lines == [
        "against origin/main as last fetched; worktree prune fetches first",
        "no linked worktrees",
        f"dropped    feat/abandoned  {open_tip}",
    ]


def test_drop_of_a_name_dropped_before_prints_the_sha_it_replaces(repo_set, capsys):
    repo_set.started_worktree("first", "feat/abandoned")
    first_tip = repo_set.tip_of("feat/abandoned")
    run_drop(repo_set, capsys, "first")
    repo_set.started_worktree("second", "feat/abandoned")
    second_tip = repo_set.tip_of("feat/abandoned")

    _, out_lines, _ = run_drop(repo_set, capsys, "second")

    assert f"replacing refs/dropped/feat/abandoned, which held {first_tip}" in out_lines
    assert git(repo_set.main_dir, "rev-parse", "refs/dropped/feat/abandoned").strip() == second_tip


def test_drop_refuses_a_name_two_worktrees_carry_and_lists_their_paths(repo_set, capsys):
    first_dir = repo_set.started_worktree("twin", "feat/twin-a")
    second_dir = repo_set.base_dir / "elsewhere" / "twin"
    git(repo_set.main_dir, "worktree", "add", "--quiet", "-b", "feat/twin-b", str(second_dir), "origin/main")

    with pytest.raises(worktree_cli.WorktreeError) as raised_error:
        run_drop(repo_set, capsys, "twin")

    error_text = str(raised_error.value)
    assert error_text.startswith("twin names 2 worktrees (")
    assert str(first_dir) in error_text and str(second_dir) in error_text
    assert error_text.endswith("pass the path: worktree drop <path>")
    assert first_dir.exists() and second_dir.exists()


def test_drop_takes_a_path_too(repo_set, capsys):
    open_dir = repo_set.started_worktree("abandoned", "feat/abandoned")

    exit_code, _, _ = run_drop(repo_set, capsys, str(open_dir))

    assert exit_code == 0
    assert not open_dir.exists()


def test_drop_refuses_a_dirty_worktree_and_lists_its_files(repo_set, capsys):
    dirty_dir = repo_set.started_worktree("abandoned", "feat/abandoned")
    (dirty_dir / "notes.txt").write_text("keep\n")

    exit_code, out_lines, err_text = run_drop(repo_set, capsys, "abandoned")

    assert exit_code == 1
    assert out_lines == [f"dirty      {dirty_dir}  feat/abandoned", "    ?? notes.txt"]
    assert "commit, move or delete them, then run worktree drop abandoned again" in err_text
    assert dirty_dir.exists()
    assert "feat/abandoned" in repo_set.branch_names()


def test_drop_refuses_the_current_checkout(repo_set):
    current_dir = repo_set.started_worktree("abandoned", "feat/abandoned")

    with pytest.raises(worktree_cli.WorktreeError, match="is current"):
        worktree_cli.main(["--root", str(current_dir), "drop", "abandoned"])

    assert current_dir.exists()


def test_drop_refuses_a_locked_worktree(repo_set, capsys):
    locked_dir = repo_set.started_worktree("abandoned", "feat/abandoned")
    git(repo_set.main_dir, "worktree", "lock", str(locked_dir))

    with pytest.raises(worktree_cli.WorktreeError, match="is locked"):
        run_drop(repo_set, capsys, "abandoned")

    assert locked_dir.exists()


def test_drop_refuses_a_landed_worktree_and_names_prune(repo_set, capsys):
    landed_dir = repo_set.started_worktree("landed", "feat/landed")
    repo_set.rebase_merge("feat/landed")
    git(repo_set.main_dir, "fetch", "--quiet", "origin")

    with pytest.raises(worktree_cli.WorktreeError, match="has landed; run worktree prune"):
        run_drop(repo_set, capsys, "landed")

    assert landed_dir.exists()


def test_drop_of_an_unknown_name_names_doctor(repo_set, capsys):
    with pytest.raises(worktree_cli.WorktreeError, match="run worktree doctor"):
        run_drop(repo_set, capsys, "nowhere")


def test_unknown_command_names_the_valid_ones(repo_set):
    with pytest.raises(worktree_cli.WorktreeError, match="the commands are doctor, prune, drop <name>, hook and help"):
        worktree_cli.main(["--root", str(repo_set.main_dir), "remove"])


REFUSED_COMMANDS = [
    "git worktree remove /w/.claude/worktrees/x",
    "git -C /w worktree remove --force /w/.claude/worktrees/x",
    "git -c core.pager=cat --no-pager worktree remove x",
    "git branch -D feat/x",
    "git -C /w branch -D feat/x",
    "git branch --delete --force feat/x",
    "git branch -d -f feat/x",
    "git branch -df feat/x",
    "git status && git worktree remove x",
    "command git branch -D feat/x",
    "GIT_TRACE=1 git branch -D feat/x",
    "bash -c 'git worktree remove x'",
    "flock /l git branch -D feat/x",
    "echo $(git worktree remove x)",
    "for b in a b; do git branch -D $b; done",
]

PASSING_COMMANDS = [
    "git worktree list --porcelain",
    "git worktree add -b feat/x /w/.claude/worktrees/x origin/main",
    "git worktree prune",
    "git branch -d feat/x",
    "git branch --list 'feat/*'",
    "git commit -m 'stop running git worktree remove by hand'",
    "echo 'git branch -D feat/x'",
    "rg -n 'branch -D' docs",
    f"{CLI_FILE} prune",
    f"{CLI_FILE} --root /w doctor",
]


def hook_exit(command_text, capsys):
    hook_input = json.dumps({"tool_name": "Bash", "tool_input": {"command": command_text}})
    exit_code = worktree_cli.hook_main(hook_input)
    return exit_code, capsys.readouterr().err


@pytest.mark.parametrize("command_text", REFUSED_COMMANDS)
def test_hook_refuses_a_hand_removal_and_names_doctor_and_prune(command_text, capsys):
    exit_code, err_text = hook_exit(command_text, capsys)

    assert exit_code == 2
    assert f"{worktree_cli.CLI_PATH} doctor" in err_text
    assert f"{worktree_cli.CLI_PATH} prune" in err_text
    assert f"{worktree_cli.CLI_PATH} drop <name>" in err_text


@pytest.mark.parametrize("command_text", PASSING_COMMANDS)
def test_hook_passes_reads_safe_deletes_mentions_and_the_cli_itself(command_text, capsys):
    assert hook_exit(command_text, capsys) == (0, "")


def test_hook_names_each_refused_command(capsys):
    _, err_text = hook_exit("git branch -D feat/a; git -C /w worktree remove /w/t", capsys)

    assert "  refused  git branch -D feat/a" in err_text
    assert "  refused  git -C /w worktree remove /w/t" in err_text


def test_hook_refuses_with_the_parser_restore_step_when_the_checks_cli_breaks(capsys, monkeypatch):
    def broken_loader():
        raise SyntaxError("broken")
    monkeypatch.setattr(worktree_cli, "load_checks_cli", broken_loader)

    exit_code, err_text = hook_exit("git branch -D feat/x", capsys)

    assert exit_code == 2
    assert f"git checkout -- {worktree_cli.CHECKS_CLI_PATH}" in err_text


def run_hook_file(hook_input):
    return subprocess.run(["bash", str(HOOK_FILE)], input=hook_input, capture_output=True, text=True)


def test_the_hook_script_refuses_a_hand_removal():
    hook_run = run_hook_file(json.dumps({"tool_name": "Bash", "tool_input": {
        "command": "git -C /w worktree remove /w/.claude/worktrees/x"}}))

    assert hook_run.returncode == 2
    assert "worktree prune" in hook_run.stderr


def test_the_hook_script_passes_the_cli_and_other_tools():
    for hook_input in (json.dumps({"tool_name": "Bash", "tool_input": {"command": f"{CLI_FILE} prune"}}),
                       json.dumps({"tool_name": "Read", "tool_input": {"file_path": "git branch -D x"}}),
                       "not json"):
        hook_run = run_hook_file(hook_input)
        assert (hook_run.returncode, hook_run.stderr) == (0, ""), hook_input


def test_settings_wire_the_hook_for_bash():
    settings_file = Path(__file__).resolve().parents[4] / ".claude" / "settings.json"
    bash_hooks = [hook_entry["command"] for matcher_entry in json.loads(settings_file.read_text())["hooks"]["PreToolUse"]
                  if matcher_entry.get("matcher") == "Bash" for hook_entry in matcher_entry["hooks"]]

    assert "$CLAUDE_PROJECT_DIR/.claude/hooks/worktree-redirect.sh" in bash_hooks
