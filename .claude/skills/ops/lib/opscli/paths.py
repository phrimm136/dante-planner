import dataclasses
import itertools
import os
import re
import subprocess
from pathlib import Path

CLI_PATH = ".claude/skills/ops/bin/ops"
CHECKS_CLI_PATH = ".claude/skills/checks/bin/checks"
CONSTANTS_PATH = "scripts/ops/lib/constants.sh"
TERRAFORM_ROOT = "terraform"
TERRAFORM_RUNNER = "scripts/ops/terraform-run.sh"
METRICS_SCRIPT = "scripts/ops/access/metrics-query.sh"
LOGS_SCRIPT = "scripts/ops/access/logs-query.sh"
SQL_SCRIPT = "scripts/ops/access/rds-query.sh"
TUNNEL_SCRIPT = "scripts/ops/access/rds-tunnel.sh"
DB_VERIFY_SCRIPT = "scripts/ops/access/db-observability-check.sh"
FLEET_VERIFY_SCRIPT = "scripts/ops/fleet-verify.sh"
NODES_SCRIPT = "scripts/ops/access/fleet-nodes.sh"
BOOTLOG_SCRIPT = "scripts/ops/access/boot-log.sh"
APP_SCRIPT = "scripts/ops/access/argocd-app.sh"
REPLICA_SCRIPT = "scripts/ops/access/rds-replica-restart.sh"
RULES_LOADER = "deploy/grafana/rules.py"
PRESENCE_LABEL = "metric"
READER_RANGE = "1m"
DEFAULT_SERIES_WINDOW = "24h"
CP_OVERRIDE_ENV = "CP_INSTANCE_ID"
STS_ARGV = ("aws", "sts", "get-caller-identity", "--output", "json")

ENV_PROFILES = {"prod": "prod", "staging": "staging", "mgmt": "mgmt"}
APPLY_SUFFIX = "-apply"
APPLY_PROFILES = {env_name: f"{profile_name}{APPLY_SUFFIX}" for env_name, profile_name in ENV_PROFILES.items()}
APPLY_ROLE = "TerraformApply"
FIXED_BACKEND_ENVS = {"backend.management.hcl": "mgmt"}
MODULES_DIR = "modules"
SETTINGS_DIR = "envs"
ACCOUNT_VARIABLE = "aws_account_id"
ACCOUNT_VARIABLE_PATTERN = re.compile(rf'^\s*variable\s+"{ACCOUNT_VARIABLE}"', re.MULTILINE)
ACCOUNT_VARS_EXAMPLE = "account.tfvars.example"
DEFAULT_ENV = "prod"
SITE_NAMES = ("oregon", "seoul")
DEFAULT_SITE = "oregon"
TUNNEL_MODES = ("start", "stop", "status")
TUNNEL_PORT_ENV = "RDS_TUNNEL_PORT"
DEFAULT_TUNNEL_PORT = "3306"
REPLICA_SITE = "seoul"
REPLICA_START_ATTEMPTS = 5
REPLICA_RETRY_SECONDS = 30
REPLICA_SETTLE_SECONDS = 10
REPLICA_REFUSED_EXIT = 1
REPLICA_NOT_RESTARTED_EXIT = 3
REPLICA_UNFINISHED_EXIT = 4
REPLICA_INTERRUPTED_EXIT = 130
EXPIRED_MARKERS = ("Token has expired", "SSO session")
SINCE_PATTERN = re.compile(r"^\d+[mhd]$")
STEP_PATTERN = re.compile(r"^\d+[smhd]$")
INSTANCE_PATTERN = re.compile(r"^i-[0-9a-f]+\Z")
DEFAULT_BOOTLOG_LINES = 60
DAY_PATTERN = re.compile(r"^\d{4}-\d{2}-\d{2}$")
TUNNEL_PLUGIN = "session-manager-plugin"
TUNNEL_DOCUMENT = "AWS-StartPortForwardingSessionToRemoteHost"
AWS_TIMEOUT_SECONDS = 30
DOCKER_TIMEOUT_SECONDS = 10
ERROR_TAIL_LINES = 20
GIT_ENV_NAMES = ("GIT_DIR", "GIT_WORK_TREE", "GIT_INDEX_FILE", "GIT_COMMON_DIR")
ANSI_PATTERN = re.compile(r"\x1b\[[0-9;?]*[A-Za-z]")
AWS_CONFIG_ENV = "AWS_CONFIG_FILE"
DEFAULT_AWS_CONFIG = "~/.aws/config"
CONFIG_SECTION_PATTERN = re.compile(r"^\s*\[(?:profile\s+)?([^\]]+?)\s*\]")
ACCOUNT_ID_LINE = re.compile(r"^\s*sso_account_id\s*=\s*(\d+)\s*$")
ARN_ACCOUNT_PATTERN = re.compile(r"(arn:aws[a-z-]*:[^:\s]*:[^:\s]*:)\d{12}(?=:)")
UNMAPPED_ACCOUNT = "<account>"
ECR_HOST_PATTERN = re.compile(r"\b\d{12}(?=\.dkr\.ecr\.)")
GUARDED_KINDS = ("destroy", "replace", "forget")
GUARDED_UPDATE_TYPES = ("aws_instance", "aws_autoscaling_group", "aws_db_instance")
WARN_CHECK_STATUSES = ("fail", "error")
VERDICT_SUFFIX = ".verdict.json"
VERDICT_CLEAR = "clear"
VERDICT_BLOCKED = "blocked"
BLOCKED_EXIT = 3
BLOCKED_LINE = ("blocked: name each change you mean with --expect <address>, before the -- ; "
                "no apply command is printed")
