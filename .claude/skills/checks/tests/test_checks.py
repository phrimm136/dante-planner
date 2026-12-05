import datetime
import fcntl
import importlib.machinery
import importlib.util
import json
import os
import re
import subprocess
import sys
import threading
from pathlib import Path

import pytest

SKILL_DIR = Path(__file__).resolve().parents[1]
REPO_ROOT = SKILL_DIR.parents[2]
FIXTURE_DIR = Path(__file__).resolve().parent / "fixtures"
CLI_FILE = SKILL_DIR / "bin" / "checks"
HOOK_FILE = REPO_ROOT / ".claude" / "hooks" / "check-output-redirect.sh"

cli_loader = importlib.machinery.SourceFileLoader("checks_cli", str(CLI_FILE))
module_spec = importlib.util.spec_from_loader("checks_cli", cli_loader)
checks_cli = importlib.util.module_from_spec(module_spec)
sys.modules["checks_cli"] = checks_cli
cli_loader.exec_module(checks_cli)

FAKE_PATHS = checks_cli.RepoPaths(Path("/repo/wt"), Path("/repo"))
CLI_TEXT = checks_cli.CLI_PATH


def plan_for(*command_words):
    return checks_cli.build_plan(FAKE_PATHS, command_words[0], command_words[1], list(command_words[2:]))


def test_global_options_are_taken_before_and_after_the_lane():
    command_line = checks_cli.parse_command_line(["--root", "/x", "be", "test", "--print", "--tests", "A"])
    assert command_line.root_arg == "/x"
    assert command_line.print_only
    assert command_line.command_words == ("be", "test", "--tests", "A")


def test_words_after_double_dash_reach_the_check():
    command_line = checks_cli.parse_command_line(["e2e", "run", "a.spec.ts", "--", "--print", "--headed"])
    assert not command_line.print_only
    assert command_line.command_words == ("e2e", "run", "a.spec.ts", "--", "--print", "--headed")


def test_help_flag_is_seen():
    assert checks_cli.parse_command_line(["help"]).wants_help
    with pytest.raises(checks_cli.CheckError, match="run checks help"):
        checks_cli.parse_command_line(["--help"])


def test_root_without_a_path_names_the_fix():
    with pytest.raises(checks_cli.CheckError, match="--root needs a path"):
        checks_cli.parse_command_line(["--root"])


def test_yarn_checks_run_their_script_in_the_package():
    typecheck_plan = plan_for("fe", "typecheck")
    assert typecheck_plan.command_argv == ("yarn", "typecheck")
    assert typecheck_plan.work_dir == Path("/repo/wt/frontend")
    assert plan_for("fe", "bailouts").command_argv == ("yarn", "check:compiler-bailouts")
    assert plan_for("e2e", "fmt-check").command_argv == ("yarn", "fmt:check")
    assert plan_for("e2e", "fmt-check").work_dir == Path("/repo/wt/e2e")


def test_fe_fmt_without_paths_runs_the_script():
    assert plan_for("fe", "fmt").command_argv == ("yarn", "fmt")


@pytest.mark.parametrize("path_text", [
    "/repo/wt/frontend/src/lib/a.ts", "frontend/src/lib/a.ts", "src/lib/a.ts", "src/lib/../lib/a.ts"])
def test_fe_fmt_formats_only_the_given_files(path_text):
    fmt_plan = plan_for("fe", "fmt", path_text, "src/b.tsx")
    assert fmt_plan.command_argv == ("yarn", "oxfmt", "src/lib/a.ts", "src/b.tsx")
    assert fmt_plan.work_dir == Path("/repo/wt/frontend")


@pytest.mark.parametrize("path_text", [
    "/repo/other/frontend/src/a.ts", "e2e/tests/a.spec.ts", "frontend/vite.config.ts", "src/../package.json",
    "--check"])
def test_fe_fmt_refuses_a_path_outside_src(path_text):
    with pytest.raises(checks_cli.CheckError, match="formats files under /repo/wt/frontend/src"):
        plan_for("fe", "fmt", path_text)


def test_build_carries_the_ci_heap():
    assert dict(plan_for("fe", "build").extra_env) == {"NODE_OPTIONS": "--max-old-space-size=6144"}


def test_frontend_test_passes_its_arguments_to_yarn_test_run():
    assert plan_for("fe", "test", "src/pages/abEvent", "-t", "name").command_argv == (
        "yarn", "test", "run", "src/pages/abEvent", "-t", "name")


def test_unknown_check_names_the_lane_line():
    with pytest.raises(checks_cli.CheckError) as raised_error:
        plan_for("fe", "tests")
    assert "fe has no check 'tests'" in str(raised_error.value)
    assert "fe checks: typecheck, lint, lint-validation" in str(raised_error.value)


def test_unknown_lane_names_the_lanes():
    with pytest.raises(checks_cli.CheckError, match="lanes: be, e2e, fe"):
        plan_for("frontend", "typecheck")


def test_a_check_without_arguments_refuses_them():
    with pytest.raises(checks_cli.CheckError, match="takes no arguments"):
        plan_for("fe", "lint", "src")


def test_e2e_run_maps_its_flags_onto_playwright():
    run_plan = plan_for("e2e", "run", "tests/discard-durability.spec.ts", "--base-url", "http://[::1]:4183",
                        "--repeat", "2", "--jobs=2")
    assert run_plan.command_argv == (
        "/repo/wt/e2e/node_modules/.bin/playwright", "test", "--config", "playwright.config.ts",
        "--project=chromium", "tests/discard-durability.spec.ts", "--repeat-each=2", "--workers=2")
    assert dict(run_plan.extra_env) == {"E2E_BASE_URL": "http://[::1]:4183"}
    assert run_plan.work_dir == Path("/repo/wt/e2e")


def test_e2e_run_passes_words_after_double_dash():
    run_plan = plan_for("e2e", "run", "--project", "contract", "--", "--grep", "login")
    assert run_plan.command_argv[4:] == ("--project=contract", "--grep", "login")


def test_e2e_run_refuses_a_bad_count_and_unknown_flags():
    with pytest.raises(checks_cli.CheckError, match="--jobs takes a positive whole number"):
        plan_for("e2e", "run", "--jobs", "0")
    with pytest.raises(checks_cli.CheckError, match="pass playwright's own flags after --"):
        plan_for("e2e", "run", "--headed")


def test_backend_targeted_test_adds_the_archunit_pattern():
    run_plan = plan_for("be", "test", "--tests", "*PlannerCommandService*")
    assert run_plan.command_argv == (
        "/repo/wt/backend/gradlew", "-p", "/repo/wt/backend", "--console=plain", "test",
        "--tests", "*PlannerCommandService*", "--tests", "org.danteplanner.backend.architecture.*")


def test_backend_full_test_runs_without_a_filter():
    assert plan_for("be", "test").command_argv[-1] == "test"
    assert plan_for("be", "test", "--exclude-tags", "containerized").command_argv[-1] == \
        "-PexcludeTags=containerized"


