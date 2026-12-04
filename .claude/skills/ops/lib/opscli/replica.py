import contextlib
import dataclasses
import re
import shlex
import signal
import sys

from opscli.paths import (
    CLI_PATH, DEFAULT_ENV, ENV_PROFILES, REPLICA_INTERRUPTED_EXIT, REPLICA_NOT_RESTARTED_EXIT, REPLICA_REFUSED_EXIT,
    REPLICA_UNFINISHED_EXIT, REPLICA_RETRY_SECONDS, REPLICA_SCRIPT, REPLICA_SETTLE_SECONDS, REPLICA_SITE, REPLICA_START_ATTEMPTS, TUNNEL_SCRIPT, log_stem)
from opscli.redaction import redacted_log
from opscli.session import (
    TunnelDown, child_environment, require_docker, require_session, require_tunnel_site, write_header)

READ_ONLY_FIELD = "@@global.read_only"
FIELD_PATTERN = re.compile(r"^\s*(@@global\.read_only|[A-Z][A-Za-z_]*):(.*)$")
NO_ERRNO = ("", "0")
EXTERNAL_ACCESS_DOC = "docs/external-access.md"
REPLICA_DOC_SECTION = "Restart the replica's replication"
ACCESS_DENIED_MARK = "ERROR 1045 "
CHANGING_MODES = ("stop", "start")
STEADY_TRIES = 3
INTERRUPT_SIGNALS = (signal.SIGTERM, signal.SIGHUP)


class SignalInterrupt(KeyboardInterrupt):
    pass


@dataclasses.dataclass(frozen=True)
class Running:
    seconds_behind: str
    executed_gtids: str
    stale_error: str


@dataclasses.dataclass(frozen=True)
class Stopped:
    io_running: str
    sql_running: str


@dataclasses.dataclass(frozen=True)
class Errored:
    io_errno: str
    io_error: str
    sql_errno: str
    sql_error: str


@dataclasses.dataclass(frozen=True)
class NotAReplica:
    reason_text: str


@dataclasses.dataclass(frozen=True)
class Unreadable:
    error_text: str


@dataclasses.dataclass(frozen=True)
class Restarted:
    final_status: Running


@dataclasses.dataclass(frozen=True)
class Refused:
    reason_text: str


@dataclasses.dataclass(frozen=True)
class NotRestarted:
    final_status: object
    attempt_count: int


@dataclasses.dataclass(frozen=True)
class Unfinished:
    after_change: bool
    cause_text: str
    interrupted: bool


def status_fields(status_text):
    found_fields = {}
    field_name = ""
    for text_line in status_text.splitlines():
        field_match = FIELD_PATTERN.match(text_line)
        if field_match:
            field_name = field_match.group(1)
            found_fields[field_name] = field_match.group(2).strip()
        elif field_name and text_line.strip() and not text_line.lstrip().startswith("*"):
            found_fields[field_name] += text_line.strip()
    return found_fields


def replica_state(status_text):
    found_fields = status_fields(status_text)
    if found_fields.get(READ_ONLY_FIELD) == "0":
        return NotAReplica(f"{READ_ONLY_FIELD} is 0: it reached a primary, not the replica")
    if "Replica_IO_Running" not in found_fields:
        return NotAReplica("SHOW REPLICA STATUS is empty: it reached a primary, not the replica")
    io_errno, sql_errno = found_fields.get("Last_IO_Errno", ""), found_fields.get("Last_SQL_Errno", "")
    io_error, sql_error = found_fields.get("Last_IO_Error", ""), found_fields.get("Last_SQL_Error", "")
    io_running, sql_running = found_fields["Replica_IO_Running"], found_fields.get("Replica_SQL_Running", "")
    if io_running == sql_running == "Yes":
        stale_errors = [f"Last_{thread_name}_Errno {errno_text}: {error_text or '-'}"
                        for thread_name, errno_text, error_text in (("IO", io_errno, io_error),
                                                                    ("SQL", sql_errno, sql_error))
                        if errno_text not in NO_ERRNO]
        return Running(found_fields.get("Seconds_Behind_Source", ""), found_fields.get("Executed_Gtid_Set", ""),
                       "; ".join(stale_errors))
    if io_errno not in NO_ERRNO or sql_errno not in NO_ERRNO:
        return Errored(io_errno, io_error, sql_errno, sql_error)
    return Stopped(io_running, sql_running)


