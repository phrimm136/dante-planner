import json
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / "node-ami-bump.sh"
PINS = "terraform/node-amis.json"
BRANCH = "bot/node-ami"
OREGON_PINNED = "ami-0a63bc26aeb544e31"
SEOUL_PINNED = "ami-0c752e0d8198a3081"
OREGON_LATEST = "ami-08b291e5d88fcf465"
SEOUL_LATEST = "ami-0ab4e372791777198"

FAKE_AWS = """#!/bin/sh
printf '%s\\n' "$*" >> "$FAKE_DIR/aws-calls"
while [ $# -gt 0 ]; do
  [ "$1" = --region ] && region=$2
  shift
done
cat "$FAKE_DIR/latest-$region"
"""

FAKE_GH = """#!/bin/sh
printf '%s\\n' "$*" | tr '\\n' ' ' >> "$FAKE_DIR/gh-calls"
echo >> "$FAKE_DIR/gh-calls"
case "$*" in
  "pr list"*"--state closed"*) cat "$FAKE_DIR/closed-prs" ;;
  "pr list"*) cat "$FAKE_DIR/open-pr" ;;
  "pr create"*)
    while [ $# -gt 0 ]; do
      [ "$1" = --body ] && printf '%s' "$2" > "$FAKE_DIR/created-body"
      shift
    done ;;
esac
"""


def git(cwd, *args):
    return subprocess.run(["git", "-C", str(cwd), *args], check=True, capture_output=True, text=True).stdout