def test_backend_task_checks():
    assert plan_for("be", "check").command_argv[4:] == ("check",)
    assert plan_for("be", "checkstyle").command_argv[4:] == ("checkstyleMain", "checkstyleTest", "--rerun-tasks")
    assert plan_for("be", "pit").command_argv[4:] == ("pitestRatchet",)


def test_backend_lint_runs_the_lint_tasks_of_check_and_keeps_going():
    assert plan_for("be", "lint").command_argv[4:] == (
        "checkstyleMain", "checkstyleTest", "checkstyleServiceJavadoc", "checkstyleValidation", "cpdCheck",
        "astGrepRuleTests", "astGrep", "astGrepTestSources", "astGrepStaleIgnores", "--continue")


def test_a_failed_lint_names_each_failed_task_with_its_report():
    assert checks_cli.gradle_failure_lines(fixture_text("gradle-lint-fail.log")) == [
        "  failed astGrepTestSources: Process 'command '/repo/wt/frontend/node_modules/.bin/ast-grep'' "
        "finished with non-zero exit value 1",
        "  failed cpdCheck: CPD found duplicate code. See the report at "
        "file:///repo/wt/backend/build/reports/cpd/cpdCheck.text",
        "  failed checkstyleServiceJavadoc: Checkstyle rule violations were found. See the report at: "
        "file:///repo/wt/backend/build/reports/checkstyle/serviceJavadoc.html",
        "  failed checkstyleTest: Checkstyle rule violations were found. See the report at: "
        "file:///repo/wt/backend/build/reports/checkstyle/test.html"]


def test_a_lint_without_ast_grep_names_the_missing_binary_and_the_install():
    assert checks_cli.gradle_failure_lines(fixture_text("gradle-lint-no-ast-grep.log")) == [
        "  failed astGrepInstalled: astGrepInstalled: /repo/wt/frontend/node_modules/.bin/ast-grep is missing; "
        "run `yarn --cwd frontend install` from the repo root."]


def test_a_passing_gradle_run_has_no_failure_lines():
    assert checks_cli.gradle_failure_lines(fixture_text("gradle-pass.log")) == []


def test_freezing_the_branches_runs_the_task_and_takes_no_arguments():
    assert plan_for("be", "freeze-branches").command_argv[4:] == ("freezeShellBranches",)
    with pytest.raises(checks_cli.CheckError, match="unknown argument --reason"):
        plan_for("be", "freeze-branches", "--reason", "the port moved")


def test_a_freeze_shows_every_count_that_moved():
    log_text = "\n".join(["> Task :freezeShellBranches", "moved:",
                          "a.B.run(a.Port) 0 -> 1", "a.C.<init>() 12 -> 1", "", "BUILD SUCCESSFUL in 9s"])
    assert checks_cli.moved_branch_lines(log_text) == [
        "moved:", "a.B.run(a.Port) 0 -> 1", "a.C.<init>() 12 -> 1"]
    assert checks_cli.moved_branch_lines("> Task :freezeShellBranches\nBUILD SUCCESSFUL in 9s") == []


def test_tools_test_runs_the_shared_tooling_script_from_the_root():
    run_plan = plan_for("tools", "test")
    assert run_plan.command_argv == ("bash", "/repo/wt/.github/scripts/tooling-tests.sh")
    assert run_plan.work_dir == Path("/repo/wt")
    assert run_plan.module_dir is None
    with pytest.raises(checks_cli.CheckError, match="takes no arguments"):
        plan_for("tools", "test", "-k", "x")


def test_the_ci_job_runs_the_tooling_script():
    workflow_text = (REPO_ROOT / checks_cli.WORKFLOW_PATH).read_text()
    job_steps = checks_cli.workflow_steps(workflow_text, checks_cli.TOOLING_JOB)
    assert checks_cli.TOOLING_SCRIPT in [one_step.run_text for one_step in job_steps]


def test_list_names_every_check_once():
    list_lines = checks_cli.list_lines()
    list_text = "\n".join(list_lines)
    for one_spec in checks_cli.CHECK_TABLE:
        command_prefix = f"checks {one_spec.lane_name} {one_spec.check_name}"
        assert sum(1 for text_line in list_lines
                   if text_line == command_prefix or text_line.startswith(command_prefix + " ")) == 1
    assert "checks doctor" in list_text


PR_GATE_STEPS = [
    ("FE Install", "yarn install --frozen-lockfile"),
    ("FE Typecheck", "yarn typecheck"),
    ("FE Test", "yarn test:coverage"),
    ("FE Lint", "yarn lint"),
    ("FE Validation Lint", "yarn lint:validation"),
    ("FE False Positive Scan", "yarn check:fp"),
    ("FE Rule Tests", "yarn check:rules"),
    ("FE Compiler Bailouts", "yarn check:compiler-bailouts"),
    ("FE Format Check", "yarn fmt:check"),
]


def test_the_real_workflow_yields_the_test_frontend_steps_in_order():
    workflow_text = (REPO_ROOT / checks_cli.WORKFLOW_PATH).read_text()
    parsed_steps = checks_cli.workflow_steps(workflow_text, "test-frontend")
    assert [(one_step.step_name, one_step.run_text) for one_step in parsed_steps] == PR_GATE_STEPS
    assert {one_step.work_dir for one_step in parsed_steps} == {"./frontend"}


def test_the_line_parser_agrees_with_a_yaml_parser():
    yaml_module = pytest.importorskip("yaml")
    workflow_data = yaml_module.safe_load((REPO_ROOT / checks_cli.WORKFLOW_PATH).read_text())
    for job_name, job_data in workflow_data["jobs"].items():
        if "steps" not in job_data:
            continue
        yaml_steps = [(one_step.get("name") or one_step["run"].splitlines()[0], one_step["run"].rstrip("\n"),
                       one_step.get("working-directory", "."))
                      for one_step in job_data["steps"] if "run" in one_step]
        workflow_text = (REPO_ROOT / checks_cli.WORKFLOW_PATH).read_text()
        try:
            parsed_steps = checks_cli.workflow_steps(workflow_text, job_name)
        except checks_cli.CheckError as parse_error:
            assert "GitHub expression" in str(parse_error)
            continue
        assert [(one_step.step_name, one_step.run_text, one_step.work_dir)
                for one_step in parsed_steps] == yaml_steps, job_name


SYNTHETIC_WORKFLOW = """name: x
jobs:
  other:
    steps:
      - run: echo other
  test-frontend:
    runs-on: ubuntu-latest
    steps:
      # a comment between steps
      - uses: actions/checkout@abc  # v1
      - name: 'Quoted name'
        working-directory: ./frontend
        run: yarn lint  # trailing comment
      - run: |
          yarn one
          yarn two

      - name: With env
        env:
          NODE_OPTIONS: '--max-old-space-size=6144'
          PLAIN: value
        run: yarn build
  after:
    steps:
      - run: echo after
"""


