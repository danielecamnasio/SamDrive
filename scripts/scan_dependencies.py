#!/usr/bin/env python3
"""Check resolved Maven dependencies against OSV. Reports are not a security certification."""
import json
import pathlib
import re
import sys
import urllib.request

source = pathlib.Path(sys.argv[1]).read_text()
coords = sorted(set(re.findall(r"^SAMDRIVE_DEP=([^:\s]+:[^:\s]+:[^\s]+)$", source, re.M)))
if not coords:
    raise SystemExit("No resolved dependencies: scan incomplete")
# SESL is a fork; an upstream version match cannot establish fork safety.
unverified = [c for c in coords if c.startswith("sesl.")]
public = [c for c in coords if c not in unverified]
upstream = {c: c.removeprefix("sesl.").split("+", 1)[0] for c in unverified}
scan = sorted(set(coords) | set(upstream.values()))
results = []
errors = []
for start in range(0, len(scan), 100):
    batch = scan[start:start+100]
    queries = []
    for c in batch:
        g, a, v = c.split(":", 2)
        queries.append({"package": {"ecosystem": "Maven", "name": g+":"+a}, "version": v})
    try:
        req = urllib.request.Request("https://api.osv.dev/v1/querybatch",
            data=json.dumps({"queries": queries}).encode(),
            headers={"Content-Type": "application/json"}, method="POST")
        with urllib.request.urlopen(req, timeout=60) as response:
            rows = json.load(response)["results"]
        if len(rows) != len(batch):
            raise ValueError("Unexpected OSV response")
        for c, row in zip(batch, rows):
            results.append({"coordinate": c, "advisories": [v["id"] for v in row.get("vulns", [])]})
    except Exception as exc:
        errors.append(str(exc))
report = {"resolved": len(coords), "checked": len(results), "unverified_forks": unverified,
          "fork_upstream_reference": upstream,
          "coverage_note": "Exact fork and inferred upstream coordinates checked for known advisories. Neither absence of advisories nor version labels establish fork security or patch equivalence.",
          "errors": errors, "results": results}
output = pathlib.Path(sys.argv[2])
output.parent.mkdir(parents=True, exist_ok=True)
output.write_text(json.dumps(report, indent=2))
hits = sum(bool(r["advisories"]) for r in results)
print(f"Resolved {len(coords)}; checked {len(results)}; advisory matches {hits}; forks needing source/binary review {len(unverified)}")
for row in results:
    if row["advisories"]:
        print(row["coordinate"], ", ".join(row["advisories"]))
if errors:
    raise SystemExit("OSV scan incomplete; inspect report")
if hits:
    raise SystemExit("Known advisories detected; review before release")