def state_line(replica_status):
    match replica_status:
        case Running(seconds_behind, executed_gtids, stale_error):
            stale_text = f"; a past error is still recorded: {stale_error}" if stale_error else ""
            return f"Running (Seconds_Behind_Source {seconds_behind}, Executed_Gtid_Set {executed_gtids}{stale_text})"
        case Stopped(io_running, sql_running):
            return f"Stopped (Replica_IO_Running {io_running}, Replica_SQL_Running {sql_running})"
        case Errored(io_errno, io_error, sql_errno, sql_error):
            return (f"Errored (Last_IO_Errno {io_errno or 0}: {io_error or '-'}; "
                    f"Last_SQL_Errno {sql_errno or 0}: {sql_error or '-'})")
        case NotAReplica(reason_text):
            return f"NotAReplica ({reason_text})"
        case Unreadable(error_text):
            return f"Unreadable ({error_text})"
    raise TypeError(f"not a replica status: {replica_status!r}")


def error_line(script_run):
    output_lines = [one_line.strip() for one_line in (script_run.stderr or script_run.stdout or "").splitlines()
                    if one_line.strip()]
    return output_lines[-1] if output_lines else f"exit {script_run.returncode}"


def read_state(replica_steps, label_text):
    status_run = replica_steps.run_mode("status")
    replica_status = (replica_state(status_run.stdout) if status_run.returncode == 0
                      else Unreadable(error_line(status_run)))
    replica_steps.say(f"status {label_text}: {state_line(replica_status)}")
    return replica_status


def start_until_running(replica_steps):
    last_status = None
    for attempt_number in range(1, REPLICA_START_ATTEMPTS + 1):
        start_run = replica_steps.run_mode("start")
        attempt_text = f"start attempt {attempt_number}/{REPLICA_START_ATTEMPTS}"
        if start_run.returncode == 0:
            replica_steps.say(f"{attempt_text}: accepted; reading the status in {REPLICA_SETTLE_SECONDS}s")
            replica_steps.sleep_for(REPLICA_SETTLE_SECONDS)
        else:
            replica_steps.say(f"{attempt_text}: refused: {error_line(start_run)}; "
                              f"reading the status and retrying in {REPLICA_RETRY_SECONDS}s")
            replica_steps.sleep_for(REPLICA_RETRY_SECONDS)
        last_status = read_state(replica_steps, f"after {attempt_text}")
        if isinstance(last_status, Running):
            return Restarted(last_status)
    return NotRestarted(last_status, REPLICA_START_ATTEMPTS)


def restart_outcome(replica_steps):
    before_status = read_state(replica_steps, "before")
    match before_status:
        case NotAReplica(reason_text):
            return Refused(reason_text)
        case Unreadable(error_text):
            return Refused(" ".join([f"the replica status could not be read ({error_text})",
                                     *access_denied_lines(error_text)]))
        case Errored():
            return Refused(f"replication has an error, and a stop would keep it down: {state_line(before_status)}")
        case Stopped():
            replica_steps.say("replication is stopped without an error: only the start is issued")
        case Running():
            stop_run = replica_steps.run_mode("stop")
            if stop_run.returncode == 0:
                replica_steps.say("stop: accepted")
            else:
                replica_steps.say(f"stop: refused: {error_line(stop_run)}")
                if isinstance(read_state(replica_steps, "after the refused stop"), Running):
                    return Refused(f"the stop was refused ({error_line(stop_run)}) and replication still runs")
    return start_until_running(replica_steps)


def access_denied_lines(error_text):
    if ACCESS_DENIED_MARK not in error_text:
        return []
    return ["The server refused the master user. The tunnel check compares the instance name and region only, so",
            "the tunnel may reach another account's database with the same name; check --env and ops tunnel status."]


def restart_lines(env_words):
    return [f"  run next:    ! {shlex.join((CLI_PATH, *env_words, 'replica', 'restart'))}",
            "  (from Stopped it only starts replication; it issues no stop)"]


def status_read_lines(env_words):
    status_command = shlex.join((CLI_PATH, *env_words, "sql", "SHOW REPLICA STATUS\\G", "--site", REPLICA_SITE))
    return ["  read it with (needs the REPLICATION CLIENT grant):", f"  {status_command}"]


def not_restarted_lines(final_status, attempt_count, env_words):
    attempts_text = f"after {attempt_count} start attempts"
    match final_status:
        case Stopped():
            return [f"replica restart: NotRestarted: replication is NOT running {attempts_text}",
                    f"  last status: {state_line(final_status)}", *restart_lines(env_words)]
        case Errored():
            return [f"replica restart: NotRestarted: replication is in error {attempts_text}",
                    f"  last status: {state_line(final_status)}",
                    "  replica restart refuses an errored replica, and no ops command clears a replication error;",
                    f"  see \"{REPLICA_DOC_SECTION}\" in {EXTERNAL_ACCESS_DOC}"]
        case Unreadable(error_text):
            return [f"replica restart: NotRestarted: the replication state is unknown {attempts_text}: the status "
                    "could not be read, and replication may be running",
                    f"  last status: {state_line(final_status)}",
                    *[f"  {note_line}" for note_line in access_denied_lines(error_text)],
                    *status_read_lines(env_words)]
    return [f"replica restart: NotRestarted {attempts_text}", f"  last status: {state_line(final_status)}",
            "  no ops command applies to this state"]


