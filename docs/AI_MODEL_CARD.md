# ClaimIQ fraud review model card

| Field | Current release |
|---|---|
| Model | Logistic regression, version synthetic-study-v2 |
| Intended use | Triage synthetic insurance claims for human review |
| Data | Original 5,000 synthetic claims, seed 42, no real customer data |
| Deployment operating point | Probability cutoff .178581 mapped to risk index 70 |
| Held-out results | Precision .309, recall .459, F1 .370, AP .351, ROC-AUC .740 |
| Prior benchmark | LightGBM AP .331 on the same published split |
| Calibration | Raw logistic probability retained after comparing sigmoid calibration on validation data |
| Explanations | Exact interventional linear SHAP on fraud log-odds, with a training-only reference |

Inputs are claim-to-limit ratio, early-policy exposure, prior claim count, duplicate evidence, invoice mismatch, missing documents, submission delay, a duplicate/mismatch interaction and a high-utilization hinge. Each is derived from fields already supplied at assessment time. Labels were generated from a noisy logistic process related to these predictors. Neither model has prospective validation, subgroup validation, temporal drift estimates or calibration evidence on real claims. No customer decision should be automated from this model.

The API keeps the existing score and explanation schema. Its score is a priority index with version-specific semantics. Incident decisions and claim settlement remain human-controlled. The original LightGBM artifact format is still accepted for rollback.

[Full study and limitations](fraud-study/REPORT.md) · [Original evaluation](fraud-evaluation.json)
