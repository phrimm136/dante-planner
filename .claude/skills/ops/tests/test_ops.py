import contextlib
import datetime
import errno
import importlib
import importlib.machinery
import importlib.util
import inspect
import io
import json
import os
import re
import shutil
import signal
import subprocess
import sys
import tempfile
import textwrap
import types
import unittest
import unittest.mock
from pathlib import Path

SKILL_DIR = Path(__file__).resolve().parents[1]
REPO_ROOT = SKILL_DIR.parents[2]
FIXTURE_DIR = Path(__file__).resolve().parent / "fixtures"
CLI_FILE = SKILL_DIR / "bin" / "ops"
HOOK_FILE = REPO_ROOT / ".claude" / "hooks" / "ops-redirect.sh"

cli_loader = importlib.machinery.SourceFileLoader("ops_cli", str(CLI_FILE))
module_spec = importlib.util.spec_from_loader("ops_cli", cli_loader)
ops_entry = importlib.util.module_from_spec(module_spec)
sys.modules["ops_cli"] = ops_entry
cli_loader.exec_module(ops_entry)
MODULE_NAMES = ("paths", "redaction", "session", "series", "replica", "commands", "terraform", "hook")
MODULE_FILES = [SKILL_DIR / "lib" / "opscli" / f"{module_name}.py" for module_name in MODULE_NAMES]
ops_cli = types.SimpleNamespace(main=ops_entry.main)
for module_name in MODULE_NAMES:
    vars(ops_cli).update(vars(importlib.import_module(f"opscli.{module_name}")))

RUN_MOMENT = datetime.datetime(2026, 11, 9, 12, 30, 5)
STAMP_TEXT = "20261109-123005"
CLI_TEXT = ops_cli.CLI_PATH
EXPIRED_STDERR = ("\nError when retrieving token from sso: Token has expired and refresh failed\n")
S3_BACKEND_PATTERN = re.compile(r'^\s*backend\s+"s3"\s*\{', re.MULTILINE)


def stacks_without_s3_backend(repo_root):
    tracked_paths = subprocess.run(["git", "-C", str(repo_root), "ls-files", "--", "terraform"],
                                   capture_output=True, text=True, check=True).stdout.split()
    return [stack_name for stack_name in ops_cli.plan_stacks(repo_root)
            if not any(S3_BACKEND_PATTERN.search((repo_root / tracked_path).read_text(encoding="utf-8"))
                       for tracked_path in tracked_paths
                       if tracked_path.startswith(f"terraform/{stack_name}/") and tracked_path.count("/") == 2
                       and tracked_path.endswith(".tf"))]
PROFILE_ACCOUNTS = {"prod": "111122223333", "staging": "444455556666", "mgmt": "777788889999"}
UNMAPPED_ID = "999988887777"
FAKE_CONFIG_TEXT = "".join(f"[profile {profile_name}]\nsso_session = s\nsso_account_id = {account_id}\n\n"
                           for profile_name, account_id in PROFILE_ACCOUNTS.items())
FAKE_CONFIG_TEXT += "[profile prod-provisioner]\nsso_account_id = 111122223333\n\n"
START_URL = "https://d-0000000000.awsapps.com/start"
SSO_SESSION_TEXT = (f"[sso-session danteplanner]\nsso_start_url = {START_URL}\nsso_region = us-west-2\n"
                    "sso_registration_scopes = sso:account:access\n\n")
APPLY_CONFIG_TEXT = "[sso-session danteplanner-apply]\nsso_start_url = x\nsso_region = us-west-2\n\n" + "".join(
    f"[profile {profile_name}-apply]\nsso_session = danteplanner-apply\nsso_account_id = {account_id}\n"
    "sso_role_name = TerraformApply\n\n" for profile_name, account_id in PROFILE_ACCOUNTS.items())
BASE_CONFIG_TEXT = SSO_SESSION_TEXT + FAKE_CONFIG_TEXT
FAKE_CONFIG_TEXT = BASE_CONFIG_TEXT + APPLY_CONFIG_TEXT
PLAN_BYTES = b"tfplan zip bytes\x00\x01"
OREGON_HOST = "danteplanner-mysql.abc123.us-west-2.rds.amazonaws.com"
SEOUL_HOST = "danteplanner-mysql-seoul.def456.ap-northeast-2.rds.amazonaws.com"


def identity_json(account_id):
    return json.dumps({"Account": account_id, "Arn": f"arn:aws:sts::{account_id}:assumed-role/AdminRole/caller-x"})
TABLE_SCRIPTS = {one_spec.script_path for one_spec in ops_cli.DISPATCH_TABLE if one_spec.script_path}


def plugin_argv(local_port, remote_host, region_name):
    start_request = {"Target": "i-0abc", "DocumentName": "AWS-StartPortForwardingSessionToRemoteHost",
                     "Parameters": {"host": [remote_host], "portNumber": ["3306"], "localPortNumber": [local_port]}}
    return ("session-manager-plugin", "AWS_SSM_START_SESSION_RESPONSE", region_name, "StartSession", "",
            json.dumps(start_request), f"https://ssm.{region_name}.amazonaws.com")


class FakeEffects:
    def __init__(self, session_rows=None, docker_up=True, stream_exit=0, show_text="", process_list=(),
                 tool_paths=None, stream_text="script output\n", identity_accounts=None, stream_err=""):
        self.stream_text = stream_text
        self.stream_err = stream_err
        self.identity_accounts = identity_accounts or PROFILE_ACCOUNTS
        self.session_rows = session_rows or {}
        self.docker_up = docker_up
        self.stream_exit = stream_exit
        self.show_text = show_text
        self.process_list = list(process_list)
        self.tool_paths = {"session-manager-plugin": "/usr/bin/session-manager-plugin", "jq": "/usr/bin/jq"} \
            if tool_paths is None else tool_paths
        self.capture_calls = []
        self.stream_calls = []
        self.silenced_streams = []

    def run_captured(self, command_argv, child_env=None, work_dir=None, timeout_seconds=None):
        command_argv = list(command_argv)
        self.capture_calls.append((command_argv, child_env))
        if command_argv[:3] == ["aws", "sts", "get-caller-identity"]:
            profile_name = command_argv[command_argv.index("--profile") + 1]
            exit_code, stderr_text = self.session_rows.get(profile_name, (0, ""))
            identity_text = identity_json(self.identity_accounts.get(profile_name, UNMAPPED_ID))
            return subprocess.CompletedProcess(command_argv, exit_code, identity_text if exit_code == 0 else "",
                                               stderr_text)
        if command_argv[:2] == ["docker", "version"]:
            return subprocess.CompletedProcess(command_argv, 0 if self.docker_up else 1,
                                               "27.3.1\n" if self.docker_up else "",
                                               "" if self.docker_up else "Cannot connect to the Docker daemon at "
                                               "unix:///var/run/docker.sock. Is the docker daemon running?")
        if command_argv[:3] == ["docker", "image", "inspect"]:
            return subprocess.CompletedProcess(command_argv, 0, "sha256:abc\n", "")
        if "show" in command_argv:
            return subprocess.CompletedProcess(command_argv, 0, self.show_text, "")
        raise AssertionError(f"unexpected capture {command_argv}")

    def run_streamed(self, command_argv, child_env, work_dir, log_file, echo_output):
        self.stream_calls.append((tuple(command_argv), child_env, work_dir, echo_output))
        for one_arg in command_argv:
            if one_arg.startswith("-out="):
                Path(one_arg.split("=", 1)[1]).write_bytes(PLAN_BYTES)
        for text_chunk in (self.stream_err, self.stream_text):
            log_file.write(text_chunk)
            if echo_output:
                sys.stdout.write(text_chunk)
        return self.stream_exit

    def run_split(self, command_argv, child_env, work_dir):
        self.stream_calls.append((tuple(command_argv), child_env, work_dir, False))
        return subprocess.CompletedProcess(command_argv, self.stream_exit, self.stream_text, self.stream_err)

    def process_rows(self):
        return self.process_list

    def tool_path(self, tool_name):
        return self.tool_paths.get(tool_name, "")

    def silence_stream(self, stream_name):
        self.silenced_streams.append(stream_name)


class RepoCase(unittest.TestCase):
    def setUp(self):
        self.temp_handle = tempfile.TemporaryDirectory()
        self.repo_root = Path(self.temp_handle.name).resolve()
        (self.repo_root / ".claude" / "reports").mkdir(parents=True)
        (self.repo_root / "scripts" / "ops" / "lib").mkdir(parents=True)
        shutil.copy(REPO_ROOT / ops_cli.CONSTANTS_PATH, self.repo_root / ops_cli.CONSTANTS_PATH)
        for stack_name, backend_text in (("rds", 'terraform {\n  backend "s3" {}\n}\n'),
                                         ("oregon", '  backend "s3" {\n  }\n'),
                                         ("state-backend", 'terraform {\n  backend "s3" {}\n}\n'),
                                         ("registry", '# init -backend-config=../backend.management.hcl\n'
                                                      'terraform {\n  backend "s3" {}\n}\n'),
                                         ("log-archive", '# init -backend-config=../backend.log-archive.hcl\n'
                                                         'terraform {\n  backend "s3" {}\n}\n')):
            stack_dir = self.repo_root / "terraform" / stack_name
            stack_dir.mkdir(parents=True)
            (stack_dir / "versions.tf").write_text(backend_text)
            if stack_name in ("rds", "oregon"):
                (stack_dir / ".terraform").mkdir()
        (self.repo_root / "terraform" / "modules").mkdir()
        self.repo_paths = ops_cli.RepoPaths(self.repo_root, self.repo_root)
        self.log_dir = self.repo_root / ".claude" / "reports" / "logs"
        config_file = self.repo_root / "aws-config"
        config_file.write_text(FAKE_CONFIG_TEXT)
        self.env_patch = unittest.mock.patch.dict(os.environ, {"AWS_CONFIG_FILE": str(config_file)})
        self.env_patch.start()

    def tearDown(self):
        self.env_patch.stop()
        self.temp_handle.cleanup()

    def assert_no_ids(self, *checked_texts):
        for checked_text in checked_texts:
            for account_id in (*PROFILE_ACCOUNTS.values(), UNMAPPED_ID):
                self.assertNotIn(account_id, checked_text)

    def run_main(self, argv_words, fake_effects):
        out_buffer, err_buffer = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out_buffer), contextlib.redirect_stderr(err_buffer):
            exit_code = ops_cli.main(argv_words, fake_effects, str(self.repo_root), RUN_MOMENT, self.repo_paths)
        return exit_code, out_buffer.getvalue(), err_buffer.getvalue()

    def script_argv(self, script_path, *script_args):
        return (str(self.repo_root / script_path), *script_args)


class ParseTest(unittest.TestCase):
    def test_env_is_taken_anywhere_before_double_dash(self):
        self.assertEqual(ops_cli.parse_request(["sql", "SELECT 1", "--env", "staging"]).env_name, "staging")
        self.assertEqual(ops_cli.parse_request(["--env=staging", "logs", "q"]).env_name, "staging")
        self.assertEqual(ops_cli.parse_request(["logs", "q"]).env_name, "")
        self.assertEqual(ops_cli.parse_request(["--env", "mgmt", "whoami"]).env_name, "mgmt")

    def test_words_after_double_dash_stay_with_the_command(self):
        parsed_request = ops_cli.parse_request(["tf", "plan", "rds", "--", "--env", "x", "-var-file=a.tfvars"])
        self.assertEqual(parsed_request.env_name, "")
        self.assertEqual(parsed_request.command_words, ("tf", "plan", "rds", "--", "--env", "x", "-var-file=a.tfvars"))

    def test_unknown_env_names_the_valid_ones(self):
        with self.assertRaisesRegex(ops_cli.OpsError, "use one of prod, staging, mgmt"):
            ops_cli.parse_request(["--env", "log-archive", "whoami"])

    def test_help_flag_is_seen(self):
        self.assertTrue(ops_cli.parse_request(["help"]).wants_help)
        with self.assertRaisesRegex(ops_cli.OpsError, "run ops help"):
            ops_cli.parse_request(["--help"])

    def test_metrics_maps_flags_to_positionals(self):
        self.assertEqual(ops_cli.build_invocation(["metrics", "up"], "/").script_args, ("up",))
        self.assertEqual(ops_cli.build_invocation(["metrics", "up", "--step", "1m"], "/").script_args,
                         ("up", "", "1m"))
        self.assertEqual(ops_cli.build_invocation(["metrics", "up", "--since=6h", "--step", "1m"], "/").script_args,
                         ("up", "6h", "1m"))

    def test_logs_maps_since_limit_and_day(self):
        self.assertEqual(ops_cli.build_invocation(["logs", "{app=\"backend\"}", "--limit", "5"], "/").script_args,
                         ("{app=\"backend\"}", "", "5"))
        self.assertEqual(ops_cli.build_invocation(["logs", "--day", "2026-07-23", "q", "--limit", "9"], "/")
                         .script_args, ("--day", "2026-07-23", "q", "9"))

    def test_logs_refuses_day_with_since(self):
        with self.assertRaisesRegex(ops_cli.OpsError, "pass one"):
            ops_cli.build_invocation(["logs", "--day", "2026-07-23", "q", "--since", "1h"], "/")

    def test_bad_window_and_limit_values_are_refused(self):
        with self.assertRaisesRegex(ops_cli.OpsError, "--since takes a window"):
            ops_cli.build_invocation(["metrics", "up", "--since", "yesterday"], "/")
        with self.assertRaisesRegex(ops_cli.OpsError, "--limit takes a positive whole number"):
            ops_cli.build_invocation(["logs", "q", "--limit", "0"], "/")
        with self.assertRaisesRegex(ops_cli.OpsError, "--day takes a date"):
            ops_cli.build_invocation(["logs", "--day", "23/07", "q"], "/")

    def test_sql_takes_a_statement_or_a_file_and_a_site(self):
        self.assertEqual(ops_cli.build_invocation(["sql", "SELECT 1", "--site", "seoul"], "/").script_args,
                         ("SELECT 1", "seoul"))
        with tempfile.TemporaryDirectory() as caller_dir:
            Path(caller_dir, "q.sql").write_text("SELECT 1;\n")
            file_invocation = ops_cli.build_invocation(["sql", "-f", "q.sql"], caller_dir)
            self.assertEqual(file_invocation.script_args, ("-f", str(Path(caller_dir, "q.sql").resolve())))
            with self.assertRaisesRegex(ops_cli.OpsError, "no SQL file at"):
                ops_cli.build_invocation(["sql", "-f", "missing.sql"], caller_dir)
        with self.assertRaisesRegex(ops_cli.OpsError, "--site takes oregon or seoul"):
            ops_cli.build_invocation(["sql", "SELECT 1", "--site", "tokyo"], "/")

    def test_tunnel_needs_a_session_only_to_start(self):
        self.assertTrue(ops_cli.build_invocation(["tunnel", "start"], "/").needs_session)
        self.assertFalse(ops_cli.build_invocation(["tunnel", "status", "--site", "seoul"], "/").needs_session)
        self.assertEqual(ops_cli.build_invocation(["tunnel", "stop", "--site", "seoul"], "/").script_args,
                         ("stop", "seoul"))
        with self.assertRaisesRegex(ops_cli.OpsError, "mode is one of start, stop, status"):
            ops_cli.build_invocation(["tunnel", "restart"], "/")

    def test_replica_takes_only_restart(self):
        self.assertEqual(ops_cli.build_invocation(["replica", "restart"], "/").tunnel_site, "seoul")
        for arg_words in (["replica"], ["replica", "start"], ["replica", "restart", "--site", "oregon"]):
            with self.assertRaisesRegex(ops_cli.OpsError, "ops replica takes only restart"):
                ops_cli.build_invocation(arg_words, "/")

    def test_unknown_command_points_at_list(self):
        with self.assertRaisesRegex(ops_cli.OpsError, "run ops list"):
            ops_cli.build_invocation(["restart-redis"], "/")


class DispatchTest(unittest.TestCase):
    def test_the_dispatch_table_is_the_read_and_plan_set_and_one_apply(self):
        command_classes = [
            ("metrics", "scripts/ops/access/metrics-query.sh", "read"),
            ("logs", "scripts/ops/access/logs-query.sh", "read"),
            ("sql", "scripts/ops/access/rds-query.sh", "read"),
            ("tunnel", "scripts/ops/access/rds-tunnel.sh", "read"),
            ("verify db", "scripts/ops/access/db-observability-check.sh", "read"),
            ("verify fleet", "scripts/ops/fleet-verify.sh", "read"),
            ("verify rules", "scripts/ops/access/metrics-query.sh", "read"),
            ("nodes", "scripts/ops/access/fleet-nodes.sh", "read"),
            ("bootlog", "scripts/ops/access/boot-log.sh", "read"),
            ("app", "scripts/ops/access/argocd-app.sh", "read"),
            ("replica restart", "scripts/ops/access/rds-replica-restart.sh", "apply"),
            ("tf plan", "scripts/ops/terraform-run.sh", "plan"),
            ("tf apply", "scripts/ops/terraform-run.sh", "apply"),
            ("whoami", "", "read"),
            ("doctor", "", "read"),
            ("list", "", "read"),
        ]
        self.assertEqual([(one_spec.command_name, one_spec.script_path) for one_spec in ops_cli.DISPATCH_TABLE],
                         [(command_name, script_path) for command_name, script_path, _ in command_classes],
                         "a new ops command must be classified read, plan or apply in command_classes here; "
                         "an apply also needs the hook to refuse it from the Bash tool")
        self.assertEqual([command_name for command_name, _, class_name in command_classes if class_name == "apply"],
                         [" ".join(command_words) for command_words in ops_cli.USER_ONLY_COMMANDS])

    def test_list_says_the_user_runs_apply_and_the_hook_refuses_it(self):
        list_text = "\n".join(ops_cli.list_lines())
        apply_row = next(one_line for one_line in ops_cli.list_lines() if one_line.startswith("ops tf apply"))
        self.assertTrue(apply_row.startswith("ops tf apply <plan file>"))
        self.assertIn("you run it with !, and the hook refuses every form of it that it can see", apply_row)
        self.assertIn("ops tf plan <stack> [--expect <address>]...", list_text)

    def test_help_says_the_hook_is_not_a_sandbox_and_names_the_known_cost(self):
        self.assertIn("is not a sandbox", ops_cli.USAGE_TEXT)
        self.assertIn("put the pattern in a file (rg -f <file>)", ops_cli.USAGE_TEXT)
        self.assertNotIn("never applies", ops_cli.USAGE_TEXT)

    def test_every_invocation_runs_a_script_from_the_table(self):
        for command_words in (["metrics", "up"], ["logs", "q"], ["sql", "SELECT 1"], ["tunnel", "status"],
                              ["verify", "db"], ["verify", "fleet"], ["verify", "fleet", "--site", "seoul"],
                              ["replica", "restart"]):
            self.assertIn(ops_cli.build_invocation(command_words, "/").command_spec.script_path, TABLE_SCRIPTS)

    def test_fleet_verify_passes_the_site_and_never_fetches_the_kubeconfig(self):
        self.assertEqual(ops_cli.build_invocation(["verify", "fleet"], "/").script_args, ("oregon",))
        seoul_invocation = ops_cli.build_invocation(["verify", "fleet", "--site", "seoul"], "/")
        self.assertEqual((seoul_invocation.script_args, seoul_invocation.log_parts),
                         (("seoul",), ("verify", "fleet", "seoul")))
        with self.assertRaisesRegex(ops_cli.OpsError, "unknown option --kubeconfig"):
            ops_cli.build_invocation(["verify", "fleet", "--kubeconfig"], "/")
        with self.assertRaisesRegex(ops_cli.OpsError, "--site takes oregon or seoul"):
            ops_cli.build_invocation(["verify", "fleet", "--site", "tokyo"], "/")
        with self.assertRaisesRegex(ops_cli.OpsError, "takes only --site, not 'seoul'"):
            ops_cli.build_invocation(["verify", "fleet", "seoul"], "/")
        with self.assertRaisesRegex(ops_cli.OpsError, "ops verify db: takes no arguments"):
            ops_cli.build_invocation(["verify", "db", "--site", "seoul"], "/")

    def test_verify_oregon_is_gone(self):
        with self.assertRaisesRegex(ops_cli.OpsError, "ops verify takes one of db, fleet"):
            ops_cli.build_invocation(["verify", "oregon"], "/")

    def test_list_names_every_table_command(self):
        list_text = "\n".join(ops_cli.list_lines())
        for one_spec in ops_cli.DISPATCH_TABLE:
            self.assertIn(f"ops {one_spec.command_name}", list_text)


class RunTest(RepoCase):
    def test_a_metrics_read_runs_the_script_with_the_prod_profile_and_logs(self):
        fake_effects = FakeEffects(stream_exit=3)
        exit_code, _, err_text = self.run_main(["metrics", "up", "--since", "1h"], fake_effects)
        self.assertEqual(exit_code, 3)
        command_argv, child_env, work_dir, echo_output = fake_effects.stream_calls[0]
        self.assertEqual(command_argv, self.script_argv(ops_cli.METRICS_SCRIPT, "up", "1h"))
        self.assertEqual(child_env["AWS_PROFILE"], "prod")
        self.assertEqual(work_dir, self.repo_root)
        self.assertTrue(echo_output)
        log_path = self.log_dir / f"ops-metrics-{STAMP_TEXT}.log"
        log_text = log_path.read_text()
        self.assertIn("# ops: env AWS_PROFILE=prod", log_text)
        self.assertIn("script output", log_text)
        self.assertIn("# ops: exit 3", log_text)
        self.assertIn(f"log {log_path}", err_text)

    def test_staging_selection_reaches_the_script(self):
        fake_effects = FakeEffects()
        self.run_main(["sql", "SELECT 1", "--env", "staging"], fake_effects)
        command_argv, child_env, _, _ = fake_effects.stream_calls[0]
        self.assertEqual(command_argv, self.script_argv(ops_cli.SQL_SCRIPT, "SELECT 1"))
        self.assertEqual(child_env["AWS_PROFILE"], "staging")
        self.assertIn(["aws", "sts", "get-caller-identity", "--output", "json", "--profile", "staging"],
                      [capture_argv for capture_argv, _ in fake_effects.capture_calls])

    def test_sql_without_docker_says_to_start_it(self):
        fake_effects = FakeEffects(docker_up=False)
        with self.assertRaisesRegex(ops_cli.OpsError, "start Docker"):
            self.run_main(["sql", "SELECT 1"], fake_effects)
        self.assertEqual(fake_effects.stream_calls, [])

    def test_an_expired_session_stops_every_aws_command_before_the_script(self):
        for argv_words in (["metrics", "up"], ["logs", "q"], ["sql", "SELECT 1"], ["tunnel", "start"],
                           ["verify", "db"], ["verify", "fleet"], ["tf", "plan", "rds"], ["whoami"],
                           ["replica", "restart"]):
            profile_name = "prod-apply" if argv_words[0] == "replica" else "prod"
            fake_effects = FakeEffects(session_rows={profile_name: (255, EXPIRED_STDERR)})
            with self.assertRaisesRegex(ops_cli.OpsError, f"profile '{profile_name}' has expired; run: aws sso login "
                                                          f"--sso-session danteplanner"):
                self.run_main(argv_words, fake_effects)
            self.assertEqual(fake_effects.stream_calls, [], argv_words)

    def test_verify_fleet_needs_the_site_stack_initialized(self):
        (self.repo_root / "terraform" / "oregon" / ".terraform").rmdir()
        fake_effects = FakeEffects()
        with self.assertRaisesRegex(ops_cli.OpsError, "terraform/oregon is not initialized"):
            self.run_main(["verify", "fleet"], fake_effects)
        self.assertEqual(fake_effects.stream_calls, [])
        with unittest.mock.patch.dict(os.environ, {"CP_INSTANCE_ID": "i-0abc"}):
            self.run_main(["verify", "fleet"], fake_effects)
        self.assertEqual(fake_effects.stream_calls[0][0], self.script_argv(ops_cli.FLEET_VERIFY_SCRIPT, "oregon"))

    def test_verify_fleet_seoul_needs_the_seoul_stack_initialized(self):
        seoul_dir = self.repo_root / "terraform" / "seoul"
        seoul_dir.mkdir()
        (seoul_dir / "versions.tf").write_text('terraform {\n  backend "s3" {}\n}\n')
        fake_effects = FakeEffects()
        with self.assertRaisesRegex(ops_cli.OpsError, "terraform/seoul is not initialized"):
            self.run_main(["verify", "fleet", "--site", "seoul"], fake_effects)
        (seoul_dir / ".terraform").mkdir()
        self.run_main(["verify", "fleet", "--site", "seoul"], fake_effects)
        self.assertEqual(fake_effects.stream_calls[0][0], self.script_argv(ops_cli.FLEET_VERIFY_SCRIPT, "seoul"))
        self.assertTrue((self.log_dir / f"ops-verify-fleet-seoul-{STAMP_TEXT}.log").is_file())

    def test_tunnel_status_runs_without_a_session(self):
        fake_effects = FakeEffects(session_rows={"prod": (255, EXPIRED_STDERR)}, stream_exit=1)
        exit_code, _, _ = self.run_main(["tunnel", "status"], fake_effects)
        self.assertEqual(exit_code, 1)
        self.assertEqual(fake_effects.capture_calls, [])
        self.assertTrue((self.log_dir / f"ops-tunnel-status-{STAMP_TEXT}.log").is_file())

    def test_other_session_failures_name_a_retry(self):
        fake_effects = FakeEffects(session_rows={"prod": (255, "Could not connect to the endpoint URL")})
        with self.assertRaisesRegex(ops_cli.OpsError, "retry with aws sts get-caller-identity --profile prod"):
            self.run_main(["logs", "q"], fake_effects)

    def test_whoami_prints_the_identity(self):
        exit_code, out_text, _ = self.run_main(["whoami", "--env", "staging"], FakeEffects())
        self.assertEqual(exit_code, 0)
        self.assertIn("profile staging: account <account:staging> as caller-x", out_text)
        self.assertTrue((self.log_dir / f"ops-whoami-{STAMP_TEXT}.log").is_file())

    def test_whoami_hides_the_account(self):
        exit_code, out_text, err_text = self.run_main(["whoami"], FakeEffects())
        log_text = (self.log_dir / f"ops-whoami-{STAMP_TEXT}.log").read_text()
        self.assertEqual(exit_code, 0)
        self.assertIn("<account:prod>", out_text)
        self.assertIn("<account:prod>", log_text)
        self.assert_no_ids(out_text, err_text, log_text)

    def test_an_unmapped_account_prints_no_number(self):
        _, out_text, _ = self.run_main(["whoami"], FakeEffects(identity_accounts={"prod": UNMAPPED_ID}))
        self.assertIn("profile prod: account <account> as caller-x", out_text)
        self.assert_no_ids(out_text, (self.log_dir / f"ops-whoami-{STAMP_TEXT}.log").read_text())

    def test_streamed_script_output_is_redacted_on_stdout_and_in_the_log(self):
        stream_text = (f"owner {PROFILE_ACCOUNTS['prod']} role arn:aws:iam::{UNMAPPED_ID}:role/q "
                       f"bucket arn:aws:s3:::x-{PROFILE_ACCOUNTS['staging']}\n")
        _, out_text, err_text = self.run_main(["metrics", "up"], FakeEffects(stream_text=stream_text))
        log_text = (self.log_dir / f"ops-metrics-{STAMP_TEXT}.log").read_text()
        for checked_text in (out_text, log_text):
            self.assertIn("owner <account:prod> role arn:aws:iam::<account>:role/q bucket "
                          "arn:aws:s3:::x-<account:staging>", checked_text)
        self.assert_no_ids(out_text, err_text, log_text)

    def test_the_plan_text_in_the_log_is_redacted(self):
        stream_text = f"credentials resolve to {PROFILE_ACCOUNTS['prod']}\n"
        fake_effects = FakeEffects(stream_text=stream_text, stream_exit=1)
        _, out_text, err_text = self.run_main(["tf", "plan", "rds"], fake_effects)
        log_text = (self.log_dir / f"ops-tf-rds-{STAMP_TEXT}.log").read_text()
        self.assertIn("credentials resolve to <account:prod>", log_text)
        self.assertIn("credentials resolve to <account:prod>", err_text)
        self.assert_no_ids(out_text, err_text, log_text)

    def test_a_shared_id_maps_to_the_ops_profile(self):
        self.assertEqual(ops_cli.config_accounts(ops_cli.aws_config_path())[PROFILE_ACCOUNTS["prod"]], "prod")

    def test_no_config_file_redacts_only_arns(self):
        with unittest.mock.patch.dict(os.environ, {"AWS_CONFIG_FILE": str(self.repo_root / "absent")}):
            self.assertEqual(ops_cli.redact_text(f"{UNMAPPED_ID} arn:aws:iam::{UNMAPPED_ID}:role/q"),
                             f"{UNMAPPED_ID} arn:aws:iam::<account>:role/q")

    def test_sql_refuses_a_tunnel_open_to_another_site(self):
        fake_effects = FakeEffects(process_list=[(4242, plugin_argv("3306", OREGON_HOST, "us-west-2"))])
        with self.assertRaises(ops_cli.OpsError) as raised_error:
            self.run_main(["sql", "SELECT 1", "--site", "seoul"], fake_effects)
        self.assertIn("open to oregon", str(raised_error.exception))
        self.assertIn(f"{CLI_TEXT} tunnel stop", str(raised_error.exception))
        self.assertEqual(fake_effects.stream_calls, [])

    def test_sql_runs_with_no_tunnel_or_one_open_to_its_site(self):
        for process_list in ([], [(4242, plugin_argv("3306", SEOUL_HOST, "ap-northeast-2"))],
                             [(4243, plugin_argv("3307", OREGON_HOST, "us-west-2"))]):
            with self.subTest(process_list=process_list):
                fake_effects = FakeEffects(process_list=process_list)
                exit_code, _, _ = self.run_main(["sql", "SELECT 1", "--site", "seoul"], fake_effects)
                self.assertEqual(exit_code, 0)
                self.assertEqual(fake_effects.stream_calls[0][0],
                                 self.script_argv(ops_cli.SQL_SCRIPT, "SELECT 1", "seoul"))

    def test_the_tunnel_port_variable_picks_the_tunnel_that_is_checked(self):
        fake_effects = FakeEffects(process_list=[(4243, plugin_argv("3307", OREGON_HOST, "us-west-2"))])
        with unittest.mock.patch.dict(os.environ, {"RDS_TUNNEL_PORT": "3307"}):
            with self.assertRaisesRegex(ops_cli.OpsError, "127.0.0.1:3307 is open to oregon, not seoul"):
                self.run_main(["sql", "SELECT 1", "--site", "seoul"], fake_effects)

    def test_sql_without_a_site_and_tunnel_start_refuse_a_tunnel_to_another_site(self):
        for argv_words in (["sql", "SELECT 1"], ["tunnel", "start"]):
            fake_effects = FakeEffects(process_list=[(4242, plugin_argv("3306", SEOUL_HOST, "ap-northeast-2"))])
            with self.assertRaisesRegex(ops_cli.OpsError, "open to seoul, not oregon"):
                self.run_main(argv_words, fake_effects)
            self.assertEqual(fake_effects.stream_calls, [], argv_words)

    def test_a_tunnel_to_no_site_names_its_host(self):
        other_host = "danteplanner-mysql.abc123.eu-west-1.rds.amazonaws.com"
        fake_effects = FakeEffects(process_list=[(4242, plugin_argv("3306", other_host, "eu-west-1"))])
        with self.assertRaisesRegex(ops_cli.OpsError, f"open to {other_host}, no site's database, not oregon"):
            self.run_main(["sql", "SELECT 1"], fake_effects)

    def test_log_names_never_collide(self):
        self.log_dir.mkdir(parents=True)
        (self.log_dir / f"ops-logs-{STAMP_TEXT}.log").write_text("")
        self.run_main(["logs", "q"], FakeEffects())
        self.assertTrue((self.log_dir / f"ops-logs-{STAMP_TEXT}-2.log").is_file())

    def test_two_claims_in_the_same_second_before_either_writes_get_two_files(self):
        first_path = ops_cli.claim_log_path(self.log_dir, ("logs",), RUN_MOMENT)
        second_path = ops_cli.claim_log_path(self.log_dir, ("logs",), RUN_MOMENT)
        self.assertEqual((first_path.name, second_path.name),
                         (f"ops-logs-{STAMP_TEXT}.log", f"ops-logs-{STAMP_TEXT}-2.log"))
        self.assertTrue(first_path.is_file() and second_path.is_file())

    def test_a_claim_skips_a_stem_whose_sibling_file_exists(self):
        self.log_dir.mkdir(parents=True)
        (self.log_dir / f"ops-tf-rds-{STAMP_TEXT}.plan").write_text("")
        claimed_path = ops_cli.claim_log_path(self.log_dir, ("tf", "rds"), RUN_MOMENT, (".plan",))
        self.assertEqual(claimed_path.name, f"ops-tf-rds-{STAMP_TEXT}-2.log")


