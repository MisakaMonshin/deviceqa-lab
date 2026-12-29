from unittest.mock import Mock
from xml.etree import ElementTree

from scripts.summarize_qa_reports import parse_pytest_xml


def test_nested_totals_do_not_double_count(monkeypatch):
    xml = ElementTree.fromstring("""
        <testsuites><testsuite tests="4">
          <testsuite tests="4" errors="1" failures="1" skipped="1"/>
        </testsuite></testsuites>""")
    monkeypatch.setattr(ElementTree, "parse", lambda _: ElementTree.ElementTree(xml))
    result = parse_pytest_xml(Mock(), "仅单元测试")
    assert result["total"] == 4
    assert result["failed"] == 2
    assert result["passed"] == 1
    assert result["skipped"] == 1
    assert result["reason"] == ""


def test_missing_xml_keeps_reason(monkeypatch):
    missing = Mock()
    missing.exists.return_value = False
    result = parse_pytest_xml(missing, "未执行实库集成测试")
    assert result["executed"] is False
    assert result["total"] == 0
    assert result["reason"] == "未执行实库集成测试"
