"""Evaluate isolated no-provider Copilot sessions against independently specified checks."""
import json
import os
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "tests"))
from smoke_api import Client

client = Client().login("customer")
results = []
for row in json.loads((ROOT / "datasets/copilot-benchmark.json").read_text(encoding="utf-8")):
    sid = None
    if row["setup"]:
        sid = client.call("/assistant/chat", "POST", {"question": row["setup"]})["sessionId"]
    response = client.call("/assistant/chat", "POST", {
        "question": row["question"], "sessionId": sid, "useProvider": row["useProvider"],
    })
    sources = response["sources"]
    answer = response["answer"]
    source = row["source"]
    retrieval = bool(sources) and all(p["source"] == source for p in sources) if source else not sources
    citation = retrieval and all(p["page"] == 1 and f'[{p["source"]}, p. {p["page"]}]' in answer for p in sources)
    results.append({**row, "answer": answer, "sources": sources,
                    "correct": row["expected"].casefold() in answer.casefold(),
                    "relevant": retrieval, "citation_valid": citation,
                    "local_mode": response["mode"] == "RETRIEVAL_ONLY"})

def measure(field, subset):
    return {"passed": sum(r[field] for r in subset), "total": len(subset)}

report = {"mode": "RETRIEVAL_ONLY", "results": results,
          "correctness": measure("correct", results),
          "retrieval_relevance": measure("relevant", [r for r in results if r["source"]]),
          "citation_accuracy": measure("citation_valid", [r for r in results if r["source"]]),
          "calculation_accuracy": measure("correct", [r for r in results if r["kind"] == "calculation"]),
          "unsupported_handling": measure("correct", [r for r in results if r["kind"] == "unsupported"])}
path = Path(os.environ.get("COPILOT_EVAL_OUTPUT", str(ROOT / "docs/copilot-evaluation.json")))
path.write_text(json.dumps(report, ensure_ascii=False, indent=2)+"\n", encoding="utf-8")
print({k: v for k, v in report.items() if k != "results"})
for r in results:
    if not all(r[k] for k in ("correct", "relevant", "citation_valid", "local_mode")):
        print(f'FAIL {r["question"]}: {r["answer"]}')
if any(not all(r[k] for k in ("correct", "relevant", "citation_valid", "local_mode")) for r in results):
    sys.exit(1)