class FleetReadTest(RepoCase):

    def test_many_claims_in_one_second_do_not_reprobe_the_names_already_taken(self):
        create_attempts = []
        real_open = Path.open

        def counted_open(opened_path, *open_args, **open_kwargs):
            if open_args[:1] == ("x",):
                create_attempts.append(opened_path.name)
            return real_open(opened_path, *open_args, **open_kwargs)

        with unittest.mock.patch.object(Path, "open", counted_open):
            claimed_names = [ops_cli.claim_log_path(self.log_dir, ("logs",), RUN_MOMENT).name for _ in range(200)]
        self.assertEqual(len(set(claimed_names)), 200)
        self.assertLessEqual(len(create_attempts), 2 * 200)

    def test_nodes_and_app_pass_the_site_and_need_its_stack_initialized(self):
        for command_name, script_path in (("nodes", ops_cli.NODES_SCRIPT), ("app", ops_cli.APP_SCRIPT)):
            with self.subTest(command_name=command_name):
                fake_effects = FakeEffects(stream_exit=4)
                exit_code, _, _ = self.run_main([command_name], fake_effects)
                self.assertEqual(exit_code, 4)
                self.assertEqual(fake_effects.stream_calls[0][0], self.script_argv(script_path, "oregon"))
                with self.assertRaisesRegex(ops_cli.OpsError, "terraform/seoul is not initialized"):
                    self.run_main([command_name, "--site", "seoul"], FakeEffects())
                with self.assertRaisesRegex(ops_cli.OpsError, f"ops {command_name}: takes only --site, not 'x'"):
                    self.run_main([command_name, "x"], FakeEffects())

    def test_bootlog_refuses_an_id_that_is_not_i_and_hex(self):
        for instance_id in ("i-0xyz", "0abc", "i-", "i-0abc;id", "i-0abc\n", "I-0abc"):
            with self.subTest(instance_id=instance_id):
                fake_effects = FakeEffects()
                with self.assertRaisesRegex(ops_cli.OpsError, "<instance-id> is i- and hex digits"):
                    self.run_main(["bootlog", instance_id], fake_effects)
                self.assertEqual(fake_effects.stream_calls, [])

    def test_bootlog_prints_and_logs_only_the_tail(self):
        stream_text = "".join(f"line {line_number}\n" for line_number in range(100))
        for extra_words, first_line in ((), "line 40"), (("--lines", "2", "--site", "seoul"), "line 98"):
            with self.subTest(extra_words=extra_words):
                for stale_file in self.log_dir.glob("*"):
                    stale_file.unlink()
                fake_effects = FakeEffects(stream_text=stream_text)
                exit_code, out_text, _ = self.run_main(["bootlog", "i-0abc", *extra_words], fake_effects)
                self.assertEqual((exit_code, out_text.splitlines()[0]), (0, first_line))
                self.assertEqual(out_text.splitlines()[-1], "line 99")
                self.assertFalse(fake_effects.stream_calls[0][3])
                log_text = (self.log_dir / f"ops-bootlog-i-0abc-{STAMP_TEXT}.log").read_text()
                self.assertIn(out_text, log_text)
                self.assertNotIn("line 0\n", log_text)
        self.assertEqual(fake_effects.stream_calls[0][0][1:], ("i-0abc", "seoul"))
        with self.assertRaisesRegex(ops_cli.OpsError, "--lines takes a positive whole number"):
            self.run_main(["bootlog", "i-0abc", "--lines", "0"], FakeEffects())

    def test_metrics_names_reaches_the_script(self):
        self.assertEqual(ops_cli.build_invocation(["metrics", "up", "--names", "--step", "1m"], "/").script_args,
                         ("--names", "up", "", "1m"))


JOIN_TOKENS = ("K10" + "a1b2c3d4" * 8 + "::server:" + "0f9e8d7c" * 4, "Zx81" * 12)
IMDS_TOKEN = "AQAEA" + "Nq7-_x" * 8 + "=="
SSH_BLOCK = ("-----BEGIN SSH HOST KEY KEYS-----", "ecdsa-sha2-nistp256 AAAAE2" + "Vj" * 20 + " root@ip",
             "-----END SSH HOST KEY KEYS-----")
PRIVATE_BLOCK = ("-----BEGIN RSA " + "PRIVATE KEY-----", "MIIE" + "pQIB" * 15, "-----END RSA " + "PRIVATE KEY-----")


FIRST_LINE_NOTICE = "<first line dropped: the console buffer may start inside a secret>"


def unclosed_notice(line_count):
    return f"<redacted key block never closed: {line_count} lines hidden>"


def text_pieces(secret_text):
    return {secret_text[start_index:start_index + 16] for start_index in range(len(secret_text) - 15)}


def boot_trace(join_token, work_dir):
    # Pet nodes keep the boot script they were built with, and the older one prints the join token
    # in its trace; these are its token and install steps.
    fixture_text = (Path(__file__).parent / "fixtures" / "pet-node-boot.sh.tftpl").read_text()
    script_text = "set -euxo pipefail\nCPV=/cpv\n" + fixture_text
    for template_text, value_text in (("${region}", "us-west-2"), ("${token_param}", "/p/token"),
                                      ("${k3s_version}", "v1"), ("${server_url}", "https://10.0.0.1:6443"),
                                      ("${node_label}", "role=app"), ("/etc/k3s-token", f"{work_dir}/k3s-token")):
        script_text = script_text.replace(template_text, value_text)
    fake_bin = Path(work_dir) / "bin"
    fake_bin.mkdir()
    for tool_name, tool_text in (("aws", f"echo '{join_token}'"),
                                 ("curl", f"case \"$*\" in *PUT*) echo '{IMDS_TOKEN}';; *get.k3s*) echo true;; esac")):
        (fake_bin / tool_name).write_text(f"#!/bin/sh\n{tool_text}\n")
        (fake_bin / tool_name).chmod(0o755)
    trace_run = subprocess.run(["bash", "-c", script_text], capture_output=True, text=True,
                               env={**os.environ, "PATH": f"{fake_bin}:{os.environ['PATH']}"})
    assert trace_run.returncode == 0, trace_run.stderr
    return [f"[   31.{line_index:06d}] cloud-init[1893]: {text_line}"
            for line_index, text_line in enumerate(trace_run.stderr.splitlines())]


class BootRedactionTest(RepoCase):
    def console_texts(self, console_text, *extra_words):
        for stale_file in self.log_dir.glob("*"):
            stale_file.unlink()
        _, out_text, err_text = self.run_main(["bootlog", "i-0abc", *extra_words],
                                              FakeEffects(stream_text=console_text))
        return out_text, err_text, (self.log_dir / f"ops-bootlog-i-0abc-{STAMP_TEXT}.log").read_text()

    def bootlog_texts(self, console_lines, *extra_words):
        return self.console_texts("\n".join(["cut line", *console_lines]) + "\n", *extra_words)

    def assert_hidden(self, shown_texts, secret_texts):
        for shown_text in shown_texts:
            for secret_text in secret_texts:
                self.assertNotIn(secret_text, shown_text)

    def test_no_token_of_a_real_trace_reaches_the_terminal_or_the_log_at_any_tail_length(self):
        for join_token in JOIN_TOKENS:
            with tempfile.TemporaryDirectory() as work_dir:
                trace_lines = boot_trace(join_token, work_dir)
            trace_text = "\n".join(trace_lines)
            self.assertIn(f"+ TOKEN={join_token}", trace_text)
            self.assertIn(f"+ echo {join_token}", trace_text)
            self.assertIn(f"K3S_TOKEN={join_token}", trace_text)
            self.assertIn(f"X-aws-ec2-metadata-token: {IMDS_TOKEN}", trace_text)
            for tail_count in range(1, len(trace_lines) + 1):
                shown_texts = self.bootlog_texts(trace_lines, "--lines", str(tail_count))
                self.assert_hidden(shown_texts, (join_token, join_token[:12], IMDS_TOKEN))
            self.assertIn("+ TOKEN=<redacted>", shown_texts[0])
            for cut_offset in range(len(trace_text)):
                self.assert_hidden(self.console_texts(trace_text[cut_offset:] + "\n", "--lines", "5000"),
                                   text_pieces(join_token) | text_pieces(IMDS_TOKEN))

    def test_no_piece_of_a_token_is_shown_when_the_buffer_is_cut_at_any_byte(self):
        join_token = JOIN_TOKENS[0]
        console_text = f"+ TOKEN={join_token}\n+ K3S_TOKEN={join_token}\nafter\n"
        for cut_offset in range(console_text.index("after")):
            shown_texts = self.console_texts(console_text[cut_offset:])
            self.assert_hidden(shown_texts, text_pieces(join_token))
            self.assertEqual(shown_texts[0].splitlines()[0], FIRST_LINE_NOTICE)
            self.assertEqual(shown_texts[0].splitlines()[-1], "after")
            self.assertIn(shown_texts[0], shown_texts[2])

    def test_the_dropped_first_line_still_teaches_its_whole_token_and_opens_its_key_block(self):
        shown_texts = self.console_texts(f"+ TOKEN={JOIN_TOKENS[1]}\nbare {JOIN_TOKENS[1]}\n")
        self.assertEqual(shown_texts[0], f"{FIRST_LINE_NOTICE}\nbare <redacted>\n")
        shown_texts = self.console_texts("\n".join([*PRIVATE_BLOCK, "after"]) + "\n")
        self.assert_hidden(shown_texts, text_pieces(PRIVATE_BLOCK[1]))
        self.assertTrue(shown_texts[0].endswith("\nafter\n"))
        shown_texts = self.console_texts("\n".join(PRIVATE_BLOCK[:2]) + "\n")
        self.assert_hidden(shown_texts, text_pieces(PRIVATE_BLOCK[1]))
        self.assertIn("never closed", shown_texts[0])

    def test_the_first_line_ends_at_a_newline_only_and_an_empty_console_says_nothing(self):
        shown_texts = self.console_texts(f"tail\x0b{JOIN_TOKENS[1]}\x0c{JOIN_TOKENS[1]}\nafter\n")
        self.assertEqual(shown_texts[0], f"{FIRST_LINE_NOTICE}\nafter\n")
        self.assertEqual(self.console_texts(JOIN_TOKENS[1])[0], f"{FIRST_LINE_NOTICE}\n")
        self.assertEqual(self.console_texts("")[0], "")

    def test_a_buffer_cut_inside_a_key_marker_shows_no_body_line(self):
        begin_line, body_line, end_line = PRIVATE_BLOCK
        for cut_offset in range(1, len(begin_line) + 1):
            shown_texts = self.console_texts("\n".join([begin_line[cut_offset:], body_line, end_line, "after"]) + "\n")
            self.assert_hidden(shown_texts, text_pieces(body_line))
            self.assertTrue(shown_texts[0].endswith("\nafter\n"))
        for cut_offset in range(len(end_line) + 1):
            shown_texts = self.console_texts("\n".join([end_line[cut_offset:], "middle", "after"]) + "\n")
            self.assertEqual(shown_texts[0], f"{FIRST_LINE_NOTICE}\nmiddle\nafter\n")

    def test_each_token_form_is_hidden_without_an_earlier_assignment(self):
        for join_token in JOIN_TOKENS:
            with tempfile.TemporaryDirectory() as work_dir:
                echo_lines = [one_line for one_line in boot_trace(join_token, work_dir) if "+ echo " in one_line]
            self.assertTrue(echo_lines)
            self.assert_hidden(self.bootlog_texts(echo_lines), (join_token,))
        for console_line in ("+ TOKEN=short1", "+ K3S_TOKEN='short1 x'", f"joined with {JOIN_TOKENS[0]}",
                             "-H 'X-aws-ec2-metadata-token: short1'", "ssh-ed25519 AAAAshort1 root@ip"):
            with self.subTest(console_line=console_line):
                self.assert_hidden(self.bootlog_texts([console_line]), ("short1", JOIN_TOKENS[0]))

    def test_key_blocks_are_hidden_also_when_the_output_starts_inside_one(self):
        for key_block in (SSH_BLOCK, PRIVATE_BLOCK):
            console_lines = ["before", *key_block, "after"]
            for tail_count in range(1, 6):
                shown_texts = self.bootlog_texts(console_lines, "--lines", str(tail_count))
                self.assert_hidden(shown_texts, (key_block[1][:30],))
                self.assertIn("after", shown_texts[0])
            self.assert_hidden(self.bootlog_texts(console_lines[2:]), (key_block[1][:30],))

    def stream_texts(self, stream_text):
        for stale_file in self.log_dir.glob("*"):
            stale_file.unlink()
        fake_effects = FakeEffects(stream_text=stream_text, stream_exit=3)
        exit_code, out_text, err_text = self.run_main(["metrics", "up"], fake_effects)
        self.assertEqual(exit_code, 3)
        self.assertNotIn("never closed", err_text)
        return out_text, (self.log_dir / f"ops-metrics-{STAMP_TEXT}.log").read_text()

    def test_an_unclosed_key_block_is_left_at_the_bound_and_announced(self):
        body_lines = [f"body {line_number:03d}" for line_number in range(1, 301)]
        hidden_count = ops_cli.KEY_BLOCK_MAX_LINES + 1
        for shown_text in self.stream_texts("\n".join([PRIVATE_BLOCK[0], *body_lines]) + "\n"):
            self.assertIn(f"<redacted key block>\n{unclosed_notice(hidden_count)}\nbody 129\nbody 130\n", shown_text)
            self.assertIn("body 300\n", shown_text)
            self.assertNotIn("body 128", shown_text)
            self.assertEqual(shown_text.count("never closed"), 1)

    def test_an_output_that_ends_inside_a_key_block_is_announced_on_stdout_and_in_the_log(self):
        out_text, log_text = self.stream_texts("\n".join(["before", PRIVATE_BLOCK[0], "one", "two", "three"]) + "\n")
        self.assertEqual(out_text, f"before\n<redacted key block>\n{unclosed_notice(4)}\n")
        self.assertTrue(log_text.endswith(
            f"before\n<redacted key block>\n{unclosed_notice(4)}\n\n# ops: exit 3\n"), log_text)
        self.assertNotIn("three", log_text)
        self.assertEqual(ops_cli.redact_text(f"{PRIVATE_BLOCK[0]} one\ntwo"),
                         f"<redacted key block>\n{unclosed_notice(2)}\n")
        err_buffer = io.StringIO()
        with contextlib.redirect_stderr(err_buffer), ops_cli.redacted_streams():
            print(PRIVATE_BLOCK[0], file=sys.stderr)
        self.assertEqual(err_buffer.getvalue(), f"<redacted key block>\n{unclosed_notice(1)}\n")

    def test_a_closed_key_block_up_to_the_bound_is_hidden_in_every_chunking(self):
        body_lines = [f"MIIE{line_number:03d}pQIB" for line_number in range(ops_cli.KEY_BLOCK_MAX_LINES - 2)]
        for lead_lines in ([], [PRIVATE_BLOCK[0], *["cut key"] * 100]):
            text_lines = [f"{one_line}\n" for one_line in
                          ["before", *lead_lines, PRIVATE_BLOCK[0], *body_lines, PRIVATE_BLOCK[2], "after"]]
            for chunk_size in range(1, len(text_lines) + 1):
                out_buffer = io.StringIO()
                one_writer = ops_cli.RedactingWriter(out_buffer)
                for start_index in range(0, len(text_lines), chunk_size):
                    one_writer.write("".join(text_lines[start_index:start_index + chunk_size]))
                one_writer.end_output()
                self.assertNotIn("MIIE", out_buffer.getvalue())
                self.assertNotIn("cut key", out_buffer.getvalue())
                self.assertTrue(out_buffer.getvalue().endswith("after\n"))
                self.assertEqual(out_buffer.getvalue().count(unclosed_notice(101)), 1 if lead_lines else 0)

    def test_a_key_block_body_stays_hidden_when_the_end_marker_is_split_at_any_offset(self):
        body_text = f"{PRIVATE_BLOCK[1]}\n" * 3
        for split_offset in range(len(PRIVATE_BLOCK[2]) + 1):
            out_buffer = io.StringIO()
            one_writer = ops_cli.RedactingWriter(out_buffer)
            for text_chunk in (PRIVATE_BLOCK[0] + "\n", body_text, PRIVATE_BLOCK[2][:split_offset],
                               PRIVATE_BLOCK[2][split_offset:] + "\n"):
                one_writer.write(text_chunk)
            one_writer.end_output()
            self.assert_hidden((out_buffer.getvalue(),), text_pieces(PRIVATE_BLOCK[1]))

    def test_a_plan_log_that_ends_inside_a_key_block_still_holds_its_footer(self):
        self.run_main(["tf", "plan", "rds"], FakeEffects(stream_text=f"{PRIVATE_BLOCK[0]}\none\n", stream_exit=1))
        log_text = (self.log_dir / f"ops-tf-rds-{STAMP_TEXT}.log").read_text()
        self.assertTrue(log_text.endswith(
            f"<redacted key block>\n{unclosed_notice(2)}\n\n# ops: plan exit 1\n"), log_text)

    def bootlog_with_stderr(self, **effect_values):
        exit_code, out_text, err_text = self.run_main(["bootlog", "i-0abc"], FakeEffects(**effect_values))
        return exit_code, out_text, err_text, (self.log_dir / f"ops-bootlog-i-0abc-{STAMP_TEXT}.log").read_text()

    def test_a_warning_before_the_console_text_is_not_the_dropped_line(self):
        exit_code, *shown_texts = self.bootlog_with_stderr(
            stream_err=f"warning: old CLI password=hunter2x\n{PRIVATE_BLOCK[0]}\n",
            stream_text=f"{JOIN_TOKENS[0][40:]}\nafter\n")
        self.assertEqual(exit_code, 0)
        self.assert_hidden(shown_texts, text_pieces(JOIN_TOKENS[0]) | {"hunter2x"})
        out_text, err_text, log_text = shown_texts
        self.assertEqual(out_text, f"{FIRST_LINE_NOTICE}\nafter\n")
        self.assertIn("warning: old CLI password=<redacted>\n", err_text)
        self.assertIn("warning: old CLI password=<redacted>\n", log_text)
        self.assertIn(out_text, log_text)

    def test_a_failed_console_read_shows_its_one_line_error(self):
        exit_code, out_text, err_text, log_text = self.bootlog_with_stderr(
            stream_err="aws: no such instance\n", stream_text="", stream_exit=1)
        self.assertEqual((exit_code, out_text), (1, ""))
        self.assertTrue(err_text.startswith("aws: no such instance\n"))
        self.assertIn("aws: no such instance\n\n# ops: exit 1\n", log_text)

    def test_two_blocks_in_one_chunk_and_a_bound_in_the_middle_of_a_chunk(self):
        block_text = "\n".join(PRIVATE_BLOCK)
        self.assertEqual(ops_cli.redact_text(f"a\n{block_text}\nb\n{block_text}\nc\n"),
                         "a\n<redacted key block>\nb\n<redacted key block>\nc\n")
        unclosed_text = f"a\n{PRIVATE_BLOCK[0]}\n" + "x\n" * 128 + "shown\n"
        once_text = ops_cli.redact_text(unclosed_text)
        self.assertEqual(once_text, f"a\n<redacted key block>\n{unclosed_notice(129)}\nshown\n")
        self.assertEqual(ops_cli.redact_text(once_text), once_text)
        late_end_text = ops_cli.redact_text(unclosed_text + f"{PRIVATE_BLOCK[2]}\nc\n")
        self.assertEqual(late_end_text, f"a\n<redacted key block>\n{unclosed_notice(129)}\n<redacted key block>\nc\n")

    def test_passwords_accounts_and_command_line_tokens_are_hidden(self):
        console_lines = ["+ mysql --password=hunter2x", "+ mysql --password hunter2x", "DB_PASSWORD='hunter2x y'",
                         '{"password": "hunter2x"}', "redis://u:hunter2x@h", "+ MYSQL_PWD=hunter2x",
                         f"k3s agent --token {JOIN_TOKENS[1]}", f"{UNMAPPED_ID}.dkr.ecr.us-west-2.amazonaws.com/x",
                         f"owner {PROFILE_ACCOUNTS['prod']}"]
        shown_texts = self.bootlog_texts(console_lines)
        self.assert_hidden(shown_texts, ("hunter2x", JOIN_TOKENS[1]))
        self.assert_no_ids(*shown_texts)
        self.assertEqual(len(shown_texts[0].splitlines()), len(console_lines) + 1)

    def test_every_other_stream_is_redacted_line_by_line(self):
        stream_lines = [f"+ TOKEN={JOIN_TOKENS[1]}", f"later {JOIN_TOKENS[1]}", *PRIVATE_BLOCK, "after"]
        out_buffer = io.StringIO()
        one_writer = ops_cli.RedactingWriter(out_buffer)
        for one_line in stream_lines:
            one_writer.write(one_line)
            one_writer.write("\n")
        self.assert_hidden((out_buffer.getvalue(),), (JOIN_TOKENS[1], PRIVATE_BLOCK[1]))
        self.assertTrue(out_buffer.getvalue().endswith("after\n"))

    def test_redaction_is_stable_and_leaves_ordinary_text_alone(self):
        ordinary_text = ('kubernetes_secret: token bucket 3, 2026-11-09 sha256:' + "0f" * 32 +
                         ' X-aws-ec2-metadata-token-ttl-seconds: 300 ~ random_password.k3s_token')
        self.assertEqual(ops_cli.redact_text(ordinary_text), ordinary_text)
        once_text = ops_cli.redact_text(f"+ TOKEN={JOIN_TOKENS[0]} --token x PASSWORD=y")
        self.assertEqual(ops_cli.redact_text(once_text), once_text)

    def test_a_plan_verdict_is_judged_on_account_redaction_only(self):
        plan_info = ops_cli.plan_summary({"resource_changes": [
            {"address": f'x.y["PASSWORD={key_text}"]', "type": "x", "change": {"actions": ["delete"]}}
            for key_text in ("a", "b")]})
        one_verdict = ops_cli.plan_verdict(plan_info, ops_cli.PlanRequest("rds", (), ('x.y["PASSWORD=a"]',)), "prod", "0")
        self.assertEqual(one_verdict.unexpected_addresses, ('x.y["PASSWORD=b"]',))