def test_the_line_parser_reads_blocks_env_quotes_and_comments():
    parsed_steps = checks_cli.workflow_steps(SYNTHETIC_WORKFLOW, "test-frontend")
    assert [(one_step.step_name, one_step.run_text, one_step.work_dir, one_step.step_env)
            for one_step in parsed_steps] == [
        ("Quoted name", "yarn lint", "./frontend", ()),
        ("yarn one", "yarn one\nyarn two", ".", ()),
        ("With env", "yarn build", ".", (("NODE_OPTIONS", "--max-old-space-size=6144"), ("PLAIN", "value"))),
    ]


def test_a_github_expression_stops_the_gate():
    expression_workflow = SYNTHETIC_WORKFLOW.replace("run: yarn build", "run: yarn build ${{ matrix.x }}")
    with pytest.raises(checks_cli.CheckError, match="GitHub expression"):
        checks_cli.workflow_steps(expression_workflow, "test-frontend")


def test_a_missing_job_names_the_job():
    with pytest.raises(checks_cli.CheckError, match="no job 'test-frontend'"):
        checks_cli.workflow_steps("jobs:\n  other:\n    steps: []\n", "test-frontend")


def test_the_gate_skips_installs_and_runs_each_step_with_bash(tmp_path):
    workflow_file = tmp_path / checks_cli.WORKFLOW_PATH
    workflow_file.parent.mkdir(parents=True)
    workflow_file.write_text((REPO_ROOT / checks_cli.WORKFLOW_PATH).read_text())
    gate_rows = checks_cli.gate_plans(checks_cli.RepoPaths(tmp_path, tmp_path))
    assert gate_rows[0][1] is None
    assert [workflow_step.step_name for workflow_step, _ in gate_rows] == [step_name for step_name, _ in PR_GATE_STEPS]
    typecheck_plan = gate_rows[1][1]
    assert typecheck_plan.command_argv[-2:] == ("-c", "yarn typecheck")
    assert typecheck_plan.work_dir == tmp_path / "frontend"
    assert typecheck_plan.module_dir == tmp_path / "frontend"


def test_log_names_carry_lane_check_and_second(tmp_path):
    run_moment = datetime.datetime(2026, 11, 8, 23, 5, 9)
    assert checks_cli.claim_log_path(tmp_path, ("fe", "test"), run_moment) == \
        tmp_path / "checks-fe-test-20261108-230509.log"
    assert checks_cli.claim_log_path(tmp_path, ("fe", "gate"), run_moment, ("02", "FE Typecheck")) == \
        tmp_path / "checks-fe-gate-20261108-230509-02-fe-typecheck.log"


def test_a_second_log_in_the_same_second_gets_a_suffix(tmp_path):
    run_moment = datetime.datetime(2026, 11, 8, 23, 5, 9)
    (tmp_path / "checks-be-pit-20261108-230509.log").write_text("")
    assert checks_cli.claim_log_path(tmp_path, ("be", "pit"), run_moment).name == \
        "checks-be-pit-20261108-230509-2.log"


def test_two_runs_claiming_in_the_same_second_before_either_writes_get_two_files(tmp_path):
    run_moment = datetime.datetime(2026, 11, 8, 23, 5, 9)
    first_path = checks_cli.claim_log_path(tmp_path, ("be", "test"), run_moment)
    second_path = checks_cli.claim_log_path(tmp_path, ("be", "test"), run_moment)
    assert (first_path.name, second_path.name) == \
        ("checks-be-test-20261108-230509.log", "checks-be-test-20261108-230509-2.log")
    assert first_path.is_file() and second_path.is_file()


def test_many_claims_in_one_second_do_not_reprobe_the_names_already_taken(tmp_path, monkeypatch):
    run_moment = datetime.datetime(2026, 11, 8, 23, 5, 9)
    create_attempts = []
    real_open = Path.open

    def counted_open(opened_path, *open_args, **open_kwargs):
        if open_args[:1] == ("x",):
            create_attempts.append(opened_path.name)
        return real_open(opened_path, *open_args, **open_kwargs)

    monkeypatch.setattr(Path, "open", counted_open)
    claimed_names = [checks_cli.claim_log_path(tmp_path, ("be", "test"), run_moment).name for _ in range(200)]
    assert len(set(claimed_names)) == 200
    assert len(create_attempts) <= 2 * 200


def test_claims_past_the_highest_suffix_create_each_next_name_and_overwrite_nothing(tmp_path):
    run_moment = datetime.datetime(2026, 11, 8, 23, 5, 9)
    for taken_name in ("checks-be-test-20261108-230509.log", "checks-be-test-20261108-230509-2.log",
                       "checks-be-test-20261108-230509-3.log"):
        (tmp_path / taken_name).write_bytes(taken_name.encode())
    first_claim = checks_cli.claim_log_path(tmp_path, ("be", "test"), run_moment)
    second_claim = checks_cli.claim_log_path(tmp_path, ("be", "test"), run_moment)
    assert (first_claim.name, second_claim.name) == \
        ("checks-be-test-20261108-230509-4.log", "checks-be-test-20261108-230509-5.log")
    assert first_claim.read_bytes() == b""
    assert (tmp_path / "checks-be-test-20261108-230509-3.log").read_bytes() == b"checks-be-test-20261108-230509-3.log"


def gate_repo(tmp_path, monkeypatch, step_rows):
    gate_rows = [(checks_cli.WorkflowStep(step_name, "", "frontend", ()),
                  checks_cli.RunPlan(step_name, tmp_path, command_argv)) for step_name, command_argv in step_rows]
    monkeypatch.setattr(checks_cli, "gate_plans", lambda _: gate_rows)
    monkeypatch.setattr(checks_cli, "require_modules", lambda *_: None)
    (tmp_path / ".claude" / "reports").mkdir(parents=True)
    return checks_cli.RepoPaths(tmp_path, tmp_path)


def gate_log_lines(repo_paths):
    [gate_log] = [one_log for one_log in repo_paths.log_dir.glob("checks-fe-gate-*.log")
                  if re.fullmatch(r"checks-fe-gate-\d{8}-\d{6}\.log", one_log.name)]
    return gate_log.read_text().splitlines()


def test_an_interrupted_gate_log_names_the_steps_that_ran_and_is_no_pass(tmp_path, monkeypatch):
    repo_paths = gate_repo(tmp_path, monkeypatch, [("FE Lint", ("true",)), ("FE Test", ("true",))])
    real_execute = checks_cli.execute_plan

    def interrupt_second(run_plan, log_path):
        if run_plan.step_label == "FE Test":
            raise KeyboardInterrupt
        return real_execute(run_plan, log_path)

    monkeypatch.setattr(checks_cli, "execute_plan", interrupt_second)
    with pytest.raises(KeyboardInterrupt):
        checks_cli.run_gate(repo_paths, False)
    log_lines = gate_log_lines(repo_paths)
    assert log_lines[1].startswith("PASS FE Lint")
    assert log_lines[-1].startswith("FAIL FE Test  interrupted")


