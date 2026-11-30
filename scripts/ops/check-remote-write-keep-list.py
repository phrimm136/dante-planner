#!/usr/bin/env python3
"""Fail when a Grafana alert rule or fleet-dashboard panel queries a metric the
remote_write keep regex in deploy/chart/templates/prometheus.yaml does not admit, or selects
only series its label drop rules remove; when a scrape job's __name__ keep rule is not the
remote_write one; and when a local recording rule reads a name the scrape jobs do not store."""

import importlib.machinery
import importlib.util
import json
import re
import sys
from pathlib import Path

import yaml

REPO_ROOT = Path(__file__).resolve().parents[2]
PROMETHEUS_CONFIG = REPO_ROOT / "deploy/chart/templates/prometheus.yaml"
GRAFANA_DIR = REPO_ROOT / "deploy/grafana"
DASHBOARD_FILE = GRAFANA_DIR / "fleet-dashboard.json"
RULES_PY = GRAFANA_DIR / "rules.py"
RULES_DIR = GRAFANA_DIR / "rules"

JQ_EXPR_LITERAL = re.compile(r'expr:\s*"((?:[^"\\]|\\.)*)"')
JQ_EXPR_CONCAT = re.compile(r'expr:\s*\(((?:"(?:[^"\\]|\\.)*"|[^()"])*)\)')
JQ_STRING = re.compile(r'"((?:[^"\\]|\\.)*)"')
REGEX_METACHARACTERS = set(".^$*+?()[]{}\\")


def config_entries_from_config(config_text):
    config_maps = [
        {entry_name: yaml.safe_load(entry_text) for entry_name, entry_text in config_data.items()}
        for manifest_text in re.split(r"^---\s*$", config_text, flags=re.MULTILINE)
        if re.search(r"^kind: ConfigMap$", manifest_text, re.MULTILINE)
        for config_data in [yaml.safe_load(manifest_text).get("data", {})]
    ]
    holding_remote_write = [
        config_entries
        for config_entries in config_maps
        if any(isinstance(entry_doc, dict) and "remote_write" in entry_doc for entry_doc in config_entries.values())
    ]
    if len(holding_remote_write) != 1:
        sys.exit(f"expected one ConfigMap holding remote_write in {PROMETHEUS_CONFIG}, found {len(holding_remote_write)}")
    return holding_remote_write[0]


def config_doc_from_config(config_text):
    return next(
        entry_doc
        for entry_doc in config_entries_from_config(config_text).values()
        if isinstance(entry_doc, dict) and "remote_write" in entry_doc
    )


def recording_exprs_from_config(config_text):
    rules_doc = config_entries_from_config(config_text).get("rules.yml") or {}
    return [
        rule_entry["expr"]
        for rule_group in rules_doc.get("groups") or []
        for rule_entry in rule_group.get("rules") or []
    ]


def name_keep_regexes(relabel_configs):
    return [
        str(relabel_config.get("regex", "(.*)"))
        for relabel_config in relabel_configs or []
        if relabel_config.get("action") == "keep" and relabel_config.get("source_labels") == ["__name__"]
    ]


def scrape_keep_problems(config_doc, keep_pattern):
    return [
        (scrape_job["job_name"], "stores every name" if not job_keeps else "keeps other names than remote_write")
        for scrape_job in config_doc.get("scrape_configs") or []
        for job_keeps in [name_keep_regexes(scrape_job.get("metric_relabel_configs"))]
        if job_keeps != [keep_pattern]
    ]


def relabel_configs_from_config(config_text):
    relabel_configs = [
        relabel_config
        for remote_write in config_doc_from_config(config_text)["remote_write"]
        for relabel_config in remote_write.get("write_relabel_configs") or []
    ]
    if not relabel_configs:
        sys.exit(f"no write_relabel_configs in {PROMETHEUS_CONFIG}")
    return relabel_configs