class PlanTest(RepoCase):
    def plan_run(self, fixture_name, extra_words=()):
        fake_effects = FakeEffects(show_text=(FIXTURE_DIR / fixture_name).read_text())
        exit_code, out_text, err_text = self.run_main(["tf", "plan", "rds", *extra_words], fake_effects)
        return fake_effects, exit_code, out_text.splitlines(), err_text

    def test_plan_writes_its_file_beside_the_log_and_hands_off_apply(self):
        fake_effects, exit_code, out_lines, _ = self.plan_run(
            "terraform-show-mixed.json", ("--expect", "terraform_data.gone", "--expect=terraform_data.swap"))
        plan_path = self.log_dir / f"ops-tf-rds-{STAMP_TEXT}.plan"
        self.assertEqual(exit_code, 0)
        command_argv, child_env, _, echo_output = fake_effects.stream_calls[0]
        self.assertEqual(command_argv, self.script_argv(ops_cli.TERRAFORM_RUNNER, "-chdir=terraform/rds", "plan",
                                                        f"-out={plan_path}"))
        self.assertEqual(child_env["AWS_PROFILE"], "prod")
        self.assertFalse(echo_output)
        show_argv = [capture_argv for capture_argv, _ in fake_effects.capture_calls if "show" in capture_argv][0]
        self.assertEqual(show_argv, list(self.script_argv(ops_cli.TERRAFORM_RUNNER, "-chdir=terraform/rds", "show",
                                                          "-json", str(plan_path))))
        self.assertEqual(out_lines, [
            "- terraform_data.gone",
            "-/+ terraform_data.swap",
            "~ terraform_data.changed",
            "+ terraform_data.new_a",
            "+ terraform_data.new_b",
            "Plan: 3 to add, 1 to change, 2 to destroy.",
            f"! {self.repo_root / CLI_TEXT} tf apply {plan_path}",
        ])
        log_text = (self.log_dir / f"ops-tf-rds-{STAMP_TEXT}.log").read_text()
        self.assertIn("script output", log_text)
        self.assertIn("Plan: 3 to add, 1 to change, 2 to destroy.", log_text)

    def test_a_plan_with_neither_resource_nor_output_changes_prints_no_changes(self):
        _, exit_code, out_lines, _ = self.plan_run("terraform-show-no-changes.json")
        self.assertEqual(exit_code, 0)
        self.assertEqual(out_lines, ["No changes."])

    def test_an_output_only_plan_is_applicable(self):
        _, exit_code, out_lines, _ = self.plan_run("terraform-show-outputs-only.json")
        plan_path = self.log_dir / f"ops-tf-rds-{STAMP_TEXT}.plan"
        self.assertEqual(exit_code, 0)
        self.assertEqual(out_lines, [
            "Outputs only: 1 changed.",
            f"! {self.repo_root / CLI_TEXT} tf apply {plan_path}",
        ])
        self.assertEqual(json.loads(Path(f"{plan_path}.verdict.json").read_text())["verdict"], "clear")

    def test_double_dash_out_is_refused(self):
        for extra_word in ("--out", "--out=x.plan", "-out"):
            with self.assertRaisesRegex(ops_cli.OpsError, "drop -out"):
                self.run_main(["tf", "plan", "rds", "--", extra_word], FakeEffects())

    def test_detailed_exitcode_is_refused(self):
        for extra_word in ("-detailed-exitcode", "-detailed-exitcode=true", "--detailed-exitcode"):
            with self.assertRaisesRegex(ops_cli.OpsError, "owns the exit code.*drop -detailed-exitcode"):
                self.run_main(["tf", "plan", "rds", "--", extra_word], FakeEffects())

    def test_an_uninitialized_stack_names_the_init_command_before_terraform(self):
        fake_effects = FakeEffects()
        (self.repo_root / "terraform" / "rds" / ".terraform").rmdir()
        for env_words, backend_name in (((), "backend.prod.hcl"), (("--env", "staging"), "backend.staging.hcl")):
            with self.assertRaises(ops_cli.OpsError) as raised_error:
                self.run_main(["tf", "plan", "rds", *env_words], fake_effects)
            profile_name = "staging" if env_words else "prod"
            self.assertIn(f"AWS_PROFILE={profile_name} {self.repo_root / ops_cli.TERRAFORM_RUNNER} "
                          f"-chdir={self.repo_root / 'terraform' / 'rds'} init "
                          f"-backend-config={self.repo_root / 'terraform' / backend_name}",
                          str(raised_error.exception))
            self.assertIn(f"{backend_name} is not in this checkout", str(raised_error.exception))
        self.assertEqual((fake_effects.stream_calls, fake_effects.capture_calls), ([], []))

    def plan_rds_with_data_dir(self, data_dir_text):
        fake_effects = FakeEffects(stream_exit=1)
        with unittest.mock.patch.dict(os.environ):
            os.environ.pop("TF_DATA_DIR", None)
            if data_dir_text is not None:
                os.environ["TF_DATA_DIR"] = data_dir_text
            self.run_main(["tf", "plan", "rds"], fake_effects)
        return fake_effects

    def test_an_unset_data_dir_takes_the_stack_terraform_directory(self):
        self.assertNotEqual(self.plan_rds_with_data_dir(None).stream_calls, [])

    def test_an_empty_data_dir_takes_the_stack_terraform_directory(self):
        stack_dir = self.repo_root / "terraform" / "rds"
        self.assertNotEqual(self.plan_rds_with_data_dir("").stream_calls, [])
        (stack_dir / ".terraform").rmdir()
        with self.assertRaisesRegex(ops_cli.OpsError, f"\\({stack_dir / '.terraform'} is missing"):
            self.plan_rds_with_data_dir("")

    def test_an_absolute_data_dir_is_the_initialized_directory(self):
        stack_dir = self.repo_root / "terraform" / "rds"
        data_dir = self.repo_root / "elsewhere"
        data_dir.mkdir()
        (stack_dir / ".terraform").rmdir()
        self.assertNotEqual(self.plan_rds_with_data_dir(str(data_dir)).stream_calls, [])
        data_dir.rmdir()
        (stack_dir / ".terraform").mkdir()
        with self.assertRaisesRegex(ops_cli.OpsError, f"not initialized in this checkout \\({data_dir} is missing"):
            self.plan_rds_with_data_dir(str(data_dir))

    def test_a_relative_data_dir_resolves_under_the_stack(self):
        stack_dir = self.repo_root / "terraform" / "rds"
        (stack_dir / ".terraform").rmdir()
        (stack_dir / "own-data").mkdir()
        self.assertNotEqual(self.plan_rds_with_data_dir("own-data").stream_calls, [])
        (stack_dir / "own-data").rmdir()
        (stack_dir / ".terraform").mkdir()
        with self.assertRaisesRegex(ops_cli.OpsError, f"\\({stack_dir / 'own-data'} is missing"):
            self.plan_rds_with_data_dir("own-data")

    def test_a_management_stack_defaults_to_mgmt_and_names_its_backend_file(self):
        (self.repo_root / "terraform" / "backend.management.hcl").write_text("bucket = \"x\"\n")
        with self.assertRaises(ops_cli.OpsError) as raised_error:
            self.run_main(["tf", "plan", "registry"], FakeEffects())
        self.assertIn(f"AWS_PROFILE=mgmt {self.repo_root / ops_cli.TERRAFORM_RUNNER} "
                      f"-chdir={self.repo_root / 'terraform' / 'registry'} init "
                      f"-backend-config={self.repo_root / 'terraform' / 'backend.management.hcl'}",
                      str(raised_error.exception))
        self.assertNotIn("is not in this checkout", str(raised_error.exception))

    def test_a_management_stack_plans_with_the_mgmt_profile(self):
        (self.repo_root / "terraform" / "registry" / ".terraform").mkdir()
        fake_effects = FakeEffects(show_text=(FIXTURE_DIR / "terraform-show-no-changes.json").read_text())
        self.run_main(["tf", "plan", "registry"], fake_effects)
        self.assertEqual(fake_effects.stream_calls[0][1]["AWS_PROFILE"], "mgmt")
        self.assertIn(["aws", "sts", "get-caller-identity", "--output", "json", "--profile", "mgmt"],
                      [capture_argv for capture_argv, _ in fake_effects.capture_calls])

    def test_a_management_stack_refuses_another_env(self):
        with self.assertRaisesRegex(ops_cli.OpsError, "plan it with --env mgmt or without --env"):
            self.run_main(["tf", "plan", "registry", "--env", "staging"], FakeEffects())

    def test_a_stack_whose_account_has_no_profile_is_planned_directly(self):
        fake_effects = FakeEffects()
        with self.assertRaises(ops_cli.OpsError) as raised_error:
            self.run_main(["tf", "plan", "log-archive"], fake_effects)
        self.assertIn("backend.log-archive.hcl, which has no ops profile", str(raised_error.exception))
        self.assertIn(f"AWS_PROFILE=<profile for that account> {self.repo_root / ops_cli.TERRAFORM_RUNNER} "
                      f"-chdir={self.repo_root / 'terraform' / 'log-archive'} plan", str(raised_error.exception))
        self.assertEqual((fake_effects.stream_calls, fake_effects.capture_calls), ([], []))

    def test_the_real_tree_backend_files(self):
        self.assertEqual(ops_cli.backend_file_name(REPO_ROOT, "registry"), "backend.management.hcl")
        self.assertEqual(ops_cli.backend_file_name(REPO_ROOT, "organization"), "backend.management.hcl")
        self.assertEqual(ops_cli.backend_file_name(REPO_ROOT, "log-archive"), "backend.log-archive.hcl")
        self.assertEqual(ops_cli.backend_file_name(REPO_ROOT, "oregon"), "")
        self.assertEqual(ops_cli.backend_file_name(REPO_ROOT, "cloudflare"), "")
        self.assertEqual(ops_cli.stack_info(REPO_ROOT, "registry").default_env(), "mgmt")
        self.assertTrue(ops_cli.stack_info(REPO_ROOT, "log-archive").is_unmapped)
        for stack_name in ("iam-bootstrap", "state-backend"):
            self.assertEqual(ops_cli.stack_info(REPO_ROOT, stack_name),
                             ops_cli.StackInfo(stack_name, "", True, False, True))
        for stack_name in ("oregon", "rds", "registry", "log-archive"):
            self.assertFalse(ops_cli.stack_info(REPO_ROOT, stack_name).per_account)

    def test_a_per_account_stack_needs_an_env_and_lists_the_envs_it_can_take(self):
        (self.repo_root / "terraform" / "state-backend" / ops_cli.ACCOUNT_VARS_EXAMPLE).write_text("")
        (self.repo_root / "terraform" / "state-backend" / ".terraform").mkdir()
        for backend_name in ("backend.staging.hcl", "backend.management.hcl"):
            (self.repo_root / "terraform" / backend_name).write_text("bucket = \"x\"\n")
        fake_effects = FakeEffects()
        with self.assertRaises(ops_cli.OpsError) as raised_error:
            self.run_main(["tf", "plan", "state-backend"], fake_effects)
        self.assertIn("terraform/state-backend is applied once per account, so it takes no default profile; "
                      "name the account: --env staging (backend.staging.hcl), --env mgmt (backend.management.hcl)",
                      str(raised_error.exception))
        self.assertEqual((fake_effects.stream_calls, fake_effects.capture_calls), ([], []))

    def test_a_per_account_stack_plans_with_the_env_named(self):
        (self.repo_root / "terraform" / "state-backend" / ops_cli.ACCOUNT_VARS_EXAMPLE).write_text("")
        (self.repo_root / "terraform" / "state-backend" / ".terraform").mkdir()
        fake_effects = FakeEffects(show_text=(FIXTURE_DIR / "terraform-show-no-changes.json").read_text())
        exit_code, _, _ = self.run_main(["--env", "staging", "tf", "plan", "state-backend"], fake_effects)
        self.assertEqual(exit_code, 0)
        self.assertEqual(fake_effects.stream_calls[0][1]["AWS_PROFILE"], "staging")

    def test_a_per_account_stack_names_the_mgmt_backend_file_in_its_init_command(self):
        (self.repo_root / "terraform" / "state-backend" / ops_cli.ACCOUNT_VARS_EXAMPLE).write_text("")
        with self.assertRaises(ops_cli.OpsError) as raised_error:
            self.run_main(["--env", "mgmt", "tf", "plan", "state-backend"], FakeEffects())
        self.assertIn(f"-backend-config={self.repo_root / 'terraform' / 'backend.management.hcl'}",
                      str(raised_error.exception))

    def test_imports_and_moves_are_changes(self):
        for fixture_name, expect_words, expected_lines in (
                ("terraform-show-import-move-mixed.json", ("--expect", "terraform_data.gone"), [
                    "- terraform_data.gone", "+ terraform_data.fresh", "<= terraform_data.imported",
                    "-> terraform_data.old_name to terraform_data.new_name",
                    "Plan: 1 to import, 1 to add, 0 to change, 1 to destroy."]),
                ("terraform-show-import-only.json", (), [
                    "<= terraform_data.imported", "Plan: 1 to import, 0 to add, 0 to change, 0 to destroy."]),
                ("terraform-show-move-only.json", (), [
                    "-> terraform_data.old_name to terraform_data.new_name",
                    "Plan: 0 to add, 0 to change, 0 to destroy."])):
            with self.subTest(fixture_name=fixture_name):
                for stale_file in self.log_dir.glob("*"):
                    stale_file.unlink()
                _, exit_code, out_lines, _ = self.plan_run(fixture_name, expect_words)
                self.assertEqual(exit_code, 0)
                self.assertEqual(out_lines[:-1], expected_lines)
                self.assertTrue(out_lines[-1].startswith(f"! {self.repo_root / CLI_TEXT} tf apply "))

    def test_read_actions_are_not_listed(self):
        show_data = json.loads((FIXTURE_DIR / "terraform-show-mixed.json").read_text())
        read_rows = [resource_change["address"] for resource_change in show_data["resource_changes"]
                     if resource_change["change"]["actions"] == ["read"]]
        self.assertEqual(read_rows, ["data.terraform_remote_state.peek"])
        self.assertNotIn("data.terraform_remote_state.peek",
                         "\n".join(ops_cli.plan_summary(show_data).change_lines))

    def test_create_then_delete_is_a_replace(self):
        plan_info = ops_cli.plan_summary({"resource_changes": [
            {"address": "a.b", "change": {"actions": ["create", "delete"]}}]})
        self.assertEqual(plan_info.change_lines, ("-/+ a.b",))
        self.assertEqual(plan_info.counts_line, "Plan: 1 to add, 0 to change, 1 to destroy.")
        self.assertEqual(plan_info.guarded_markers, {"a.b": "-/+ "})

    def test_extra_args_pass_through_and_out_is_refused(self):
        fake_effects, _, _, _ = self.plan_run("terraform-show-no-changes.json", ("--", "-var-file=prod.tfvars"))
        self.assertEqual(fake_effects.stream_calls[0][0][-1], "-var-file=prod.tfvars")
        with self.assertRaisesRegex(ops_cli.OpsError, "drop -out"):
            self.run_main(["tf", "plan", "rds", "--", "-out=x.plan"], FakeEffects())

    def test_a_failed_plan_prints_the_error_tail_and_the_log(self):
        fake_effects = FakeEffects(stream_exit=1)
        exit_code, out_text, err_text = self.run_main(["tf", "plan", "rds"], fake_effects)
        self.assertEqual(exit_code, 1)
        self.assertEqual(out_text, "")
        self.assertIn("script output", err_text)
        self.assertIn(str(self.log_dir / f"ops-tf-rds-{STAMP_TEXT}.log"), err_text)

    def test_unknown_stack_lists_the_stacks_with_a_backend(self):
        with self.assertRaisesRegex(ops_cli.OpsError,
                                    r"unknown stack 'nope'; .*: log-archive, oregon, rds, registry, state-backend$"):
            self.run_main(["tf", "plan", "nope"], FakeEffects())

    def test_apply_takes_one_plan_file_and_destroy_is_refused(self):
        for argv_words, message_pattern in (
                (["tf", "apply"], "takes one plan file and nothing else"),
                (["tf", "apply", "x.plan", "-auto-approve"], "takes one plan file and nothing else"),
                (["tf", "apply", "x.plan", "--", "-var-file=prod.tfvars"], "takes one plan file and nothing else"),
                (["tf", "apply", "-auto-approve"], "takes one plan file and nothing else"),
                (["tf", "destroy"], "ops tf has no destroy.*--expect <address> -- -destroy")):
            fake_effects = FakeEffects()
            with self.assertRaisesRegex(ops_cli.OpsError, message_pattern):
                self.run_main(argv_words, fake_effects)
            self.assertEqual((fake_effects.stream_calls, fake_effects.capture_calls), ([], []))

    def test_the_real_tree_stacks_are_the_ones_with_a_backend(self):
        self.assertEqual(ops_cli.plan_stacks(REPO_ROOT), ["cloudflare", "iam-bootstrap", "log-archive", "oregon",
                                                          "organization", "rds", "registry", "secrets", "seoul",
                                                          "state-backend"])
        self.assertEqual(stacks_without_s3_backend(REPO_ROOT), [])


ACCOUNT_BOUND_SHAPES = {
    "an account id": re.compile(r"(?<![0-9.])[0-9]{12}(?![0-9])"),
    "an ARN": re.compile(r"arn:aws"),
    "a resource id": re.compile(r"\b(?:vpc|subnet|sg|rtb|igw|pcx|eni|ami|i|vol)-[0-9a-f]{8,}\b"),
    "a hostname": re.compile(r"\b[a-z0-9-]+(?:\.[a-z0-9-]+)*\.(?:com|net|org|io|dev|internal)\b"),
    "a long hex value": re.compile(r"\b[0-9a-f]{32,}\b"),
}


def account_bound_shapes(settings_text):
    return sorted(shape_name for shape_name, shape in ACCOUNT_BOUND_SHAPES.items() if shape.search(settings_text))


class MovedStackTest(RepoCase):
    def setUp(self):
        super().setUp()
        self.rds_dir = self.repo_root / "terraform" / "rds"
        (self.rds_dir / "variables.tf").write_text('variable "aws_account_id" {\n  type = string\n}\n')
        (self.rds_dir / "envs").mkdir()
        (self.rds_dir / "envs" / "prod.tfvars").write_text('engine_version = "8.4.11"\n')

    def moved_plan(self, argv_words):
        fake_effects = FakeEffects(show_text=(FIXTURE_DIR / "terraform-show-no-changes.json").read_text())
        exit_code, out_text, err_text = self.run_main(argv_words, fake_effects)
        stack_name = argv_words[argv_words.index("plan") + 1]
        plan_path = self.log_dir / f"ops-tf-{stack_name}-{STAMP_TEXT}.plan"
        log_text = (self.log_dir / f"ops-tf-{stack_name}-{STAMP_TEXT}.log").read_text()
        return fake_effects, exit_code, plan_path, out_text + err_text, log_text

    def assert_refused(self, argv_words, message_pattern):
        fake_effects = FakeEffects()
        with self.assertRaisesRegex(ops_cli.OpsError, message_pattern):
            self.run_main(argv_words, fake_effects)
        self.assertEqual((fake_effects.stream_calls, fake_effects.capture_calls), ([], []))

    def test_a_moved_stack_is_planned_with_its_settings_and_the_account(self):
        fake_effects, exit_code, plan_path, out_text, log_text = self.moved_plan(["tf", "plan", "rds"])
        self.assertEqual(exit_code, 0)
        self.assertEqual(fake_effects.stream_calls[0][0], self.script_argv(
            ops_cli.TERRAFORM_RUNNER, "-chdir=terraform/rds", "plan", f"-out={plan_path}",
            "-var-file=envs/prod.tfvars", "-var", "aws_account_id=111122223333"))
        self.assertIn("-var-file=envs/prod.tfvars -var aws_account_id=<account:prod>", log_text.splitlines()[0])
        self.assert_no_ids(out_text, log_text)
        show_argv = [capture_argv for capture_argv, _ in fake_effects.capture_calls if "show" in capture_argv][0]
        self.assertEqual(show_argv, list(self.script_argv(ops_cli.TERRAFORM_RUNNER, "-chdir=terraform/rds", "show",
                                                          "-json", str(plan_path))))

    def test_staging_takes_its_own_settings_file_and_account(self):
        (self.rds_dir / "envs" / "staging.tfvars").write_text('engine_version = "8.4.11"\n')
        fake_effects, _, plan_path, out_text, log_text = self.moved_plan(["--env", "staging", "tf", "plan", "rds"])
        self.assertEqual(fake_effects.stream_calls[0][0][-4:], (
            f"-out={plan_path}", "-var-file=envs/staging.tfvars", "-var", "aws_account_id=444455556666"))
        self.assertEqual(fake_effects.stream_calls[0][1]["AWS_PROFILE"], "staging")
        self.assertIn("-var-file=envs/staging.tfvars -var aws_account_id=<account:staging>", log_text)
        self.assert_no_ids(out_text, log_text)

    def test_other_terraform_arguments_follow_the_inputs(self):
        fake_effects, _, _, _, _ = self.moved_plan(
            ["tf", "plan", "rds", "--", "-refresh=false", "-target=aws_db_instance.primary"])
        self.assertEqual(fake_effects.stream_calls[0][0][-5:], (
            "-var-file=envs/prod.tfvars", "-var", "aws_account_id=111122223333", "-refresh=false",
            "-target=aws_db_instance.primary"))

    def test_a_moved_stack_refuses_every_var_file(self):
        for extra_words in (["-var-file=prod.tfvars"], ["-var-file", "prod.tfvars"], ["--var-file=prod.tfvars"],
                            ["--var-file", "prod.tfvars"], ["-refresh=false", "-var-file=prod.tfvars"]):
            with self.subTest(extra_words=extra_words):
                self.assert_refused(["tf", "plan", "rds", "--", *extra_words],
                                    "never from -var-file; edit terraform/rds/envs/prod.tfvars instead")

    def test_a_moved_stack_refuses_a_var_the_settings_file_assigns(self):
        for extra_words in (["-var", "engine_version=8.4.12"], ["-var=engine_version=8.4.12"],
                            ["--var", "engine_version=8.4.12"], ["--var=engine_version=8.4.12"],
                            ["-var", "apply_immediately=true", "-var", "engine_version=8.4.12"]):
            with self.subTest(extra_words=extra_words):
                self.assert_refused(["tf", "plan", "rds", "--", *extra_words],
                                    "-var engine_version is refused: terraform/rds/envs/prod.tfvars sets it.*"
                                    "edit that file instead")

    def test_a_moved_stack_refuses_a_var_for_the_account(self):
        for extra_words in (["-var", "aws_account_id=000000000000"], ["-var=aws_account_id=000000000000"]):
            with self.subTest(extra_words=extra_words):
                self.assert_refused(["tf", "plan", "rds", "--", *extra_words],
                                    "-var aws_account_id is refused: ops passes the account of the selected profile")

    def test_a_per_run_var_follows_the_automatic_arguments(self):
        for extra_words in (["-var", "apply_immediately=true"], ["-var=apply_immediately=true"],
                            ["--var", "apply_immediately=true"], ["-var", "no_equals_sign"]):
            with self.subTest(extra_words=extra_words):
                for stale_file in self.log_dir.glob("*"):
                    stale_file.unlink()
                fake_effects, _, _, _, _ = self.moved_plan(["tf", "plan", "rds", "--", *extra_words])
                self.assertEqual(fake_effects.stream_calls[0][0][-3 - len(extra_words):], (
                    "-var-file=envs/prod.tfvars", "-var", "aws_account_id=111122223333", *extra_words))

    def test_assigned_names_are_the_top_level_ones(self):
        settings_text = "\n".join([
            "# engine_version = \"commented\"",
            "create_vpc = true # trailing comment with { brace",
            "tags = {",
            "  Project = \"danteplanner\"",
            "  nested = [\"a\", \"}\"]",
            "}",
            "/* block_name = 1",
            "   still_block = 2 */",
            "policy = <<EOT",
            "inner_name = 3",
            "EOT",
            "subnet_ids = [",
            "  \"subnet-a\",",
            "]",
            "multi_az=false",
            "  sql_mode   = \"A,B\"",
            "// slash_comment = 4",
        ])
        self.assertEqual(ops_cli.assigned_names(settings_text),
                         {"create_vpc", "tags", "policy", "subnet_ids", "multi_az", "sql_mode"})

    def test_a_missing_settings_file_is_named(self):
        self.assert_refused(["--env", "staging", "tf", "plan", "rds"],
                            "terraform/rds/envs/staging.tfvars is missing.*--env staging.*create it")

    def test_an_empty_envs_directory_fails_every_plan(self):
        (self.rds_dir / "envs" / "prod.tfvars").unlink()
        self.assert_refused(["tf", "plan", "rds"], "terraform/rds/envs/prod.tfvars is missing")

    def test_a_profile_without_an_account_id_is_named_with_the_config_file(self):
        (self.rds_dir / "envs" / "staging.tfvars").write_text('engine_version = "8.4.11"\n')
        config_file = self.repo_root / "aws-config-no-staging-id"
        config_file.write_text(FAKE_CONFIG_TEXT.replace(f"sso_account_id = {PROFILE_ACCOUNTS['staging']}\n", ""))
        with unittest.mock.patch.dict(os.environ, {"AWS_CONFIG_FILE": str(config_file)}):
            self.assert_refused(["--env", "staging", "tf", "plan", "rds"],
                                f"profile 'staging' has no sso_account_id in {re.escape(str(config_file))}")

    def test_a_fixed_account_stack_reads_the_settings_of_its_own_env(self):
        registry_dir = self.repo_root / "terraform" / "registry"
        (registry_dir / ".terraform").mkdir()
        (registry_dir / "variables.tf").write_text('variable "aws_account_id" {}\n')
        (registry_dir / "envs").mkdir()
        (registry_dir / "envs" / "mgmt.tfvars").write_text("")
        fake_effects, _, _, _, _ = self.moved_plan(["tf", "plan", "registry"])
        self.assertEqual(fake_effects.stream_calls[0][0][-3:],
                         ("-var-file=envs/mgmt.tfvars", "-var", "aws_account_id=777788889999"))

    def test_a_moved_stack_without_the_account_variable_takes_only_its_settings(self):
        (self.repo_root / "terraform" / "oregon" / "envs").mkdir()
        (self.repo_root / "terraform" / "oregon" / "envs" / "prod.tfvars").write_text("")
        fake_effects, _, plan_path, _, _ = self.moved_plan(["tf", "plan", "oregon"])
        self.assertEqual(fake_effects.stream_calls[0][0][-2:], (f"-out={plan_path}", "-var-file=envs/prod.tfvars"))

    def test_a_stack_that_is_not_moved_is_planned_as_before(self):
        fake_effects, _, plan_path, _, _ = self.moved_plan(["tf", "plan", "oregon", "--", "-var-file=prod.tfvars"])
        self.assertEqual(fake_effects.stream_calls[0][0], self.script_argv(
            ops_cli.TERRAFORM_RUNNER, "-chdir=terraform/oregon", "plan", f"-out={plan_path}", "-var-file=prod.tfvars"))

    def test_apply_takes_no_variable(self):
        _, _, plan_path, _, _ = self.moved_plan(["tf", "plan", "rds"])
        fake_effects = FakeEffects()
        self.run_main(["tf", "apply", str(plan_path)], fake_effects)
        self.assertEqual(fake_effects.stream_calls[0][0], self.script_argv(
            ops_cli.TERRAFORM_RUNNER, "-chdir=terraform/rds", "apply", str(plan_path)))


