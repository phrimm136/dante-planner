import configparser
import dataclasses
import datetime
import json
import os
import re
import shlex
import shutil
import signal
import subprocess
import sys
import time
from pathlib import Path

from opscli.paths import (
    APPLY_PROFILES, APPLY_ROLE, APPLY_SUFFIX, AWS_TIMEOUT_SECONDS, CLI_PATH, CONSTANTS_PATH, DEFAULT_TUNNEL_PORT,
    DOCKER_TIMEOUT_SECONDS, ENV_PROFILES, EXPIRED_MARKERS, OpsError, SITE_NAMES, STS_ARGV, TERRAFORM_RUNNER,
    TUNNEL_DOCUMENT, TUNNEL_PLUGIN, TUNNEL_PORT_ENV)
from opscli.redaction import account_label, aws_config_path, caller_name


def shell_constant(repo_root, constant_name):
    constants_file = repo_root / CONSTANTS_PATH
    value_match = re.search(rf'^{constant_name}="([^"]*)"', constants_file.read_text(encoding="utf-8"),
                            re.MULTILINE) if constants_file.is_file() else None
    if not value_match:
        raise OpsError(f"{CONSTANTS_PATH} defines no {constant_name}; restore it from git")
    return value_match.group(1)


def sso_session_name(repo_root, profile_name):
    base_session = shell_constant(repo_root, "AWS_SSO_SESSION")
    return f"{base_session}{APPLY_SUFFIX}" if profile_name in APPLY_PROFILES.values() else base_session


def login_command(repo_root, profile_name):
    return f"aws sso login --sso-session {sso_session_name(repo_root, profile_name)}"


def config_sections():
    config_parser = configparser.ConfigParser(interpolation=None, strict=False)
    try:
        config_parser.read(aws_config_path(), encoding="utf-8")
    except configparser.Error:
        return {}
    return {section_name: dict(config_parser[section_name]) for section_name in config_parser.sections()}


def missing_apply_envs(found_sections):
    return [env_name for env_name, apply_profile in APPLY_PROFILES.items()
            if f"profile {apply_profile}" not in found_sections]


def apply_config_lines(repo_root, found_sections, env_names):
    base_session = shell_constant(repo_root, "AWS_SSO_SESSION")
    apply_session = f"{base_session}{APPLY_SUFFIX}"
    config_lines = []
    if f"sso-session {apply_session}" not in found_sections:
        base_values = found_sections.get(f"sso-session {base_session}") or {
            "sso_start_url": f"<the sso_start_url of [sso-session {base_session}]>",
            "sso_region": f"<the sso_region of [sso-session {base_session}]>"}
        config_lines += [f"[sso-session {apply_session}]",
                         *[f"{value_key} = {key_value}" for value_key, key_value in base_values.items()], ""]
    for env_name in env_names:
        base_profile = ENV_PROFILES[env_name]
        base_values = found_sections.get(f"profile {base_profile}", {})
        region_name = base_values.get("region") or found_sections.get(f"sso-session {base_session}", {}).get(
            "sso_region", f"<the region of [profile {base_profile}]>")
        config_lines += [f"[profile {APPLY_PROFILES[env_name]}]", f"sso_session = {apply_session}",
                         f"sso_account_id = <the sso_account_id of [profile {base_profile}]>",
                         f"sso_role_name = {APPLY_ROLE}", f"region = {region_name}", ""]
    return config_lines


def apply_profile(repo_paths, env_name, system_effects):
    found_sections = config_sections()
    if env_name in missing_apply_envs(found_sections):
        apply_name = APPLY_PROFILES[env_name]
        config_lines = apply_config_lines(repo_paths.repo_root, found_sections, missing_apply_envs(found_sections))
        raise OpsError("\n".join([
            f"profile '{apply_name}' is not in {aws_config_path()}; tf apply and replica restart run as the "
            f"{APPLY_ROLE} permission set through the <env>{APPLY_SUFFIX} profiles, and nothing ran. Add these "
            f"lines to {aws_config_path()}, then run {login_command(repo_paths.repo_root, apply_name)}:", "",
            *config_lines,
            f"If that login offers no {APPLY_ROLE} role, terraform/organization has not been applied yet: "
            f"apply it once by hand through {TERRAFORM_RUNNER} with the {ENV_PROFILES['mgmt']} profile, "
            "typed with a leading !."]).rstrip())
    require_session(repo_paths, APPLY_PROFILES[env_name], system_effects)
    return APPLY_PROFILES[env_name]


