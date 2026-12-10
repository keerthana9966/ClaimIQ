"""Train, select and evaluate on the frozen ClaimIQ benchmark."""
import argparse
import hashlib
import json
from pathlib import Path
from time import perf_counter

import joblib
import numpy as np
import pandas as pd
from sklearn.base import BaseEstimator, ClassifierMixin
from sklearn.calibration import calibration_curve
from sklearn.ensemble import RandomForestClassifier
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import average_precision_score, brier_score_loss, log_loss, precision_recall_curve, roc_curve
from sklearn.model_selection import RandomizedSearchCV, StratifiedKFold, cross_val_predict, train_test_split
from sklearn.pipeline import make_pipeline
from sklearn.preprocessing import StandardScaler

from fraud_model import calibrated, explain, margin, probability, risk_index, transform
from train import FEATURES, SEED, dataset, metrics, split_rows

COST_FN = 5
HASH = "6b2fd6fdc5bf86334f6c9d1d571f19450b925c33b45e7d7cdd9ca4e801663d3b"


def estimator(family, params):
    if family == "logistic":
        return make_pipeline(StandardScaler(), LogisticRegression(max_iter=600, **params))
    if family == "random_forest":
        return RandomForestClassifier(random_state=SEED, n_jobs=2, **params)
    if family == "lightgbm":
        from lightgbm import LGBMClassifier
        return LGBMClassifier(random_state=SEED, n_jobs=2, verbosity=-1, **params)
    if family == "xgboost":
        from xgboost import XGBClassifier
        return XGBClassifier(random_state=SEED, n_jobs=2, tree_method="hist", **params)
    from catboost import CatBoostClassifier
    return CatBoostClassifier(random_seed=SEED, thread_count=2, verbose=False, allow_writing_files=False, **params)