class RealSettingsTest(unittest.TestCase):
    def test_each_account_bound_shape_is_recognized(self):
        samples = {
            "an account id": 'aws_account_id = "123456789012"',
            "an ARN": 'role = "arn:aws:iam::role/x"',
            "a resource id": 'vpc_id = "vpc-0abc1234def567890"',
            "a hostname": 'host = "db.example.com"',
            "a long hex value": 'zone = "0123456789abcdef0123456789abcdef"',
        }
        for shape_name, sample_text in samples.items():
            with self.subTest(shape_name=shape_name):
                self.assertIn(shape_name, account_bound_shapes(sample_text))
        self.assertEqual(account_bound_shapes('engine_version = "8.4.11"\nmulti_az = false\ncidr = "10.30.0.0/16"\n'), [])

    def test_no_tracked_settings_file_holds_an_account_bound_value(self):
        settings_paths = sorted((REPO_ROOT / "terraform").glob("*/envs/*.tfvars"))
        self.assertTrue(settings_paths)
        for settings_path in settings_paths:
            with self.subTest(settings_path=str(settings_path.relative_to(REPO_ROOT))):
                self.assertEqual(account_bound_shapes(settings_path.read_text()), [])

    def test_the_real_moved_stacks_take_the_account(self):
        for stack_name in ("rds", "oregon", "seoul", "secrets"):
            with self.subTest(stack_name=stack_name):
                moved_stack = ops_cli.stack_info(REPO_ROOT, stack_name)
                self.assertEqual((moved_stack.is_moved, moved_stack.takes_account), (True, True))
        self.assertFalse(ops_cli.stack_info(REPO_ROOT, "cloudflare").is_moved)

    def test_settings_files_are_tracked_and_other_tfvars_stay_ignored(self):
        for relative_path, ignore_exit in (("terraform/rds/envs/prod.tfvars", 1), ("terraform/oregon/envs/prod.tfvars", 1),
                                           ("terraform/rds/prod.tfvars", 0), ("terraform/rds/envs/x/prod.tfvars", 0),
                                           ("terraform/rds/environment.tfvars.example", 1)):
            with self.subTest(relative_path=relative_path):
                ignore_run = subprocess.run(["git", "-C", str(REPO_ROOT), "check-ignore", "--no-index", "-q",
                                             relative_path], capture_output=True, text=True,
                                            env=ops_cli.git_environment())
                self.assertEqual(ignore_run.returncode, ignore_exit)


CHECK_MESSAGE = ("The cp instance was built from an older boot script than the code holds. It takes the current one "
                 "when node_generation.cp is raised, which replaces it.")


class SeoulCase(RepoCase):
    def setUp(self):
        super().setUp()
        seoul_dir = self.repo_root / "terraform" / "seoul"
        seoul_dir.mkdir()
        (seoul_dir / "versions.tf").write_text('terraform {\n  backend "s3" {}\n}\n')
        (seoul_dir / ".terraform").mkdir()

    def guarded_plan(self, stack_name, fixture_name, *plan_words, show_text=None):
        fake_effects = FakeEffects(show_text=show_text or (FIXTURE_DIR / fixture_name).read_text())
        exit_code, out_text, err_text = self.run_main(["tf", "plan", stack_name, *plan_words], fake_effects)
        plan_path = self.log_dir / f"ops-tf-{stack_name}-{STAMP_TEXT}.plan"
        verdict_data = json.loads(Path(f"{plan_path}.verdict.json").read_text())
        return fake_effects, exit_code, out_text.splitlines(), verdict_data, plan_path


FORGOTTEN_ADDRESSES = ("aws_s3_bucket.tf_state[0]", "aws_s3_bucket_lifecycle_configuration.tf_state[0]",
                       "aws_s3_bucket_public_access_block.tf_state[0]",
                       "aws_s3_bucket_server_side_encryption_configuration.tf_state[0]",
                       "aws_s3_bucket_versioning.tf_state[0]")
FORGET_LINES = [f"forget {one_address}" for one_address in FORGOTTEN_ADDRESSES]
FORGET_EXPECTATIONS = tuple(word for one_address in FORGOTTEN_ADDRESSES for word in ("--expect", one_address))


class ForgetGuardTest(SeoulCase):
    def test_an_unexpected_forget_blocks_the_plan(self):
        _, exit_code, out_lines, verdict_data, _ = self.guarded_plan("seoul", "terraform-show-forget-update.json")
        self.assertEqual(out_lines, [
            "~ aws_iam_policy.provisioning", *FORGET_LINES,
            "Plan: 0 to add, 1 to change, 0 to destroy, 5 to forget.",
            *[f"UNEXPECTED {one_line}" for one_line in FORGET_LINES], ops_cli.BLOCKED_LINE])
        self.assertEqual((verdict_data["verdict"], verdict_data["guarded"]), ("blocked", list(FORGOTTEN_ADDRESSES)))
        self.assertEqual(exit_code, 3)

    def test_every_forget_expected_clears_the_plan(self):
        _, exit_code, out_lines, verdict_data, plan_path = self.guarded_plan(
            "seoul", "terraform-show-forget-update.json", *FORGET_EXPECTATIONS)
        self.assertEqual(out_lines, [
            "~ aws_iam_policy.provisioning", *FORGET_LINES,
            "Plan: 0 to add, 1 to change, 0 to destroy, 5 to forget.",
            f"! {self.repo_root / CLI_TEXT} tf apply {plan_path}"])
        self.assertEqual((verdict_data["verdict"], verdict_data["expected"]), ("clear", list(FORGOTTEN_ADDRESSES)))
        self.assertEqual(exit_code, 0)

    def test_an_expected_forget_the_plan_lacks_is_absent(self):
        _, exit_code, out_lines, verdict_data, _ = self.guarded_plan(
            "seoul", "terraform-show-forget-update.json", *FORGET_EXPECTATIONS, "--expect", "aws_s3_bucket.other[0]")
        self.assertEqual(out_lines[-2:], ["ABSENT aws_s3_bucket.other[0]", ops_cli.BLOCKED_LINE])
        self.assertFalse(any(one_line.startswith("UNEXPECTED") for one_line in out_lines))
        self.assertEqual(verdict_data["verdict"], "blocked")
        self.assertEqual(exit_code, 3)

    def test_a_forget_only_plan_prints_its_apply_command_once_expected(self):
        show_data = json.loads((FIXTURE_DIR / "terraform-show-forget-update.json").read_text())
        show_data["resource_changes"] = [resource_change for resource_change in show_data["resource_changes"]
                                         if resource_change["change"]["actions"] == ["forget"]]
        counts_line = "Plan: 0 to add, 0 to change, 0 to destroy, 5 to forget."
        _, exit_code, out_lines, _, plan_path = self.guarded_plan(
            "seoul", "", *FORGET_EXPECTATIONS, show_text=json.dumps(show_data))
        self.assertEqual(out_lines, [*FORGET_LINES, counts_line, f"! {self.repo_root / CLI_TEXT} tf apply {plan_path}"])
        self.assertEqual(exit_code, 0)
        for stale_file in self.log_dir.glob("*"):
            stale_file.unlink()
        _, exit_code, out_lines, _, _ = self.guarded_plan("seoul", "", show_text=json.dumps(show_data))
        self.assertEqual(out_lines, [*FORGET_LINES, counts_line,
                                     *[f"UNEXPECTED {one_line}" for one_line in FORGET_LINES], ops_cli.BLOCKED_LINE])
        self.assertEqual(exit_code, 3)


class GuardTest(SeoulCase):
    def test_a_plan_with_no_guarded_change_is_clear(self):
        _, exit_code, out_lines, verdict_data, plan_path = self.guarded_plan("oregon", "terraform-show-guard-clear.json")
        self.assertEqual(out_lines, [
            "~ module.fleet.aws_launch_template.app",
            "+ aws_iam_role.new_a",
            "+ aws_iam_role_policy.new_b",
            "Plan: 2 to add, 1 to change, 0 to destroy.",
            f"! {self.repo_root}/.claude/skills/ops/bin/ops tf apply {plan_path}",
        ])
        self.assertEqual(verdict_data, {"stack": "oregon", "env": "prod", "verdict": "clear", "expected": [],
                                        "guarded": [], "plan_sha256": ops_cli.hashlib.sha256(PLAN_BYTES).hexdigest()})
        self.assertEqual(exit_code, 0)

    def test_an_unexpected_replacement_blocks_the_plan(self):
        _, exit_code, out_lines, verdict_data, _ = self.guarded_plan("seoul", "terraform-show-guard-replace.json")
        self.assertEqual(out_lines, [
            "-/+ module.fleet.aws_instance.cp",
            "~ aws_iam_policy.app_node",
            "Plan: 1 to add, 1 to change, 1 to destroy.",
            "UNEXPECTED -/+ module.fleet.aws_instance.cp",
            "blocked: name each change you mean with --expect <address>, before the -- ; no apply command is printed",
        ])
        self.assertFalse(any(one_line.startswith("!") for one_line in out_lines))
        self.assertEqual((verdict_data["verdict"], verdict_data["guarded"]),
                         ("blocked", ["module.fleet.aws_instance.cp"]))
        self.assertTrue((self.log_dir / f"ops-tf-seoul-{STAMP_TEXT}.plan").is_file())
        self.assertEqual(exit_code, 3)

    def test_an_expected_replacement_is_clear(self):
        _, exit_code, out_lines, verdict_data, plan_path = self.guarded_plan(
            "seoul", "terraform-show-guard-replace.json", "--expect", "module.fleet.aws_instance.cp")
        self.assertEqual(out_lines[-1], f"! {self.repo_root / CLI_TEXT} tf apply {plan_path}")
        self.assertEqual((verdict_data["verdict"], verdict_data["expected"]),
                         ("clear", ["module.fleet.aws_instance.cp"]))
        self.assertEqual(exit_code, 0)

    def test_an_expectation_the_plan_does_not_carry_blocks_it(self):
        _, exit_code, out_lines, verdict_data, _ = self.guarded_plan(
            "seoul", "terraform-show-create-only.json", "--expect", "module.fleet.aws_instance.cp")
        self.assertIn("ABSENT module.fleet.aws_instance.cp", out_lines)
        self.assertFalse(any(one_line.startswith("!") for one_line in out_lines))
        self.assertEqual(verdict_data["verdict"], "blocked")
        self.assertEqual(exit_code, 3)

    def test_an_expectation_on_a_plan_without_changes_blocks_it(self):
        _, exit_code, out_lines, _, _ = self.guarded_plan(
            "seoul", "terraform-show-no-changes.json", "--expect", "module.fleet.aws_instance.cp")
        self.assertEqual(out_lines, ["No changes.", "ABSENT module.fleet.aws_instance.cp", ops_cli.BLOCKED_LINE])
        self.assertEqual(exit_code, 3)

    def test_a_destroy_and_an_instance_update_are_guarded_other_updates_are_not(self):
        _, exit_code, out_lines, verdict_data, _ = self.guarded_plan(
            "oregon", "terraform-show-guard-destroy-update.json")
        unexpected_lines = [one_line for one_line in out_lines if one_line.startswith("UNEXPECTED")]
        self.assertEqual(unexpected_lines, ["UNEXPECTED - aws_iam_role_policy.old",
                                            "UNEXPECTED ~ module.fleet.aws_instance.data"])
        self.assertNotIn("aws_s3_bucket.logs", "\n".join(unexpected_lines))
        self.assertEqual(verdict_data["guarded"], ["aws_iam_role_policy.old", "module.fleet.aws_instance.data"])
        self.assertEqual(exit_code, 3)

    def test_a_failed_check_is_in_the_summary(self):
        _, exit_code, out_lines, verdict_data, plan_path = self.guarded_plan(
            "seoul", "terraform-show-failed-check.json")
        self.assertEqual(out_lines, [
            f"WARN {CHECK_MESSAGE}",
            "+ aws_iam_role.new_a",
            "Plan: 1 to add, 0 to change, 0 to destroy.",
            f"! {self.repo_root / CLI_TEXT} tf apply {plan_path}",
        ])
        self.assertEqual((verdict_data["verdict"], exit_code), ("clear", 0))

    def test_the_real_plans_failed_check_is_read(self):
        _, exit_code, out_lines, verdict_data, _ = self.guarded_plan("seoul", "terraform-show-real-checks.json")
        self.assertEqual(out_lines, [f"WARN {CHECK_MESSAGE}", "No changes."])
        self.assertEqual((verdict_data["verdict"], exit_code), ("clear", 0))

    def test_an_errored_check_without_problems_names_its_address_and_unknown_prints_nothing(self):
        def one_check(check_name, check_status):
            check_address = {"kind": "check", "name": check_name, "to_display": f"check.{check_name}"}
            return {"address": check_address, "status": check_status,
                    "instances": [{"address": {"to_display": f"check.{check_name}"}, "status": check_status}]}
        show_data = {"checks": [one_check("errored", "error"), one_check("pending", "unknown"),
                                one_check("fine", "pass"), one_check("failed_silently", "fail")]}
        self.assertEqual(ops_cli.plan_summary(show_data).check_messages,
                         ("check.errored error", "check.failed_silently fail"))

    def test_an_update_of_an_autoscaling_group_or_a_database_instance_is_guarded(self):
        _, exit_code, out_lines, verdict_data, _ = self.guarded_plan(
            "oregon", "terraform-show-guard-fleet-updates.json")
        self.assertEqual([one_line for one_line in out_lines if one_line.startswith("UNEXPECTED")],
                         ["UNEXPECTED ~ aws_db_instance.primary", "UNEXPECTED ~ module.fleet.aws_autoscaling_group.app"])
        self.assertEqual(verdict_data["guarded"], ["aws_db_instance.primary", "module.fleet.aws_autoscaling_group.app"])
        self.assertEqual(exit_code, 3)

    def test_expect_after_the_double_dash_belongs_to_terraform(self):
        fake_effects, exit_code, _, verdict_data, _ = self.guarded_plan(
            "seoul", "terraform-show-guard-replace.json", "--", "--expect", "module.fleet.aws_instance.cp")
        self.assertEqual(fake_effects.stream_calls[0][0][-2:], ("--expect", "module.fleet.aws_instance.cp"))
        self.assertEqual((verdict_data["expected"], verdict_data["verdict"], exit_code), ([], "blocked", 3))

    def test_expect_without_a_value_or_twice_is_an_ops_error(self):
        for plan_words, message_pattern in (
                (["--expect"], "--expect needs the address of a change you mean"),
                (["--expect", "--", "-var-file=x"], "--expect needs the address"),
                (["--expect="], "--expect needs the address"),
                (["--expect", "a.b", "--expect=a.b"], "--expect a.b is given twice; name each address once")):
            fake_effects = FakeEffects()
            with self.assertRaisesRegex(ops_cli.OpsError, message_pattern):
                self.run_main(["tf", "plan", "seoul", *plan_words], fake_effects)
            self.assertEqual(fake_effects.stream_calls, [])

    def test_a_moved_and_updated_instance_is_guarded_by_its_current_address(self):
        plan_info = ops_cli.plan_summary({"resource_changes": [
            {"address": "module.fleet.aws_instance.cp_next", "previous_address": "module.fleet.aws_instance.cp",
             "type": "aws_instance", "change": {"actions": ["update"]}}]})
        self.assertEqual(plan_info.guarded_markers, {"module.fleet.aws_instance.cp_next": "~ "})

    def test_an_address_holding_an_account_id_is_written_and_compared_redacted(self):
        show_text = json.dumps({"resource_changes": [
            {"address": f'aws_s3_bucket.x["logs-{PROFILE_ACCOUNTS["prod"]}"]', "type": "aws_s3_bucket",
             "change": {"actions": ["delete"]}}]})
        for expect_text in ('aws_s3_bucket.x["logs-<account:prod>"]',
                            f'aws_s3_bucket.x["logs-{PROFILE_ACCOUNTS["prod"]}"]'):
            with self.subTest(expect_text=expect_text):
                for stale_file in self.log_dir.glob("*"):
                    stale_file.unlink()
                _, exit_code, out_lines, verdict_data, plan_path = self.guarded_plan(
                    "seoul", "", "--expect", expect_text, show_text=show_text)
                self.assertEqual(verdict_data["guarded"], ['aws_s3_bucket.x["logs-<account:prod>"]'])
                self.assertEqual(verdict_data["expected"], ['aws_s3_bucket.x["logs-<account:prod>"]'])
                self.assertEqual(exit_code, 0)
                self.assert_no_ids(Path(f"{plan_path}.verdict.json").read_text(), "\n".join(out_lines))


class ApplyTest(SeoulCase):
    def cleared_plan(self, fixture_name="terraform-show-guard-replace.json",
                     plan_words=("--expect", "module.fleet.aws_instance.cp")):
        _, exit_code, _, _, plan_path = self.guarded_plan("seoul", fixture_name, *plan_words)
        return exit_code, plan_path

    def test_apply_runs_a_clear_plan_through_the_runner_redacted_and_logged(self):
        plan_exit, plan_path = self.cleared_plan()
        self.assertEqual(plan_exit, 0)
        stream_text = f"aws_instance.cp: Creation complete in account {PROFILE_ACCOUNTS['prod']}\n"
        fake_effects = FakeEffects(stream_text=stream_text, stream_exit=4)
        exit_code, out_text, err_text = self.run_main(["tf", "apply", str(plan_path)], fake_effects)
        self.assertEqual(exit_code, 4)
        command_argv, child_env, work_dir, echo_output = fake_effects.stream_calls[0]
        self.assertEqual(command_argv, self.script_argv(ops_cli.TERRAFORM_RUNNER, "-chdir=terraform/seoul", "apply",
                                                        str(plan_path)))
        self.assertEqual((child_env["AWS_PROFILE"], work_dir, echo_output), ("prod-apply", self.repo_root, True))
        self.assertEqual(fake_effects.capture_calls[0][0],
                         ["aws", "sts", "get-caller-identity", "--output", "json", "--profile", "prod-apply"])
        log_path = self.log_dir / f"ops-tf-apply-seoul-{STAMP_TEXT}.log"
        log_text = log_path.read_text()
        for checked_text in (out_text, log_text):
            self.assertIn("Creation complete in account <account:prod>", checked_text)
        self.assertIn(f"log {log_path}", err_text)
        self.assert_no_ids(out_text, err_text, log_text)

    def test_apply_takes_the_plan_file_by_a_relative_path(self):
        _, plan_path = self.cleared_plan()
        fake_effects = FakeEffects()
        exit_code, _, _ = self.run_main(["tf", "apply", str(plan_path.relative_to(self.repo_root))], fake_effects)
        self.assertEqual(exit_code, 0)
        self.assertEqual(fake_effects.stream_calls[0][0][-1], str(plan_path))

    def test_apply_refuses_a_plan_file_without_a_verdict_file(self):
        bare_plan = self.repo_root / "bare.plan"
        bare_plan.write_bytes(PLAN_BYTES)
        fake_effects = FakeEffects()
        with self.assertRaisesRegex(ops_cli.OpsError, r"is not a plan ops produced.*ops tf plan <stack>"):
            self.run_main(["tf", "apply", str(bare_plan)], fake_effects)
        self.assertEqual(fake_effects.stream_calls, [])

    def test_apply_refuses_a_blocked_verdict_and_names_its_addresses(self):
        _, plan_path = self.cleared_plan("terraform-show-guard-destroy-update.json", ("--expect", "aws_absent.x"))
        fake_effects = FakeEffects()
        with self.assertRaises(ops_cli.OpsError) as raised_error:
            self.run_main(["tf", "apply", str(plan_path)], fake_effects)
        for named_text in ("UNEXPECTED aws_iam_role_policy.old", "UNEXPECTED module.fleet.aws_instance.data",
                           "ABSENT aws_absent.x", "the guard blocked"):
            self.assertIn(named_text, str(raised_error.exception))
        self.assertEqual(fake_effects.stream_calls, [])

    def test_apply_refuses_a_plan_file_changed_after_it_was_judged(self):
        _, plan_path = self.cleared_plan()
        plan_path.write_bytes(PLAN_BYTES + b"changed")
        fake_effects = FakeEffects()
        with self.assertRaisesRegex(ops_cli.OpsError, "changed after it was judged"):
            self.run_main(["tf", "apply", str(plan_path)], fake_effects)
        self.assertEqual(fake_effects.stream_calls, [])

    def test_apply_refuses_an_env_that_disagrees_with_the_verdict(self):
        _, plan_path = self.cleared_plan()
        fake_effects = FakeEffects()
        with self.assertRaisesRegex(ops_cli.OpsError, "made with --env prod.*drop --env staging"):
            self.run_main(["--env", "staging", "tf", "apply", str(plan_path)], fake_effects)
        self.assertEqual(fake_effects.stream_calls, [])
        self.run_main(["tf", "apply", str(plan_path), "--env", "prod"], fake_effects)
        self.assertEqual(fake_effects.stream_calls[0][1]["AWS_PROFILE"], "prod-apply")

    def test_apply_needs_the_stack_initialized(self):
        _, plan_path = self.cleared_plan()
        (self.repo_root / "terraform" / "seoul" / ".terraform").rmdir()
        fake_effects = FakeEffects()
        with self.assertRaisesRegex(ops_cli.OpsError, "terraform/seoul is not initialized"):
            self.run_main(["tf", "apply", str(plan_path)], fake_effects)
        self.assertEqual((fake_effects.stream_calls, fake_effects.capture_calls), ([], []))

    def test_apply_without_the_apply_profile_refuses_and_prints_the_config_lines(self):
        _, plan_path = self.cleared_plan()
        config_file = self.repo_root / "aws-config"
        config_file.write_text(BASE_CONFIG_TEXT)
        fake_effects = FakeEffects()
        with self.assertRaises(ops_cli.OpsError) as raised_error:
            self.run_main(["tf", "apply", str(plan_path)], fake_effects)
        self.assertEqual(str(raised_error.exception).splitlines(), [
            f"profile 'prod-apply' is not in {config_file}; tf apply and replica restart run as the TerraformApply "
            f"permission set through the <env>-apply profiles, and nothing ran. Add these lines to {config_file}, "
            "then run aws sso login --sso-session danteplanner-apply:",
            "",
            "[sso-session danteplanner-apply]",
            f"sso_start_url = {START_URL}",
            "sso_region = us-west-2",
            "sso_registration_scopes = sso:account:access",
            "",
            *[profile_line for env_name in ("prod", "staging", "mgmt") for profile_line in (
                f"[profile {env_name}-apply]",
                "sso_session = danteplanner-apply",
                f"sso_account_id = <the sso_account_id of [profile {env_name}]>",
                "sso_role_name = TerraformApply",
                "region = us-west-2",
                "")],
            "If that login offers no TerraformApply role, terraform/organization has not been applied yet: "
            "apply it once by hand through scripts/ops/terraform-run.sh with the mgmt profile, typed with a "
            "leading !.",
        ])
        self.assertEqual((fake_effects.stream_calls, fake_effects.capture_calls), ([], []))

    def test_apply_lists_only_the_missing_apply_config(self):
        _, plan_path = self.cleared_plan()
        (self.repo_root / "aws-config").write_text(FAKE_CONFIG_TEXT.replace(
            "[profile prod-apply]", "[profile prod-apply-old]"))
        with self.assertRaises(ops_cli.OpsError) as raised_error:
            self.run_main(["tf", "apply", str(plan_path)], FakeEffects())
        refusal_text = str(raised_error.exception)
        self.assertIn("[profile prod-apply]\n", refusal_text)
        for absent_text in ("[sso-session danteplanner-apply]", "[profile staging-apply]", "[profile mgmt-apply]"):
            self.assertNotIn(absent_text, refusal_text)

    def test_apply_names_the_apply_login_when_its_session_expired(self):
        _, plan_path = self.cleared_plan()
        fake_effects = FakeEffects(session_rows={"prod-apply": (255, EXPIRED_STDERR)})
        with self.assertRaisesRegex(ops_cli.OpsError, "profile 'prod-apply' has expired; run: "
                                                      "aws sso login --sso-session danteplanner-apply$"):
            self.run_main(["tf", "apply", str(plan_path)], fake_effects)
        self.assertEqual(fake_effects.stream_calls, [])

    def test_reads_and_plans_keep_the_env_profile_without_any_apply_profile(self):
        (self.repo_root / "aws-config").write_text(BASE_CONFIG_TEXT)
        fake_effects = FakeEffects(show_text=(FIXTURE_DIR / "terraform-show-no-changes.json").read_text())
        for argv_words in (["logs", "{app=\"x\"}"], ["metrics", "up"], ["tf", "plan", "seoul"]):
            with self.subTest(argv_words=argv_words):
                self.assertEqual(self.run_main(argv_words, fake_effects)[0], 0)
        self.assertEqual({call_row[1]["AWS_PROFILE"] for call_row in fake_effects.stream_calls}, {"prod"})


START_REFUSAL = "ERROR 1644 (45000) at line 1: Replication has encountered an error\n"
MAY_ALREADY_RUN = "ERROR 1644 (45000) at line 1: Replication may already be running\n"
UNREACHABLE_ERROR = "ERROR 2003 (HY000): Can't connect to MySQL server on '127.0.0.1:3306' (111)\n"
ACCESS_DENIED_ERROR = "ERROR 1045 (28000): Access denied for user 'admin'@'10.0.1.5' (using password: YES)\n"
FAILED_READS = {"unreadable": UNREACHABLE_ERROR, "denied": ACCESS_DENIED_ERROR}
SEOUL_TUNNEL_ROW = (4242, plugin_argv("3306", SEOUL_HOST, "ap-northeast-2"))
REPLICA_NAME = Path(ops_cli.REPLICA_SCRIPT).name
TUNNEL_NAME = Path(ops_cli.TUNNEL_SCRIPT).name


def replica_fixture(fixture_name):
    return (FIXTURE_DIR / f"replica-status-{fixture_name}.txt").read_text()


def next_or_last(value_queue):
    return value_queue.pop(0) if len(value_queue) > 1 else value_queue[0]


class ReplicaEffects(FakeEffects):
    def __init__(self, status_names, start_runs=((0, ""),), stop_code=0, check_run=(0, ""), tunnel_start=(0, ""),
                 check_text="read danteplanner/rds/master-password\n", interrupt_at=None, failure_at=None,
                 close_failure=None, sleep_signal=None, fills_disk_at=None, kills_terminal_at=None,
                 tunnel_stop=(0, ""), **fake_args):
        super().__init__(**fake_args)
        self.failure_at = failure_at if failure_at else ((interrupt_at, KeyboardInterrupt()) if interrupt_at else None)
        self.close_failure = close_failure
        self.tunnel_stop = tunnel_stop
        self.sleep_signal = sleep_signal
        self.fills_disk_at = fills_disk_at
        self.disk_full = False
        self.kills_terminal_at = kills_terminal_at
        self.terminal_dead = False
        self.status_texts = [fixture_name if fixture_name in FAILED_READS else replica_fixture(fixture_name)
                             for fixture_name in status_names]
        self.call_counts = {}
        self.start_runs = list(start_runs)
        self.stop_code = stop_code
        self.check_run = check_run
        self.check_text = check_text
        self.tunnel_start = tunnel_start
        self.script_calls = []
        self.sleep_calls = []

    def count_call(self, call_kind):
        self.call_counts[call_kind] = self.call_counts.get(call_kind, 0) + 1
        if self.fills_disk_at == call_kind:
            self.disk_full = True
        if self.kills_terminal_at == call_kind:
            self.terminal_dead = True
        if self.failure_at and self.failure_at[0] == (call_kind, self.call_counts[call_kind]):
            raise self.failure_at[1]

    def run_split(self, command_argv, child_env, work_dir):
        self.stream_calls.append((tuple(command_argv), child_env, work_dir, False))
        script_call = (Path(command_argv[0]).name, *command_argv[1:])
        self.script_calls.append(script_call)
        if script_call[0] == REPLICA_NAME:
            self.count_call(script_call[1])
        if script_call[:2] == (TUNNEL_NAME, "start"):
            self.count_call("tunnel start")
        if script_call[:2] == (TUNNEL_NAME, "start"):
            tunnel_code, tunnel_err = self.tunnel_start
            tunnel_out = "" if tunnel_code else f"tunnel up: 127.0.0.1:3306 -> {SEOUL_HOST}\n"
            return subprocess.CompletedProcess(command_argv, tunnel_code, tunnel_out, tunnel_err)
        if script_call[0] == TUNNEL_NAME:
            if self.close_failure:
                raise self.close_failure
            stop_code, stop_err = self.tunnel_stop
            stop_out = "" if stop_code else f"tunnel stopped (was -> {SEOUL_HOST})\n"
            return subprocess.CompletedProcess(command_argv, stop_code, stop_out, stop_err)
        mode_name = script_call[1]
        if mode_name == "check":
            check_code, check_err = self.check_run
            return subprocess.CompletedProcess(command_argv, check_code, "" if check_code else self.check_text,
                                               check_err)
        if mode_name == "status":
            status_text = next_or_last(self.status_texts)
            if status_text in FAILED_READS:
                return subprocess.CompletedProcess(command_argv, 1, "", FAILED_READS[status_text])
            return subprocess.CompletedProcess(command_argv, 0, status_text, "")
        if mode_name == "stop":
            return subprocess.CompletedProcess(command_argv, self.stop_code, "", "")
        start_code, start_err = next_or_last(self.start_runs)
        return subprocess.CompletedProcess(command_argv, start_code, "", start_err)

    def sleep_for(self, wait_seconds):
        self.sleep_calls.append(wait_seconds)
        if self.sleep_signal is not None:
            self.terminal_dead = self.terminal_dead or self.kills_terminal_at == "signal"
            signal.raise_signal(self.sleep_signal)
        self.count_call("sleep")


