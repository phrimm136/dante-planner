import re
import unittest
from pathlib import Path

import yaml

REPO_ROOT = Path(__file__).resolve().parents[3]
TEMPLATES_DIR = REPO_ROOT / "deploy" / "chart" / "templates"
DIRECTIVE_LINE = re.compile(r"^\s*\{\{-?.*-?\}\}\s*$", re.MULTILINE)
INLINE_DIRECTIVE = re.compile(r"\{\{.*?\}\}")
APPLICATION_KIND = re.compile(r"^kind: Application$", re.MULTILINE)


def template_documents(template_text):
    yaml_text = INLINE_DIRECTIVE.sub("TEMPLATE", DIRECTIVE_LINE.sub("", template_text))
    return [document for document in yaml.safe_load_all(yaml_text) if document]


def null_paths(value, path):
    if value is None:
        return [path]
    if isinstance(value, dict):
        return [found for key, child in value.items() for found in null_paths(child, f"{path}.{key}")]
    if isinstance(value, list):
        return [found for index, child in enumerate(value) for found in null_paths(child, f"{path}[{index}]")]
    return []


def application_templates():
    return [template_path for template_path in sorted(TEMPLATES_DIR.glob("*.yaml"))
            if APPLICATION_KIND.search(template_path.read_text(encoding="utf-8"))]


def values_object_nulls(template_paths):
    return [
        f"{template_path.name}: {found}"
        for template_path in template_paths
        for document in template_documents(template_path.read_text(encoding="utf-8"))
        if document.get("kind") == "Application"
        for found in null_paths(((document["spec"].get("source") or {}).get("helm") or {}).get("valuesObject"), "valuesObject")
        if found != "valuesObject"
    ]


class ValuesObjectNullsTest(unittest.TestCase):
    def test_no_application_values_object_carries_a_null(self):
        template_paths = application_templates()
        self.assertTrue(template_paths)
        self.assertEqual(values_object_nulls(template_paths), [],
                         "kubectl apply drops a null from an Application, so Argo CD renders the chart default "
                         "while helm template deletes the key: write the value production runs")

    def test_a_nested_null_is_found(self):
        self.assertEqual(null_paths({"metrics": {"prometheus": None}, "list": [None, 1]}, "valuesObject"),
                         ["valuesObject.metrics.prometheus", "valuesObject.list[0]"])


if __name__ == "__main__":
    unittest.main()