def keep_regex_from_config(config_text):
    keep_regexes = name_keep_regexes(relabel_configs_from_config(config_text))
    if len(keep_regexes) != 1:
        sys.exit(f"expected one __name__ keep rule in {PROMETHEUS_CONFIG}, found {len(keep_regexes)}")
    return re.compile(keep_regexes[0])


def name_drop_regexes_from_config(config_text):
    return [
        re.compile(str(relabel_config.get("regex", "(.*)")))
        for relabel_config in relabel_configs_from_config(config_text)
        if relabel_config.get("action") == "drop" and relabel_config.get("source_labels") == ["__name__"]
    ]


def shipped(metric_name, keep_regex, name_drop_regexes):
    return bool(keep_regex.fullmatch(metric_name)) and not any(
        drop_regex.fullmatch(metric_name) for drop_regex in name_drop_regexes
    )


def unstored_names(config_text, rules_module):
    keep_regex = keep_regex_from_config(config_text)
    return sorted({
        one_selector.metric_name
        for promql_expr in recording_exprs_from_config(config_text)
        for one_selector in expr_selectors(rules_module, promql_expr)
        if not keep_regex.fullmatch(one_selector.metric_name)
    })


def drop_rules_from_config(config_text):
    drop_rules = []
    for relabel_config in relabel_configs_from_config(config_text):
        if relabel_config.get("action") != "drop":
            continue
        source_labels = relabel_config.get("source_labels") or []
        if source_labels == ["__name__"]:
            continue
        drop_regex = str(relabel_config.get("regex", "(.*)"))
        if len(source_labels) != 2 or source_labels[0] != "__name__":
            sys.exit(f"drop rule in {PROMETHEUS_CONFIG} is not on [__name__, <label>]: {relabel_config}")
        if relabel_config.get("separator", ";") != ";":
            sys.exit(f"drop rule in {PROMETHEUS_CONFIG} sets a non-default separator: {relabel_config}")
        if ";" not in drop_regex:
            sys.exit(f"drop rule in {PROMETHEUS_CONFIG} is not <name_re>;<value_re>: {relabel_config}")
        name_regex, value_regex = drop_regex.split(";", 1)
        drop_rules.append((source_labels[1], re.compile(name_regex), re.compile(value_regex)))
    return drop_rules


def matched_values(match_op, match_value):
    if match_op == "=":
        return [match_value]
    if match_op == "=~" and not REGEX_METACHARACTERS.intersection(match_value.replace("|", "")):
        return match_value.split("|")
    return None


def rules_loader():
    module_loader = importlib.machinery.SourceFileLoader("grafana_rules", str(RULES_PY))
    rules_module = importlib.util.module_from_spec(importlib.util.spec_from_loader("grafana_rules", module_loader))
    module_loader.exec_module(rules_module)
    return rules_module


def expr_selectors(rules_module, promql_expr):
    try:
        return rules_module.expression_selectors(promql_expr)
    except rules_module.ExprError as expr_problem:
        sys.exit(f"cannot read the metrics of {promql_expr!r}: {expr_problem}")


def dropped_selections(series_selectors, drop_rules):
    selection_hits = []
    for one_selector in series_selectors:
        metric_name = one_selector.metric_name
        for match_label, match_op, match_value in one_selector.label_matchers:
            selected_values = matched_values(match_op, match_value)
            if selected_values is None:
                continue
            for drop_label, name_regex, value_regex in drop_rules:
                if (
                    drop_label == match_label
                    and name_regex.fullmatch(metric_name)
                    and all(value_regex.fullmatch(selected_value) for selected_value in selected_values)
                ):
                    selection_hits.append((metric_name, match_label, match_op, match_value))
    return selection_hits


def unescape_double(quoted_body):
    return re.sub(r'\\(.)', r"\1", quoted_body)


def exprs_from_rules(rules_module):
    try:
        loaded_rules = rules_module.load_rules(rules_module.DEFAULT_FILES)
    except rules_module.RuleError as rule_problem:
        sys.exit(f"{RULES_PY} could not load the rules: {rule_problem}")
    return [rule_entry.test_expr() for rule_entry in loaded_rules if rule_entry.rule_kind == "prometheus"]