def unfinished_lines(after_change, cause_text, env_words):
    if not after_change:
        return [f"replica restart: Unfinished before any stop or start was issued ({cause_text}); "
                "nothing was changed"]
    return [f"replica restart: Unfinished after a stop or start was issued ({cause_text}); "
            "replication may be stopped", *status_read_lines(env_words), *restart_lines(env_words)]


def cause_line(stop_cause):
    if isinstance(stop_cause, SignalInterrupt):
        return f"interrupted by {stop_cause.args[0]}"
    if isinstance(stop_cause, KeyboardInterrupt):
        return "interrupted (Ctrl-C)"
    return " ".join(f"{type(stop_cause).__name__}: {stop_cause}".split())


def script_failure(script_run):
    return f"script exit {script_run.returncode}: {error_line(script_run)}"


def outcome_report(replica_outcome, env_words):
    match replica_outcome:
        case Restarted(final_status):
            return [f"replica restart: Restarted: {state_line(final_status)}"], 0
        case Refused(reason_text):
            return [f"replica restart: Refused, nothing was changed: {reason_text}"], REPLICA_REFUSED_EXIT
        case NotRestarted(final_status, attempt_count):
            return not_restarted_lines(final_status, attempt_count, env_words), REPLICA_NOT_RESTARTED_EXIT
        case Unfinished(after_change, cause_text, interrupted):
            if interrupted:
                unfinished_exit = REPLICA_INTERRUPTED_EXIT
            else:
                unfinished_exit = REPLICA_UNFINISHED_EXIT if after_change else REPLICA_REFUSED_EXIT
            return unfinished_lines(after_change, cause_text, env_words), unfinished_exit
    raise TypeError(f"not a replica outcome: {replica_outcome!r}")


def write_terminal(system_effects, stream_name, terminal_text):
    try:
        target_stream = getattr(sys, stream_name)
        target_stream.write(terminal_text)
        target_stream.flush()
    except Exception as terminal_error:
        system_effects.silence_stream(stream_name)
        return terminal_error
    return None


def steadily(write_call, *call_args):
    for attempt_number in range(STEADY_TRIES):
        try:
            write_call(*call_args)
            return
        except KeyboardInterrupt:
            continue


class ReplicaSteps:
    def __init__(self, repo_paths, profile_name, system_effects, log_file):
        self.repo_paths = repo_paths
        self.profile_name = profile_name
        self.system_effects = system_effects
        self.log_file = log_file
        self.changed_replication = False
        self.tunnel_to_close = False
        self.log_failure = None
        self.dead_streams = set()

    def write_log(self, *text_chunks):
        if self.log_failure:
            return
        try:
            for text_chunk in text_chunks:
                self.log_file.write(text_chunk)
            self.log_file.flush()
        except Exception as log_error:
            self.log_failure = log_error
            self.tell(f"ops: the log stopped being written ({cause_line(log_error)}); the run goes on", "stderr")

    def tell(self, text_line, stream_name="stdout"):
        self.write_terminal(stream_name, f"{text_line}\n")

    def write_terminal(self, stream_name, terminal_text):
        if not terminal_text or stream_name in self.dead_streams:
            return
        terminal_error = write_terminal(self.system_effects, stream_name, terminal_text)
        if terminal_error:
            self.dead_streams.add(stream_name)
            self.write_log(f"# ops: the terminal's {stream_name} stopped taking output ({cause_line(terminal_error)})\n")

    def run_script(self, script_path, *script_args, changes_replication=False, steady_log=False):
        command_argv = (str(self.repo_paths.repo_root / script_path), *script_args)
        self.log_step(steady_log, f"$ {shlex.join(command_argv)}\n")
        self.changed_replication = self.changed_replication or changes_replication
        script_run = self.system_effects.run_split(command_argv, child_environment(self.profile_name),
                                                   self.repo_paths.repo_root)
        self.log_step(steady_log, script_run.stdout, script_run.stderr, f"# exit {script_run.returncode}\n")
        return script_run

    def log_step(self, steady_log, *text_chunks):
        if steady_log:
            steadily(self.write_log, *text_chunks)
        else:
            self.write_log(*text_chunks)

    def run_mode(self, mode_name):
        return self.run_script(REPLICA_SCRIPT, mode_name, changes_replication=mode_name in CHANGING_MODES)

    def show_run(self, script_run):
        self.write_terminal("stdout", script_run.stdout)
        self.write_terminal("stderr", script_run.stderr)

    def sleep_for(self, wait_seconds):
        self.system_effects.sleep_for(wait_seconds)

    def say(self, text_line):
        self.write_log(f"# ops: {text_line}\n")
        self.tell(text_line)