PYTHON_PATTERN = re.compile(r"^python3?(\.\d+)?$")
OPS_CLI_NAME = Path(CLI_PATH).name
USER_ONLY_SUBCOMMANDS = ("apply", "destroy")
USER_ONLY_COMMANDS = (("replica", "restart"), ("tf", "apply"))
REPLICA_WRITE_MODES = ("start", "stop")
REPLICA_READ_MODES = ("status", "check")
NET_WORD_GROUPS = {"skills/ops/bin/ops": (("apply",), ("destroy",), USER_ONLY_COMMANDS[0]),
                   Path(TERRAFORM_RUNNER).name: tuple((one_word,) for one_word in USER_ONLY_SUBCOMMANDS),
                   Path(REPLICA_SCRIPT).name: tuple((one_word,) for one_word in REPLICA_WRITE_MODES)}
NET_NAMES = tuple(NET_WORD_GROUPS)
VAR_FILE_FLAGS = {"-var-file", "--var-file"}


def net_word_pattern(net_word):
    return re.compile(rf"(?<![A-Za-z0-9_-]){net_word}(?![A-Za-z0-9_-])")


class OpsError(Exception):
    pass


def git_environment():
    return {env_key: env_value for env_key, env_value in os.environ.items() if env_key not in GIT_ENV_NAMES}


def find_repo_paths(checkout_dir):
    top_run = subprocess.run(["git", "-C", str(checkout_dir), "rev-parse", "--show-toplevel"],
                             capture_output=True, text=True, env=git_environment())
    if top_run.returncode != 0:
        raise OpsError(f"{checkout_dir} is not inside a git checkout; run the ops CLI of a checkout")
    common_run = subprocess.run(["git", "-C", str(checkout_dir), "rev-parse", "--path-format=absolute",
                                 "--git-common-dir"], capture_output=True, text=True, env=git_environment())
    repo_root = Path(top_run.stdout.strip())
    main_root = Path(common_run.stdout.strip()).parent if common_run.returncode == 0 else repo_root
    return RepoPaths(repo_root, main_root)


def claim_log_path(log_dir, name_parts, run_moment, sibling_suffixes=()):
    stem_text = "-".join(["ops", *[slug_text(one_part) for one_part in name_parts if one_part],
                          run_moment.strftime("%Y%m%d-%H%M%S")])
    log_dir.mkdir(parents=True, exist_ok=True)
    taken_names = [taken_file.name for taken_file in log_dir.iterdir()]
    for collision_count in itertools.count(first_free_count(stem_text, taken_names)):
        candidate_path = log_dir / (f"{stem_text}.log" if collision_count == 1 else f"{stem_text}-{collision_count}.log")
        if any(candidate_path.with_suffix(one_suffix).exists() for one_suffix in sibling_suffixes):
            continue
        try:
            candidate_path.open("x").close()
            return candidate_path
        except FileExistsError:
            continue


def first_free_count(stem_text, taken_names):
    taken_pattern = re.compile(re.escape(stem_text) + r"(?:-(\d+))?\.[^.]+")
    taken_matches = [taken_pattern.fullmatch(taken_name) for taken_name in taken_names]
    return max((int(taken_match.group(1) or 1) for taken_match in taken_matches if taken_match), default=0) + 1


def own_checkout_dir():
    return Path(__file__).resolve().parents[5]


def slug_text(label_text):
    return re.sub(r"[^a-z0-9]+", "-", label_text.lower()).strip("-")


@dataclasses.dataclass(frozen=True)
class RepoPaths:
    repo_root: Path
    main_root: Path

    @property
    def log_dir(self):
        if (self.repo_root / ".claude" / "reports").is_dir():
            return self.repo_root / ".claude" / "reports" / "logs"
        return self.main_root / ".claude" / "reports" / "logs"