def exprs_from_script(script_path):
    script_text = script_path.read_text()
    found_exprs = []
    for literal_body in JQ_EXPR_LITERAL.findall(script_text):
        found_exprs.append(unescape_double(literal_body))
    for concat_body in JQ_EXPR_CONCAT.findall(script_text):
        found_exprs.append("".join(unescape_double(string_piece) for string_piece in JQ_STRING.findall(concat_body)))
    return found_exprs


def exprs_from_dashboard(dashboard_path):
    dashboard_doc = json.loads(dashboard_path.read_text())
    found_exprs = []

    def collect_panels(panel_list):
        for panel_item in panel_list:
            panel_source = panel_item.get("datasource") or {}
            for query_target in panel_item.get("targets", []):
                target_source = query_target.get("datasource") or panel_source
                if target_source.get("type") == "prometheus":
                    found_exprs.append(query_target["expr"])
            collect_panels(panel_item.get("panels", []))

    collect_panels(dashboard_doc.get("panels", []))
    return found_exprs


def main():
    config_text = PROMETHEUS_CONFIG.read_text()
    keep_regex = keep_regex_from_config(config_text)
    name_drop_regexes = name_drop_regexes_from_config(config_text)
    drop_rules = drop_rules_from_config(config_text)
    rules_module = rules_loader()
    expr_sources = [(RULES_DIR, exprs_from_rules(rules_module))]
    expr_sources += [(script_path, exprs_from_script(script_path)) for script_path in sorted(GRAFANA_DIR.glob("*.sh"))]
    expr_sources.append((DASHBOARD_FILE, exprs_from_dashboard(DASHBOARD_FILE)))

    missing_names = {}
    dropped_hits = {}
    checked_names = set()
    for source_path, source_exprs in expr_sources:
        for promql_expr in source_exprs:
            series_selectors = expr_selectors(rules_module, promql_expr)
            for selection_hit in dropped_selections(series_selectors, drop_rules):
                dropped_hits.setdefault(selection_hit, set()).add(source_path.relative_to(REPO_ROOT))
            for metric_name in {one_selector.metric_name for one_selector in series_selectors}:
                checked_names.add(metric_name)
                if not shipped(metric_name, keep_regex, name_drop_regexes):
                    missing_names.setdefault(metric_name, set()).add(source_path.relative_to(REPO_ROOT))

    not_stored = unstored_names(config_text, rules_module)
    keep_problems = scrape_keep_problems(config_doc_from_config(config_text), keep_regex.pattern)

    expr_count = sum(len(source_exprs) for source_path, source_exprs in expr_sources)
    for job_name, keep_problem in keep_problems:
        print(f"SCRAPE KEEP job {job_name} {keep_problem}; give it the kept_names alias")
    for metric_name in not_stored:
        print(f"NOT STORED {metric_name}  (rules.yml in {PROMETHEUS_CONFIG.relative_to(REPO_ROOT)})")
    for metric_name in sorted(missing_names):
        source_list = ", ".join(sorted(str(source_path) for source_path in missing_names[metric_name]))
        print(f"NOT KEPT {metric_name}  ({source_list})")
    for metric_name, match_label, match_op, match_value in sorted(dropped_hits):
        source_list = ", ".join(
            sorted(str(source_path) for source_path in dropped_hits[(metric_name, match_label, match_op, match_value)])
        )
        print(f'DROPPED {metric_name}{{{match_label}{match_op}"{match_value}"}}  ({source_list})')
    print(
        f"{len(checked_names)} metrics from {expr_count} expressions checked, "
        f"{len(missing_names)} not admitted by the remote_write keep regex, "
        f"{len(dropped_hits)} selecting only series its drop rules remove"
    )
    return 1 if missing_names or dropped_hits or keep_problems or not_stored else 0


if __name__ == "__main__":
    sys.exit(main())