class Candidate(ClassifierMixin, BaseEstimator):
    def __init__(self, family, params=None, strategy="plain"):
        self.family = family
        self.params = params
        self.strategy = strategy

    def fit(self, x, y):
        self.classes_ = np.array([0, 1])
        self.model_ = estimator(self.family, self.params or {})
        labels = np.asarray(y)
        weights = None
        if self.strategy == "oversample":
            positive, negative = np.flatnonzero(labels == 1), np.flatnonzero(labels == 0)
            rng = np.random.default_rng(SEED)
            added = rng.choice(positive, max(0, len(negative) // 2 - len(positive)), replace=True)
            indices = rng.permutation(np.r_[np.arange(len(labels)), added])
            x, labels = x.iloc[indices], labels[indices]
        elif self.strategy in ("balanced", "cost"):
            ratio = (labels == 0).sum() / (labels == 1).sum()
            weights = np.where(labels == 1, ratio if self.strategy == "balanced" else COST_FN, 1.)
        kwargs = {}
        if weights is not None:
            kwargs["logisticregression__sample_weight" if self.family == "logistic" else "sample_weight"] = weights
        self.model_.fit(x, labels, **kwargs)
        return self

    def predict_proba(self, x):
        return self.model_.predict_proba(x)


BOOST = [{"n_estimators": n, "max_depth": d, "learning_rate": rate}
         for n in (70, 140) for d in (2, 4) for rate in (.035, .08)]
GRIDS = {
    "logistic": [{"C": c} for c in (.01, .05, .2, 1, 5, 20)],
    "random_forest": [{"n_estimators": 100, "max_depth": d, "min_samples_leaf": leaf, "max_features": f}
                      for d in (5, 10) for leaf in (8, 22) for f in (.65, 1.)],
    "lightgbm": [{**p, "num_leaves": 2 ** p["max_depth"], "min_child_samples": 30} for p in BOOST],
    "xgboost": [{**p, "min_child_weight": 6, "reg_lambda": 3, "subsample": .85} for p in BOOST],
    "catboost": [{"iterations": p["n_estimators"], "depth": p["max_depth"],
                  "learning_rate": p["learning_rate"], "l2_leaf_reg": 5} for p in BOOST],
}


def partitions(rows):
    training, validation, test = split_rows(rows)
    calibration, threshold = train_test_split(validation, test_size=.5, stratify=validation.label, random_state=61)
    return training, calibration, threshold, test


def fit_recipe(recipe, rows):
    training, calibration, _, _ = partitions(rows)
    family, features = recipe["family"], recipe["features"]
    fit = Candidate(family, recipe["params"], recipe["strategy"]).fit(transform(training, features), training.label)
    model = fit.model_
    margins = margin(model, transform(calibration, features))
    slope, intercept = 1., 0.
    if recipe["calibration"] == "sigmoid":
        calibrator = LogisticRegression(C=1e5).fit(margins.reshape(-1, 1), calibration.label)
        slope, intercept = float(calibrator.coef_[0, 0]), float(calibrator.intercept_[0])
    if slope <= 0:
        raise ValueError("Calibration inverted the model ranking")
    return {"model": model, "family": family, "features": features, "slope": slope, "intercept": intercept,
            "reference": transform(training.sample(32, random_state=7), features).to_numpy(),
            "threshold": recipe.get("threshold"), "version": "synthetic-study-v2"}


def choose_threshold(labels, scores):
    grid = np.r_[np.unique(scores), 1.]
    y = np.asarray(labels, dtype=bool)
    predictions = scores[:, None] >= grid
    fp = (predictions & ~y[:, None]).sum(axis=0)
    fn = (~predictions & y[:, None]).sum(axis=0)
    # Minimize hypothetical fraud misses at 5x review cost; prefer recall on ties.
    index = np.lexsort((grid, fn, fp + COST_FN * fn))[0]
    return float(grid[index])


def evaluate(labels, scores, threshold):
    result = metrics(labels, scores, threshold)
    (_, fp), (fn, _) = result["confusion_matrix"]
    return {**result, "cost_per_100": 100 * (fp + COST_FN * fn) / len(labels),
            "brier": brier_score_loss(labels, scores), "log_loss": log_loss(labels, scores)}


def latency(model, x):
    row = x.iloc[[0]]
    probability(model, row)
    samples = []
    for i in range(36):
        start = perf_counter()
        probability(model, x.iloc[[i]])
        samples.append(1000 * (perf_counter() - start))
    return {"median_ms": float(np.median(samples)), "p95_ms": float(np.percentile(samples, 95))}


def fit_study(rows, output, artifacts):
    training, calibration, validation, held = partitions(rows)
    # No held-out features or labels are accessed during search, calibration or selection.
    results, models = {}, {}
    cv = StratifiedKFold(n_splits=4, shuffle=True, random_state=SEED)
    for family, params in GRIDS.items():
        print("Searching", family, flush=True)
        records, family_best = [], None
        for features in ("raw", "engineered"):
            x = transform(training, features)
            for strategy in ("plain", "balanced", "cost", "oversample"):
                search = RandomizedSearchCV(Candidate(family, strategy=strategy), {"params": params}, n_iter=3,
                                            scoring="average_precision", cv=cv, random_state=SEED, error_score="raise")
                search.fit(x, training.label)
                records.append({"features": features, "strategy": strategy, "cv_ap": search.best_score_,
                                "params": search.best_params_["params"]})
                if family_best is None or records[-1]["cv_ap"] > family_best["cv_ap"]:
                    family_best = records[-1]
        recipe = {**family_best, "family": family, "calibration": "none"}
        bundle = fit_recipe(recipe, rows)
        cal_x = transform(calibration, recipe["features"])
        cal_margins = margin(bundle["model"], cal_x).reshape(-1, 1)
        raw_brier = brier_score_loss(calibration.label, probability(bundle["model"], cal_x))
        cal_oof = cross_val_predict(LogisticRegression(C=1e5), cal_margins, calibration.label,
                                    cv=cv, method="predict_proba")[:, 1]
        sigmoid_brier = brier_score_loss(calibration.label, cal_oof)
        if sigmoid_brier < raw_brier:
            recipe["calibration"] = "sigmoid"
            bundle = fit_recipe(recipe, rows)
        val_scores = calibrated(bundle, transform(validation, recipe["features"]))
        recipe["threshold"] = choose_threshold(validation.label, val_scores)
        bundle["threshold"] = recipe["threshold"]
        models[family] = bundle
        results[family] = {"recipe": recipe, "search": records, "calibration_cv_brier": {
            "raw": raw_brier, "sigmoid": sigmoid_brier},
            "validation": evaluate(validation.label, val_scores, recipe["threshold"])}
    # Cost is noisy on 500 claims. Among models within 1 cost unit per 100 of the best,
    # prefer validation AP, which uses the whole ranking.
    floor = min(row["validation"]["cost_per_100"] for row in results.values())
    selected = max((name for name, row in results.items() if row["validation"]["cost_per_100"] <= floor + 1),
                   key=lambda name: results[name]["validation"]["pr_auc_average_precision"])
    output.mkdir(parents=True, exist_ok=True)
    artifacts.mkdir(parents=True, exist_ok=True)
    (output/"selected-recipe.json").write_text(json.dumps(results[selected]["recipe"], indent=2)+"\n")
    joblib.dump(models[selected], artifacts/"fraud.joblib")
    print("Locked deployment candidate:", selected, flush=True)
    # Final evaluation starts only after the recipe and artifact are locked.
    scores = {}
    for name, bundle in models.items():
        x = transform(held, bundle["features"])
        test_scores = calibrated(bundle, x)
        scores[name] = test_scores
        results[name]["test"] = evaluate(held.label, test_scores, bundle["threshold"])
        results[name]["inference_latency"] = latency(bundle["model"], x)
        results[name]["test_raw_brier"] = brier_score_loss(held.label, probability(bundle["model"], x))
    from lightgbm import LGBMClassifier
    legacy_training, _, _ = split_rows(rows)
    legacy = LGBMClassifier(n_estimators=110, num_leaves=12, learning_rate=.04, class_weight="balanced",
                            random_state=SEED, n_jobs=2, verbosity=-1).fit(legacy_training[FEATURES], legacy_training.label)
    scores["original_lightgbm"] = probability(legacy, held[FEATURES])
    original = evaluate(held.label, scores["original_lightgbm"], .64)
    rng = np.random.default_rng(872)
    delta = []
    labels = held.label.to_numpy()
    for _ in range(1000):
        indices = np.concatenate([rng.choice(np.flatnonzero(labels == k), (labels == k).sum(), replace=True) for k in (0, 1)])
        delta.append(average_precision_score(labels[indices], scores[selected][indices])
                     - average_precision_score(labels[indices], scores["original_lightgbm"][indices]))
    audit = {"rows": len(rows), "prevalence": float(rows.label.mean()), "test_prevalence": float(held.label.mean()),
             "missing": rows.isna().sum().to_dict(), "distribution": rows.describe().to_dict(),
             "duplicate_feature_rows": int(rows[FEATURES].duplicated().sum()),
             "split_sizes": [len(training), len(calibration), len(validation), len(held)]}
    report = {"audit": audit, "dataset_sha256": HASH, "selected": selected, "original_lightgbm": original,
              "original_inference_latency": latency(legacy, held[FEATURES]), "models": results,
              "paired_test_ap_difference_95pct": np.percentile(delta, [2.5, 97.5]).tolist()}
    (output/"evaluation.json").write_text(json.dumps(report, indent=2)+"\n")
    pd.DataFrame({"row_id": held.index, "label": labels, **scores}).to_csv(output/"held-out-predictions.csv", index=False)
    plots(output, held, scores, selected, models[selected], results, original)


def plots(output, held, scores, selected, bundle, results, original):
    import matplotlib
    matplotlib.use("Agg")
    import matplotlib.pyplot as plt
    y = held.label
    for kind in ("precision-recall", "roc", "calibration"):
        fig, ax = plt.subplots(figsize=(7, 5))
        for name, prob in scores.items():
            if kind == "precision-recall":
                precision, recall, _ = precision_recall_curve(y, prob)
                ax.plot(recall, precision, label=name)
                ax.set(xlabel="Recall", ylabel="Precision")
            elif kind == "roc":
                fpr, tpr, _ = roc_curve(y, prob)
                ax.plot(fpr, tpr, label=name)
                ax.set(xlabel="False-positive rate", ylabel="True-positive rate")
            else:
                observed, predicted = calibration_curve(y, prob, n_bins=8, strategy="quantile")
                ax.plot(predicted, observed, marker=".", label=name)
                ax.set(xlabel="Predicted probability", ylabel="Observed fraud rate")
        if kind == "precision-recall":
            ax.axhline(y.mean(), linestyle=":", color="grey", label="Fraud prevalence")
        else:
            ax.plot([0, 1], [0, 1], ":", color="grey")
        ax.legend(fontsize=8)
        ax.set_title("Held-out " + kind.replace("-", " "))
        fig.tight_layout()
        fig.savefig(output/(kind+".png"), dpi=160)
        plt.close(fig)
    fig, axes = plt.subplots(2, 3, figsize=(10, 6), layout="constrained")
    panels = {"original_lightgbm": original, **{name: item["test"] for name, item in results.items()}}
    for ax, (name, item) in zip(axes.flat, panels.items()):
        matrix = np.asarray(item["confusion_matrix"])
        ax.imshow(matrix, cmap="Blues")
        for (i, j), value in np.ndenumerate(matrix):
            ax.text(j, i, value, ha="center", va="center", color="white" if value>matrix.max()/2 else "black")
        ax.set(title=name, xticks=[0, 1], yticks=[0, 1], xlabel="Predicted", ylabel="Actual")
    fig.savefig(output/"confusion-matrices.png", dpi=160)
    plt.close(fig)
    sample = transform(held.sample(80, random_state=91), bundle["features"])
    explanations = [explain(bundle, sample.iloc[[i]]) for i in range(len(sample))]
    effects = np.stack([e[1] for e in explanations])
    np.testing.assert_allclose(np.array([e[0] for e in explanations])+effects.sum(axis=1),
                               bundle["slope"]*margin(bundle["model"], sample)+bundle["intercept"], atol=1e-6)
    for kind, values in [("global", np.abs(effects).mean(axis=0)), ("individual", effects[0])]:
        fig, ax = plt.subplots(figsize=(7, 5))
        order = np.argsort(np.abs(values))
        ax.barh(sample.columns[order], values[order], color=np.where(values[order]<0,"#2563a3","#bd5434"))
        ax.set(xlabel="SHAP contribution to calibrated log-odds", title=f"{selected} · {kind} explanation")
        fig.tight_layout()
        fig.savefig(output/f"shap-{kind}.png", dpi=160)
        plt.close(fig)
    (output/"individual-explanation.json").write_text(json.dumps({
        "row_id": int(sample.index[0]), "reference_log_odds": explanations[0][0],
        "calibrated_probability": float(calibrated(bundle,sample.iloc[[0]])[0]),
        "risk_index": int(risk_index(calibrated(bundle,sample.iloc[[0]]),bundle["threshold"])[0]),
        "shap": dict(zip(sample.columns, effects[0]))}, indent=2)+"\n")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--dataset", type=Path)
    parser.add_argument("--output", type=Path, default=Path("docs/fraud-study"))
    parser.add_argument("--artifacts", type=Path, default=Path("ai-service/artifacts"))
    parser.add_argument("--deploy-recipe", type=Path)
    args = parser.parse_args()
    if args.deploy_recipe:
        bundle = fit_recipe(json.loads(args.deploy_recipe.read_text()), dataset())
        args.artifacts.mkdir(parents=True, exist_ok=True)
        joblib.dump(bundle, args.artifacts/"fraud.joblib")
        return
    path = args.dataset or Path("datasets/synthetic_claims.csv")
    if hashlib.sha256(path.read_bytes()).hexdigest() != HASH:
        raise ValueError("Original benchmark CSV does not match the frozen source")
    fit_study(pd.read_csv(path, float_precision="round_trip"), args.output, args.artifacts)


if __name__ == "__main__":
    main()