class DeadTerminal:
    def __init__(self, replica_effects, terminal_error):
        self.replica_effects = replica_effects
        self.terminal_error = terminal_error
        self.written_text = []

    def write(self, text_chunk):
        if self.replica_effects.terminal_dead:
            raise self.terminal_error
        self.written_text.append(text_chunk)
        return len(text_chunk)

    def flush(self):
        if self.replica_effects.terminal_dead:
            raise self.terminal_error


def replica_calls(*mode_names, opens_tunnel=True):
    tunnel_start = ((TUNNEL_NAME, "start", "seoul"),) if opens_tunnel else ()
    tunnel_stop = ((TUNNEL_NAME, "stop", "seoul"),) if opens_tunnel else ()
    return [(REPLICA_NAME, "check"), *tunnel_start, *[(REPLICA_NAME, mode_name) for mode_name in mode_names],
            *tunnel_stop]


class ReplicaStateTest(unittest.TestCase):
    def test_each_recorded_status_is_one_state(self):
        self.assertEqual(ops_cli.replica_state(replica_fixture("running")), ops_cli.Running(
            "1", "f2bd313f-efb6-11f1-a24a-1e44769bce34:1-9,f2efe522-efb6-11f1-9084-062828f53fd1:1-5", ""))
        self.assertEqual(ops_cli.replica_state(replica_fixture("stopped")), ops_cli.Stopped("No", "No"))
        errored_state = ops_cli.replica_state(replica_fixture("errored"))
        self.assertIsInstance(errored_state, ops_cli.Errored)
        self.assertEqual((errored_state.io_errno, errored_state.sql_errno), ("0", "1062"))
        self.assertTrue(errored_state.sql_error.startswith("Coordinator stopped because there were error(s)"))
        for fixture_name in ("primary", "detached"):
            with self.subTest(fixture_name=fixture_name):
                not_replica = ops_cli.replica_state(replica_fixture(fixture_name))
                self.assertIsInstance(not_replica, ops_cli.NotAReplica)
                self.assertIn("it reached a primary", not_replica.reason_text)

    def test_running_threads_with_a_recorded_errno_are_running(self):
        stale_text = (replica_fixture("running")
                      .replace("Last_IO_Errno: 0", "Last_IO_Errno: 2003")
                      .replace("Last_IO_Error: ", "Last_IO_Error: error reconnecting to source 'repl@src:3306'"))
        stale_state = ops_cli.replica_state(stale_text)
        self.assertIsInstance(stale_state, ops_cli.Running)
        self.assertEqual(stale_state.stale_error, "Last_IO_Errno 2003: error reconnecting to source 'repl@src:3306'")
        self.assertIn("a past error is still recorded: Last_IO_Errno 2003", ops_cli.state_line(stale_state))
        stopped_text = stale_text.replace("Replica_IO_Running: Yes", "Replica_IO_Running: Connecting")
        self.assertEqual(ops_cli.replica_state(stopped_text).io_errno, "2003")


class ReplicaRestartTest(RepoCase):
    def restart_run(self, replica_effects, *env_words):
        return self.run_main([*env_words, "replica", "restart"], replica_effects)

    def log_text(self):
        return (self.log_dir / f"ops-replica-restart-{STAMP_TEXT}.log").read_text()

    def test_a_running_replica_is_stopped_started_and_read_back(self):
        replica_effects = ReplicaEffects(("running", "running"))
        exit_code, out_text, err_text = self.restart_run(replica_effects)
        self.assertEqual(exit_code, 0)
        self.assertEqual(replica_effects.script_calls, replica_calls("status", "stop", "start", "status"))
        self.assertEqual(replica_effects.sleep_calls, [ops_cli.REPLICA_SETTLE_SECONDS])
        self.assertIn("status before: Running (Seconds_Behind_Source 1", out_text)
        self.assertIn("status after start attempt 1/5: Running", out_text)
        self.assertIn("replica restart: Restarted: Running", out_text)
        self.assertTrue(all(call_row[1]["AWS_PROFILE"] == "prod-apply" for call_row in replica_effects.stream_calls))
        self.assertIn(f"log {self.log_dir / f'ops-replica-restart-{STAMP_TEXT}.log'}", err_text)
        self.assertIn("Replica_IO_Running: Yes", self.log_text())
        self.assertIn("# ops: exit 0", self.log_text())

    def test_an_open_seoul_tunnel_is_reused_and_left_open(self):
        replica_effects = ReplicaEffects(("running", "running"), process_list=[SEOUL_TUNNEL_ROW])
        exit_code, out_text, _ = self.restart_run(replica_effects)
        self.assertEqual(exit_code, 0)
        self.assertEqual(replica_effects.script_calls,
                         replica_calls("status", "stop", "start", "status", opens_tunnel=False))
        self.assertIn("reusing the open seoul tunnel; it stays open", out_text)

    def test_a_refused_start_is_retried_after_the_wait(self):
        replica_effects = ReplicaEffects(("running", "stopped", "running"),
                                         start_runs=((1, START_REFUSAL), (0, "")))
        exit_code, out_text, _ = self.restart_run(replica_effects)
        self.assertEqual(exit_code, 0)
        self.assertEqual(replica_effects.script_calls,
                         replica_calls("status", "stop", "start", "status", "start", "status"))
        self.assertEqual(replica_effects.sleep_calls,
                         [ops_cli.REPLICA_RETRY_SECONDS, ops_cli.REPLICA_SETTLE_SECONDS])
        self.assertIn("start attempt 1/5: refused: ERROR 1644 (45000) at line 1: Replication has encountered an "
                      "error; reading the status and retrying in 30s", out_text)
        self.assertIn("status after start attempt 1/5: Stopped (Replica_IO_Running No, Replica_SQL_Running No)",
                      out_text)
        self.assertIn("start attempt 2/5: accepted", out_text)
        self.assertIn("replica restart: Restarted", out_text)

    def test_a_start_refused_every_time_leaves_it_stopped_and_names_the_next_command(self):
        replica_effects = ReplicaEffects(("running", "stopped"), start_runs=((1, START_REFUSAL),))
        exit_code, out_text, _ = self.restart_run(replica_effects)
        self.assertEqual(exit_code, ops_cli.REPLICA_NOT_RESTARTED_EXIT)
        self.assertNotEqual(exit_code, 0)
        self.assertEqual(replica_effects.script_calls,
                         replica_calls("status", "stop", *["start", "status"] * ops_cli.REPLICA_START_ATTEMPTS))
        self.assertEqual(replica_effects.sleep_calls, [ops_cli.REPLICA_RETRY_SECONDS] * 5)
        self.assertIn("replica restart: NotRestarted: replication is NOT running after 5 start attempts", out_text)
        self.assertIn("  last status: Stopped (Replica_IO_Running No, Replica_SQL_Running No)", out_text)
        self.assertIn(f"  run next:    ! {CLI_TEXT} replica restart\n"
                      "  (from Stopped it only starts replication; it issues no stop)", out_text)

    def not_restarted_tail(self, final_name):
        replica_effects = ReplicaEffects(("running", final_name), start_runs=((1, START_REFUSAL),))
        exit_code, out_text, _ = self.restart_run(replica_effects)
        self.assertEqual(exit_code, ops_cli.REPLICA_NOT_RESTARTED_EXIT)
        return out_text.split("replica restart: NotRestarted:", 1)[1]

    def test_a_stopped_end_names_a_restart_the_state_machine_accepts(self):
        tail_text = self.not_restarted_tail("stopped")
        self.assertIn(f"! {CLI_TEXT} replica restart", tail_text)
        replica_effects = ReplicaEffects(("stopped", "running"))
        exit_code, _, _ = self.restart_run(replica_effects)
        self.assertEqual(exit_code, 0)
        self.assertIn((REPLICA_NAME, "start"), replica_effects.script_calls)
        self.assertNotIn((REPLICA_NAME, "stop"), replica_effects.script_calls)

    def test_an_errored_end_names_no_command_and_points_at_the_docs(self):
        tail_text = self.not_restarted_tail("errored")
        self.assertTrue(tail_text.startswith(" replication is in error after 5 start attempts"), tail_text)
        self.assertIn("last status: Errored (Last_IO_Errno 0: -; Last_SQL_Errno 1062: Coordinator stopped", tail_text)
        self.assertIn("replica restart refuses an errored replica, and no ops command clears a replication error",
                      tail_text)
        self.assertIn("see \"Restart the replica's replication\" in docs/external-access.md", tail_text)
        self.assertNotIn("! ", tail_text)
        self.assertNotIn("run next", tail_text)
        self.assertIn("## Restart the replica's replication",
                      (REPO_ROOT / "docs" / "external-access.md").read_text())

    def test_an_unreadable_end_names_only_the_status_read(self):
        tail_text = self.not_restarted_tail("unreadable")
        self.assertTrue(tail_text.startswith(" the replication state is unknown after 5 start attempts: the status "
                                             "could not be read, and replication may be running"), tail_text)
        self.assertNotIn("NOT running", tail_text)
        self.assertNotIn("another account", tail_text)
        self.assertIn(f"last status: Unreadable ({UNREACHABLE_ERROR.strip()})", tail_text)
        self.assertIn("the status could not be read", tail_text)
        self.assertIn(f"  {CLI_TEXT} sql 'SHOW REPLICA STATUS\\G' --site seoul", tail_text)
        self.assertNotIn("replica restart", tail_text.split("the status could not be read", 1)[1])
        self.assertNotIn("! ", tail_text)

    def test_access_denied_names_another_account_behind_the_tunnel(self):
        tail_text = self.not_restarted_tail("denied")
        self.assertIn("the tunnel may reach another account's database with the same name", tail_text)
        replica_effects = ReplicaEffects(("denied",))
        exit_code, out_text, _ = self.restart_run(replica_effects)
        self.assertEqual(exit_code, ops_cli.REPLICA_REFUSED_EXIT)
        self.assertIn("ERROR 1045 (28000)", out_text)
        self.assertIn("The tunnel check compares the instance name and region only", out_text)

    def interrupted_run(self, status_names, interrupt_at, start_runs=((0, ""),)):
        replica_effects = ReplicaEffects(status_names, start_runs=start_runs, interrupt_at=interrupt_at)
        exit_code, out_text, _ = self.restart_run(replica_effects)
        self.assertEqual(exit_code, ops_cli.REPLICA_INTERRUPTED_EXIT)
        self.assertEqual(replica_effects.script_calls[-1], (TUNNEL_NAME, "stop", "seoul"))
        self.assertIn("# ops: exit 130", self.log_text())
        return replica_effects, out_text

    def test_an_interrupt_before_the_stop_changes_nothing_and_says_so(self):
        replica_effects, out_text = self.interrupted_run(("running",), ("status", 1))
        self.assertEqual(replica_effects.script_calls, replica_calls("status"))
        self.assertIn("replica restart: Unfinished before any stop or start was issued (interrupted (Ctrl-C)); "
                      "nothing was changed", out_text)
        self.assertNotIn("! ", out_text)

    def assert_after_change_lines(self, out_text, cause_text):
        self.assertIn(f"replica restart: Unfinished after a stop or start was issued ({cause_text}); replication may "
                      "be stopped", out_text)
        self.assertIn(f"  {CLI_TEXT} sql 'SHOW REPLICA STATUS\\G' --site seoul", out_text)
        self.assertIn(f"  run next:    ! {CLI_TEXT} replica restart", out_text)

    def test_an_interrupt_at_or_after_the_stop_names_the_status_read_and_the_restart(self):
        for status_names, interrupt_at, start_runs, mode_names in (
                (("running",), ("start", 1), ((0, ""),), ("status", "stop", "start")),
                (("running", "stopped"), ("sleep", 1), ((1, START_REFUSAL),), ("status", "stop", "start")),
                (("running", "stopped"), ("status", 2), ((0, ""),), ("status", "stop", "start", "status"))):
            with self.subTest(interrupt_at=interrupt_at):
                replica_effects, out_text = self.interrupted_run(status_names, interrupt_at, start_runs)
                self.assertEqual(replica_effects.script_calls, replica_calls(*mode_names))
                self.assert_after_change_lines(out_text, "interrupted (Ctrl-C)")

    def test_any_error_after_the_stop_is_unfinished_with_its_cause(self):
        for failure_at, cause_text in (
                (("status", 2), OSError(errno.ENOMEM, "Cannot allocate memory")),
                (("start", 1), ops_cli.OpsError("rds-replica-restart.sh is not installed or not on PATH")),
                (("start", 1), RuntimeError("worker vanished"))):
            with self.subTest(cause=repr(cause_text)):
                replica_effects = ReplicaEffects(("running", "running"), failure_at=(failure_at, cause_text))
                exit_code, out_text, err_text = self.restart_run(replica_effects)
                self.assertEqual(exit_code, ops_cli.REPLICA_UNFINISHED_EXIT)
                self.assertNotIn(exit_code, (0, ops_cli.REPLICA_REFUSED_EXIT, ops_cli.REPLICA_NOT_RESTARTED_EXIT,
                                             ops_cli.REPLICA_INTERRUPTED_EXIT))
                self.assert_after_change_lines(out_text, f"{type(cause_text).__name__}: {cause_text}")
                self.assertEqual(replica_effects.script_calls[-1], (TUNNEL_NAME, "stop", "seoul"))
                self.assertNotIn("Traceback", out_text + err_text)

    def test_every_ending_before_a_change_says_nothing_was_changed_with_a_documented_code(self):
        secret_error = "cannot read danteplanner/rds/master-password\n"
        tunnel_error = "An error occurred (ExpiredToken) when calling the DescribeDBInstances operation\n"
        for effect_args, expected_line, expected_exit, expected_calls in (
                ({"tunnel_start": (254, tunnel_error)},
                 "replica restart: Refused, nothing was changed: the seoul tunnel did not open (script exit 254: An "
                 "error occurred (ExpiredToken)", ops_cli.REPLICA_REFUSED_EXIT,
                 [(REPLICA_NAME, "check"), (TUNNEL_NAME, "start", "seoul")]),
                ({"check_run": (255, secret_error)},
                 "replica restart: Refused, nothing was changed: the master password could not be read (script exit "
                 "255: cannot read danteplanner/rds/master-password); no tunnel was opened",
                 ops_cli.REPLICA_REFUSED_EXIT, [(REPLICA_NAME, "check")]),
                ({"interrupt_at": ("tunnel start", 1)},
                 "replica restart: Unfinished before any stop or start was issued (interrupted (Ctrl-C)); nothing was "
                 "changed", ops_cli.REPLICA_INTERRUPTED_EXIT,
                 [(REPLICA_NAME, "check"), (TUNNEL_NAME, "start", "seoul"), (TUNNEL_NAME, "stop", "seoul")]),
                ({"failure_at": (("tunnel start", 1), OSError(errno.EAGAIN, "Resource temporarily unavailable"))},
                 "replica restart: Unfinished before any stop or start was issued (BlockingIOError: [Errno 11] "
                 "Resource temporarily unavailable); nothing was changed", ops_cli.REPLICA_REFUSED_EXIT,
                 [(REPLICA_NAME, "check"), (TUNNEL_NAME, "start", "seoul"), (TUNNEL_NAME, "stop", "seoul")])):
            with self.subTest(expected_line=expected_line):
                replica_effects = ReplicaEffects(("running",), **effect_args)
                exit_code, out_text, err_text = self.restart_run(replica_effects)
                self.assertEqual(exit_code, expected_exit)
                self.assertIn(expected_line, out_text)
                self.assertEqual(replica_effects.script_calls, expected_calls)
                self.assertIn(f"# ops: exit {expected_exit}", Path(err_text.rsplit(", log ", 1)[1].strip()).read_text())

    def dead_terminal_run(self, replica_effects, terminal_error):
        dead_terminal = DeadTerminal(replica_effects, terminal_error)
        err_buffer = io.StringIO()
        with contextlib.redirect_stdout(dead_terminal), contextlib.redirect_stderr(err_buffer):
            exit_code = ops_cli.main(["replica", "restart"], replica_effects, str(self.repo_root), RUN_MOMENT,
                                     self.repo_paths)
        return exit_code, "".join(dead_terminal.written_text), err_buffer.getvalue()

    def test_a_dead_terminal_after_the_stop_leaves_the_outcome_in_the_log_and_its_exit_code(self):
        for terminal_error in (BrokenPipeError(errno.EPIPE, "Broken pipe"), OSError(errno.EIO, "Input/output error")):
            with self.subTest(terminal_error=repr(terminal_error)):
                replica_effects = ReplicaEffects(("running", "running"), kills_terminal_at="stop",
                                                 failure_at=(("start", 1), RuntimeError("worker vanished")))
                exit_code, shown_text, err_text = self.dead_terminal_run(replica_effects, terminal_error)
                self.assertEqual(exit_code, ops_cli.REPLICA_UNFINISHED_EXIT)
                log_text = Path(err_text.rsplit(", log ", 1)[1].strip()).read_text()
                self.assertIn("# ops: replica restart: Unfinished after a stop or start was issued (RuntimeError: "
                              "worker vanished); replication may be stopped", log_text)
                self.assertIn(f"# ops:   run next:    ! {CLI_TEXT} replica restart", log_text)
                self.assertIn("# ops: exit 4", log_text)
                self.assertIn("# ops: the terminal's stdout stopped taking output", log_text)
                self.assertNotIn("Unfinished", shown_text)
                self.assertIn("stdout", replica_effects.silenced_streams)
                self.assertEqual(replica_effects.script_calls[-1], (TUNNEL_NAME, "stop", "seoul"))

    def test_a_tunnel_stop_that_exits_non_zero_says_the_tunnel_may_be_open(self):
        replica_effects = ReplicaEffects(("running", "running"),
                                         tunnel_stop=(1, "port 3306 still held by 4242 after SIGTERM\n"))
        exit_code, out_text, err_text = self.restart_run(replica_effects)
        self.assertEqual(exit_code, 0)
        close_text = ("closing the seoul tunnel did not finish (script exit 1: port 3306 still held by 4242 after "
                      f"SIGTERM); it may still be open: {CLI_TEXT} tunnel stop")
        self.assertIn(close_text, out_text)
        self.assertLess(out_text.index("replica restart: Restarted: Running"), out_text.index(close_text))
        self.assertIn("port 3306 still held by 4242 after SIGTERM", err_text)

    def test_a_log_directory_that_cannot_be_made_changes_nothing_and_says_so(self):
        (self.repo_root / ".claude" / "reports" / "logs").write_text("a file where the log directory goes")
        replica_effects = ReplicaEffects(("running",))
        exit_code, out_text, err_text = self.restart_run(replica_effects)
        self.assertEqual(exit_code, ops_cli.REPLICA_REFUSED_EXIT)
        self.assertIn("replica restart: Unfinished before any stop or start was issued (FileExistsError: ", out_text)
        self.assertIn("); nothing was changed", out_text)
        self.assertIn("ops: exit 1, log none", err_text)
        self.assertEqual(replica_effects.script_calls, [])

    def test_a_full_disk_after_the_stop_warns_and_the_restart_goes_on(self):
        replica_effects = ReplicaEffects(("running", "running"), fills_disk_at="stop")
        written_chunks = []

        @contextlib.contextmanager
        def full_disk_log(log_path, open_mode):
            class FullDiskWriter:
                def write(self, text_chunk):
                    if replica_effects.disk_full:
                        raise OSError(errno.ENOSPC, "No space left on device")
                    written_chunks.append(text_chunk)

                def flush(self):
                    self.write("")

                def end_output(self):
                    self.write("")
            yield FullDiskWriter()

        with unittest.mock.patch.object(sys.modules["opscli.replica"], "redacted_log", full_disk_log):
            exit_code, out_text, err_text = self.restart_run(replica_effects)
        self.assertEqual(exit_code, 0)
        self.assertEqual(replica_effects.script_calls, replica_calls("status", "stop", "start", "status"))
        self.assertIn("ops: the log stopped being written (OSError: [Errno 28] No space left on device); the run goes "
                      "on", err_text)
        self.assertIn("replica restart: Restarted: Running", out_text)
        self.assertIn("ops: exit 0, log", err_text)

    def test_a_failed_tunnel_close_keeps_the_printed_outcome(self):
        restarted_text = "replica restart: Restarted: Running"
        for interrupt_at, start_runs, status_names, outcome_text, close_failure, expected_exit in (
                (("sleep", 1), ((1, START_REFUSAL),), ("running", "stopped"),
                 "replica restart: Unfinished after a stop or start was issued", KeyboardInterrupt(),
                 ops_cli.REPLICA_INTERRUPTED_EXIT),
                (None, ((0, ""),), ("running", "running"), restarted_text, KeyboardInterrupt(), 0),
                (None, ((0, ""),), ("running", "running"), restarted_text,
                 OSError(errno.ENOMEM, "Cannot allocate memory"), 0),
                (None, ((1, START_REFUSAL),), ("running", "stopped"),
                 "replica restart: NotRestarted: replication is NOT running", KeyboardInterrupt(),
                 ops_cli.REPLICA_NOT_RESTARTED_EXIT)):
            with self.subTest(outcome_text=outcome_text, close_failure=repr(close_failure)):
                replica_effects = ReplicaEffects(status_names, start_runs=start_runs, interrupt_at=interrupt_at,
                                                 close_failure=close_failure)
                exit_code, out_text, err_text = self.restart_run(replica_effects)
                self.assertEqual(exit_code, expected_exit)
                log_path = Path(err_text.rsplit(", log ", 1)[1].strip())
                self.assertEqual(replica_effects.script_calls[-1], (TUNNEL_NAME, "stop", "seoul"))
                close_text = f"); it may still be open: {CLI_TEXT} tunnel stop"
                self.assertIn("closing the seoul tunnel did not finish (", out_text)
                self.assertIn(close_text, out_text)
                self.assertLess(out_text.index(outcome_text), out_text.index(close_text))
                self.assertIn(f"# ops: exit {expected_exit}", log_path.read_text())

    def test_sigterm_and_sighup_become_the_interrupt_outcome_and_the_handlers_are_restored(self):
        for sent_signal in (signal.SIGTERM, signal.SIGHUP):
            with self.subTest(sent_signal=sent_signal.name):
                def previous_handler(signal_number, stack_frame):
                    raise AssertionError(f"{sent_signal.name} reached the handler installed before the run")
                saved_handlers = {signal_number: signal.signal(signal_number, previous_handler)
                                  for signal_number in (signal.SIGTERM, signal.SIGHUP)}
                try:
                    replica_effects = ReplicaEffects(("running", "stopped"), start_runs=((1, START_REFUSAL),),
                                                     sleep_signal=sent_signal, kills_terminal_at="signal")
                    exit_code, shown_text, err_text = self.dead_terminal_run(
                        replica_effects, OSError(errno.EIO, "Input/output error"))
                    for signal_number in (signal.SIGTERM, signal.SIGHUP):
                        self.assertIs(signal.getsignal(signal_number), previous_handler)
                finally:
                    for signal_number, saved_handler in saved_handlers.items():
                        signal.signal(signal_number, saved_handler)
                self.assertEqual(exit_code, ops_cli.REPLICA_INTERRUPTED_EXIT)
                log_text = Path(err_text.rsplit(", log ", 1)[1].strip()).read_text()
                self.assertIn(f"# ops: replica restart: Unfinished after a stop or start was issued (interrupted by "
                              f"{sent_signal.name}); replication may be stopped", log_text)
                self.assertIn("# ops: exit 130", log_text)
                self.assertNotIn("Unfinished", shown_text)
                self.assertEqual(replica_effects.script_calls[-1], (TUNNEL_NAME, "stop", "seoul"))

    def test_the_exit_codes_are_the_documented_table(self):
        access_text = (REPO_ROOT / "docs" / "external-access.md").read_text()
        for exit_code in (0, ops_cli.REPLICA_REFUSED_EXIT, ops_cli.REPLICA_NOT_RESTARTED_EXIT,
                          ops_cli.REPLICA_UNFINISHED_EXIT, ops_cli.REPLICA_INTERRUPTED_EXIT):
            self.assertRegex(access_text, rf"(?m)^\| {exit_code} \|")
        self.assertIn("the table in docs/external-access.md", ops_cli.USAGE_TEXT)
        self.assertIn("the table in `docs/external-access.md`", (SKILL_DIR / "SKILL.md").read_text())

    def test_the_next_command_keeps_the_env(self):
        replica_effects = ReplicaEffects(("stopped",), start_runs=((1, START_REFUSAL),))
        _, out_text, _ = self.restart_run(replica_effects, "--env", "staging")
        self.assertIn(f"  run next:    ! {CLI_TEXT} --env staging replica restart", out_text)
        self.assertTrue(all(call_row[1]["AWS_PROFILE"] == "staging-apply"
                            for call_row in replica_effects.stream_calls))

    def test_may_already_be_running_counts_only_when_the_status_runs(self):
        replica_effects = ReplicaEffects(("running", "running"), start_runs=((1, MAY_ALREADY_RUN),))
        exit_code, out_text, _ = self.restart_run(replica_effects)
        self.assertEqual(exit_code, 0)
        self.assertIn("refused: ERROR 1644 (45000) at line 1: Replication may already be running", out_text)
        self.assertIn("replica restart: Restarted", out_text)
        replica_effects = ReplicaEffects(("running", "stopped"), start_runs=((1, MAY_ALREADY_RUN),))
        exit_code, out_text, _ = self.restart_run(replica_effects)
        self.assertEqual(exit_code, ops_cli.REPLICA_NOT_RESTARTED_EXIT)

    def test_a_primary_is_refused_and_nothing_is_called(self):
        for fixture_name in ("primary", "detached"):
            with self.subTest(fixture_name=fixture_name):
                replica_effects = ReplicaEffects((fixture_name,))
                exit_code, out_text, _ = self.restart_run(replica_effects)
                self.assertEqual(exit_code, ops_cli.REPLICA_REFUSED_EXIT)
                self.assertEqual(replica_effects.script_calls, replica_calls("status"))
                self.assertEqual(replica_effects.sleep_calls, [])
                self.assertIn("replica restart: Refused, nothing was changed:", out_text)
                self.assertIn("it reached a primary, not the replica", out_text)

    def test_an_errored_replica_is_refused_with_its_error(self):
        replica_effects = ReplicaEffects(("errored",))
        exit_code, out_text, _ = self.restart_run(replica_effects)
        self.assertEqual(exit_code, ops_cli.REPLICA_REFUSED_EXIT)
        self.assertEqual(replica_effects.script_calls, replica_calls("status"))
        self.assertIn("a stop would keep it down: Errored (Last_IO_Errno 0: -; Last_SQL_Errno 1062: Coordinator "
                      "stopped", out_text)

    def test_a_stopped_replica_gets_only_the_start(self):
        replica_effects = ReplicaEffects(("stopped", "running"))
        exit_code, out_text, _ = self.restart_run(replica_effects)
        self.assertEqual(exit_code, 0)
        self.assertEqual(replica_effects.script_calls, replica_calls("status", "start", "status"))
        self.assertIn("only the start is issued", out_text)

    def test_a_refused_stop_of_a_running_replica_changes_nothing(self):
        replica_effects = ReplicaEffects(("running", "running"), stop_code=1)
        exit_code, out_text, _ = self.restart_run(replica_effects)
        self.assertEqual(exit_code, ops_cli.REPLICA_REFUSED_EXIT)
        self.assertEqual(replica_effects.script_calls, replica_calls("status", "stop", "status"))
        self.assertIn("the stop was refused", out_text)

    def test_a_tunnel_open_to_oregon_is_refused_before_anything_runs(self):
        replica_effects = ReplicaEffects(("running",), process_list=[
            (4242, plugin_argv("3306", OREGON_HOST, "us-west-2"))])
        with self.assertRaisesRegex(ops_cli.OpsError, f"open to oregon, not seoul.*{CLI_TEXT} tunnel stop"):
            self.restart_run(replica_effects)
        self.assertEqual(replica_effects.script_calls, [])

    def test_an_unreadable_secret_stops_before_the_tunnel(self):
        secret_error = ("cannot read danteplanner/rds/master-password — create it per "
                        "docs/runbooks/secrets-consolidation.md step 1\n")
        replica_effects = ReplicaEffects(("running",), check_run=(1, secret_error))
        exit_code, out_text, err_text = self.restart_run(replica_effects)
        self.assertEqual(exit_code, 1)
        self.assertEqual(replica_effects.script_calls, [(REPLICA_NAME, "check")])
        self.assertIn(secret_error, err_text)
        self.assertIn("Refused, nothing was changed: the master password could not be read (script exit 1: ", out_text)

    def test_an_expired_session_stops_before_any_script(self):
        replica_effects = ReplicaEffects(("running",), session_rows={"prod-apply": (255, EXPIRED_STDERR)})
        with self.assertRaisesRegex(ops_cli.OpsError, "aws sso login --sso-session danteplanner-apply$"):
            self.restart_run(replica_effects)
        self.assertEqual(replica_effects.script_calls, [])

    def test_a_missing_apply_profile_refuses_before_any_script(self):
        (self.repo_root / "aws-config").write_text(FAKE_CONFIG_TEXT.replace(
            "[profile staging-apply]", "[profile staging-apply-old]"))
        replica_effects = ReplicaEffects(("running",))
        with self.assertRaisesRegex(ops_cli.OpsError, r"profile 'staging-apply' is not in (.|\n)*"
                                                      r"\[profile staging-apply\]\nsso_session = danteplanner-apply"):
            self.restart_run(replica_effects, "--env", "staging")
        self.assertEqual((replica_effects.script_calls, replica_effects.capture_calls), ([], []))

    def test_an_account_without_a_seoul_replica_ends_at_the_tunnel(self):
        tunnel_error = "cannot resolve danteplanner-mysql-seoul in ap-northeast-2\n"
        replica_effects = ReplicaEffects(("running",), tunnel_start=(1, tunnel_error))
        exit_code, out_text, err_text = self.restart_run(replica_effects, "--env", "staging")
        self.assertEqual(exit_code, 1)
        self.assertEqual(replica_effects.script_calls, [(REPLICA_NAME, "check"), (TUNNEL_NAME, "start", "seoul")])
        self.assertIn(tunnel_error, err_text)
        self.assertIn("the seoul tunnel did not open", out_text)

    def test_a_password_in_any_output_is_redacted(self):
        replica_effects = ReplicaEffects(("running", "running"), check_text="MYSQL_PWD=hunter2x\n")
        _, out_text, err_text = self.restart_run(replica_effects)
        self.assertIn("MYSQL_PWD=<redacted>", out_text + self.log_text())
        for checked_text in (out_text, err_text, self.log_text()):
            self.assertNotIn("hunter2x", checked_text)