def test_a_gate_whose_tool_is_missing_leaves_a_failing_gate_log(tmp_path, monkeypatch):
    repo_paths = gate_repo(tmp_path, monkeypatch, [("FE Lint", ("true",)),
                                                   ("FE Test", ("no-such-tool-for-checks-tests",))])
    with pytest.raises(checks_cli.CheckError, match="not on PATH"):
        checks_cli.run_gate(repo_paths, False)
    log_lines = gate_log_lines(repo_paths)
    assert log_lines[1].startswith("PASS FE Lint")
    assert log_lines[-1].startswith("FAIL FE Test")
    assert "not on PATH" in log_lines[-1]


def test_a_finished_gate_log_ends_with_its_verdict(tmp_path, monkeypatch):
    repo_paths = gate_repo(tmp_path, monkeypatch, [("FE Lint", ("true",)), ("FE Test", ("false",))])
    assert checks_cli.run_gate(repo_paths, False) == 1
    log_lines = gate_log_lines(repo_paths)
    assert log_lines[0].startswith("# checks: ")
    assert [one_line.split("  ")[0] for one_line in log_lines[1:3]] == ["PASS FE Lint", "FAIL FE Test"]
    assert log_lines[-1] == "FAIL 1 of 2 steps failed: FE Test"


def test_a_claim_creates_a_missing_logs_directory(tmp_path):
    run_moment = datetime.datetime(2026, 11, 8, 23, 5, 9)
    claimed_path = checks_cli.claim_log_path(tmp_path / "reports" / "logs", ("fe", "lint"), run_moment)
    assert claimed_path == tmp_path / "reports" / "logs" / "checks-fe-lint-20261108-230509.log"
    assert claimed_path.is_file()


def test_the_default_root_is_the_checkout_holding_the_cli():
    assert checks_cli.own_checkout_dir() == REPO_ROOT


def test_the_cli_targets_its_own_checkout_from_any_directory(tmp_path):
    print_run = subprocess.run([sys.executable, "-I", str(CLI_FILE), "--print", "fe", "typecheck"],
                               cwd=tmp_path, capture_output=True, text=True)
    assert print_run.returncode == 0, print_run.stderr
    assert f"cwd  {REPO_ROOT / 'frontend'}" in print_run.stdout.splitlines()


def test_root_overrides_the_cli_location(tmp_path):
    subprocess.run(["git", "init", "-q", str(tmp_path)], check=True)
    print_run = subprocess.run([sys.executable, "-I", str(CLI_FILE), "--root", str(tmp_path), "--print",
                                "fe", "typecheck"], capture_output=True, text=True)
    assert f"cwd  {tmp_path.resolve() / 'frontend'}" in print_run.stdout.splitlines()


def test_logs_go_to_the_worktree_when_it_has_reports(tmp_path):
    worktree_root = tmp_path / "wt"
    (worktree_root / ".claude" / "reports").mkdir(parents=True)
    repo_paths = checks_cli.RepoPaths(worktree_root, tmp_path / "main")
    assert repo_paths.log_dir == worktree_root / ".claude" / "reports" / "logs"
    assert repo_paths.lock_path == tmp_path / "main" / ".claude" / ".test.lock"


def test_logs_go_to_the_main_checkout_when_the_worktree_has_none(tmp_path):
    repo_paths = checks_cli.RepoPaths(tmp_path / "wt", tmp_path / "main")
    assert repo_paths.log_dir == tmp_path / "main" / ".claude" / "reports" / "logs"


def fixture_text(fixture_name):
    return (FIXTURE_DIR / fixture_name).read_text()


def test_summary_of_a_vitest_run():
    assert checks_cli.summary_line(fixture_text("vitest-pass.log")) == "Test Files  11 passed (11)"


def test_summary_of_a_failing_tsc_run():
    assert checks_cli.summary_line(fixture_text("tsc-fail.log")) == (
        "1 tsc error; first: src/checksPlantedError.ts(1,14): error TS2322: "
        "Type 'string' is not assignable to type 'number'.")


def test_summary_of_a_clean_tsc_run():
    assert checks_cli.summary_line("yarn run v1.22.22\n$ tsc -b\nDone in 9.84s.\n") == "0 tsc errors"


def test_summary_falls_back_to_the_tool_s_last_line():
    assert checks_cli.summary_line(fixture_text("oxfmt-pass.log")) == \
        "Finished in 225ms on 1234 files using 12 threads."


def test_summary_of_a_playwright_run():
    assert checks_cli.summary_line(fixture_text("playwright-pass.log")) == "4 passed (4.4s)"


def test_summary_of_a_gradle_run():
    assert checks_cli.summary_line(fixture_text("gradle-pass.log")).startswith("BUILD SUCCESSFUL")


def test_summary_counts_oxlint_diagnostics():
    assert checks_cli.summary_line(fixture_text("oxlint-warnings.log")) == "100 warnings, 0 errors"


def test_summary_of_a_vite_build():
    assert checks_cli.summary_line(fixture_text("vite-build-tail.log")) == "\u2713 built in 36.86s"


def test_summary_of_a_tooling_run_is_its_suite_count():
    assert checks_cli.summary_line(fixture_text("tooling-tests-fail.log")) == \
        "1 of 4 suites failed: .githooks/tests/reference-transaction.sh"


def test_summary_of_a_silent_tool_names_the_command():
    assert checks_cli.summary_line("yarn run v1.22.22\n$ ast-grep scan\nDone in 0.29s.\n") == \
        "(no output from `ast-grep scan`)"


def test_a_run_without_containers_takes_a_slot_and_the_lock_shared():
    assert plan_for("be", "test", "--tests", "*X", "--exclude-tags", "containerized").lock_share == "slot"
    assert plan_for("be", "test", "--tests", "*XIT").lock_share == "exclusive"


def test_two_slot_runs_hold_the_lock_together_and_keep_an_exclusive_run_out(tmp_path):
    lock_path = tmp_path / ".test.lock"
    with checks_cli.CheckLock(lock_path, "slot"), checks_cli.CheckLock(lock_path, "slot") as second:
        assert second.free_slot() is None
        with open(lock_path, "a") as exclusive_probe:
            with pytest.raises(BlockingIOError):
                fcntl.flock(exclusive_probe, fcntl.LOCK_EX | fcntl.LOCK_NB)
    with open(lock_path, "a") as exclusive_probe:
        fcntl.flock(exclusive_probe, fcntl.LOCK_EX | fcntl.LOCK_NB)


def test_a_waiting_slot_run_takes_whichever_slot_frees_first(tmp_path):
    lock_path = tmp_path / ".test.lock"
    holders = [checks_cli.CheckLock(lock_path, "slot") for _ in range(checks_cli.SLOT_COUNT)]
    held = [holder.free_slot() for holder in holders]
    waiter = checks_cli.CheckLock(lock_path, "slot")
    freed_index = (os.getpid() + 1) % checks_cli.SLOT_COUNT
    releaser = threading.Timer(0.2, lambda: held[freed_index].close())
    releaser.start()
    waiter.take_slot(poll_seconds=0.05)
    releaser.join()
    assert waiter.slot_file.name == str(waiter.slot_path(freed_index))
    waiter.slot_file.close()
    for index, slot_file in enumerate(held):
        if index != freed_index:
            slot_file.close()


