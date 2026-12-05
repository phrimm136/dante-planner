import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

import yaml

REPO_ROOT = Path(__file__).resolve().parents[3]
SCRIPT = REPO_ROOT / "scripts" / "ops" / "terraform-drift-check.sh"
GUARD = REPO_ROOT / "scripts" / "ops" / "lib" / "terraform-guard.sh"
WORKFLOW = yaml.safe_load((REPO_ROOT / ".github" / "workflows" / "terraform-drift.yml").read_text(encoding="utf-8"))
STACKS = ("oregon", "seoul", "rds", "secrets")

FAKE_RUNNER = """#!/bin/sh
stack=$(basename "${1#-chdir=}")
printf '%s %s\\n' "$stack" "$2" >> "$FAKE_DIR/runner-calls"
[ "$2" = plan ] || exit 0
rc=$(cat "$FAKE_DIR/plan-rc-$stack")
[ "$rc" = 2 ] && echo "Plan: 0 to add, 1 to change, 0 to destroy."
exit "$rc"
"""

FAKE_GH = """#!/bin/sh
printf '%s\\n' "$*" >> "$FAKE_DIR/gh-calls"
case "$1 $2" in
  "issue list") cat "$FAKE_DIR/open-issue" 2>/dev/null ;;
  "issue comment"|"issue create") [ ! -e "$FAKE_DIR/issue-writes-fail" ] || exit 1 ;;
esac
"""


def check_drift_step():
    steps = WORKFLOW["jobs"]["drift"]["steps"]
    return next(step for step in steps if step.get("name") == "Check drift")


class TerraformDriftCheckTest(unittest.TestCase):
    def setUp(self):
        self.work = Path(tempfile.mkdtemp(prefix="drift-check-"))
        self.addCleanup(shutil.rmtree, self.work)
        ops = self.work / "scripts" / "ops"
        (ops / "lib").mkdir(parents=True)
        shutil.copy(SCRIPT, ops / SCRIPT.name)
        shutil.copy(GUARD, ops / "lib" / GUARD.name)
        runner = ops / "terraform-run.sh"
        runner.write_text(FAKE_RUNNER)
        runner.chmod(0o755)
        for stack in STACKS:
            envs = self.work / "terraform" / stack / "envs"
            envs.mkdir(parents=True)
            (envs / "prod.tfvars").write_text('environment = "prod"\n')
            (self.work / "terraform" / stack / "main.tf").write_text("")
        self.fake_dir = self.work / "fake"
        bin_dir = self.fake_dir / "bin"
        bin_dir.mkdir(parents=True)
        gh = bin_dir / "gh"
        gh.write_text(FAKE_GH)
        gh.chmod(0o755)
        self.env = {**os.environ, "PATH": f"{bin_dir}:{os.environ['PATH']}", "FAKE_DIR": str(self.fake_dir)}
        self.env.pop("GITHUB_RUN_ID", None)
        self.plan_results()

    def plan_results(self, **codes):
        for stack in STACKS:
            (self.fake_dir / f"plan-rc-{stack}").write_text(str(codes.get(stack, 0)))

    def run_check(self):
        return subprocess.run(["bash", str(self.work / "scripts" / "ops" / SCRIPT.name)], env=self.env,
                              capture_output=True, text=True, timeout=30)

    def run_step(self):
        return subprocess.run(["bash", "--noprofile", "--norc", "-eo", "pipefail", "-c", check_drift_step()["run"]],
                              cwd=self.work, env=self.env, capture_output=True, text=True, timeout=30)

    def gh_calls(self):
        path = self.fake_dir / "gh-calls"
        return path.read_text().splitlines() if path.exists() else []

    def test_no_drift_exits_zero_and_reports_nothing(self):
        result = self.run_check()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), "no drift across 4 stacks")
        self.assertEqual(self.gh_calls(), [])

    def test_drift_alone_is_reported_and_exits_two(self):
        self.plan_results(oregon=2, seoul=2)
        result = self.run_check()
        self.assertEqual(result.returncode, 2, result.stderr)
        self.assertIn("drift reported: drifted=oregon seoul failed=none", result.stdout)
        self.assertTrue(any(call.startswith("issue create") for call in self.gh_calls()))

    def test_a_plan_failure_is_reported_and_exits_one(self):
        self.plan_results(oregon=2, rds=1)
        result = self.run_check()
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertIn("drift reported: drifted=oregon failed=rds", result.stdout)
        self.assertTrue(any(call.startswith("issue create") for call in self.gh_calls()))

    def test_drift_whose_new_issue_fails_exits_one(self):
        self.plan_results(oregon=2)
        (self.fake_dir / "issue-writes-fail").write_text("")
        result = self.run_check()
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn("drift NOT reported", result.stderr)
        self.assertNotIn("drift reported:", result.stdout)

    def test_drift_whose_comment_on_the_open_issue_fails_ends_the_step_red(self):
        self.plan_results(oregon=2)
        (self.fake_dir / "open-issue").write_text("236\n")
        (self.fake_dir / "issue-writes-fail").write_text("")
        result = self.run_step()
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertTrue(any(call.startswith("issue comment 236") for call in self.gh_calls()))
        self.assertNotIn("drift reported to the tracking issue", result.stdout)

    def test_drift_is_commented_on_the_open_issue(self):
        self.plan_results(oregon=2)
        (self.fake_dir / "open-issue").write_text("236\n")
        result = self.run_check()
        self.assertEqual(result.returncode, 2, result.stdout + result.stderr)
        self.assertTrue(any(call.startswith("issue comment 236") for call in self.gh_calls()))
        self.assertFalse(any(call.startswith("issue create") for call in self.gh_calls()))

    def test_the_workflow_step_ends_green_on_reported_drift(self):
        self.plan_results(seoul=2)
        result = self.run_step()
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn("drift reported to the tracking issue", result.stdout)

    def test_the_workflow_step_ends_red_on_a_plan_failure(self):
        self.plan_results(seoul=2, secrets=1)
        result = self.run_step()
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertNotIn("drift reported to the tracking issue", result.stdout)


if __name__ == "__main__":
    unittest.main()