@dataclasses.dataclass(frozen=True)
class SessionState:
    profile_name: str
    state_name: str
    detail_text: str


class SystemEffects:
    def run_captured(self, command_argv, child_env=None, work_dir=None, timeout_seconds=None):
        return subprocess.run(command_argv, capture_output=True, text=True, env=child_env, cwd=work_dir,
                              timeout=timeout_seconds, stdin=subprocess.DEVNULL)

    def run_split(self, command_argv, child_env, work_dir):
        try:
            return subprocess.run(command_argv, capture_output=True, encoding="utf-8", errors="replace",
                                  env=child_env, cwd=work_dir, stdin=subprocess.DEVNULL)
        except FileNotFoundError:
            raise OpsError(f"{command_argv[0]} is not installed or not on PATH; run ops doctor") from None

    def run_streamed(self, command_argv, child_env, work_dir, log_file, echo_output):
        try:
            child_process = subprocess.Popen(command_argv, cwd=work_dir, env=child_env, stdin=subprocess.DEVNULL,
                                             stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                             start_new_session=True)
        except FileNotFoundError:
            raise OpsError(f"{command_argv[0]} is not installed or not on PATH; run ops doctor") from None
        try:
            for raw_line in child_process.stdout:
                text_line = raw_line.decode(errors="replace")
                log_file.write(text_line)
                if echo_output:
                    sys.stdout.write(text_line)
                    sys.stdout.flush()
            return child_process.wait()
        except KeyboardInterrupt:
            os.killpg(child_process.pid, signal.SIGINT)
            child_process.wait()
            raise

    def process_rows(self):
        found_rows = []
        for proc_dir in Path("/proc").glob("[0-9]*"):
            try:
                raw_bytes = (proc_dir / "cmdline").read_bytes()
            except OSError:
                continue
            if raw_bytes:
                found_rows.append((int(proc_dir.name), tuple(raw_bytes.rstrip(b"\0").decode(errors="replace")
                                                             .split("\0"))))
        return found_rows

    def tool_path(self, tool_name):
        return shutil.which(tool_name) or ""

    def sleep_for(self, wait_seconds):
        time.sleep(wait_seconds)

    def silence_stream(self, stream_name):
        try:
            null_descriptor = os.open(os.devnull, os.O_WRONLY)
            os.dup2(null_descriptor, getattr(sys, f"__{stream_name}__").fileno())
            os.close(null_descriptor)
        except (OSError, ValueError, AttributeError):
            pass


def session_state(system_effects, profile_name):
    try:
        sts_run = system_effects.run_captured([*STS_ARGV, "--profile", profile_name],
                                              timeout_seconds=AWS_TIMEOUT_SECONDS)
    except FileNotFoundError:
        return SessionState(profile_name, "missing", "no aws CLI on PATH; install the AWS CLI v2")
    except subprocess.TimeoutExpired:
        return SessionState(profile_name, "failed", f"aws sts timed out after {AWS_TIMEOUT_SECONDS}s")
    if sts_run.returncode == 0:
        try:
            identity_data = json.loads(sts_run.stdout)
        except json.JSONDecodeError:
            identity_data = {}
        return SessionState(profile_name, "valid",
                            f"account {account_label(str(identity_data.get('Account', '?')))} as "
                            f"{caller_name(str(identity_data.get('Arn', '?')))}")
    error_text = " ".join((sts_run.stderr or sts_run.stdout).split())
    if any(marker_text in error_text for marker_text in EXPIRED_MARKERS):
        return SessionState(profile_name, "expired", error_text)
    return SessionState(profile_name, "failed", error_text or f"aws sts exit {sts_run.returncode}")


