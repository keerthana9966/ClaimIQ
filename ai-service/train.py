"""Generate synthetic claims, compare candidates and persist validation-selected artifacts."""
import argparse
import json
from pathlib import Path

import joblib
import lightgbm as lgb
import numpy as np
import pandas as pd
from sklearn.ensemble import RandomForestClassifier
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import average_precision_score, confusion_matrix, precision_score, recall_score, f1_score, roc_auc_score
from sklearn.model_selection import train_test_split
from sklearn.pipeline import make_pipeline
from sklearn.preprocessing import StandardScaler

SEED = 42
FEATURES = ["amount", "coverage", "ratio", "policy_age", "previous_claims", "duplicate", "invoice_mismatch", "missing", "submission_delay"]
VERSION = "synthetic-v1"


def dataset(size=5000):
    rng = np.random.default_rng(SEED)
    coverage = rng.choice([150000, 500000, 800000, 1200000], size)
    ratio = rng.beta(1.4, 7, size)
    rows = pd.DataFrame({
        "amount": np.round(coverage * ratio, 2), "coverage": coverage, "ratio": ratio,
        "policy_age": rng.integers(0, 366, size), "previous_claims": rng.poisson(1.2, size),
        "duplicate": rng.binomial(1, .06, size), "invoice_mismatch": rng.binomial(1, .13, size),
        "missing": rng.binomial(2, .14, size), "submission_delay": rng.integers(0, 50, size),
    })
    logit = (-4.1 + 3 * rows.ratio + 2.1 * rows.duplicate + 1.45 * rows.invoice_mismatch
             + .27 * rows.previous_claims + .42 * rows.missing + .014 * rows.submission_delay
             + .6 * (rows.policy_age < 20) + rng.normal(0, .4, size))
    rows["label"] = rng.binomial(1, 1 / (1 + np.exp(-logit)))
    return rows


def metrics(y, scores, threshold):
    prediction = scores >= threshold
    tn, fp, fn, tp = (int(x) for x in confusion_matrix(y, prediction, labels=[0, 1]).ravel())
    return {"precision": precision_score(y,prediction,zero_division=0),
            "recall": recall_score(y,prediction,zero_division=0),
            "f1": f1_score(y,prediction,zero_division=0),
            "pr_auc_average_precision": average_precision_score(y,scores), "roc_auc": roc_auc_score(y,scores),
            "false_positive_rate": fp/(fp+tn), "confusion_matrix": [[tn,fp],[fn,tp]]}


def split_rows(rows):
    first, test = train_test_split(rows, test_size=.2, stratify=rows.label, random_state=SEED)
    training, validation = train_test_split(first, test_size=.25, stratify=first.label, random_state=SEED)
    assert not set(training.index) & set(validation.index)
    assert not set(training.index) & set(test.index)
    assert not set(validation.index) & set(test.index)
    return training, validation, test


def train(output, csv):
    rows = dataset()
    training, validation, test = split_rows(rows)
    candidates = {
        "logistic": make_pipeline(StandardScaler(),LogisticRegression(class_weight="balanced",random_state=SEED)),
        "random_forest": RandomForestClassifier(n_estimators=120,min_samples_leaf=12,class_weight="balanced",n_jobs=2,random_state=SEED),
        "lightgbm": lgb.LGBMClassifier(n_estimators=110,num_leaves=12,learning_rate=.04,class_weight="balanced",n_jobs=2,random_state=SEED,verbosity=-1),
    }
    report = {"version": VERSION,"seed": SEED,"rows": len(rows),"positive_rows": int(rows.label.sum()),
              "split_sizes": [len(training),len(validation),len(test)],"deployed_model": "lightgbm","models": {}}
    for name, model in candidates.items():
        model.fit(training[FEATURES],training.label)
        val = model.predict_proba(validation[FEATURES])[:,1]
        threshold = float(max(np.linspace(.15,.85,71),key=lambda t:f1_score(validation.label,val>=t,zero_division=0)))
        report["models"][name] = {"validation_threshold": threshold,
                                  "test": metrics(test.label,model.predict_proba(test[FEATURES])[:,1],threshold)}
    output.mkdir(parents=True,exist_ok=True)
    joblib.dump({"model":candidates["lightgbm"],"version":VERSION},output/"fraud.joblib")
    (output/"evaluation.json").write_text(json.dumps(report,indent=2)+"\n")
    if csv:
        csv.parent.mkdir(parents=True,exist_ok=True)
        rows.to_csv(csv,index=False)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--output",type=Path,default=Path("artifacts"))
    parser.add_argument("--csv",type=Path)
    args=parser.parse_args()
    train(args.output,args.csv)