SWEEP_SCENARIOS = {
    "running replica": (("running", "running"), ((0, ""),)),
    "start refused then accepted": (("running", "stopped", "running"), ((1, START_REFUSAL), (0, ""))),
    "start refused always": (("running", "stopped"), ((1, START_REFUSAL),)),
    "stopped at entry": (("stopped", "running"), ((0, ""),)),
}
RAISED_FAULTS = {
    "OSError": lambda: OSError(errno.ENOMEM, "Cannot allocate memory"),
    "OpsError": lambda: ops_cli.OpsError("injected ops error"),
    "RuntimeError": lambda: RuntimeError("injected unexpected error"),
    "Ctrl-C": KeyboardInterrupt,
    "SIGTERM": lambda: ops_cli.SignalInterrupt("SIGTERM"),
}
DEAD_FAULTS = {"terminal dead from here": "terminal", "log dead from here": "log"}
SCRIPT_FAULT = "script exits 1"
FAULT_KINDS = (*RAISED_FAULTS, *DEAD_FAULTS, SCRIPT_FAULT)
OUTCOME_MARK = "replica restart: "
ACCEPTED_SILENCES = {
    "log and terminal both failed": "two faults that kill both the log and the terminal leave no channel to hold "
                                    "the outcome; the exit code is still the outcome's",
}


class SweepEffects(ReplicaEffects):
    def __init__(self, scenario_name, injected_faults=()):
        status_names, start_runs = SWEEP_SCENARIOS[scenario_name]
        super().__init__(status_names, start_runs=start_runs)
        self.injected_faults = dict(injected_faults)
        self.dead_from = {DEAD_FAULTS[fault_kind]: fault_position for fault_position, fault_kind in injected_faults
                          if fault_kind in DEAD_FAULTS}
        self.effect_position = 0
        self.effect_rows = []
        self.log_chunks, self.out_chunks, self.err_chunks = [], [], []
        self.dead_channels = set()
        self.issued = False
        self.refused_stop = False
        self.awaits_read_after_refusal = False
        self.refusal_left_running = False
        self.decided_exit = None
        self.last_running = False
        self.must_close = False
        self.close_attempted = False

    def effect(self, effect_kind, effect_detail):
        self.effect_position += 1
        self.effect_rows.append((self.effect_position, effect_kind, effect_detail))
        dead_start = self.dead_from.get(effect_kind)
        if dead_start is not None and self.effect_position >= dead_start:
            raise OSError(errno.EIO, f"injected: the {effect_kind} is gone")
        fault_kind = self.injected_faults.get(self.effect_position, "")
        if fault_kind in RAISED_FAULTS:
            raise RAISED_FAULTS[fault_kind]()
        return fault_kind == SCRIPT_FAULT and effect_kind == "script"

    def run_split(self, command_argv, child_env, work_dir):
        script_call = (Path(command_argv[0]).name, *command_argv[1:])
        changing_call = script_call[0] == REPLICA_NAME and script_call[1] in ("stop", "start")
        if script_call[:2] == (TUNNEL_NAME, "start"):
            self.must_close = True
        if script_call[:2] == (TUNNEL_NAME, "stop"):
            self.close_attempted = True
        try:
            exits_one = self.effect("script", " ".join(script_call))
        except BaseException:
            self.issued = self.issued or changing_call
            raise
        script_run = super().run_split(command_argv, child_env, work_dir)
        if exits_one:
            script_run = subprocess.CompletedProcess(command_argv, 1, "", "injected script failure\n")
        if changing_call and (script_call[1] == "start" or script_run.returncode == 0):
            self.issued = True
        elif changing_call:
            self.refused_stop = True
            self.awaits_read_after_refusal = True
        if script_call[:2] == (TUNNEL_NAME, "start") and script_run.returncode != 0:
            self.must_close = False
        if script_call[:2] == (REPLICA_NAME, "status"):
            self.last_running = (script_run.returncode == 0
                                 and isinstance(ops_cli.replica_state(script_run.stdout), ops_cli.Running))
            if self.awaits_read_after_refusal:
                self.refusal_left_running = self.last_running
                self.awaits_read_after_refusal = False
        return script_run

    def sleep_for(self, wait_seconds):
        self.effect("sleep", str(wait_seconds))
        super().sleep_for(wait_seconds)


class SweepChannel:
    def __init__(self, sweep_effects, channel_name, written_chunks):
        self.sweep_effects = sweep_effects
        self.channel_name = channel_name
        self.written_chunks = written_chunks

    def pass_effect(self, text_chunk):
        try:
            self.sweep_effects.effect("log" if self.channel_name == "log" else "terminal", text_chunk)
        except Exception:
            self.sweep_effects.dead_channels.add(self.channel_name)
            raise

    def write(self, text_chunk):
        self.pass_effect(text_chunk)
        self.written_chunks.append(text_chunk)
        return len(text_chunk)

    def flush(self):
        self.pass_effect("")


def outcome_text_in(text_chunks, line_prefix):
    return next((text_line[len(line_prefix):] for text_line in "".join(text_chunks).splitlines()
                 if text_line.startswith(line_prefix)), "")


def table_reading(outcome_text):
    interrupted = "was issued (interrupted" in outcome_text
    for text_start, says_change, table_exit in (
            ("Restarted:", True, 0),
            ("NotRestarted", True, ops_cli.REPLICA_NOT_RESTARTED_EXIT),
            ("Unfinished after a stop or start was issued (", True,
             ops_cli.REPLICA_INTERRUPTED_EXIT if interrupted else ops_cli.REPLICA_UNFINISHED_EXIT),
            ("Refused, nothing was changed", False, ops_cli.REPLICA_REFUSED_EXIT),
            ("Unfinished before any stop or start was issued (", False,
             ops_cli.REPLICA_INTERRUPTED_EXIT if interrupted else ops_cli.REPLICA_REFUSED_EXIT)):
        if outcome_text.startswith(text_start):
            return says_change, table_exit
    return None, None


def first_position(sweep_effects, effect_kind, text_start):
    return next((effect_position for effect_position, row_kind, effect_detail in sweep_effects.effect_rows
                 if row_kind == effect_kind and effect_detail.startswith(text_start)), None)


def invariant_breaks(sweep_effects, exit_code, escaped_text):
    found_breaks = [escaped_text] if escaped_text else []
    if sweep_effects.must_close and not sweep_effects.close_attempted:
        found_breaks.append("the tunnel this run opened was not closed")
    if sweep_effects.decided_exit is not None and exit_code != sweep_effects.decided_exit:
        found_breaks.append(f"exit {exit_code} differs from the decided outcome's {sweep_effects.decided_exit}")
    changed = sweep_effects.issued or (sweep_effects.refused_stop and not sweep_effects.refusal_left_running)
    log_live = "log" not in sweep_effects.dead_channels
    terminal_live = "stdout" not in sweep_effects.dead_channels
    if not log_live and not terminal_live:
        return found_breaks, "log and terminal both failed"
    log_outcome = outcome_text_in(sweep_effects.log_chunks, f"# ops: {OUTCOME_MARK}")
    shown_outcome = outcome_text_in(sweep_effects.out_chunks, OUTCOME_MARK)
    if terminal_live and not shown_outcome:
        found_breaks.append("the live terminal lacks the outcome")
    if changed and log_live:
        if not log_outcome or f"# ops: exit {exit_code}\n" not in "".join(sweep_effects.log_chunks):
            found_breaks.append("the live log lacks the outcome or its exit line")
        log_written = first_position(sweep_effects, "log", f"# ops: {OUTCOME_MARK}")
        shown_written = first_position(sweep_effects, "terminal", OUTCOME_MARK)
        if terminal_live and log_written and shown_written and shown_written < log_written:
            found_breaks.append("the outcome reached the terminal before the log")
    judged_outcome = log_outcome or shown_outcome
    says_change, table_exit = table_reading(judged_outcome)
    if says_change is None:
        found_breaks.append(f"no outcome the table names: {judged_outcome!r}")
        return found_breaks, ""
    if says_change != changed:
        found_breaks.append(f"the outcome says {'a' if says_change else 'no'} change was issued, but "
                            f"{'one was' if changed else 'none was'}: {judged_outcome[:60]!r}")
    if exit_code != table_exit:
        found_breaks.append(f"exit {exit_code} where the table gives {table_exit} for {judged_outcome[:60]!r}")
    if says_change and table_exit == 0 and not sweep_effects.last_running:
        found_breaks.append("Restarted without a last status read of Running")
    return found_breaks, ""


class FaultSweepTest(RepoCase):
    def sweep_run(self, scenario_name, injected_faults):
        sweep_effects = SweepEffects(scenario_name, injected_faults)
        replica_module = sys.modules["opscli.replica"]
        decided_report = replica_module.outcome_report

        def spied_report(replica_outcome, env_words):
            report_lines, decided_exit = decided_report(replica_outcome, env_words)
            sweep_effects.decided_exit = decided_exit
            return report_lines, decided_exit

        @contextlib.contextmanager
        def sweep_log(log_path, open_mode):
            yield SweepChannel(sweep_effects, "log", sweep_effects.log_chunks)

        escaped_text = ""
        with unittest.mock.patch.object(replica_module, "redacted_log", sweep_log), \
                unittest.mock.patch.object(replica_module, "outcome_report", spied_report), \
                contextlib.redirect_stdout(SweepChannel(sweep_effects, "stdout", sweep_effects.out_chunks)), \
                contextlib.redirect_stderr(SweepChannel(sweep_effects, "stderr", sweep_effects.err_chunks)):
            try:
                exit_code = ops_cli.main(["replica", "restart"], sweep_effects, str(self.repo_root), RUN_MOMENT,
                                         self.repo_paths)
            except KeyboardInterrupt:
                exit_code, escaped_text = ops_cli.REPLICA_INTERRUPTED_EXIT, "an interrupt escaped the command"
            except ops_cli.OpsError as ops_error:
                exit_code, escaped_text = 2, f"an ops error escaped the command: {ops_error}"
            except Exception as other_error:
                exit_code, escaped_text = 1, f"a traceback ended the command: {other_error!r}"
        for claimed_log in self.log_dir.glob("*"):
            claimed_log.unlink()
        return sweep_effects, exit_code, escaped_text

    def fault_kinds_at(self, effect_kind):
        return [fault_kind for fault_kind in FAULT_KINDS if fault_kind != SCRIPT_FAULT or effect_kind == "script"]

    def judged_run(self, scenario_name, injected_faults, sweep_tally):
        sweep_effects, exit_code, escaped_text = self.sweep_run(scenario_name, injected_faults)
        found_breaks, accepted_name = invariant_breaks(sweep_effects, exit_code, escaped_text)
        sweep_tally["runs"] += 1
        if accepted_name:
            sweep_tally["accepted"].add(accepted_name)
        if found_breaks:
            sweep_tally["breaks"].append(f"{scenario_name} {injected_faults}: {'; '.join(found_breaks)}")
        return sweep_effects

    def assert_tally(self, sweep_tally):
        self.assertLessEqual(sweep_tally["accepted"], set(ACCEPTED_SILENCES))
        self.assertEqual(sweep_tally["breaks"], [], f"{len(sweep_tally['breaks'])} of {sweep_tally['runs']} runs "
                                                    "break the invariant; the first ones:\n"
                                                    + "\n".join(sweep_tally["breaks"][:25]))

    def test_every_fault_at_every_effect_keeps_the_invariant(self):
        sweep_tally = {"runs": 0, "breaks": [], "accepted": set()}
        for scenario_name in SWEEP_SCENARIOS:
            clean_effects = self.judged_run(scenario_name, (), sweep_tally)
            for effect_position, effect_kind, _ in clean_effects.effect_rows:
                for fault_kind in self.fault_kinds_at(effect_kind):
                    self.judged_run(scenario_name, ((effect_position, fault_kind),), sweep_tally)
        self.assert_tally(sweep_tally)
        self.assertEqual(sweep_tally["accepted"], set())

    def test_a_second_fault_while_the_first_is_handled_keeps_the_invariant(self):
        sweep_tally = {"runs": 0, "breaks": [], "accepted": set()}
        for scenario_name in SWEEP_SCENARIOS:
            clean_effects = self.judged_run(scenario_name, (), sweep_tally)
            first_positions = sorted({next(effect_position for effect_position, effect_kind, effect_detail
                                           in clean_effects.effect_rows if row_test(effect_kind, effect_detail))
                                      for row_test in FIRST_FAULT_SAMPLES
                                      if any(row_test(effect_kind, effect_detail)
                                             for _, effect_kind, effect_detail in clean_effects.effect_rows)})
            for first_position in first_positions:
                first_kind_at = next(effect_kind for effect_position, effect_kind, _ in clean_effects.effect_rows
                                     if effect_position == first_position)
                for first_kind in self.fault_kinds_at(first_kind_at):
                    first_fault = (first_position, first_kind)
                    once_effects = self.judged_run(scenario_name, (first_fault,), sweep_tally)
                    outcome_position = next((effect_position for effect_position, _, effect_detail
                                             in once_effects.effect_rows
                                             if effect_position > first_position and OUTCOME_MARK in effect_detail),
                                            first_position + 1)
                    for second_position, second_kind_at, _ in once_effects.effect_rows:
                        if second_position < max(outcome_position, first_position + 1):
                            continue
                        for second_kind in self.fault_kinds_at(second_kind_at):
                            self.judged_run(scenario_name, (first_fault, (second_position, second_kind)), sweep_tally)
        self.assert_tally(sweep_tally)
        self.assertEqual(sweep_tally["accepted"], set(ACCEPTED_SILENCES))


    def first_break(self):
        for scenario_name in SWEEP_SCENARIOS:
            sweep_tally = {"runs": 0, "breaks": [], "accepted": set()}
            clean_effects = self.judged_run(scenario_name, (), sweep_tally)
            for effect_position, effect_kind, _ in clean_effects.effect_rows:
                for fault_kind in self.fault_kinds_at(effect_kind):
                    if sweep_tally["breaks"]:
                        return sweep_tally["breaks"][0]
                    self.judged_run(scenario_name, ((effect_position, fault_kind),), sweep_tally)
            if sweep_tally["breaks"]:
                return sweep_tally["breaks"][0]
        return ""

    def test_the_sweep_catches_each_mutation_of_the_restart(self):
        self.assertEqual(self.first_break(), "")
        missed_mutations = []
        for mutation_name, owner_name, function_name, mutation_edits in REPLICA_MUTATIONS:
            with self.subTest(mutation_name=mutation_name), \
                    mutant_patch(mutation_name, owner_name, function_name, mutation_edits):
                if not self.first_break():
                    missed_mutations.append(mutation_name)
        self.assertEqual(missed_mutations, [])


def mutant_patch(mutation_name, owner_name, function_name, mutation_edits):
    replica_module = sys.modules["opscli.replica"]
    if owner_name == "constant":
        return unittest.mock.patch.object(replica_module, function_name, mutation_edits)
    patched_owner = getattr(replica_module, owner_name) if owner_name else replica_module
    original_function = getattr(patched_owner, function_name)
    source_text = textwrap.dedent(inspect.getsource(original_function))
    for old_text, new_text in mutation_edits:
        if source_text.count(old_text) != 1:
            raise AssertionError(f"mutation '{mutation_name}' no longer applies to {function_name}: {old_text!r}")
        source_text = source_text.replace(old_text, new_text)
    module_code = compile(source_text, f"<mutant: {mutation_name}>", "exec")
    function_code = next(code_const for code_const in module_code.co_consts if isinstance(code_const, types.CodeType))
    mutant_function = types.FunctionType(function_code, replica_module.__dict__, function_name,
                                         original_function.__defaults__)
    mutant_function.__kwdefaults__ = original_function.__kwdefaults__
    return unittest.mock.patch.object(patched_owner, function_name, mutant_function)


REPLICA_MUTATIONS = (
    ("the Running check after a refused stop removed", "", "restart_outcome",
     (('"after the refused stop"), Running)', '"after the refused stop"), object)'),)),
    ("changed_replication never set", "ReplicaSteps", "run_script",
     (("self.changed_replication = self.changed_replication or changes_replication", "pass"),)),
    ("changed_replication set only after the call returns", "ReplicaSteps", "run_script",
     (("    self.changed_replication = self.changed_replication or changes_replication\n", ""),
      ("    self.log_step(steady_log, script_run.stdout",
       "    self.changed_replication = self.changed_replication or changes_replication\n"
       "    self.log_step(steady_log, script_run.stdout"))),
    ("the outcome written to the terminal before the log", "", "guarded_restart",
     ((r'''        for log_line in [*[f"# ops: {report_line}\n" for report_line in report_lines], f"\n# ops: exit {exit_code}\n"]:
            steadily(replica_steps.write_log, log_line)
        for report_line in report_lines:
            steadily(replica_steps.tell, report_line)
''', r'''        for report_line in report_lines:
            steadily(replica_steps.tell, report_line)
        for log_line in [*[f"# ops: {report_line}\n" for report_line in report_lines], f"\n# ops: exit {exit_code}\n"]:
            steadily(replica_steps.write_log, log_line)
'''),)),
    ("the tunnel close skipped on an interrupt", "", "owned_outcome",
     (("    except BaseException as stop_cause:\n",
       "    except BaseException as stop_cause:\n"
       "        replica_steps.tunnel_to_close = (replica_steps.tunnel_to_close\n"
       "                                         and not isinstance(stop_cause, KeyboardInterrupt))\n"),)),
    ("write_log catching only OSError", "ReplicaSteps", "write_log",
     (("except Exception as log_error:", "except OSError as log_error:"),)),
    ("steadily absorbing zero interrupts", "", "steadily",
     (("        except KeyboardInterrupt:\n            continue", "        except KeyboardInterrupt:\n            raise"),)),
    ("the after-change outcome text replaced by the before-change text", "", "unfinished_lines",
     (("    if not after_change:", "    if True:"),)),
    ("exit 4 replaced by 1", "constant", "REPLICA_UNFINISHED_EXIT", 1),
)


FIRST_FAULT_SAMPLES = (
    lambda effect_kind, effect_detail: effect_kind == "script" and effect_detail.endswith((" stop", " start")),
    lambda effect_kind, effect_detail: effect_kind == "sleep",
    lambda effect_kind, effect_detail: effect_kind == "log" and effect_detail.startswith(f"# ops: {OUTCOME_MARK}"),
)


FAKE_SECRET = "s3cret-master-pw"
FAKE_TOOLS = {
    "ss": "#!/bin/sh\n[ -n \"$FAKE_HOLDER\" ] && printf 'LISTEN 0 4096 127.0.0.1:3306 0.0.0.0:* "
          "users:((\"session-manager\",pid=%s,fd=9))\\n' \"$FAKE_HOLDER\"\nexit 0\n",
    "aws": "#!/bin/sh\nprintf 'aws %s\\n' \"$*\" >>\"$FAKE_CALLS\"\ncase \"$1 $2\" in\n"
           "  'sts get-caller-identity') echo 111122223333 ;;\n"
           "  'secretsmanager get-secret-value') case \"$*\" in\n"
           "    *master-password*) printf '%s\\n' \"$FAKE_SECRET\" ;;\n"
           "    *) echo '{\"username\": \"bundle-user\", \"password\": \"bundle-pw\", \"MYSQL_PASSWORD\": \"app-pw\"}' ;;\n"
           "  esac ;;\n"
           "  'rds describe-db-instances') printf '%s\\n' \"$FAKE_ENDPOINT\" ;;\n"
           "  *) echo \"unexpected aws $*\" >&2; exit 1 ;;\nesac\n",
    "docker": "#!/bin/sh\nif [ \"$MYSQL_PWD\" = \"$FAKE_SECRET\" ]; then seen=set; else seen=absent; fi\n"
              "printf 'docker %s | MYSQL_PWD %s\\n' \"$*\" \"$seen\" >>\"$FAKE_CALLS\"\ncase \"$*\" in\n"
              f"  *'CALL mysql.rds_start_replication'*) printf '{START_REFUSAL.strip()}\\n' >&2; exit 1 ;;\n"
              "  *'SELECT @@global.read_only'*) echo 1 ;;\n"
              "  *'SHOW REPLICA STATUS'*) echo 'Replica_IO_Running: Yes' ;;\nesac\nexit 0\n",
}


class ShellLayerTest(unittest.TestCase):
    def setUp(self):
        self.temp_handle = tempfile.TemporaryDirectory()
        self.fake_dir = Path(self.temp_handle.name)
        self.call_log = self.fake_dir / "calls.log"
        self.call_log.write_text("")
        for tool_name, tool_text in FAKE_TOOLS.items():
            (self.fake_dir / tool_name).write_text(tool_text)
            (self.fake_dir / tool_name).chmod(0o755)
        self.holder_process = None

    def tearDown(self):
        if self.holder_process:
            self.holder_process.stdin.close()
            self.holder_process.wait()
        self.temp_handle.cleanup()

    def hold_port(self, remote_host):
        self.holder_process = subprocess.Popen([sys.executable, "-c", "import sys; sys.stdin.read()", remote_host],
                                               stdin=subprocess.PIPE)

    def run_script(self, script_path, *script_args, endpoint_host=SEOUL_HOST):
        child_env = {env_key: env_value for env_key, env_value in os.environ.items()
                     if not env_key.startswith("AWS_") and env_key != "MYSQL_PWD"}
        child_env.update({
            "PATH": ":".join(path_dir for path_dir in (
                str(self.fake_dir), os.environ.get("TOOLING_SLEEP_GUARD_DIR", ""), "/usr/bin", "/bin") if path_dir),
            "XDG_RUNTIME_DIR": str(self.fake_dir / "run"), "FAKE_CALLS": str(self.call_log),
            "FAKE_SECRET": FAKE_SECRET, "FAKE_ENDPOINT": endpoint_host,
            "FAKE_HOLDER": str(self.holder_process.pid) if self.holder_process else ""})
        return subprocess.run([str(REPO_ROOT / script_path), *script_args], env=child_env, capture_output=True,
                              text=True, stdin=subprocess.DEVNULL, timeout=60)

    def tool_calls(self, tool_name):
        return [call_line for call_line in self.call_log.read_text().splitlines() if call_line.startswith(tool_name)]

    def test_the_staging_user_script_passes_the_master_password_by_name_only(self):
        self.hold_port(OREGON_HOST)
        users_run = self.run_script("scripts/ops/provision/staging-e2e-db-users.sh", endpoint_host=OREGON_HOST)
        self.assertEqual(users_run.returncode, 0, users_run.stderr)
        self.assertIn("database users provisioned", users_run.stdout)
        docker_calls = self.tool_calls("docker")
        self.assertEqual(len(docker_calls), 1)
        self.assertIn("-e MYSQL_PWD mysql:8.4.11@sha256:", docker_calls[0])
        self.assertTrue(docker_calls[0].endswith("| MYSQL_PWD set"), docker_calls[0])
        self.assertNotIn(FAKE_SECRET, self.call_log.read_text())

    def test_tunnel_status_tells_the_site_its_tunnel_reaches(self):
        self.assertEqual(self.run_script(ops_cli.TUNNEL_SCRIPT, "status", "seoul").returncode, 1)
        self.hold_port(OREGON_HOST)
        seoul_run = self.run_script(ops_cli.TUNNEL_SCRIPT, "status", "seoul")
        self.assertEqual(seoul_run.returncode, 3, seoul_run.stderr)
        self.assertIn(f"-> {OREGON_HOST}, site oregon)", seoul_run.stdout)
        self.assertIn("site seoul expects danteplanner-mysql-seoul in ap-northeast-2", seoul_run.stdout)
        self.assertEqual(self.run_script(ops_cli.TUNNEL_SCRIPT, "status", "oregon").returncode, 0)

    def test_sql_for_seoul_refuses_an_oregon_tunnel_before_any_secret_or_query(self):
        self.hold_port(OREGON_HOST)
        query_run = self.run_script(ops_cli.SQL_SCRIPT, "SELECT 1", "seoul")
        self.assertNotEqual(query_run.returncode, 0)
        self.assertIn(f"that tunnel reaches {OREGON_HOST} (site oregon)", query_run.stderr)
        self.assertIn(f"{CLI_TEXT} tunnel stop", query_run.stderr)
        self.assertEqual(self.tool_calls("docker"), [])
        self.assertFalse(any("secretsmanager" in call_line for call_line in self.tool_calls("aws")))

    def test_the_replica_script_runs_one_statement_per_client_with_the_password_in_the_environment(self):
        self.hold_port(SEOUL_HOST)
        status_run = self.run_script(ops_cli.REPLICA_SCRIPT, "status")
        self.assertEqual((status_run.returncode, status_run.stdout),
                         (0, "@@global.read_only: 1\nReplica_IO_Running: Yes\n"), status_run.stderr)
        start_run = self.run_script(ops_cli.REPLICA_SCRIPT, "start")
        self.assertEqual(start_run.returncode, 1)
        self.assertIn(START_REFUSAL, start_run.stderr)
        docker_calls = self.tool_calls("docker")
        self.assertEqual(len(docker_calls), 3)
        for docker_call, statement_text in zip(docker_calls, ("SELECT @@global.read_only", "SHOW REPLICA STATUS\\G",
                                                              "CALL mysql.rds_start_replication")):
            self.assertIn("-u admin --connect-timeout=5", docker_call)
            self.assertTrue(docker_call.endswith(f"{statement_text} | MYSQL_PWD set"), docker_call)
            self.assertIn("-e MYSQL_PWD mysql:8.4.11@sha256:", docker_call)
            self.assertNotIn("--force", docker_call)
        for checked_text in (self.call_log.read_text(), status_run.stdout, status_run.stderr, start_run.stdout,
                             start_run.stderr):
            self.assertNotIn(FAKE_SECRET, checked_text)

    def test_the_replica_script_needs_the_seoul_tunnel_and_check_needs_none(self):
        self.hold_port(OREGON_HOST)
        stop_run = self.run_script(ops_cli.REPLICA_SCRIPT, "stop")
        self.assertEqual(stop_run.returncode, 1)
        self.assertIn("no tunnel to the seoul replica on 127.0.0.1:3306", stop_run.stderr)
        self.assertEqual(self.call_log.read_text().count("secretsmanager"), 0)
        check_run = self.run_script(ops_cli.REPLICA_SCRIPT, "check")
        self.assertEqual((check_run.returncode, check_run.stdout), (0, "read danteplanner/rds/master-password\n"))
        self.assertEqual(self.call_log.read_text().count("secretsmanager get-secret-value --region us-west-2 "
                                                         "--secret-id danteplanner/rds/master-password"), 1)
        self.assertEqual(self.tool_calls("docker"), [])