class NodeAmiBumpTest(unittest.TestCase):
    def setUp(self):
        self.work = Path(tempfile.mkdtemp(prefix="node-ami-bump-"))
        self.addCleanup(shutil.rmtree, self.work)
        self.origin = self.work / "origin.git"
        subprocess.run(["git", "init", "-q", "--bare", "-b", "main", str(self.origin)], check=True)
        self.repo = self.work / "repo"
        subprocess.run(["git", "init", "-q", "-b", "main", str(self.repo)], check=True)
        ops = self.repo / "scripts" / "ops"
        ops.mkdir(parents=True)
        shutil.copy(SCRIPT, ops / SCRIPT.name)
        (self.repo / "terraform").mkdir()
        (self.repo / PINS).write_text(json.dumps({"us-west-2": OREGON_PINNED, "ap-northeast-2": SEOUL_PINNED},
                                                 indent=2) + "\n")
        git(self.repo, "add", ".")
        git(self.repo, "-c", "user.name=t", "-c", "user.email=t@example.com", "commit", "-q", "-m", "chore(terraform): pin the node AMIs")
        git(self.repo, "remote", "add", "origin", str(self.origin))
        git(self.repo, "push", "-q", "origin", "main")
        self.fake_dir = self.work / "fake"
        bin_dir = self.fake_dir / "bin"
        bin_dir.mkdir(parents=True)
        for name, text in (("aws", FAKE_AWS), ("gh", FAKE_GH)):
            path = bin_dir / name
            path.write_text(text)
            path.chmod(0o755)
        self.env = {**os.environ, "PATH": f"{bin_dir}:{os.environ['PATH']}", "FAKE_DIR": str(self.fake_dir)}
        self.latest(OREGON_PINNED, SEOUL_PINNED)
        self.open_pr("")
        self.closed_prs([])

    def closed_prs(self, prs):
        (self.fake_dir / "closed-prs").write_text(json.dumps(prs))

    def remote_head(self):
        return git(self.origin, "rev-parse", BRANCH).strip()

    def next_run(self):
        git(self.repo, "switch", "-q", "main")
        calls = self.fake_dir / "gh-calls"
        if calls.exists():
            calls.unlink()

    def push_human_commit(self):
        clone = self.work / "human"
        subprocess.run(["git", "clone", "-q", "-b", BRANCH, str(self.origin), str(clone)], check=True)
        (clone / "NOTE").write_text("reviewed\n")
        git(clone, "add", "NOTE")
        git(clone, "-c", "user.name=person", "-c", "user.email=person@example.com", "commit", "-q", "-m",
            "docs(terraform): note the review")
        git(clone, "push", "-q", "origin", BRANCH)
        return git(clone, "rev-parse", "HEAD").strip()

    def latest(self, oregon, seoul):
        (self.fake_dir / "latest-us-west-2").write_text(oregon + "\n")
        (self.fake_dir / "latest-ap-northeast-2").write_text(seoul + "\n")

    def open_pr(self, number):
        (self.fake_dir / "open-pr").write_text(number)

    def run_bump(self):
        return subprocess.run(["bash", str(self.repo / "scripts" / "ops" / SCRIPT.name)], env=self.env,
                              capture_output=True, text=True, timeout=30)

    def calls(self, tool):
        path = self.fake_dir / f"{tool}-calls"
        return path.read_text().splitlines() if path.exists() else []

    def remote_branches(self):
        return git(self.origin, "for-each-ref", "--format=%(refname:short)", "refs/heads").split()

    def pushed_pins(self):
        return json.loads(git(self.origin, "show", f"{BRANCH}:{PINS}"))

    def test_current_pins_change_nothing(self):
        result = self.run_bump()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue(result.stdout.startswith("node AMIs current"))
        self.assertEqual(self.remote_branches(), ["main"])
        self.assertEqual(self.calls("gh"), [])
        self.assertEqual(len(self.calls("aws")), 2)

    def test_a_newer_ami_in_one_region_opens_one_pull_request_editing_only_the_pins(self):
        self.latest(OREGON_PINNED, SEOUL_LATEST)
        result = self.run_bump()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.pushed_pins(), {"us-west-2": OREGON_PINNED, "ap-northeast-2": SEOUL_LATEST})
        self.assertEqual(git(self.origin, "diff", "--name-only", "main", BRANCH).split(), [PINS])
        self.assertEqual(git(self.origin, "rev-list", "--count", f"main..{BRANCH}").strip(), "1")
        creates = [call for call in self.calls("gh") if call.startswith("pr create")]
        self.assertEqual(len(creates), 1)
        self.assertIn(f"--base main --head {BRANCH}", creates[0])
        self.assertIn(f"`{SEOUL_PINNED}` -> `{SEOUL_LATEST}`", creates[0])
        self.assertNotIn("- `us-west-2`:", creates[0])

    def test_both_regions_move_in_one_commit(self):
        self.latest(OREGON_LATEST, SEOUL_LATEST)
        result = self.run_bump()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.pushed_pins(), {"us-west-2": OREGON_LATEST, "ap-northeast-2": SEOUL_LATEST})
        self.assertEqual(git(self.origin, "rev-list", "--count", f"main..{BRANCH}").strip(), "1")

    def test_an_open_pull_request_is_updated_instead_of_a_second_one(self):
        self.latest(OREGON_LATEST, SEOUL_PINNED)
        self.run_bump()
        self.next_run()
        self.open_pr("41")
        self.latest(OREGON_LATEST, SEOUL_LATEST)
        result = self.run_bump()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.pushed_pins(), {"us-west-2": OREGON_LATEST, "ap-northeast-2": SEOUL_LATEST})
        self.assertEqual(git(self.origin, "rev-list", "--count", f"main..{BRANCH}").strip(), "1")
        gh = self.calls("gh")
        self.assertFalse(any(call.startswith("pr create") for call in gh))
        self.assertTrue(any(call.startswith("pr edit 41 ") for call in gh))
        self.assertEqual(result.stdout.strip().splitlines()[-1], "updated pull request #41")

    def test_a_second_run_with_the_same_value_leaves_the_branch_and_the_open_pull_request_alone(self):
        self.latest(OREGON_PINNED, SEOUL_LATEST)
        self.run_bump()
        head = self.remote_head()
        self.next_run()
        self.open_pr("41")
        result = self.run_bump()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.remote_head(), head)
        gh = self.calls("gh")
        self.assertFalse(any(call.startswith(("pr create", "pr edit")) for call in gh))
        self.assertTrue(result.stdout.strip().splitlines()[-1].startswith("pull request #41 already proposes"))

    def test_a_second_run_with_the_same_value_recreates_a_missing_pull_request_without_a_push(self):
        self.latest(OREGON_PINNED, SEOUL_LATEST)
        self.run_bump()
        head = self.remote_head()
        self.next_run()
        result = self.run_bump()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.remote_head(), head)
        self.assertEqual(len([call for call in self.calls("gh") if call.startswith("pr create")]), 1)

    def test_a_human_commit_on_the_branch_survives_a_run_with_the_same_value(self):
        self.latest(OREGON_PINNED, SEOUL_LATEST)
        self.run_bump()
        human = self.push_human_commit()
        self.next_run()
        self.open_pr("41")
        result = self.run_bump()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.remote_head(), human)
        self.assertFalse(any(call.startswith(("pr create", "pr edit")) for call in self.calls("gh")))

    def test_a_pull_request_closed_without_merging_is_not_proposed_again_for_the_same_pins(self):
        self.latest(OREGON_PINNED, SEOUL_LATEST)
        self.run_bump()
        head = self.remote_head()
        body = (self.fake_dir / "created-body").read_text()
        self.next_run()
        self.closed_prs([{"body": body, "mergedAt": None}])
        result = self.run_bump()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("closed without merging; not proposing it again", result.stdout)
        self.assertEqual(self.remote_head(), head)
        self.assertFalse(any(call.startswith(("pr create", "pr edit")) for call in self.calls("gh")))

    def test_a_closed_pull_request_for_older_pins_does_not_block_a_newer_target(self):
        self.latest(OREGON_PINNED, SEOUL_LATEST)
        self.run_bump()
        body = (self.fake_dir / "created-body").read_text()
        self.next_run()
        self.closed_prs([{"body": body, "mergedAt": None}])
        self.latest(OREGON_LATEST, SEOUL_LATEST)
        result = self.run_bump()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.pushed_pins(), {"us-west-2": OREGON_LATEST, "ap-northeast-2": SEOUL_LATEST})
        self.assertEqual(len([call for call in self.calls("gh") if call.startswith("pr create")]), 1)

    def test_a_merged_pull_request_with_the_same_pins_does_not_block(self):
        self.latest(OREGON_PINNED, SEOUL_LATEST)
        self.run_bump()
        body = (self.fake_dir / "created-body").read_text()
        self.next_run()
        self.closed_prs([{"body": body, "mergedAt": "2026-12-05T00:00:00Z"}])
        result = self.run_bump()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(len([call for call in self.calls("gh") if call.startswith("pr create")]), 1)

    def test_a_value_that_is_not_an_ami_id_stops_before_any_write(self):
        self.latest(OREGON_LATEST, "ParameterNotFound")
        result = self.run_bump()
        self.assertEqual(result.returncode, 1)
        self.assertIn("not an AMI id", result.stderr)
        self.assertEqual(self.remote_branches(), ["main"])
        self.assertEqual(self.calls("gh"), [])
        self.assertEqual(json.loads((self.repo / PINS).read_text())["us-west-2"], OREGON_PINNED)


if __name__ == "__main__":
    unittest.main()