def owned_outcome(replica_steps, tunnel_before):
    try:
        check_run = replica_steps.run_mode("check")
        if check_run.returncode != 0:
            replica_steps.show_run(check_run)
            return Refused(f"the master password could not be read ({script_failure(check_run)}); "
                           "no tunnel was opened")
        if isinstance(tunnel_before, TunnelDown):
            replica_steps.tunnel_to_close = True
            tunnel_run = replica_steps.run_script(TUNNEL_SCRIPT, "start", REPLICA_SITE)
            replica_steps.show_run(tunnel_run)
            if tunnel_run.returncode != 0:
                replica_steps.tunnel_to_close = False
                return Refused(f"the {REPLICA_SITE} tunnel did not open ({script_failure(tunnel_run)}), so no "
                               f"replica was reached; an account without a {REPLICA_SITE} replica ends here")
        else:
            replica_steps.say(f"reusing the open {REPLICA_SITE} tunnel; it stays open")
        return restart_outcome(replica_steps)
    except BaseException as stop_cause:
        return Unfinished(replica_steps.changed_replication, cause_line(stop_cause),
                          isinstance(stop_cause, KeyboardInterrupt))


def guarded_restart(replica_steps, tunnel_before, env_words):
    report_lines, exit_code = outcome_report(owned_outcome(replica_steps, tunnel_before), env_words)
    try:
        for log_line in [*[f"# ops: {report_line}\n" for report_line in report_lines], f"\n# ops: exit {exit_code}\n"]:
            steadily(replica_steps.write_log, log_line)
        for report_line in report_lines:
            steadily(replica_steps.tell, report_line)
    finally:
        if replica_steps.tunnel_to_close:
            close_tunnel(replica_steps)
    return exit_code


def close_tunnel(replica_steps):
    try:
        stop_run = replica_steps.run_script(TUNNEL_SCRIPT, "stop", REPLICA_SITE, steady_log=True)
        replica_steps.show_run(stop_run)
        close_cause = script_failure(stop_run) if stop_run.returncode != 0 else ""
    except BaseException as close_error:
        close_cause = cause_line(close_error)
    if close_cause:
        steadily(replica_steps.say, f"closing the {REPLICA_SITE} tunnel did not finish ({close_cause}); it may still be "
                          f"open: {CLI_PATH} tunnel stop")


@contextlib.contextmanager
def signals_as_interrupt():
    def raise_interrupt(signal_number, stack_frame):
        raise SignalInterrupt(signal.Signals(signal_number).name)
    previous_handlers = {signal_number: signal.signal(signal_number, raise_interrupt)
                         for signal_number in INTERRUPT_SIGNALS}
    try:
        yield
    finally:
        for signal_number, previous_handler in previous_handlers.items():
            signal.signal(signal_number, previous_handler)


def run_replica_restart(repo_paths, env_name, system_effects, run_moment):
    profile_name = ENV_PROFILES[env_name or DEFAULT_ENV]
    require_session(repo_paths, profile_name, system_effects)
    require_docker(system_effects)
    tunnel_before = require_tunnel_site(repo_paths.repo_root, system_effects, REPLICA_SITE)
    env_words = ("--env", env_name) if env_name and env_name != DEFAULT_ENV else ()
    exit_code = None
    replica_steps = None
    log_path = "none"
    try:
        with signals_as_interrupt():
            repo_paths.log_dir.mkdir(parents=True, exist_ok=True)
            log_path = log_stem(repo_paths.log_dir, ("replica", "restart"), run_moment).with_suffix(".log")
        with signals_as_interrupt(), redacted_log(log_path, "w") as log_file:
            write_header(log_file, (CLI_PATH, *env_words, "replica", "restart"), profile_name, repo_paths.repo_root)
            replica_steps = ReplicaSteps(repo_paths, profile_name, system_effects, log_file)
            exit_code = guarded_restart(replica_steps, tunnel_before, env_words)
    except BaseException as log_cause:
        if exit_code is not None and isinstance(log_cause, OSError):
            steadily(write_terminal, system_effects, "stderr",
                     f"ops: the log could not be closed ({cause_line(log_cause)})\n")
        elif replica_steps is None:
            report_lines, exit_code = outcome_report(
                Unfinished(False, cause_line(log_cause), isinstance(log_cause, KeyboardInterrupt)), env_words)
            steadily(write_terminal, system_effects, "stdout",
                     "".join(f"{report_line}\n" for report_line in report_lines))
        else:
            raise
    steadily(write_terminal, system_effects, "stderr", f"ops: exit {exit_code}, log {log_path}\n")
    return exit_code