def test_an_exclusive_run_keeps_a_slot_run_out(tmp_path):
    lock_path = tmp_path / ".test.lock"
    with checks_cli.CheckLock(lock_path):
        with open(lock_path, "a") as shared_probe:
            with pytest.raises(BlockingIOError):
                fcntl.flock(shared_probe, fcntl.LOCK_SH | fcntl.LOCK_NB)


def test_lock_holders_read_proc_locks():
    holder_rows = checks_cli.lock_holders(fixture_text("proc-locks.txt"), "00:26:613729",
                                          command_of=lambda holder_pid: f"cmd {holder_pid}")
    assert holder_rows == [checks_cli.LockHolder(2169408, "WRITE", "cmd 2169408")]


HOOK_TABLE = [
    ("yarn --cwd frontend typecheck", f"{CLI_TEXT} fe typecheck"),
    ("yarn --cwd frontend run typecheck", f"{CLI_TEXT} fe typecheck"),
    ("yarn --cwd frontend run test", f"{CLI_TEXT} fe test"),
    ("yarn --cwd frontend test run src/a", f"{CLI_TEXT} fe test src/a"),
    ("yarn --cwd /home/u/wt/frontend test:coverage", f"{CLI_TEXT} fe test"),
    ("./node_modules/.bin/vitest run", f"{CLI_TEXT} fe test"),
    ("frontend/node_modules/.bin/vitest run src/x.test.ts", f"{CLI_TEXT} fe test src/x.test.ts"),
    ("backend/gradlew -p backend test", f"{CLI_TEXT} be test"),
    ("./gradlew -p backend test --tests '*Foo*' > .claude/reports/logs/be.log 2>&1 && echo PASS",
     f"{CLI_TEXT} be test --tests '*Foo*'"),
    ("/r/backend/gradlew -p /r/backend checkstyleMain checkstyleTest", f"{CLI_TEXT} be checkstyle"),
    ("./gradlew -p backend cpdCheck", f"{CLI_TEXT} be lint"),
    ("./gradlew -p backend checkstyleServiceJavadoc", f"{CLI_TEXT} be lint"),
    ("./gradlew -p backend freezeShellBranches", f"{CLI_TEXT} be freeze-branches"),
    ("./gradlew -p backend pitest pitestRatchet", f"{CLI_TEXT} be pit"),
    ("./gradlew -p backend build", f"{CLI_TEXT} be check"),
    ("./gradlew -p backend :compileJava", f"{CLI_TEXT} be check"),
    ("playwright test", f"{CLI_TEXT} e2e run"),
    ("env -C e2e node_modules/.bin/playwright test tests/a.spec.ts --config playwright.config.ts",
     f"{CLI_TEXT} e2e run tests/a.spec.ts"),
    ("yarn --cwd e2e test:app", f"{CLI_TEXT} e2e run"),
    ("yarn --cwd e2e test:contract", f"{CLI_TEXT} e2e run --project contract"),
    ("yarn --cwd e2e typecheck", f"{CLI_TEXT} e2e typecheck"),
    ("yarn --cwd e2e fmt:check", f"{CLI_TEXT} e2e fmt-check"),
    ("yarn --cwd frontend tsc -b", f"{CLI_TEXT} fe typecheck"),
    ("yarn --cwd frontend lint", f"{CLI_TEXT} fe lint"),
    ("yarn --cwd frontend lint:validation", f"{CLI_TEXT} fe lint-validation"),
    ("frontend/node_modules/.bin/oxlint -c .oxlintrc.validation.json src", f"{CLI_TEXT} fe lint-validation"),
    ("yarn --cwd frontend fmt", f"{CLI_TEXT} fe fmt"),
    ("frontend/node_modules/.bin/oxfmt src", f"{CLI_TEXT} fe fmt"),
    ("frontend/node_modules/.bin/oxfmt src/lib/a.ts src/b.tsx", f"{CLI_TEXT} fe fmt src/lib/a.ts src/b.tsx"),
    ("yarn --cwd frontend check:fp", f"{CLI_TEXT} fe fp"),
    ("yarn --cwd frontend check:bundle-budget", f"{CLI_TEXT} fe budget"),
    ("yarn --cwd frontend build", f"{CLI_TEXT} fe build"),
    ("tsc --noEmit", f"{CLI_TEXT} fe typecheck"),
    ("flock /r/.claude/.test.lock -c 'yarn --cwd frontend test run src/a > x.log 2>&1'", f"{CLI_TEXT} fe test src/a"),
    ("flock -n /r/.claude/.test.lock yarn --cwd frontend typecheck", f"{CLI_TEXT} fe typecheck"),
    ("bash -c 'yarn --cwd frontend lint'", f"{CLI_TEXT} fe lint"),
    ("echo \"$(yarn --cwd frontend fmt:check)\"", f"{CLI_TEXT} fe fmt-check"),
    ("echo `yarn --cwd frontend typecheck`", f"{CLI_TEXT} fe typecheck"),
    ("x=`frontend/node_modules/.bin/vitest run`; echo $x", f"{CLI_TEXT} fe test"),
    ("echo \\`yarn --cwd frontend typecheck\\`", None),
    ("NODE_OPTIONS=--max-old-space-size=4096 timeout 600 yarn --cwd frontend test", f"{CLI_TEXT} fe test"),
    ("ls && yarn --cwd frontend typecheck | tail -3", f"{CLI_TEXT} fe typecheck"),
    ("checks fe typecheck", None),
    (".claude/skills/checks/bin/checks fe test src/pages/abEvent", None),
    ("python3 -I /x/.claude/skills/checks/bin/checks be test --tests '*X*'", None),
    ("yarn --cwd frontend install", None),
    ("yarn --cwd frontend install --frozen-lockfile", None),
    ("yarn add zod", None),
    ("yarn", None),
    ("yarn --cwd frontend dev", None),
    ("yarn --cwd frontend preview --port 4183 --host ::1", None),
    ("yarn --cwd frontend check --integrity", None),
    ("yarn --cwd frontend generate:sitemap", None),
    ("yarn --cwd e2e stack:up", None),
    ("yarn --cwd e2e playwright install chromium", None),
    ("yarn --cwd /elsewhere/static test", None),
    ("./gradlew -p backend bootRun", None),
    ("./gradlew -p backend dependencies", None),
    ("git commit -m \"fix yarn test and vitest\"", None),
    ("rg -n 'vitest|tsc' frontend", None),
    ("cat .claude/reports/logs/fe-test-1.log | tail -5", None),
    ("git commit -F - <<'EOF'\nrun yarn --cwd frontend test\nEOF", None),
    ("echo 'unbalanced", None),
]


@pytest.mark.parametrize(("command_text", "expected_replacement"), HOOK_TABLE)
def test_hook_classification(command_text, expected_replacement):
    found_refusals = checks_cli.classify_command(command_text)
    if expected_replacement is None:
        assert found_refusals == []
    else:
        assert [one_refusal.replacement_text for one_refusal in found_refusals] == [expected_replacement]


