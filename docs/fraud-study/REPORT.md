# ClaimIQ fraud risk study

## Study result

Logistic regression was selected on validation data before evaluating the held-out split. It increased test recall from 0.360 to 0.459 and F1 from 0.345 to 0.370, at a lower precision of 0.309. It flagged 165 of 1,000 claims, compared with 121 previously. The paired stratified bootstrap interval for the test average-precision change was −0.013 to +0.056. The interval is conditional on the fitted models and fixed test prevalence. The estimated gain is inconclusive.

| Model | Precision | Recall | F1 | AP | ROC-AUC | Brier | TN / FP / FN / TP | Median inference ms |
|---|---:|---:|---:|---:|---:|---:|---|---:|
| Original LightGBM | .331 | .360 | .345 | .331 | .710 | .1700 | 808 / 81 / 71 / 40 | .459 |
| **Selected logistic regression** | **.309** | **.459** | **.370** | **.351** | **.740** | **.0866** | **775 / 114 / 60 / 51** | **.504** |
| Random Forest | .425 | .279 | .337 | .336 | .731 | .0880 | 847 / 42 / 80 / 31 | 12.964 |
| Tuned LightGBM | .339 | .378 | .357 | .332 | .724 | .0874 | 807 / 82 / 69 / 42 | .423 |
| XGBoost | .324 | .414 | .364 | .337 | .726 | .0875 | 793 / 96 / 65 / 46 | .697 |
| CatBoost | .331 | .432 | .375 | .346 | .732 | .0868 | 792 / 97 / 63 / 48 | .316 |

AP is average precision, the step-weighted summary of the precision-recall curve. The no-skill AP was the 11.1% fraud prevalence on the test split. Logistic regression achieved 3.17 times that baseline. Model latencies are warm single-row probability scoring on the same local machine and include row slicing. They exclude SHAP, API transport and database time. The separate [FastAPI timing report](service-latency.json) includes explanation and response handling.

## Dataset audit

The frozen CSV contains 5,000 claims, 556 fraud labels (11.12%), no nulls, and no duplicate feature rows. No rows, labels, or features were supplied by a real insurer. Fraud occurred in 111 of 1,000 held-out claims. The duplicate-evidence indicator occurred in roughly 23.0% of positive rows and 4.0% of negatives. Invoice mismatch occurred in 30.0% and 10.7% respectively. Positive rows used 20.6% of coverage on average and negative rows used 16.4%. Mean submission delays differed by only 2.3 days. Policy age averages differed by only 6 days and hide the local early-policy effect. The full distributions are in [evaluation.json](evaluation.json).

The generator samples individual records independently, uses fixed coverage tiers, and generates labels from a known Bernoulli process with a logistic link and Gaussian perturbation. Features and outcomes share the programmed relationship, which favors a logistic model and makes generalization claims inappropriate. Outcomes can differ even for nearly identical records. There are no policyholder, household, event, provider or timeline identifiers to support grouped or chronological splitting. Independent evidence flags, no true missing fields, and historically unavailable real fraud labels limit realism. No post-assessment outcome, label-derived aggregation, dataset redesign, or resampling of calibration, validation or test rows was used.

## Protocol

- The original CSV and its published LightGBM evaluation were preserved. The same original stratified 1,000-row test partition was reused. This is a retrospective benchmark with a previously published baseline, with test rows left out of the new search, calibration, threshold tuning and selection. It provides no fresh prospective validation.
- The original 3,000 training rows were used for four-fold stratified randomized search on AP. Each family compared original and engineered features with four fold-local training strategies: ordinary fit, balanced weights, 5:1 positive weights and random minority oversampling. Three hyperparameter draws were evaluated per combination. Continuous preprocessing was fitted inside training folds. Generated labels were never passed to the feature transform. Raw ratios were recomputed from available rounded amounts and limits, matching inference.
- Apart from the training rows, the original 1,000 validation rows were stratified into separate 500-row calibration and operating-point partitions. Raw probabilities were compared against out-of-fold sigmoid calibration on Brier score. Logistic regression's raw probabilities scored .08595, versus .08633 for sigmoid, so raw probabilities were retained. Trees with beneficial calibration used a sigmoid learned only on calibration rows.
- Thresholds minimized five loss units per missed fraud plus one unit per non-fraud alert on the operating-point partition. Ties favored recall. Of the candidates within one cost unit per 100 claims of the best validation cost, the highest validation AP won. Logistic regression's validation AP was .387 and its cost was 36.6, compared with best cost 36.2. The locked probability cutoff was 0.178581.
- The selected estimator reduced illustrative test cost from 43.6 to 41.4 per 100 claims. At a 3:1 miss/review cost the two models tie; at 1:1 the original has lower cost. This illustration assigns review cost to false alerts only. The extra 44 alerts still require staffing. CatBoost had higher test F1 and slightly lower test cost after selection; the deployment choice remains the one frozen on validation data.

## Deployment and explanations

The 0–100 result is a **review-priority index**. The selected cutoff maps to 70, so the existing default review rule and admin override still operate through the same response field. The index is not a percentage probability. Its numerical values should not be compared directly to historical model versions. FastAPI returns the four largest signed contributions to fraud log-odds. Logistic explanations use exact interventional linear SHAP relative to the mean of a 32-row training reference. Summing the base and all contributions reconstructs the model log-odds. Associations and contributions do not establish fraud or causality.

[Confusion matrices](confusion-matrices.png) · [Precision-recall curves](precision-recall.png) · [ROC curves](roc.png) · [Calibration](calibration.png) · [Global SHAP](shap-global.png) · [Example SHAP](shap-individual.png) · [Held-out predictions](held-out-predictions.csv)

## Reproduce

Run from the project root with Python and the study dependencies.

```bash
python -m pip install -r ai-service/requirements-study.txt
python ai-service/fraud_study.py --dataset datasets/synthetic_claims.csv --output docs/fraud-study --artifacts ai-service/artifacts
```

To rebuild the deployed estimator using the locked recipe, run the following command with the normal service dependencies. The original generator, original results, and original training command remain available.

```bash
python ai-service/fraud_study.py --deploy-recipe ai-service/fraud-recipe.json --artifacts ai-service/artifacts
```

## Integration verification

The new artifact was rebuilt from its locked recipe and reproduced the study artifact's held-out probabilities. The unchanged API workflow smoke test passed. The dedicated Chromium check verified that the officer view displayed the API's exact score, the selected version, and the four signed SHAP contributions. See the [running frontend](frontend-fraud-assessment.png). Both old and new artifact formats returned the same schema in a direct FastAPI check.

The regression run also passed five Spring tests, six FastAPI tests, three frontend unit tests, the frontend production build, information-request/resubmission/manual rejection, and the separate API smoke workflow. The broader five-scenario browser suite did not pass in one clean sandbox run. The best run passed four scenarios, and browser renderer crashes occurred on reruns. The single-page Chromium verification above passed independently. Browser fixtures use a separate invoice for the routine-review scenario so it does not inherit the deliberate duplicate from the fraud scenario.
