"""Keep only test suite names and counts in the CI artifact."""
import json
from pathlib import Path
import xml.etree.ElementTree as ET

module = Path("payment-service")
target = module / "target"
reports = target / "surefire-reports"
counts = ("tests", "failures", "errors", "skipped")
sources = module / "src/test/java"
expected = {".".join(path.relative_to(sources).with_suffix("").parts)
            for path in sources.rglob("*Tests.java")}
suites = {}
invalid = 0
for report in sorted(reports.glob("TEST-*.xml")):
    try:
        suite = ET.parse(report).getroot()
        name = suite.attrib["name"]
        declared = {key: int(suite.attrib[key]) for key in counts}
        cases = suite.findall("testcase")
        actual = {
            "tests": len(cases),
            "failures": len(suite.findall("testcase/failure")),
            "errors": len(suite.findall("testcase/error")),
            "skipped": len(suite.findall("testcase/skipped")),
        }
        if (suite.tag != "testsuite" or report.stem != "TEST-" + name
                or name not in expected or not cases or declared != actual):
            raise ValueError("Inconsistent test suite")
        suites[name] = actual
    except (ET.ParseError, OSError, KeyError, ValueError, LookupError):
        # Keep the summary available without printing XML or exception details.
        invalid += 1

totals = {key: sum(row[key] for row in suites.values()) for key in counts}
target.mkdir(exist_ok=True)
missing = sorted(expected - suites.keys())
summary = {"totals": totals, "suites": suites, "missing": missing, "invalidReports": invalid}
(target / "ci-summary.json").write_text(json.dumps(summary, indent=2), encoding="utf-8")
print(totals)
if missing or invalid:
    raise SystemExit(f"Missing or invalid suites: {len(missing)}. Invalid reports: {invalid}.")
if totals["tests"] < 188 or any(totals[key] for key in ("failures", "errors", "skipped")):
    raise SystemExit("Expected at least 188 tests without failures, errors or skips.")
