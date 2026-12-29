"""汇总真实 Maven Surefire JUnit XML 与 pytest JUnit XML，生成仪表盘可读的 latest_qa_summary.json。

严禁手写或编造任何未实跑的通过数。
"""

from __future__ import annotations

import argparse
import json
import xml.etree.ElementTree as ET
from datetime import datetime, timezone
from pathlib import Path


def parse_surefire_dir(surefire_dir: Path) -> dict:
    files = sorted(surefire_dir.glob("TEST-*.xml")) if surefire_dir.exists() else []
    if not files:
        return {"executed": False, "total": 0, "passed": 0, "failed": 0, "errors": 0, "skipped": 0, "suites": []}
    total = failures = errors = skipped = 0
    suites = []
    for f in files:
        root = ET.parse(f).getroot()
        t = int(root.attrib.get("tests", 0))
        fl = int(root.attrib.get("failures", 0))
        er = int(root.attrib.get("errors", 0))
        sk = int(root.attrib.get("skipped", 0))
        total += t
        failures += fl
        errors += er
        skipped += sk
        suites.append({"name": root.attrib.get("name", f.stem), "tests": t, "failures": fl, "errors": er, "skipped": sk})
    return {
        "executed": total > 0,
        "total": total,
        "passed": total - failures - errors - skipped,
        "failed": failures + errors,
        "errors": errors,
        "skipped": skipped,
        "suites": suites,
    }


def parse_pytest_xml(xml_path: Path, reason_if_missing: str = "未执行实库集成测试") -> dict:
    if not xml_path.exists():
        return {"executed": False, "total": 0, "passed": 0, "failed": 0, "skipped": 0, "reason": reason_if_missing}
    root = ET.parse(xml_path).getroot()
    nodes = [node for node in root.iter("testsuite") if node.find("testsuite") is None]
    total = failures = errors = skipped = 0
    for node in nodes:
        total += int(node.attrib.get("tests", 0))
        failures += int(node.attrib.get("failures", 0))
        errors += int(node.attrib.get("errors", 0))
        skipped += int(node.attrib.get("skipped", 0))
    return {
        "executed": total > 0,
        "total": total,
        "passed": total - failures - errors - skipped,
        "failed": failures + errors,
        "errors": errors,
        "skipped": skipped,
        "reason": "" if total > 0 else "未收集到测试",
    }


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--surefire-dir", required=True)
    parser.add_argument("--pytest-xml", required=True)
    parser.add_argument("--out", required=True)
    parser.add_argument("--pytest-reason", default="")
    args = parser.parse_args()

    junit_res = parse_surefire_dir(Path(args.surefire_dir))
    pytest_res = parse_pytest_xml(
        Path(args.pytest_xml),
        reason_if_missing=args.pytest_reason or "未执行实库集成测试",
    )

    summary = {
        "generated_at": datetime.now(timezone.utc).isoformat().replace("+00:00", "Z"),
        "environment": "SIMULATED · JUnit/H2 · pytest 覆盖范围见测试详情",
        "hardware_verified": False,
        "hardware_note": "ESP32-S3 + AHT20 尚未到货，未进行硬件验证",
        "junit": junit_res,
        "pytest": pytest_res,
    }
    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"WROTE {out} -> junit={junit_res['passed']}/{junit_res['total']} pytest={pytest_res['passed']}/{pytest_res['total']}")


if __name__ == "__main__":
    main()