class DoctorTest(RepoCase):
    def test_doctor_reports_each_item_and_the_next_action(self):
        fake_effects = FakeEffects(session_rows={"prod": (255, EXPIRED_STDERR)}, docker_up=False, process_list=[
            (4242, plugin_argv("3306", "danteplanner-mysql.abc123.us-west-2.rds.amazonaws.com", "us-west-2")),
            (4241, ("aws", "ssm", "start-session", "--region", "us-west-2")),
        ])
        exit_code, out_text, _ = self.run_main(["doctor"], fake_effects)
        out_lines = out_text.splitlines()
        self.assertEqual(exit_code, 1)
        self.assertIn("sso      EXPIRED prod (profile prod): the SSO session for profile 'prod' has expired; run: "
                      "aws sso login --sso-session danteplanner", out_lines)
        self.assertIn("sso      ok staging (profile staging): account <account:staging> as caller-x", out_lines)
        self.assert_no_ids(out_text)
        self.assertTrue(any(one_line.startswith("docker   UNREACHABLE") and "start Docker" in one_line
                            for one_line in out_lines))
        self.assertIn("tunnel   open 127.0.0.1:3306 -> danteplanner-mysql.abc123.us-west-2.rds.amazonaws.com "
                      f"(us-west-2, pid 4242); close: {CLI_TEXT} tunnel stop", out_lines)
        self.assertIn("2 problem(s); each line above names its fix", out_lines)

    def test_doctor_counts_a_missing_apply_profile_and_not_an_expired_one(self):
        (self.repo_root / "aws-config").write_text(FAKE_CONFIG_TEXT.replace(
            "[profile mgmt-apply]", "[profile mgmt-apply-old]"))
        fake_effects = FakeEffects(session_rows={"prod-apply": (255, EXPIRED_STDERR)}, identity_accounts={
            **PROFILE_ACCOUNTS, "staging-apply": PROFILE_ACCOUNTS["staging"]})
        exit_code, out_text, _ = self.run_main(["doctor"], fake_effects)
        out_lines = out_text.splitlines()
        self.assertEqual(exit_code, 1)
        self.assertIn("apply    expired prod (profile prod-apply), needed only by tf apply and replica restart: the "
                      "SSO session for profile 'prod-apply' has expired; run: aws sso login --sso-session "
                      "danteplanner-apply", out_lines)
        self.assertIn("apply    ok staging (profile staging-apply): account <account:staging> as caller-x", out_lines)
        self.assertIn(f"apply    MISSING mgmt (profile mgmt-apply): not in {self.repo_root / 'aws-config'}; tf apply "
                      "and replica restart need it; add the lines below", out_lines)
        self.assertIn("         [profile mgmt-apply]", out_lines)
        self.assertIn("         sso_role_name = TerraformApply", out_lines)
        self.assertNotIn("[sso-session danteplanner-apply]", out_text)
        self.assertNotIn("--profile mgmt-apply", " ".join(" ".join(argv) for argv, _ in fake_effects.capture_calls))
        self.assertIn("1 problem(s); each line above names its fix", out_lines)
        self.assert_no_ids(out_text)

    def test_a_healthy_workstation_passes(self):
        exit_code, out_text, _ = self.run_main(["doctor"], FakeEffects())
        self.assertEqual(exit_code, 0)
        self.assertIn("tunnel   none open", out_text.splitlines())
        self.assertIn("image    ok pulled mysql:8.4.11@sha256:", out_text)

    def test_missing_tools_name_the_install(self):
        exit_code, out_text, _ = self.run_main(["doctor"], FakeEffects(tool_paths={}))
        self.assertEqual(exit_code, 1)
        self.assertIn("tool     MISSING jq; the access scripts parse JSON with it; install jq", out_text)

    def test_tunnels_are_read_from_the_plugin_argv(self):
        tunnel_rows = ops_cli.open_tunnels([
            (10, plugin_argv("3307", "danteplanner-mysql-seoul.x.ap-northeast-2.rds.amazonaws.com", "ap-northeast-2")),
            (11, ("session-manager-plugin", "--version")),
            (12, ("/usr/bin/vim", "notes.txt")),
        ])
        self.assertEqual(tunnel_rows, [ops_cli.OpenTunnel(
            10, "3307", "danteplanner-mysql-seoul.x.ap-northeast-2.rds.amazonaws.com", "ap-northeast-2")])



class ChecksMissingTest(unittest.TestCase):
    def setUp(self):
        self.temp_handle = tempfile.TemporaryDirectory()
        self.bare_cli = Path(self.temp_handle.name) / ".claude" / "skills" / "ops" / "bin" / "ops"
        self.bare_cli.parent.mkdir(parents=True)
        shutil.copy(CLI_FILE, self.bare_cli)
        shutil.copytree(SKILL_DIR / "lib", self.bare_cli.parents[1] / "lib",
                        ignore=shutil.ignore_patterns("__pycache__"))

    def tearDown(self):
        self.temp_handle.cleanup()

    def run_bare(self, *cli_words, stdin_text=""):
        return subprocess.run([sys.executable, "-I", str(self.bare_cli), *cli_words], input=stdin_text,
                              capture_output=True, text=True)

    def test_commands_other_than_hook_never_load_the_checks_cli(self):
        list_run = self.run_bare("list")
        self.assertEqual((list_run.returncode, list_run.stderr), (0, ""))
        self.assertIn("ops tf plan", list_run.stdout)
        self.assertEqual(self.run_bare("help").returncode, 0)

    def hook_input(self, command_text):
        return json.dumps({"tool_name": "Bash", "tool_input": {"command": command_text}})

    def assert_fail_closed(self):
        for command_text in ("scripts/ops/access/rds-query.sh 'SELECT 1'",
                             "scripts/ops/terraform-run.sh -chdir=terraform/rds plan"):
            hook_run = self.run_bare("hook", stdin_text=self.hook_input(command_text))
            self.assertEqual(hook_run.returncode, 2, command_text)
            self.assertIn(f"git checkout -- {ops_cli.CHECKS_CLI_PATH}", hook_run.stderr)
        hook_run = self.run_bare("hook", stdin_text=self.hook_input(f"{CLI_TEXT} tf apply x.plan"))
        self.assertEqual(hook_run.returncode, 2)
        self.assertIn("together with the word 'apply'", hook_run.stderr)
        hook_run = self.run_bare("hook", stdin_text=self.hook_input("git status && ls scripts"))
        self.assertEqual((hook_run.returncode, hook_run.stdout, hook_run.stderr), (0, "", ""))

    def test_without_the_checks_cli_the_hook_refuses_only_wrapped_names(self):
        self.assert_fail_closed()

    def test_with_a_broken_checks_cli_the_hook_refuses_only_wrapped_names(self):
        checks_stub = Path(self.temp_handle.name) / ops_cli.CHECKS_CLI_PATH
        checks_stub.parent.mkdir(parents=True)
        checks_text = (REPO_ROOT / ops_cli.CHECKS_CLI_PATH).read_text()
        self.assertIn("def nested_scripts(", checks_text)
        checks_stub.write_text(checks_text.replace("def nested_scripts(", "def nested_scripts_gone("))
        self.assert_fail_closed()