def run_hook(hook_input):
    return subprocess.run(["bash", str(HOOK_FILE)], input=json.dumps(hook_input), capture_output=True, text=True)


def test_the_hook_script_refuses_with_the_replacement():
    hook_run = run_hook({"tool_name": "Bash", "tool_input": {"command": "yarn --cwd frontend run typecheck"}})
    assert hook_run.returncode == 2
    assert f"run      {CLI_TEXT} fe typecheck" in hook_run.stderr


def test_the_hook_script_passes_other_commands_and_tools():
    assert run_hook({"tool_name": "Bash", "tool_input": {"command": f"{CLI_TEXT} fe typecheck"}}).returncode == 0
    assert run_hook({"tool_name": "Read", "tool_input": {"file_path": "x"}}).returncode == 0
    assert subprocess.run(["bash", str(HOOK_FILE)], input="not json", capture_output=True,
                          text=True).returncode == 0


def write_package(package_root, installed_oxlint):
    package_root.mkdir(parents=True)
    (package_root / "package.json").write_text(json.dumps(
        {"devDependencies": {"oxlint": "1.90.0", "oxfmt": "0.75.0", "vitest": "^4.1.2"}}))
    (package_root / "yarn.lock").write_text(fixture_text("frontend-yarn-lock-excerpt.txt"))
    for tool_name, tool_version in (("oxlint", installed_oxlint), ("oxfmt", "0.75.0"), ("vitest", "4.1.2")):
        tool_dir = package_root / "node_modules" / tool_name
        tool_dir.mkdir(parents=True)
        (tool_dir / "package.json").write_text(json.dumps({"name": tool_name, "version": tool_version}))


def test_tool_versions_compare_the_install_with_the_lockfile(tmp_path):
    write_package(tmp_path / "frontend", "1.89.0")
    version_rows = {one_row.tool_name: one_row for one_row in checks_cli.tool_versions(tmp_path / "frontend",
                                                                                         "frontend")}
    assert version_rows["oxlint"].is_stale
    assert version_rows["oxlint"].locked_version == "1.90.0"
    assert not version_rows["vitest"].is_stale
    assert version_rows["vitest"].locked_version == "4.1.2"


def fake_run(command_argv, **_):
    if command_argv[:2] == ["java", "-version"]:
        return subprocess.CompletedProcess(command_argv, 0, "", 'openjdk version "21.0.1"\n')
    return subprocess.CompletedProcess(command_argv, 0, "29.0.0\n", "")


def test_doctor_names_the_stale_package_both_versions_and_the_install(tmp_path):
    write_package(tmp_path / "frontend", "1.89.0")
    out_lines, problem_count = checks_cli.doctor_lines(checks_cli.RepoPaths(tmp_path, tmp_path), run_command=fake_run)
    assert problem_count == 1
    assert (f"frontend STALE oxlint: package.json 1.90.0, yarn.lock 1.90.0, installed 1.89.0; "
            f"run yarn --cwd {tmp_path / 'frontend'} install --frozen-lockfile") in out_lines


TOOLING_FILE = REPO_ROOT / checks_cli.TOOLING_SCRIPT


def run_tooling_tree(tree_root, suite_files):
    script_copy = tree_root / checks_cli.TOOLING_SCRIPT
    script_copy.parent.mkdir(parents=True)
    script_copy.write_text(TOOLING_FILE.read_text())
    for relative_path, file_text in suite_files.items():
        suite_file = tree_root / relative_path
        suite_file.parent.mkdir(parents=True, exist_ok=True)
        suite_file.write_text(file_text)
    return subprocess.run(["bash", str(script_copy)], capture_output=True, text=True, stdin=subprocess.DEVNULL)


def test_the_tooling_script_finds_every_suite_and_runs_past_a_failure(tmp_path):
    tooling_run = run_tooling_tree(tmp_path, {
        ".claude/skills/alpha/tests/test_alpha.py": "def test_alpha():\n    assert True\n",
        ".claude/skills/beta/tests/test_beta.py": "def test_beta():\n    assert False\n",
        ".claude/skills/gamma/bin/gamma": "",
        ".githooks/tests/delta.sh": "echo 'delta scenarios done'\n",
        ".githooks/tests/notes.txt": "",
    })
    assert tooling_run.returncode == 1, tooling_run.stdout + tooling_run.stderr
    result_lines = tooling_run.stdout.splitlines()[-4:]
    assert re.fullmatch(r"PASS \.claude/skills/alpha/tests  1 passed in \S+", result_lines[0])
    assert re.fullmatch(r"FAIL \.claude/skills/beta/tests  \(exit 1\) 1 failed in \S+", result_lines[1])
    assert result_lines[2:] == ["PASS .githooks/tests/delta.sh  delta scenarios done",
                                "tooling-tests: 1 of 3 suites failed: .claude/skills/beta/tests"]


def test_the_tooling_script_fails_when_it_finds_no_suite(tmp_path):
    tooling_run = run_tooling_tree(tmp_path, {".claude/skills/alpha/bin/alpha": ""})
    assert tooling_run.returncode == 1
    assert "no suites found" in tooling_run.stderr


def changed_rows(*changed_paths):
    return [(run_plan.step_label, run_plan.command_argv[-4:], reason_text) for run_plan, reason_text
            in checks_cli.changed_plans(FAKE_PATHS, set(changed_paths), "abc123")]


def test_a_frontend_source_runs_typecheck_and_the_vitest_files_it_reaches():
    assert changed_rows("frontend/src/lib/deck.ts") == [
        ("fe typecheck", ("yarn", "typecheck"), "frontend/src/lib/deck.ts changed"),
        ("fe test", ("test", "run", "--changed", "abc123"),
         "frontend/src/lib/deck.ts changed; vitest runs the files its import graph reaches"),
        ("fe lint", ("yarn", "lint"), "frontend/src/lib/deck.ts changed"),
        ("fe fp", ("yarn", "check:fp"), "frontend/src/lib/deck.ts changed")]


def linter_tree(tree_root, test_texts):
    for relative_path, test_text in test_texts.items():
        test_file = tree_root / "frontend" / "src" / relative_path
        test_file.parent.mkdir(parents=True, exist_ok=True)
        test_file.write_bytes(test_text)
    return checks_cli.RepoPaths(tree_root, tree_root)


def tree_rows(repo_paths, *changed_paths):
    return [(run_plan.step_label, run_plan.command_argv[3:], reason_text) for run_plan, reason_text
            in checks_cli.changed_plans(repo_paths, set(changed_paths), "abc123")]


LINTER_TEXTS = {"a.test.ts": b"execFileSync(join(cwd, 'node_modules/.bin/oxlint'))\n",
                "b.test.tsx": b"const OXLINT_BIN = 'node_modules/.bin/oxlint'\n",
                "c.test.ts": b"it('adds', () => {})\n",
                "d.test.ts": b"// oxlint-disable-next-line typescript/no-explicit-any\nconst x: any = 1\n"}


