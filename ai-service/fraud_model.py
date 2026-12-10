"""Shared, assessment-time transformations and calibrated scoring."""
import numpy as np
import pandas as pd
from scipy.special import expit, logit

from train import FEATURES


def transform(rows, feature_set):
    data = pd.DataFrame(rows).copy()
    data["ratio"] = data.amount / data.coverage
    data = data[FEATURES].astype(float)
    if feature_set == "raw":
        return data
    return pd.DataFrame({
        "claim_to_limit": data.ratio,
        "early_policy_exposure": np.maximum(0, 1 - data.policy_age / 30),
        "prior_claim_count": data.previous_claims,
        "duplicate": data.duplicate,
        "invoice_mismatch": data.invoice_mismatch,
        "missing_documents": data.missing,
        "submission_delay_weeks": data.submission_delay / 7,
        "duplicate_and_mismatch": data.duplicate * data.invoice_mismatch,
        "high_limit_utilization": np.maximum(0, data.ratio - .25),
    }, index=data.index)


def probability(model, rows):
    return np.asarray(model.predict_proba(rows))[:, 1]


def margin(model, rows):
    if hasattr(model, "decision_function"):
        return np.asarray(model.decision_function(rows))
    return logit(np.clip(probability(model, rows), 1e-10, 1 - 1e-10))


def calibrated(bundle, rows):
    return expit(bundle["slope"] * margin(bundle["model"], rows) + bundle["intercept"])


def risk_index(prob, threshold):
    odds = logit(np.clip(prob, 1e-10, 1 - 1e-10)) - logit(threshold) + logit(.70)
    # Truncate so the default review boundary corresponds exactly to the probability cutoff.
    return np.clip(np.floor(100 * expit(odds) + 1e-10), 1, 100).astype(int)


def explain(bundle, row):
    """Interventional SHAP for calibrated log-odds against a training-only reference."""
    model = bundle["model"]
    reference = np.asarray(bundle["reference"])
    values = row.to_numpy()[0]
    if bundle["family"] == "logistic":
        scaler = model.named_steps["standardscaler"]
        weights = model.named_steps["logisticregression"].coef_[0] / scaler.scale_
        base_margin = model.decision_function(pd.DataFrame(reference, columns=row.columns)).mean()
        effects = (values - reference.mean(axis=0)) * weights
    else:
        # Fixed permutation sampling, with all intermediate evaluations batched.
        rng = np.random.default_rng(107)
        orders = [rng.permutation(len(values)) for _ in range(24)]
        states = []
        for order in orders:
            current = reference.copy()
            states.append(current.copy())
            for index in order:
                current[:, index] = values[index]
                states.append(current.copy())
        scores = margin(model, pd.DataFrame(np.concatenate(states), columns=row.columns))
        scores = scores.reshape(len(orders), len(values) + 1, len(reference)).mean(axis=2)
        base_margin = scores[:, 0].mean()
        effects = np.zeros(len(values))
        for order, differences in zip(orders, np.diff(scores, axis=1)):
            effects[order] += differences / len(orders)
    return bundle["slope"] * base_margin + bundle["intercept"], bundle["slope"] * effects
