import contextlib
import importlib.util
import io
import json
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[3]
COMPARE_PATH = REPO_ROOT / ".github" / "scripts" / "config-scan-compare.py"
BASELINE_DIR = REPO_ROOT / ".github" / "config-scan"


def load_compare():
    compare_spec = importlib.util.spec_from_file_location("config_scan_compare", COMPARE_PATH)
    compare_module = importlib.util.module_from_spec(compare_spec)
    compare_spec.loader.exec_module(compare_module)
    return compare_module


COMPARE = load_compare()

REDIS_DEPLOYMENT = "Deployment.danteplanner.redis-ratelimit"


class Workspace:
    """One temporary directory holding Checkov reports and baselines."""

    def __init__(self, root):
        self.root = Path(root)

    def scan(self, name, failed_checks, summary=None):
        report = {
            "results": {"failed_checks": [
                {"file_path": file_path, "resource": resource, "check_id": check_id}
                for file_path, resource, check_id in failed_checks
            ]},
            "summary": summary or {"parsing_errors": 0, "resource_count": 10},
        }
        (self.root / f"{name}.json").write_text(json.dumps(report))
        (self.root / f"{name}.err").write_text("")
        return [str(self.root / f"{name}.json"), str(self.root / f"{name}.err")]

    def baseline(self, name, entries):
        path = self.root / f"{name}.baseline.json"
        path.write_text(COMPARE.render_baseline(set(entries)))
        return path

    def run(self, update, inputs):
        arguments = ["true" if update else "false"]
        for input_name, baseline_path, scan_arguments in inputs:
            arguments += [input_name, str(baseline_path), *scan_arguments]
        stdout, stderr = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(stdout), contextlib.redirect_stderr(stderr):
            status = COMPARE.main(arguments)
        return status, stdout.getvalue().splitlines(), stderr.getvalue()


class ConfigScanCompareTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.workspace = Workspace(self.temporary.name)

    def tearDown(self):
        self.temporary.cleanup()

    def single(self, failed_checks, baseline_entries, update=False, summary=None):
        scan = self.workspace.scan("kubernetes", failed_checks, summary)
        baseline = self.workspace.baseline("kubernetes", baseline_entries)
        return (*self.workspace.run(update, [("kubernetes", baseline, scan)]), baseline)

    def test_a_scan_that_matches_its_baseline_passes(self):
        finding = ("/oregon.yaml", REDIS_DEPLOYMENT, "CKV_K8S_38")
        status, lines, _, _ = self.single([finding], [finding])
        self.assertEqual((status, lines), (0, ["kubernetes: ok - 1 baselined findings"]))

    def test_a_new_finding_fails_with_its_advice(self):
        status, lines, _, _ = self.single([("/oregon.yaml", "Pod.danteplanner.scan-probe", "CKV_K8S_19")], [])
        self.assertEqual(status, 1)
        self.assertEqual(lines[0], "NEW CKV_K8S_19 /oregon.yaml Pod.danteplanner.scan-probe")
        self.assertTrue(lines[1].startswith("NEW: fix the finding, or record it where it lives"))

    def test_a_fixed_finding_must_leave_the_baseline(self):
        status, lines, _, _ = self.single([], [("/oregon.yaml", REDIS_DEPLOYMENT, "CKV_K8S_38")])
        self.assertEqual(status, 1)
        self.assertEqual(lines, [
            "FIXED CKV_K8S_38 /oregon.yaml Deployment.danteplanner.redis-ratelimit",
            "FIXED: run .github/scripts/config-scan.sh --update to drop the fixed entries from the baselines",
        ])

    def test_a_renamed_resource_shows_as_new_plus_fixed_with_a_way_forward(self):
        status, lines, _, _ = self.single([("/oregon.yaml", f"{REDIS_DEPLOYMENT}-renamed", "CKV_K8S_38")],
                                          [("/oregon.yaml", REDIS_DEPLOYMENT, "CKV_K8S_38")])
        self.assertEqual(status, 1)
        self.assertIn("NEW CKV_K8S_38 /oregon.yaml Deployment.danteplanner.redis-ratelimit-renamed", lines)
        self.assertIn("FIXED CKV_K8S_38 /oregon.yaml Deployment.danteplanner.redis-ratelimit", lines)
        self.assertIn("MOVED: a renamed or moved resource shows as NEW plus FIXED; "
                      "rename its entries in the baseline file by hand in the same change", lines)

    def test_update_drops_a_fixed_entry_and_keeps_the_rest(self):
        kept = ("/oregon.yaml", "Pod.danteplanner.backend.app-backend", "CKV2_K8S_6")
        status, lines, _, baseline = self.single([kept], [kept, ("/oregon.yaml", REDIS_DEPLOYMENT, "CKV_K8S_38")], update=True)
        self.assertEqual((status, lines), (0, ["kubernetes: ok - 1 baselined findings"]))
        self.assertEqual(COMPARE.read_baseline(str(baseline)), {kept})

    def test_update_never_grows_a_baseline(self):
        status, lines, _, baseline = self.single([("/oregon.yaml", "Pod.danteplanner.scan-probe", "CKV_K8S_19")], [], update=True)
        self.assertEqual(status, 1)
        self.assertEqual(lines[-1], "--update changed nothing: it only removes entries")
        self.assertEqual(COMPARE.read_baseline(str(baseline)), set())

    def test_a_no_op_update_leaves_the_baseline_byte_identical(self):
        entries = [("/oregon.yaml", REDIS_DEPLOYMENT, "CKV_K8S_38"), ("/oregon.yaml", REDIS_DEPLOYMENT, "CKV_K8S_11"),
                   ("/chart-alloy.yaml", "Deployment.danteplanner.alloy", "CKV_K8S_15")]
        scan = self.workspace.scan("kubernetes", entries)
        baseline = self.workspace.baseline("kubernetes", entries)
        before = baseline.read_bytes()
        status, _, _ = self.workspace.run(True, [("kubernetes", baseline, scan)])
        self.assertEqual((status, baseline.read_bytes()), (0, before))

    def test_a_malformed_baseline_is_a_tool_failure_that_names_it(self):
        scan = self.workspace.scan("kubernetes", [])
        baseline = self.workspace.root / "kubernetes.baseline.json"
        baseline.write_text("{}\n")
        status, lines, stderr = self.workspace.run(False, [("kubernetes", baseline, scan)])
        self.assertEqual((status, lines), (2, []))
        self.assertIn(str(baseline), stderr)

    def test_a_scan_that_covered_nothing_is_a_tool_failure(self):
        for summary in ({"parsing_errors": 1, "resource_count": 10}, {"parsing_errors": 0, "resource_count": 0}):
            with self.subTest(summary=summary):
                self.tearDown()
                self.setUp()
                status, lines, stderr, _ = self.single([], [], summary=summary)
                self.assertEqual((status, lines), (2, []))
                self.assertIn("not a clean scan", stderr)

    def test_the_committed_baselines_are_in_the_form_update_writes(self):
        for input_name in ("terraform", "kubernetes"):
            with self.subTest(input=input_name):
                baseline_path = BASELINE_DIR / f"{input_name}.baseline.json"
                committed_text = baseline_path.read_text(encoding="utf-8")
                self.assertEqual(COMPARE.render_baseline(COMPARE.read_baseline(str(baseline_path))), committed_text)

    def test_the_committed_baseline_keys_carry_no_version_label(self):
        resources = {resource for _, resource, _ in COMPARE.read_baseline(str(BASELINE_DIR / "kubernetes.baseline.json"))}
        self.assertEqual([resource for resource in resources if "helm.sh/chart-" in resource
                          or "app.kubernetes.io/version-" in resource], [])


if __name__ == "__main__":
    unittest.main()