def session_failure(repo_root, one_state):
    if one_state.state_name == "expired":
        return (f"the SSO session for profile '{one_state.profile_name}' has expired; run: "
                f"{login_command(repo_root, one_state.profile_name)}")
    return (f"no AWS identity for profile '{one_state.profile_name}' ({one_state.detail_text}); retry with "
            f"aws sts get-caller-identity --profile {one_state.profile_name}")


def docker_state(system_effects):
    try:
        docker_run = system_effects.run_captured(["docker", "version", "--format", "{{.Server.Version}}"],
                                                 timeout_seconds=DOCKER_TIMEOUT_SECONDS)
    except (OSError, subprocess.TimeoutExpired) as docker_error:
        return False, str(docker_error)
    if docker_run.returncode == 0:
        return True, docker_run.stdout.strip()
    return False, ((docker_run.stderr or "").strip().splitlines() or ["?"])[-1]


DOCKER_FIX = "start Docker (systemctl start docker)"


@dataclasses.dataclass(frozen=True)
class OpenTunnel:
    process_id: int
    local_port: str
    remote_host: str
    region_name: str


def open_tunnels(process_rows):
    found_tunnels = {}
    for process_id, argv_words in process_rows:
        if os.path.basename(argv_words[0]) != TUNNEL_PLUGIN or len(argv_words) < 6:
            continue
        try:
            start_request = json.loads(argv_words[5])
        except json.JSONDecodeError:
            continue
        if start_request.get("DocumentName") != TUNNEL_DOCUMENT:
            continue
        forward_params = start_request.get("Parameters") or {}
        local_port = (forward_params.get("localPortNumber") or ["?"])[0]
        remote_host = (forward_params.get("host") or ["?"])[0]
        tunnel_key = (local_port, remote_host)
        if tunnel_key not in found_tunnels or process_id < found_tunnels[tunnel_key].process_id:
            found_tunnels[tunnel_key] = OpenTunnel(process_id, local_port, remote_host, argv_words[2])
    return sorted(found_tunnels.values(), key=lambda one_tunnel: (one_tunnel.local_port, one_tunnel.remote_host))


@dataclasses.dataclass(frozen=True)
class TunnelDown:
    local_port: str


@dataclasses.dataclass(frozen=True)
class TunnelUp:
    site_name: str
    open_tunnel: OpenTunnel


def tunnel_site(repo_root, one_tunnel):
    instance_name = one_tunnel.remote_host.split(".")[0]
    return next((site_name for site_name in SITE_NAMES
                 if instance_name == shell_constant(repo_root, f"RDS_{site_name.upper()}_INSTANCE")
                 and one_tunnel.region_name == shell_constant(repo_root, f"RDS_{site_name.upper()}_REGION")), "")


def tunnel_state(repo_root, process_rows):
    local_port = os.environ.get(TUNNEL_PORT_ENV) or DEFAULT_TUNNEL_PORT
    port_tunnel = next((one_tunnel for one_tunnel in open_tunnels(process_rows) if one_tunnel.local_port == local_port),
                       None)
    if port_tunnel is None:
        return TunnelDown(local_port)
    return TunnelUp(tunnel_site(repo_root, port_tunnel), port_tunnel)


def require_tunnel_site(repo_root, system_effects, site_name):
    one_state = tunnel_state(repo_root, system_effects.process_rows())
    if isinstance(one_state, TunnelUp) and one_state.site_name != site_name:
        open_target = one_state.site_name or f"{one_state.open_tunnel.remote_host}, no site's database"
        raise OpsError(f"the tunnel on 127.0.0.1:{one_state.open_tunnel.local_port} is open to {open_target}, not "
                       f"{site_name}; nothing ran. Close it first with {CLI_PATH} tunnel stop")
    return one_state