def test_an_oxlint_config_change_runs_the_lint_and_the_linter_driving_tests(tmp_path):
    assert tree_rows(linter_tree(tmp_path, LINTER_TEXTS), "frontend/.oxlintrc.json") == [
        ("fe test", ("--changed", "abc123"),
         "frontend/.oxlintrc.json changed; vitest runs the files its import graph reaches"),
        ("fe lint", (), "frontend/.oxlintrc.json changed"),
        ("fe test", ("src/a.test.ts", "src/b.test.tsx"),
         "frontend/.oxlintrc.json changed; these vitest files run the linter")]


def test_a_lint_fixture_change_reaches_the_lint_and_the_linter_driving_tests(tmp_path):
    fixture_rows = tree_rows(linter_tree(tmp_path, LINTER_TEXTS),
                             "frontend/lint/__fixtures__/pages/good/lib/goodEntity.ts")
    assert [one_row[0] for one_row in fixture_rows] == ["fe typecheck", "fe test", "fe lint", "fe fp", "fe test"]
    assert fixture_rows[-1][1] == ("src/a.test.ts", "src/b.test.tsx")


def test_a_frontend_source_runs_lint_and_the_scan_but_not_the_linter_driving_tests(tmp_path):
    assert [one_row[0] for one_row in tree_rows(linter_tree(tmp_path, LINTER_TEXTS),
                                                "frontend/src/shared/sse/lib/streamMachine.ts")] == [
        "fe typecheck", "fe test", "fe lint", "fe fp"]


def test_an_ast_grep_rule_change_runs_the_rule_tests_and_the_scan():
    assert [one_row[0] for one_row in changed_rows("frontend/scripts/ast-grep-rules/no-let-in-sse.yml")] == [
        "fe test", "fe rules", "fe fp"]


@pytest.mark.parametrize("test_texts", [
    {"c.test.ts": b"it('adds', () => {})\n", "oxlint.ts": b"node_modules/.bin/oxlint\n",
     "x.spec.ts": b"node_modules/.bin/oxlint\n", "node_modules/pkg/d.test.ts": b"node_modules/.bin/oxlint\n",
     "e.test.ts": b"\xff\xfe it('adds')\n", "f.test.ts": b"// oxlint-disable-next-line no-console\n"},
    {}])
def test_without_a_linter_driving_test_an_oxlint_change_adds_only_the_lint(tmp_path, test_texts):
    assert [one_row[0] for one_row in tree_rows(linter_tree(tmp_path, test_texts),
                                                "frontend/.oxlintrc.json")] == ["fe test", "fe lint"]


def test_a_sparse_checkout_without_frontend_src_adds_only_the_lint(tmp_path):
    assert [one_row[0] for one_row in tree_rows(checks_cli.RepoPaths(tmp_path, tmp_path),
                                                "frontend/.oxlintrc.json")] == ["fe test", "fe lint"]


def test_a_deleted_linter_driving_test_is_not_passed_to_vitest(tmp_path):
    rows = tree_rows(linter_tree(tmp_path, LINTER_TEXTS), "frontend/.oxlintrc.json", "frontend/src/gone.test.ts")
    assert [one_row[0] for one_row in rows] == ["fe typecheck", "fe test", "fe lint", "fe fp", "fe test"]
    assert rows[-1][1] == ("src/a.test.ts", "src/b.test.tsx")


def test_a_whole_vitest_run_is_not_doubled_by_the_linter_driving_tests(tmp_path):
    assert tree_rows(linter_tree(tmp_path, LINTER_TEXTS), "frontend/package.json", "frontend/.oxlintrc.json") == [
        ("fe test", (), "frontend/package.json changed, which every vitest file reads"),
        ("fe lint", (), "frontend/.oxlintrc.json changed"),
        ("fe lint-validation", (), "frontend/package.json changed")]


@pytest.mark.parametrize("changed_path", ["frontend/package.json", "frontend/yarn.lock"])
def test_the_package_files_run_both_lints_and_every_vitest_file(tmp_path, changed_path):
    assert tree_rows(linter_tree(tmp_path, LINTER_TEXTS), changed_path) == [
        ("fe test", (), f"{changed_path} changed, which every vitest file reads"),
        ("fe lint", (), f"{changed_path} changed"),
        ("fe lint-validation", (), f"{changed_path} changed")]


def test_the_lint_tsconfig_runs_the_lint_but_not_the_linter_driving_tests(tmp_path):
    assert tree_rows(linter_tree(tmp_path, LINTER_TEXTS), "frontend/tsconfig.app.json") == [
        ("fe test", ("--changed", "abc123"),
         "frontend/tsconfig.app.json changed; vitest runs the files its import graph reaches"),
        ("fe lint", (), "frontend/tsconfig.app.json changed")]


def test_a_typed_file_outside_src_runs_the_scan_but_not_the_lint():
    assert [one_row[0] for one_row in changed_rows("frontend/scripts/generate-sitemap.ts")] == [
        "fe typecheck", "fe test", "fe fp"]


def test_each_frontend_lint_row_appears_once(tmp_path):
    step_labels = [one_row[0] for one_row in tree_rows(
        linter_tree(tmp_path, LINTER_TEXTS), "frontend/src/a.ts", "frontend/src/b.tsx",
        "frontend/.oxlintrc.json", "frontend/lint/entity-plugin.js")]
    assert step_labels == ["fe typecheck", "fe test", "fe lint", "fe fp", "fe test"]


def test_the_validation_config_alone_runs_only_the_validation_lint(tmp_path):
    assert tree_rows(linter_tree(tmp_path, LINTER_TEXTS), "frontend/.oxlintrc.validation.json") == [
        ("fe test", ("--changed", "abc123"),
         "frontend/.oxlintrc.validation.json changed; vitest runs the files its import graph reaches"),
        ("fe lint-validation", (), "frontend/.oxlintrc.validation.json changed")]


def test_a_source_under_the_validation_directory_runs_both_lints_and_the_scan():
    assert [one_row[0] for one_row in changed_rows("frontend/src/pages/planner/lib/floorGiftBucketing.ts")] == [
        "fe typecheck", "fe test", "fe lint", "fe lint-validation", "fe fp"]


def test_a_config_file_name_is_matched_whole():
    assert [one_row[0] for one_row in changed_rows("frontend/.oxlintrc.json.bak")] == ["fe test"]


def test_other_frontend_files_run_only_the_vitest_files_they_reach():
    assert changed_rows("frontend/public/robots.txt") == [
        ("fe test", ("test", "run", "--changed", "abc123"),
         "frontend/public/robots.txt changed; vitest runs the files its import graph reaches")]


def test_a_frontend_file_that_is_not_typed_runs_only_the_vitest_files_it_reaches():
    assert [one_row[0] for one_row in changed_rows("frontend/src/styles/deck.css")] == ["fe test"]