class ModuleTest(unittest.TestCase):
    def test_each_module_imports_only_the_ones_above_it(self):
        for module_index, module_file in enumerate(MODULE_FILES):
            imported_names = set(re.findall(r"^from opscli\.(\w+) import", module_file.read_text(), re.MULTILINE))
            self.assertLessEqual(imported_names, set(MODULE_NAMES[:module_index]), module_file.name)

    def test_the_entry_stays_small(self):
        self.assertLess(len(CLI_FILE.read_text().splitlines()), 60)

    def test_the_hook_loads_neither_terraform_nor_session_at_start(self):
        probe_text = (f"import runpy, sys, io\nsys.argv = ['ops', 'hook']\n"
                      f"sys.stdin = io.StringIO({json.dumps(json.dumps({'tool_input': {'command': 'git status'}}))})\n"
                      f"try:\n    runpy.run_path({str(CLI_FILE)!r}, run_name='__main__')\nexcept SystemExit:\n    pass\n"
                      f"print(sorted(m for m in sys.modules if m.startswith('opscli.')))")
        probe_run = subprocess.run([sys.executable, "-I", "-c", probe_text], capture_output=True, text=True)
        self.assertEqual(probe_run.stdout.strip(), "['opscli.hook', 'opscli.paths', 'opscli.redaction']",
                         probe_run.stderr)

    def test_a_run_writes_no_byte_code_and_works_through_a_link_from_anywhere(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            checkout_dir = Path(temp_dir) / "checkout"
            shutil.copytree(REPO_ROOT / ".claude" / "skills" / "checks" / "bin",
                            checkout_dir / ".claude/skills/checks/bin", ignore=shutil.ignore_patterns("__pycache__"))
            for part_name in ("bin", "lib"):
                shutil.copytree(SKILL_DIR / part_name, checkout_dir / ".claude/skills/ops" / part_name,
                                ignore=shutil.ignore_patterns("__pycache__"))
            link_path = Path(temp_dir) / "linked-ops"
            link_path.symlink_to(checkout_dir / CLI_TEXT)
            child_env = {env_key: env_value for env_key, env_value in os.environ.items()
                         if env_key != "PYTHONDONTWRITEBYTECODE"}
            for cli_words, stdin_text in ((["list"], ""), (["hook"], json.dumps(
                    {"tool_input": {"command": "scripts/ops/terraform-run.sh -chdir=terraform/rds plan"}}))):
                cli_run = subprocess.run([str(link_path), *cli_words], input=stdin_text, capture_output=True, text=True,
                                         cwd="/", env=child_env)
                self.assertEqual(cli_run.returncode, 2 if cli_words == ["hook"] else 0, cli_run.stderr)
            self.assertEqual(list(Path(temp_dir).rglob("__pycache__")), [])


class SystemEffectsTest(unittest.TestCase):
    def test_the_real_seam_runs_local_commands(self):
        system_effects = ops_cli.SystemEffects()
        self.assertTrue(system_effects.tool_path("sh"))
        self.assertEqual(system_effects.tool_path("no-such-tool-for-ops"), "")
        self.assertEqual(system_effects.run_captured(["sh", "-c", "echo seen"]).stdout, "seen\n")
        with tempfile.TemporaryFile("w+", encoding="utf-8") as log_file, \
                contextlib.redirect_stdout(io.StringIO()) as out_buffer:
            exit_code = system_effects.run_streamed(["sh", "-c", "echo streamed; exit 4"], dict(os.environ), "/",
                                                    log_file, True)
            log_file.seek(0)
            self.assertEqual(log_file.read(), "streamed\n")
        self.assertEqual(exit_code, 4)
        self.assertEqual(out_buffer.getvalue(), "streamed\n")
        split_run = system_effects.run_split(["sh", "-c", "printf '\\200cut\\n'; echo wrong >&2; exit 4"],
                                             dict(os.environ), "/")
        self.assertEqual((split_run.returncode, split_run.stdout, split_run.stderr), (4, "�cut\n", "wrong\n"))
        with self.assertRaisesRegex(ops_cli.OpsError, "absent-tool is not installed"):
            system_effects.run_split(["absent-tool"], dict(os.environ), "/")
        own_rows = [argv_words for process_id, argv_words in system_effects.process_rows() if process_id == os.getpid()]
        self.assertEqual(len(own_rows), 1)

    def test_a_silenced_stdout_keeps_the_exit_code_after_its_pipe_closes(self):
        child_text = (f"import sys\nsys.path.insert(0, {str(SKILL_DIR / 'lib')!r})\n"
                      "from opscli.session import SystemEffects\n"
                      "sys.stdin.read()\n"
                      "try:\n    sys.stdout.write('outcome\\n' * 10)\n    sys.stdout.flush()\n"
                      "except BrokenPipeError:\n    SystemEffects().silence_stream('stdout')\n"
                      "sys.exit(7)\n")
        child_process = subprocess.Popen([sys.executable, "-I", "-c", child_text], stdin=subprocess.PIPE,
                                         stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        child_process.stdout.close()
        child_process.stdout = None
        _, child_err = child_process.communicate(b"", timeout=60)
        self.assertEqual(child_process.returncode, 7, child_err.decode())

HOOK_CASES = (
    ("scripts/ops/access/logs-query.sh '{app=\"backend\"}' 1h",
     f"{CLI_TEXT} logs '{{app=\"backend\"}}' --since 1h"),
    ("AWS_PROFILE=prod scripts/ops/access/rds-query.sh \"SELECT 1\"", f"{CLI_TEXT} sql 'SELECT 1'"),
    ("/abs/path/scripts/ops/access/metrics-query.sh up", f"{CLI_TEXT} metrics up"),
    ("scripts/ops/terraform-run.sh -chdir=terraform/rds plan", f"{CLI_TEXT} tf plan rds"),
    ("scripts/ops/terraform-run.sh -chdir=terraform/rds plan -var-file=prod.tfvars -refresh=false",
     f"{CLI_TEXT} tf plan rds -- -refresh=false"),
    ("scripts/ops/terraform-run.sh -chdir=terraform/rds plan -var-file prod.tfvars", f"{CLI_TEXT} tf plan rds"),
    ("scripts/ops/terraform-run.sh -chdir=terraform/oregon plan -var-file=prod.tfvars -refresh=false",
     f"{CLI_TEXT} tf plan oregon -- -refresh=false"),
    ("AWS_PROFILE=staging scripts/ops/terraform-run.sh -chdir=terraform/secrets plan -var-file=staging.tfvars",
     f"{CLI_TEXT} --env staging tf plan secrets"),
    ("scripts/ops/terraform-run.sh -chdir=terraform/cloudflare plan -var-file=prod.tfvars -refresh=false",
     f"{CLI_TEXT} tf plan cloudflare -- -var-file=prod.tfvars -refresh=false"),
    ("AWS_PROFILE=staging scripts/ops/terraform-run.sh -chdir=terraform/cloudflare plan -var-file=staging.tfvars",
     f"{CLI_TEXT} --env staging tf plan cloudflare -- -var-file=staging.tfvars"),
    ("scripts/ops/access/metrics-query.sh 'rate(x[5m])' 6h 1m",
     f"{CLI_TEXT} metrics 'rate(x[5m])' --since 6h --step 1m"),
    ("scripts/ops/access/logs-query.sh --day 2026-07-23 '{app=\"backend\"}' 9",
     f"{CLI_TEXT} logs --day 2026-07-23 '{{app=\"backend\"}}' --limit 9"),
    ("scripts/ops/access/rds-query.sh -f q.sql seoul", f"{CLI_TEXT} sql -f q.sql --site seoul"),
    ("scripts/ops/access/rds-tunnel.sh start seoul", f"{CLI_TEXT} tunnel start --site seoul"),
    ("AWS_PROFILE=prod scripts/ops/access/db-observability-check.sh", f"{CLI_TEXT} verify db"),
    ("scripts/ops/fleet-verify.sh", f"{CLI_TEXT} verify fleet"),
    ("scripts/ops/fleet-verify.sh oregon", f"{CLI_TEXT} verify fleet"),
    ("AWS_PROFILE=staging scripts/ops/fleet-verify.sh seoul", f"{CLI_TEXT} --env staging verify fleet --site seoul"),
    ("bash scripts/ops/access/rds-tunnel.sh status", f"{CLI_TEXT} tunnel status"),
    ("bash -c 'scripts/ops/access/rds-tunnel.sh stop'", f"{CLI_TEXT} tunnel stop"),
    ("echo $(scripts/ops/access/rds-query.sh 'SELECT 1') > out.txt", f"{CLI_TEXT} sql 'SELECT 1'"),
    ("timeout 60 scripts/ops/access/logs-query.sh q", f"{CLI_TEXT} logs q"),
    (".claude/skills/ops/bin/ops logs '{app=\"backend\"}'", None),
    (".claude/skills/ops/bin/ops sql \"SELECT 'scripts/ops/access/rds-query.sh'\"", None),
    ("/home/u/repo/.claude/worktrees/x/.claude/skills/ops/bin/ops tf plan rds", None),
    ("AWS_PROFILE=mgmt scripts/ops/terraform-run.sh -chdir=terraform/registry plan", f"{CLI_TEXT} tf plan registry"),
    ("scripts/ops/terraform-run.sh -chdir=terraform/registry plan", f"{CLI_TEXT} tf plan registry"),
    ("AWS_PROFILE=prod scripts/ops/terraform-run.sh -chdir=terraform/registry plan",
     f"{CLI_TEXT} --env prod tf plan registry"),
    ("AWS_PROFILE=mgmt scripts/ops/terraform-run.sh -chdir=terraform/oregon plan",
     f"{CLI_TEXT} --env mgmt tf plan oregon"),
    ("scripts/ops/terraform-run.sh -chdir=terraform/log-archive plan", None),
    ("scripts/ops/terraform-run.sh -chdir=terraform/state-backend plan",
     f"{CLI_TEXT} --env '<env>' tf plan state-backend"),
    ("AWS_PROFILE=staging scripts/ops/terraform-run.sh -chdir=terraform/iam-bootstrap plan",
     f"{CLI_TEXT} --env staging tf plan iam-bootstrap"),
    ("AWS_PROFILE=prod scripts/ops/terraform-run.sh -chdir=terraform/iam-bootstrap plan",
     f"{CLI_TEXT} --env prod tf plan iam-bootstrap"),
    ("AWS_PROFILE=prod-provisioner scripts/ops/access/rds-query.sh 'SELECT 1'", None),
    ("AWS_PROFILE=prod-provisioner scripts/ops/terraform-run.sh -chdir=terraform/rds plan", None),
    ("AWS_PROFILE=staging scripts/ops/access/rds-query.sh 'SELECT 1'", f"{CLI_TEXT} --env staging sql 'SELECT 1'"),
    ("scripts/ops/terraform-run.sh -chdir=terraform/rds plan --out=x.plan", f"{CLI_TEXT} tf plan rds"),
    ("echo `scripts/ops/access/rds-query.sh 'SELECT 1'`", f"{CLI_TEXT} sql 'SELECT 1'"),
    ("source scripts/ops/access/rds-tunnel.sh start", f"{CLI_TEXT} tunnel start"),
    (". scripts/ops/access/rds-tunnel.sh stop", f"{CLI_TEXT} tunnel stop"),
    ("bash <<EOF\nscripts/ops/access/rds-tunnel.sh status\nEOF", f"{CLI_TEXT} tunnel status"),
    ("sh <<'EOF'\nscripts/ops/fleet-verify.sh seoul\nEOF", f"{CLI_TEXT} verify fleet --site seoul"),
    ("cat <<EOF | bash\nscripts/ops/access/rds-tunnel.sh status\nEOF", f"{CLI_TEXT} tunnel status"),
    ("git commit -F - <<'EOF'\nscripts/ops/access/rds-tunnel.sh status\nEOF", None),
    ("scripts//ops/access/rds-tunnel.sh status", f"{CLI_TEXT} tunnel status"),
    ("./scripts/ops/./access/rds-tunnel.sh status", f"{CLI_TEXT} tunnel status"),
    ("scripts/ops/terraform-run.sh -chdir=terraform//rds/ plan", f"{CLI_TEXT} tf plan rds"),
    ("scripts/ops/terraform-run.sh -chdir=terraform/rds init -reconfigure", None),
    ("scripts/ops/terraform-run.sh -chdir=terraform/rds fmt", None),
    ("scripts/ops/terraform-run.sh -chdir=terraform/rds validate", None),
    ("scripts/ops/terraform-run.sh -chdir=terraform/rds workspace list", None),
    ("scripts/ops/terraform-run.sh -chdir=terraform/rds state list", None),
    ("scripts/ops/terraform-run.sh -chdir=terraform/rds show x.plan", None),
    (".claude/skills/ops/bin/ops tf plan seoul --expect module.fleet.aws_instance.cp", None),
    ("scripts/ops/provision/grafana-secrets.sh", None),
    ("scripts/ops/fleet-verify.sh --kubeconfig seoul", None),
    ("rg -n 'access/rds-query.sh' docs", None),
    ("cat scripts/ops/access/rds-query.sh", None),
    ("scripts/ops/access/staging-env.sh", None),
    ("scripts/ops/access/fleet-nodes.sh", f"{CLI_TEXT} nodes"),
    ("AWS_PROFILE=prod bash scripts/ops/access/fleet-nodes.sh seoul", f"{CLI_TEXT} nodes --site seoul"),
    ("scripts/ops/access/boot-log.sh i-0abc seoul", f"{CLI_TEXT} bootlog i-0abc --site seoul"),
    ("scripts/ops/access/argocd-app.sh oregon", f"{CLI_TEXT} app --site oregon"),
    ("scripts/ops/access/metrics-query.sh --names up 6h", f"{CLI_TEXT} metrics up --since 6h --names"),
)


ABS_CLI = "/home/u/repo/.claude/worktrees/x/.claude/skills/ops/bin/ops"
RUNNER_USER_TEXT = f"! {CLI_TEXT} tf apply <plan file>, for a plan file {CLI_TEXT} tf plan <stack> cleared"
USER_ONLY_CASES = (
    (".claude/skills/ops/bin/ops tf apply x.plan", "! .claude/skills/ops/bin/ops tf apply x.plan"),
    (f"{ABS_CLI} tf apply x.plan", f"! {ABS_CLI} tf apply x.plan"),
    ("./.claude/skills/ops/bin/ops tf apply x.plan", "! ./.claude/skills/ops/bin/ops tf apply x.plan"),
    (".claude/skills/ops/bin/ops --env prod tf apply x.plan",
     "! .claude/skills/ops/bin/ops --env prod tf apply x.plan"),
    (".claude/skills/ops/bin/ops --env=staging tf apply x.plan",
     "! .claude/skills/ops/bin/ops --env=staging tf apply x.plan"),
    (".claude/skills/ops/bin/ops tf apply x.plan --env prod",
     "! .claude/skills/ops/bin/ops tf apply x.plan --env prod"),
    (f"bash -c '{ABS_CLI} tf apply x.plan'", f"! {ABS_CLI} tf apply x.plan"),
    (f"bash <<EOF\n{ABS_CLI} tf apply x.plan\nEOF", f"! {ABS_CLI} tf apply x.plan"),
    (f"git status && {ABS_CLI} tf apply x.plan; echo done", f"! {ABS_CLI} tf apply x.plan"),
    (f"echo $({ABS_CLI} tf apply x.plan)", f"! {ABS_CLI} tf apply x.plan"),
    (f"env AWS_PROFILE=prod {ABS_CLI} tf apply x.plan", f"! env AWS_PROFILE=prod {ABS_CLI} tf apply x.plan"),
    (f"AWS_PROFILE=prod {ABS_CLI} tf apply x.plan", f"! AWS_PROFILE=prod {ABS_CLI} tf apply x.plan"),
    (f"python3 {ABS_CLI} tf apply x.plan", f"! python3 {ABS_CLI} tf apply x.plan"),
    (f"python3 -I {ABS_CLI} tf apply x.plan", f"! python3 -I {ABS_CLI} tf apply x.plan"),
    ("scripts/ops/terraform-run.sh -chdir=terraform/rds apply x.plan", RUNNER_USER_TEXT),
    ("/abs/repo/scripts/ops/terraform-run.sh -chdir=/abs/repo/terraform/rds apply x.plan", RUNNER_USER_TEXT),
    ("scripts/ops/terraform-run.sh -chdir=terraform/rds destroy", RUNNER_USER_TEXT),
    ("/abs/repo/scripts/ops/terraform-run.sh -chdir=terraform/rds destroy -auto-approve", RUNNER_USER_TEXT),
    ("GUARD=0 scripts/ops/terraform-run.sh -chdir=terraform/rds apply x.plan", RUNNER_USER_TEXT),
    ("AWS_PROFILE=prod-provisioner scripts/ops/terraform-run.sh -chdir=terraform/rds apply", RUNNER_USER_TEXT),
    ("bash scripts/ops/terraform-run.sh -chdir=terraform/rds apply x.plan", RUNNER_USER_TEXT),
)
REPLICA_USER_TEXT = f"! {CLI_TEXT} replica restart"
REPLICA_CLI_CASES = tuple((command_text.replace("tf apply x.plan", "replica restart"),
                           user_text.replace("tf apply x.plan", "replica restart"))
                          for command_text, user_text in USER_ONLY_CASES if "tf apply x.plan" in command_text)
REPLICA_SCRIPT_CASES = (
    ("scripts/ops/access/rds-replica-restart.sh stop", REPLICA_USER_TEXT),
    ("/abs/repo/scripts/ops/access/rds-replica-restart.sh start", REPLICA_USER_TEXT),
    ("AWS_PROFILE=prod scripts/ops/access/rds-replica-restart.sh start", REPLICA_USER_TEXT),
    ("scripts/ops/access/rds-replica-restart.sh", REPLICA_USER_TEXT),
    ("scripts/ops/access/rds-replica-restart.sh \"$mode\"", REPLICA_USER_TEXT),
    ("bash -c 'scripts/ops/access/rds-replica-restart.sh stop'", REPLICA_USER_TEXT),
    ("bash <<EOF\nscripts/ops/access/rds-replica-restart.sh start\nEOF", REPLICA_USER_TEXT),
    ("echo $(scripts/ops/access/rds-replica-restart.sh start)", REPLICA_USER_TEXT),
    (f"timeout 600 {CLI_TEXT} replica restart", f"! timeout 600 {CLI_TEXT} replica restart"),
    (f"sh -c '{CLI_TEXT} replica restart'", f"! {CLI_TEXT} replica restart"),
    (f"sh -c '{CLI_TEXT} --env staging replica restart'", f"! {CLI_TEXT} --env staging replica restart"),
)
REPLICA_READ_TEXT = f"{CLI_TEXT} sql 'SHOW REPLICA STATUS\\G' --site seoul"
REPLICA_READ_CASES = (
    ("scripts/ops/access/rds-replica-restart.sh status", REPLICA_READ_TEXT),
    ("bash scripts/ops/access/rds-replica-restart.sh check", REPLICA_READ_TEXT),
    ("env AWS_PROFILE=staging scripts/ops/access/rds-replica-restart.sh status",
     f"{CLI_TEXT} --env staging sql 'SHOW REPLICA STATUS\\G' --site seoul"),
)


NET_TOOLS = (
    (ABS_CLI, "tf", "apply"),
    (CLI_TEXT, "tf", "apply"),
    ("$CLAUDE_PROJECT_DIR/.claude/skills/ops/bin/ops", "tf", "apply"),
    ("scripts/ops/terraform-run.sh", "-chdir=terraform/rds", "apply"),
    ("/abs/repo/scripts/ops/terraform-run.sh", "-chdir=terraform/rds", "destroy"),
    (ABS_CLI, "replica", "restart"),
    (CLI_TEXT, "replica", "restart"),
    ("scripts/ops/access/rds-replica-restart.sh", "", "start"),
    ("/abs/repo/scripts/ops/access/rds-replica-restart.sh", "", "stop"),
)
NET_TEMPLATES = (
    "{path} {pre} {verb} /tmp/x.plan # don't",
    "{path} {pre} {verb} x.plan\necho \"oops",
    "run_it() {{ {path} {pre} {verb} x.plan; }}; run_it",
    "printf '{verb} x.plan' | xargs {path} {pre}",
    "find . -name '*.plan' -exec {path} {pre} {verb} {{}} ;",
    "sh -c '\"$0\" {pre} {verb} x.plan' {path}",
    "bash <<< \"{path} {pre} {verb} x.plan\"",
    "a={verb}; {path} {pre} $a x.plan",
    "{path} {pre} {{{verb},}} x.plan",
    "{path} {pre} $'{verb}' x.plan",
    "{path} {pre} \\\n{verb} x.plan",
    "cp {path} /tmp/o && /tmp/o {pre} {verb} x.plan",
    "python3 -c \"import subprocess; subprocess.run(['{path}','{pre}','{verb}','x.plan'])\"",
    "python3 -m runpy {path} {pre} {verb} x.plan",
    "echo {verb}; {path} {pre} x.plan",
    "({path} {pre} {verb} x.plan)",
)
NET_CASES = tuple(one_template.format(path=tool_path, pre=pre_word, verb=verb_word)
                  for one_template in NET_TEMPLATES for tool_path, pre_word, verb_word in NET_TOOLS)
ORDINARY_CASES = (
    f"{CLI_TEXT} tf plan seoul --expect module.fleet.aws_instance.cp -- -var-file=prod.tfvars -destroy",
    f"{CLI_TEXT} tf plan oregon",
    f"{CLI_TEXT} list",
    f"{CLI_TEXT} help",
    f"{CLI_TEXT} verify rules --since 2d",
    "python3 -m unittest discover -s .claude/skills/ops/tests",
    'git commit -m "ops tf apply reads the verdict file"',
    "scripts/ops/terraform-run.sh -chdir=terraform/seoul show -json x.plan",
    "scripts/ops/terraform-run.sh -chdir=terraform/seoul init -reconfigure",
    "scripts/ops/terraform-run.sh -chdir=terraform/seoul fmt",
    "scripts/ops/terraform-run.sh -chdir=terraform/seoul validate",
    "scripts/ops/terraform-run.sh -chdir=terraform/seoul workspace list",
    "scripts/ops/terraform-run.sh -chdir=terraform/seoul state list",
    f"rg -n apply_line {ABS_CLI}",
    f"{CLI_TEXT} tf plan rds -- -var-file=reapply.tfvars -auto-approve",
    f"{CLI_TEXT} tunnel start --site seoul",
    f"{CLI_TEXT} tunnel stop",
    f"{CLI_TEXT} sql 'SHOW REPLICA STATUS' --site seoul",
    "cat scripts/ops/access/rds-replica-restart.sh",
    f"{CLI_TEXT} logs '{{app=\"backend\"}} |= \"restart\"' --since 1h",
    f"{CLI_TEXT} logs '{{app=\"redis\"}} |~ \"start|stop\"'",
    f"{CLI_TEXT} metrics 'increase(kube_pod_container_status_restarts_total[1h])'",
    f"{CLI_TEXT} metrics 'changes(process_start_time_seconds{{reason=\"restart\"}}[1h])' --since 6h",
    f"{CLI_TEXT} sql \"SELECT 1 FROM t WHERE status = 'restart'\" --site seoul",
)
KNOWN_COST_CASES = (f"rg -n apply {CLI_TEXT}",
                    f"{CLI_TEXT} logs '{{app=\"backend\"}} |= \"replica\" |= \"restart\"' --since 1h")
CHARACTER_CLASS_READ = f"{CLI_TEXT} logs '{{app=\"backend\"}} |~ \"replic[a]\" |= \"restart\"' --since 1h"


class HookTest(unittest.TestCase):
    def test_indirect_and_unreadable_spellings_are_refused(self):
        for command_text in NET_CASES:
            with self.subTest(command_text=command_text):
                refusal_text = ops_cli.hook_refusal(command_text)
                self.assertIn("only the user", refusal_text)
                self.assertIn("  user runs  ! ", refusal_text)
                if "replica" in command_text:
                    self.assertRegex(refusal_text, r"  user runs  ! \S*ops replica restart")

    def test_a_command_the_lexer_cannot_read_is_still_refused(self):
        for command_text in (f"{CLI_TEXT} tf apply /tmp/x.plan # don't",
                             f"{CLI_TEXT} tf apply /tmp/x.plan\necho \"oops"):
            with self.subTest(command_text=command_text):
                self.assertEqual(ops_cli.classify_command(command_text), [])
                self.assertIn(f"names {ops_cli.NET_NAMES[0]} together with the word 'apply'",
                              ops_cli.hook_refusal(command_text))

    def test_the_text_net_does_not_refuse_ordinary_work(self):
        for command_text in ORDINARY_CASES:
            with self.subTest(command_text=command_text):
                self.assertEqual(ops_cli.hook_refusal(command_text), "")

    def test_naming_the_cli_with_the_word_is_the_known_cost(self):
        for command_text in KNOWN_COST_CASES:
            refusal_text = ops_cli.hook_refusal(command_text)
            self.assertIn("rg -f <pattern file>", refusal_text)
            self.assertIn('with a character class: |~ "replic[a]"', refusal_text)
            self.assertIn("sql -f <file>", refusal_text)
        self.assertEqual(ops_cli.hook_refusal(CHARACTER_CLASS_READ), "")
        self.assertIn('|~ "replic[a]"', ops_cli.USAGE_TEXT)

    def test_the_net_word_is_standalone(self):
        for word_text, is_match in (("apply;", True), ("apply)", True), ("'apply'", True), ('"apply"', True),
                                    ("apply\n", True), ("(destroy", True), ("reapply", False),
                                    ("apply_line", False), ("-destroy", False), ("destroy-x", False),
                                    ("apply2", False), ("-auto-approve", False), ("restart", False),
                                    ("start", False), ("stop", False), ("replica restart", True),
                                    ("replica\nrestart", True), ("restart replica", True),
                                    ("replica -restart", False), ("rds-replica-restart.sh", False)):
            with self.subTest(word_text=word_text):
                self.assertEqual(bool(ops_cli.text_net_match(f"{CLI_TEXT} {word_text}")), is_match)

    def test_the_parse_level_refusal_keeps_its_exact_text(self):
        refusal_text = ops_cli.hook_refusal(f"{CLI_TEXT} tf apply x.plan")
        self.assertIn(f"  user runs  ! {CLI_TEXT} tf apply x.plan", refusal_text)
        self.assertNotIn("cannot show it harmless", refusal_text)

    def test_a_direct_read_of_the_replica_script_is_sent_to_the_status_read(self):
        for command_text, expected_replacement in REPLICA_READ_CASES:
            with self.subTest(command_text=command_text):
                found_refusals = ops_cli.classify_command(command_text)
                self.assertEqual([type(one_refusal) for one_refusal in found_refusals], [ops_cli.RefusedCommand])
                self.assertEqual(found_refusals[0].replacement_text, expected_replacement)
                refusal_text = ops_cli.hook_refusal(command_text)
                self.assertIn(f"  run      {expected_replacement}", refusal_text)
                self.assertIn("it needs the REPLICATION CLIENT grant", refusal_text)
                self.assertNotIn("replica restart", refusal_text)

    def test_hook_classification(self):
        for command_text, expected_replacement in HOOK_CASES:
            with self.subTest(command_text=command_text):
                found_refusals = ops_cli.classify_command(command_text)
                if expected_replacement is None:
                    self.assertEqual(found_refusals, [])
                else:
                    self.assertEqual([one_refusal.replacement_text for one_refusal in found_refusals],
                                     [expected_replacement])

    def test_an_agent_cannot_apply_or_restart_the_replica(self):
        for command_text, expected_user_text in (*USER_ONLY_CASES, *REPLICA_CLI_CASES, *REPLICA_SCRIPT_CASES):
            with self.subTest(command_text=command_text):
                found_refusals = ops_cli.classify_command(command_text)
                self.assertEqual([type(one_refusal) for one_refusal in found_refusals], [ops_cli.UserOnlyCommand])
                self.assertEqual(found_refusals[0].user_text, expected_user_text)

    def test_the_hook_script_refuses_apply_with_the_user_text(self):
        hook_run = self.run_hook(json.dumps({"tool_name": "Bash", "tool_input": {
            "command": f"{CLI_TEXT} tf apply x.plan"}}))
        self.assertEqual(hook_run.returncode, 2)
        self.assertIn("ops: an apply, a destroy or a replica restart is refused from the Bash tool; only the user\n"
                      "runs it", hook_run.stderr)
        self.assertIn(f"  user runs  ! {CLI_TEXT} tf apply x.plan", hook_run.stderr)
        self.assertNotIn("run      ", hook_run.stderr)

    def test_the_hook_script_refuses_replica_restart_with_the_user_text(self):
        for command_text in (f"{CLI_TEXT} replica restart", "scripts/ops/access/rds-replica-restart.sh start"):
            hook_run = self.run_hook(json.dumps({"tool_name": "Bash", "tool_input": {"command": command_text}}))
            self.assertEqual(hook_run.returncode, 2, command_text)
            self.assertIn(f"  user runs  {REPLICA_USER_TEXT}", hook_run.stderr)

    def run_hook(self, hook_input):
        return subprocess.run(["bash", str(HOOK_FILE)], input=hook_input, capture_output=True, text=True)

    def test_the_hook_script_refuses_with_the_ops_command(self):
        hook_run = self.run_hook(json.dumps({"tool_name": "Bash", "tool_input": {
            "command": "AWS_PROFILE=prod scripts/ops/access/rds-query.sh \"SELECT 1\""}}))
        self.assertEqual(hook_run.returncode, 2)
        self.assertIn(f"run      {CLI_TEXT} sql 'SELECT 1'", hook_run.stderr)

    def test_the_hook_script_passes_ops_and_other_tools(self):
        for hook_input in (json.dumps({"tool_name": "Bash", "tool_input": {"command": f"{CLI_TEXT} doctor"}}),
                           json.dumps({"tool_name": "Read", "tool_input": {"file_path": "x"}}), "not json"):
            hook_run = self.run_hook(hook_input)
            self.assertEqual(hook_run.returncode, 0, hook_run.stderr)

    def test_the_hook_is_registered_beside_the_checks_hook(self):
        settings_data = json.loads((REPO_ROOT / ".claude" / "settings.json").read_text())
        bash_hooks = [one_hook["command"] for one_group in settings_data["hooks"]["PreToolUse"]
                      if one_group["matcher"] == "Bash" for one_hook in one_group["hooks"]]
        checks_index = bash_hooks.index("$CLAUDE_PROJECT_DIR/.claude/hooks/check-output-redirect.sh")
        self.assertEqual(bash_hooks[checks_index + 1], "$CLAUDE_PROJECT_DIR/.claude/hooks/ops-redirect.sh")
        self.assertEqual(settings_data["permissions"]["allow"], ["Bash(.claude/skills/ops/bin/ops *)"])


PROFILE_ASSIGNMENT = re.compile(r"(^|[\s;])(export\s+)?AWS_PROFILE=|AWS_PROFILE:-|AWS_PROFILE:=")
QUOTED_SPAN = re.compile(r"\"[^\"]*\"|'[^']*'")
DANTE_PROFILE = re.compile(r"AWS_PROFILE[=:\-\"'{ ]+danteplanner\b|--profile[= ]+danteplanner\b")


class ProfileTest(unittest.TestCase):
    def script_lines(self):
        for script_file in sorted((REPO_ROOT / "scripts").rglob("*.sh")):
            for line_number, text_line in enumerate(script_file.read_text(encoding="utf-8").splitlines(), start=1):
                yield script_file, line_number, text_line

    def test_no_script_assigns_a_profile(self):
        found_sites = [f"{script_file.relative_to(REPO_ROOT)}:{line_number}" for script_file, line_number, text_line
                       in self.script_lines()
                       if not text_line.lstrip().startswith("#")
                       and PROFILE_ASSIGNMENT.search(QUOTED_SPAN.sub("", text_line))]
        self.assertEqual(found_sites, [])

    def test_no_code_path_names_a_danteplanner_profile(self):
        found_sites = [f"{script_file.relative_to(REPO_ROOT)}:{line_number}" for script_file, line_number, text_line
                       in self.script_lines() if DANTE_PROFILE.search(text_line)]
        self.assertEqual(found_sites, [])
        for code_file in (CLI_FILE, *MODULE_FILES):
            self.assertNotRegex(code_file.read_text(), DANTE_PROFILE)

    def test_a_direct_call_without_credentials_names_ops_doctor(self):
        with tempfile.TemporaryDirectory() as fake_dir:
            fake_aws = Path(fake_dir) / "aws"
            fake_aws.write_text("#!/bin/sh\necho 'Unable to locate credentials' >&2\nexit 255\n")
            fake_aws.chmod(0o755)
            child_env = {env_key: env_value for env_key, env_value in os.environ.items()
                         if not env_key.startswith("AWS_")}
            child_env["PATH"] = ":".join(path_dir for path_dir in (
                fake_dir, os.environ.get("TOOLING_SLEEP_GUARD_DIR", ""), "/usr/bin", "/bin") if path_dir)
            script_run = subprocess.run([str(REPO_ROOT / ops_cli.SQL_SCRIPT), "SELECT 1"], env=child_env,
                                        capture_output=True, text=True, stdin=subprocess.DEVNULL, timeout=60)
        self.assertNotEqual(script_run.returncode, 0)
        self.assertIn(f"{CLI_TEXT} doctor", script_run.stderr)
        self.assertIn("AWS_PROFILE=prod", script_run.stderr)
        self.assertIn("aws sso login --sso-session danteplanner", script_run.stderr)



SITE_CASES = (
    ("max(redis_master_repl_offset{job=\"redis-auth\",cluster=\"seoul\"}) == bool 0",
     (("redis_master_repl_offset", ("seoul",)),)),
    ("sum without (pod) (rate(aaa_total[5m:1m] offset 1h)) * on (cluster) group_left (region) "
     "bbb_info{cluster=\"oregon\"}",
     (("aaa_total", ("oregon", "seoul")), ("bbb_info", ("oregon",)))),
    ("ccc_up{cluster=\"oregon\"} or ccc_up{cluster!=\"oregon\"}", (("ccc_up", ("oregon", "seoul")),)),
    ("ccc_up{cluster=\"oregon\"} or ccc_up{cluster=\"seoul\"}", (("ccc_up", ("oregon", "seoul")),)),
)
READER_FAILURE = "jq: error (at <stdin>:1): Cannot iterate over null (null)\n"


def prometheus_rule(rule_name, expr_text):
    return (f"- name: {rule_name}\n  kind: prometheus\n  for: 1m\n  expr: '{expr_text}'\n  cases:\n"
            "    fires:\n      - series:\n          - series: 'aaa_total'\n            values: '1'\n        at: 1m\n"
            "    quiet:\n      - series:\n          - series: 'aaa_total'\n            values: '0'\n        at: 1m\n")


LOKI_RULE = ("- name: loki-errors\n  kind: loki\n  for: 1m\n  expr: 'count_over_time({app=\"backend\"}[5m]) > 0'\n"
             "  cases:\n    fires:\n      - lines:\n          - stream: {app: backend}\n            line: x\n"
             "    quiet:\n      - lines:\n          - stream: {app: backend}\n            line: y\n")
MIXED_RULES = (prometheus_rule("both-sites", "sum by (cluster) (rate(aaa_total[5m])) > 0")
               + prometheus_rule("two-metrics", "bbb_ready == 0 unless on (cluster) ccc_up")
               + prometheus_rule("seoul-pinned", "max(ccc_up{cluster=\"seoul\"}) == 0")
               + prometheus_rule("never-emitted", "increase(ddd_total[10m]) > 0"))


class SeriesReadTest(unittest.TestCase):
    def test_each_metric_is_checked_in_the_sites_its_selectors_pin(self):
        rules_module = ops_cli.rule_loader(REPO_ROOT)
        for expr_text, expected_reads in SITE_CASES:
            with self.subTest(expr_text=expr_text):
                self.assertEqual(tuple((metric_read.metric_name, metric_read.site_names) for metric_read in
                                       ops_cli.metric_reads(rules_module.expression_selectors(expr_text))),
                                 expected_reads)

    def test_a_metric_the_rule_declares_absent_until_an_event_is_marked(self):
        rules_module = ops_cli.rule_loader(REPO_ROOT)
        self.assertEqual([(metric_read.metric_name, metric_read.absent_until_event) for metric_read in
                          ops_cli.metric_reads(rules_module.expression_selectors("aaa_total > bbb_total"),
                                               ["bbb_total"])],
                         [("aaa_total", False), ("bbb_total", True)])

    def test_the_presence_query_labels_each_metric_it_counts(self):
        self.assertEqual(ops_cli.presence_query(["aaa_total", "bbb_ready"], "2d"),
                         'label_replace(count by (cluster) (last_over_time(aaa_total[2d])), "metric", "aaa_total", '
                         '"", "") or label_replace(count by (cluster) (last_over_time(bbb_ready[2d])), "metric", '
                         '"bbb_ready", "", "")')

    def test_the_reader_output_becomes_the_sites_of_each_metric(self):
        presence_read = ops_cli.parse_presence((FIXTURE_DIR / "metrics-query-presence.txt").read_text())
        self.assertEqual((presence_read.metric_sites, presence_read.read_problem),
                         ({"aaa_total": {"oregon", "seoul"}, "bbb_ready": {"oregon"}, "ccc_up": {"seoul"}}, ""))
        self.assertIn("reader line 1 is not <time> <value> <labels>",
                      ops_cli.parse_presence("2026-11-26T02:40:00Z  3  cluster=oregon\n").read_problem)

    def test_verify_rules_takes_only_a_window(self):
        rules_invocation = ops_cli.build_invocation(["verify", "rules"], "/")
        self.assertEqual((rules_invocation.series_window, rules_invocation.needs_session), ("24h", True))
        self.assertEqual(ops_cli.build_invocation(["verify", "rules", "--since=2d"], "/").series_window, "2d")
        with self.assertRaisesRegex(ops_cli.OpsError, "--since takes a window"):
            ops_cli.build_invocation(["verify", "rules", "--since", "yesterday"], "/")
        with self.assertRaisesRegex(ops_cli.OpsError, "ops verify rules: takes only --since, not 'seoul'"):
            ops_cli.build_invocation(["verify", "rules", "seoul"], "/")
        with self.assertRaisesRegex(ops_cli.OpsError, "unknown option --site"):
            ops_cli.build_invocation(["verify", "rules", "--site", "seoul"], "/")


class SeriesRunTest(RepoCase):
    def write_rules(self, cluster_text, app_text="[]\n"):
        rules_dir = self.repo_root / "deploy" / "grafana" / "rules"
        rules_dir.mkdir(parents=True, exist_ok=True)
        shutil.copy(REPO_ROOT / ops_cli.RULES_LOADER, self.repo_root / ops_cli.RULES_LOADER)
        (rules_dir / "cluster-rules.yaml").write_text(cluster_text)
        (rules_dir / "app-rules.yaml").write_text(app_text)

    def presence_effects(self, **effect_args):
        return FakeEffects(stream_text=(FIXTURE_DIR / "metrics-query-presence.txt").read_text(), **effect_args)

    def test_a_rule_without_series_names_each_missing_metric_and_site(self):
        self.write_rules(MIXED_RULES, LOKI_RULE)
        fake_effects = self.presence_effects()
        exit_code, out_text, err_text = self.run_main(["verify", "rules"], fake_effects)
        self.assertEqual(out_text.splitlines(), [
            "ok                      both-sites",
            "NO SERIES               two-metrics  bbb_ready (seoul), ccc_up (oregon)",
            "ok                      seoul-pinned",
            "NO SERIES               never-emitted  ddd_total (oregon, seoul)",
            "4 prometheus rules over 4 metrics in oregon, seoul, window 24h: 2 ok, 0 absent until event, "
            "2 with no series, 0 unreadable; "
            "not checked, they read no Mimir metric: 1 loki",
        ])
        self.assertEqual(exit_code, 1)
        self.assertEqual(len(fake_effects.stream_calls), 1)
        command_argv, child_env, work_dir, _ = fake_effects.stream_calls[0]
        self.assertEqual((command_argv[0], command_argv[2:]),
                         (str(self.repo_root / ops_cli.METRICS_SCRIPT), ("1m", "1m")))
        for metric_name in ("aaa_total", "bbb_ready", "ccc_up", "ddd_total"):
            self.assertIn(f"last_over_time({metric_name}[24h])", command_argv[1])
        self.assertEqual((child_env["AWS_PROFILE"], work_dir), ("prod", self.repo_root))
        log_path = self.log_dir / f"ops-verify-rules-{STAMP_TEXT}.log"
        log_text = log_path.read_text()
        self.assertIn("cluster=seoul,metric=ccc_up", log_text)
        self.assertIn("NO SERIES               never-emitted  ddd_total (oregon, seoul)", log_text)
        self.assertIn("# ops: exit 1", log_text)
        self.assertIn(f"ops: exit 1, log {log_path}", err_text)

    def test_every_rule_with_series_exits_zero_in_the_given_window(self):
        self.write_rules(prometheus_rule("both-sites", "sum by (cluster) (rate(aaa_total[5m])) > 0")
                         + prometheus_rule("seoul-pinned", "max(ccc_up{cluster=\"seoul\"}) == 0"))
        fake_effects = self.presence_effects()
        exit_code, out_text, _ = self.run_main(["--env", "staging", "verify", "rules", "--since", "2d"], fake_effects)
        self.assertEqual(out_text.splitlines(), [
            "ok                      both-sites",
            "ok                      seoul-pinned",
            "2 prometheus rules over 2 metrics in oregon, seoul, window 2d: 2 ok, 0 absent until event, "
            "0 with no series, 0 unreadable",
        ])
        self.assertEqual(exit_code, 0)
        command_argv, child_env, _, _ = fake_effects.stream_calls[0]
        self.assertIn("last_over_time(ccc_up[2d])", command_argv[1])
        self.assertEqual(child_env["AWS_PROFILE"], "staging")

    def test_a_metric_absent_until_an_event_is_ok_and_named(self):
        self.write_rules(prometheus_rule("both-sites", "sum by (cluster) (rate(aaa_total[5m])) > 0")
                         + prometheus_rule("waiting", "ddd_total == 1 or aaa_total == 0").replace(
                             "  cases:", "  absent_until_event: [ddd_total]\n  cases:", 1)
                         + prometheus_rule("partly-declared", "ddd_total > eee_total").replace(
                             "  cases:", "  absent_until_event: [ddd_total]\n  cases:", 1))
        exit_code, out_text, _ = self.run_main(["verify", "rules"], self.presence_effects())
        self.assertEqual(out_text.splitlines(), [
            "ok                      both-sites",
            "ok (absent until event) waiting  ddd_total (oregon, seoul)",
            "NO SERIES               partly-declared  eee_total (oregon, seoul)",
            "3 prometheus rules over 3 metrics in oregon, seoul, window 24h: 1 ok, 1 absent until event, "
            "1 with no series, 0 unreadable",
        ])
        self.assertEqual(exit_code, 1)

    def test_an_unreadable_mimir_makes_every_rule_unreadable(self):
        self.write_rules(MIXED_RULES)
        fake_effects = FakeEffects(stream_exit=5, stream_text="", stream_err=READER_FAILURE)
        exit_code, out_text, _ = self.run_main(["verify", "rules"], fake_effects)
        reason_text = "the Mimir read exited 5: jq: error (at <stdin>:1): Cannot iterate over null (null)"
        self.assertEqual(out_text.splitlines()[:4], [f"unreadable              both-sites  {reason_text}",
                                                     f"unreadable              two-metrics  {reason_text}",
                                                     f"unreadable              seoul-pinned  {reason_text}",
                                                     f"unreadable              never-emitted  {reason_text}"])
        self.assertIn("0 ok, 0 absent until event, 0 with no series, 4 unreadable", out_text)
        self.assertEqual(exit_code, 2)

    def test_an_expression_without_a_metric_is_unreadable_and_not_queried(self):
        self.write_rules(prometheus_rule("both-sites", "sum by (cluster) (rate(aaa_total[5m])) > 0")
                         + prometheus_rule("constant", "vector(1) > 0"))
        fake_effects = self.presence_effects()
        exit_code, out_text, _ = self.run_main(["verify", "rules"], fake_effects)
        self.assertEqual(out_text.splitlines()[:2], ["ok                      both-sites",
                                                     "unreadable              constant  expr not read: the expression names no "
                                                     "metric"])
        self.assertEqual(exit_code, 2)
        self.assertNotIn("vector", fake_effects.stream_calls[0][0][1])

    def test_an_expired_session_stops_before_mimir_is_read(self):
        self.write_rules(MIXED_RULES)
        fake_effects = self.presence_effects(session_rows={"prod": (255, EXPIRED_STDERR)})
        with self.assertRaisesRegex(ops_cli.OpsError, "has expired; run: aws sso login"):
            self.run_main(["verify", "rules"], fake_effects)
        self.assertEqual(fake_effects.stream_calls, [])

    def test_a_rule_file_that_does_not_load_is_an_ops_error(self):
        self.write_rules("- name: broken\n  kind: prometheus\n")
        with self.assertRaisesRegex(ops_cli.OpsError, "the alert rules do not load .*missing required field"):
            self.run_main(["verify", "rules"], self.presence_effects())


if __name__ == "__main__":
    unittest.main()