def doctor_lines(repo_paths, system_effects):
    out_lines = [f"root     {repo_paths.repo_root}", f"logs     {repo_paths.log_dir}"]
    problem_count = 0
    for env_name, profile_name in ENV_PROFILES.items():
        one_state = session_state(system_effects, profile_name)
        if one_state.state_name == "valid":
            out_lines.append(f"sso      ok {env_name} (profile {profile_name}): {one_state.detail_text}")
        else:
            problem_count += 1
            out_lines.append(f"sso      {one_state.state_name.upper()} {env_name} (profile {profile_name}): "
                             f"{session_failure(repo_paths.repo_root, one_state)}")
    found_sections = config_sections()
    absent_envs = missing_apply_envs(found_sections)
    for env_name, profile_name in APPLY_PROFILES.items():
        if env_name in absent_envs:
            problem_count += 1
            out_lines.append(f"apply    MISSING {env_name} (profile {profile_name}): not in {aws_config_path()}; "
                             "tf apply and replica restart need it; add the lines below")
            continue
        one_state = session_state(system_effects, profile_name)
        if one_state.state_name == "valid":
            out_lines.append(f"apply    ok {env_name} (profile {profile_name}): {one_state.detail_text}")
        else:
            out_lines.append(f"apply    {one_state.state_name} {env_name} (profile {profile_name}), needed only by "
                             f"tf apply and replica restart: {session_failure(repo_paths.repo_root, one_state)}")
    if absent_envs:
        out_lines += [f"         {config_line}".rstrip()
                      for config_line in apply_config_lines(repo_paths.repo_root, found_sections, absent_envs)][:-1]
    for tool_name, tool_use in ((TUNNEL_PLUGIN, "ops tunnel and ops sql need it; install the AWS "
                                 "Session Manager plugin"), ("jq", "the access scripts parse JSON with it; "
                                 "install jq")):
        tool_path = system_effects.tool_path(tool_name)
        if tool_path:
            out_lines.append(f"tool     ok {tool_name} {tool_path}")
        else:
            problem_count += 1
            out_lines.append(f"tool     MISSING {tool_name}; {tool_use}")
    docker_ok, docker_text = docker_state(system_effects)
    client_image = shell_constant(repo_paths.repo_root, "MYSQL_CLIENT_IMAGE")
    if docker_ok:
        out_lines.append(f"docker   ok server {docker_text}")
        image_run = system_effects.run_captured(["docker", "image", "inspect", "--format", "{{.Id}}",
                                                 client_image], timeout_seconds=DOCKER_TIMEOUT_SECONDS)
        image_state = ("ok pulled" if image_run.returncode == 0
                       else "not pulled yet; the first ops sql pulls it")
        out_lines.append(f"image    {image_state} {client_image}")
    else:
        problem_count += 1
        out_lines.append(f"docker   UNREACHABLE ({docker_text}); ops sql runs its client in Docker; {DOCKER_FIX}")
        out_lines.append(f"image    unknown {client_image} (Docker is down)")
    tunnel_rows = open_tunnels(system_effects.process_rows())
    for one_tunnel in tunnel_rows:
        out_lines.append(f"tunnel   open 127.0.0.1:{one_tunnel.local_port} -> {one_tunnel.remote_host} "
                         f"({one_tunnel.region_name}, pid {one_tunnel.process_id}); close: "
                         f"{CLI_PATH} tunnel stop")
    if not tunnel_rows:
        out_lines.append("tunnel   none open")
    return out_lines, problem_count


def child_environment(profile_name):
    return {**os.environ, "AWS_PROFILE": profile_name}


def write_header(log_file, command_argv, profile_name, work_dir):
    log_file.write(f"$ {shlex.join(command_argv)}\n")
    log_file.write(f"# ops: cwd {work_dir}\n")
    log_file.write(f"# ops: env AWS_PROFILE={profile_name}\n")
    log_file.write(f"# ops: started {datetime.datetime.now().isoformat(timespec='seconds')}\n\n")
    log_file.flush()


def require_session(repo_paths, profile_name, system_effects):
    one_state = session_state(system_effects, profile_name)
    if one_state.state_name != "valid":
        raise OpsError(session_failure(repo_paths.repo_root, one_state))
    return one_state


def require_docker(system_effects):
    docker_ok, docker_text = docker_state(system_effects)
    if not docker_ok:
        raise OpsError(f"Docker is unreachable ({docker_text}); ops sql runs its mysql client in Docker; "
                       f"{DOCKER_FIX}")


def run_doctor(repo_paths, system_effects):
    out_lines, problem_count = doctor_lines(repo_paths, system_effects)
    print("\n".join(out_lines))
    if problem_count:
        print(f"{problem_count} problem(s); each line above names its fix")
    return 1 if problem_count else 0