def test_a_static_pin_runs_every_vitest_file():
    assert changed_rows("static.lock") == [
        ("fe test", ("yarn", "test", "run"), "static.lock changed, which every vitest file reads")]


def test_an_e2e_change_runs_the_e2e_typecheck():
    assert [one_row[0] for one_row in changed_rows("e2e/tests/deck.spec.ts")] == ["e2e typecheck"]


def test_backend_sources_run_the_test_classes_named_after_them():
    (lint_plan, lint_reason), (run_plan, reason_text) = checks_cli.changed_plans(FAKE_PATHS, {
        "backend/src/main/java/org/x/PlannerService.java",
        "backend/src/test/java/org/x/DeckControllerTest.java"}, "abc123")
    assert (lint_plan.step_label, lint_reason) == (
        "be lint", "backend/src/main/java/org/x/PlannerService.java changed")
    assert run_plan.command_argv[4:] == (
        "test", "--tests", "*DeckControllerTest", "--tests", "*PlannerServiceTest*",
        "--tests", checks_cli.ARCHUNIT_PATTERN)
    assert reason_text == "2 backend file(s) changed; their test classes run"


def test_a_backend_build_or_resource_file_runs_every_backend_test():
    assert changed_rows("backend/build.gradle.kts", "backend/src/main/java/org/x/A.java")[1:] == [
        ("be test", ("-p", "/repo/wt/backend", "--console=plain", "test"),
         "backend/build.gradle.kts changed, which every backend test reads")]
    assert [one_row[0] for one_row in changed_rows(
        "backend/src/main/resources/db/migration/V9__deck.sql")] == ["be test"]


@pytest.mark.parametrize("changed_path", [
    "backend/src/test/java/org/x/ATest.java", "backend/config/checkstyle/checkstyle.xml",
    "backend/config/ast-grep/rules/no-x.yml", "backend/sgconfig.yml", "backend/build.gradle.kts"])
def test_java_and_its_lint_configuration_run_the_lint_lane(changed_path):
    assert changed_rows(changed_path)[0][0] == "be lint"


def test_the_branch_store_alone_runs_its_test():
    assert changed_rows("backend/config/shell-branches.txt") == [
        ("be test", ("--tests", "*ShellBranchTest", "--tests", checks_cli.ARCHUNIT_PATTERN),
         "1 backend file(s) changed; their test classes run")]


def test_a_backend_file_no_linter_reads_runs_no_lint_lane():
    assert "be lint" not in [one_row[0] for one_row in changed_rows(
        "backend/src/main/resources/db/migration/V9__deck.sql", "backend/config/shell-branches.txt")]


def test_a_tooling_change_runs_the_tooling_suites():
    assert [one_row[0] for one_row in changed_rows(".githooks/pre-push")] == ["tools test"]


def test_an_ops_script_or_its_test_runs_the_tooling_suites():
    for changed_path in ("scripts/ops/provision/k3s-snapshot-schedule-repair.sh",
                         "scripts/ops/tests/test_snapshot_repair.py", ".github/scripts/no-real-time-in-tooling-tests.py"):
        assert [one_row[0] for one_row in changed_rows(changed_path)] == ["tools test"], changed_path


def fleet_tree_rows(tree_root, changed_path):
    for stack_name, source_text in (("oregon", 'module "fleet" {\n  source = "../modules/fleet"\n}\n'),
                                    ("rds", 'module "db" {\n  source = "../modules/rds"\n}\n')):
        (tree_root / "terraform" / stack_name).mkdir(parents=True, exist_ok=True)
        (tree_root / "terraform" / stack_name / "main.tf").write_text(source_text)
    return [run_plan.step_label for run_plan, _ in checks_cli.changed_plans(
        checks_cli.RepoPaths(tree_root, tree_root), {changed_path}, "abc123")]


@pytest.mark.parametrize("changed_path", [
    "terraform/modules/fleet/user-data/cp.sh.tftpl", "terraform/modules/fleet/variables.tf",
    "terraform/oregon/variables.tf", "terraform/oregon/environment.tfvars.example", "terraform/rds/main.tf",
    "deploy/chart/templates/external-secrets.yaml", "deploy/chart/values-seoul.yaml",
    ".github/workflows/deploy-fleet.yml", "deploy/argocd/root-app-oregon.yaml", ".claude/settings.json",
    "scripts/dev/seed.sh", "terraform/oregon/envs/prod.tfvars", "deploy/grafana/rules/cluster-rules.yaml",
    "deploy/grafana/rules.py"])
def test_an_input_the_ops_tests_read_runs_the_tooling_suites(tmp_path, changed_path):
    assert fleet_tree_rows(tmp_path, changed_path) == ["tools test"]


@pytest.mark.parametrize("changed_path", [
    "terraform/rds/variables.tf", "terraform/modules/rds/main.tf", "terraform/oregon/README.md",
    "terraform/oregon/.terraform.lock.hcl", "deploy/chart/templates/backend.yaml", "deploy/chart/values.yaml",
    "deploy/argocd/project.yaml", "scripts/dev/seed.py", ".claude/settings.local.json",
    "deploy/grafana/tests/test_rules.py"])
def test_a_terraform_or_chart_file_no_ops_test_reads_reaches_nothing(tmp_path, changed_path):
    assert fleet_tree_rows(tmp_path, changed_path) == []


def test_a_path_no_check_reads_reaches_nothing():
    assert changed_rows("docs/adr/509-x.md", "terraform/modules/rds/main.tf", "backend/README.md",
                        "frontend/CLAUDE.md", ".claude/skills/checks/SKILL.md") == []


@pytest.mark.parametrize("command_words,expected_whole", [
    (("fe", "test"), True),
    (("fe", "test", "src/lib/deck.test.ts"), False),
    (("fe", "gate"), True),
    (("be", "test"), True),
    (("be", "test", "--exclude-tags", "containerized"), True),
    (("be", "test", "--tests", "*Deck*"), False),
    (("be", "check"), True),
    (("be", "pit"), True),
    (("be", "checkstyle"), False),
    (("e2e", "run"), True),
    (("e2e", "run", "--project", "firefox", "--repeat", "3"), True),
    (("e2e", "run", "tests/deck.spec.ts"), False),
    (("fe", "typecheck"), False),
    (("tools", "test"), False),
])
def test_whole_runs_are_the_ones_pr_gate_runs_with_nothing_to_narrow_them(command_words, expected_whole):
    assert checks_cli.whole_run(command_words[0], command_words[1], list(command_words[2:])) is expected_whole


def test_a_whole_run_without_a_reason_names_the_narrower_commands():
    with pytest.raises(checks_cli.CheckError, match="run checks changed, narrow it"):
        checks_cli.main(["fe", "test"])


def test_full_takes_its_reason_and_needs_one():
    assert checks_cli.parse_command_line(["--full", "the merge touched every page", "fe", "test"]).full_reason \
        == "the merge touched every page"
    with pytest.raises(checks_cli.CheckError, match="--full needs a reason"):
        checks_cli.parse_command_line(["fe", "test", "--full"])
