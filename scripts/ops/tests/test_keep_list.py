import importlib.util
import re
import unittest
from unittest import mock
from pathlib import Path

SCRIPT_PATH = Path(__file__).resolve().parents[1] / "check-remote-write-keep-list.py"
SCRIPT_SPEC = importlib.util.spec_from_file_location("keep_list", SCRIPT_PATH)
keep_list = importlib.util.module_from_spec(SCRIPT_SPEC)
SCRIPT_SPEC.loader.exec_module(keep_list)
rules_module = keep_list.rules_loader()
DROP_RULES = [("uri", re.compile("http_server_requests_seconds_bucket"), re.compile("/actuator/.*"))]


class DroppedSelectionTest(unittest.TestCase):
    def selections_of(self, expr_text):
        return keep_list.dropped_selections(keep_list.expr_selectors(rules_module, expr_text), DROP_RULES)

    def test_a_selector_whose_every_value_is_dropped_is_reported(self):
        self.assertEqual(self.selections_of(
            'sum(rate(http_server_requests_seconds_bucket{uri=~"/actuator/health|/actuator/info"}[5m]))'),
            [("http_server_requests_seconds_bucket", "uri", "=~", "/actuator/health|/actuator/info")])

    def test_a_selector_that_keeps_one_value_or_another_metric_is_not(self):
        self.assertEqual(self.selections_of('http_server_requests_seconds_bucket{uri=~"/actuator/health|/api"}'), [])
        self.assertEqual(self.selections_of('http_server_requests_seconds_count{uri="/actuator/health"}'), [])
        self.assertEqual(self.selections_of('http_server_requests_seconds_bucket{uri=~"/actuator/.+"}'), [])

    def test_an_expression_it_cannot_read_stops_the_check(self):
        with self.assertRaisesRegex(SystemExit, "cannot read the metrics of .*a selector without a metric name"):
            keep_list.expr_selectors(rules_module, '{__name__="up"}')

    def test_every_committed_rule_expression_loads(self):
        self.assertTrue(keep_list.exprs_from_rules(rules_module))


class ScrapeKeepTest(unittest.TestCase):
    def test_a_job_whose_name_keep_is_missing_or_another_regex_is_reported(self):
        config_doc = {"scrape_configs": [
            {"job_name": "aliased", "metric_relabel_configs": [
                {"source_labels": ["__name__"], "action": "keep", "regex": "up|jvm_.+"}]},
            {"job_name": "narrower", "metric_relabel_configs": [
                {"source_labels": ["__name__"], "action": "keep", "regex": "up"}]},
            {"job_name": "label-only", "metric_relabel_configs": [
                {"source_labels": ["container"], "action": "keep", "regex": ".+"}]},
            {"job_name": "bare"},
        ]}
        self.assertEqual(keep_list.scrape_keep_problems(config_doc, "up|jvm_.+"), [
            ("narrower", "keeps other names than remote_write"),
            ("label-only", "stores every name"),
            ("bare", "stores every name"),
        ])

    def test_the_committed_config_gives_every_job_the_remote_write_keep(self):
        config_text = keep_list.PROMETHEUS_CONFIG.read_text()
        keep_pattern = keep_list.keep_regex_from_config(config_text).pattern
        self.assertEqual(keep_list.scrape_keep_problems(keep_list.config_doc_from_config(config_text), keep_pattern), [])

    def test_the_committed_config_ships_the_latency_buckets(self):
        config_text = keep_list.PROMETHEUS_CONFIG.read_text()
        self.assertTrue(keep_list.keep_regex_from_config(config_text).fullmatch("http_server_requests_seconds_bucket"))

    def test_a_name_only_drop_rule_is_refused(self):
        relabel = [{"action": "drop", "source_labels": ["__name__"], "regex": "x"}]
        with mock.patch.object(keep_list, "relabel_configs_from_config", return_value=relabel):
            with self.assertRaisesRegex(SystemExit, r"is not on \[__name__, <label>\]"):
                keep_list.drop_rules_from_config("")

if __name__ == "__main__":
    unittest.main()
