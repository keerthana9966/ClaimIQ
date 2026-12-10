import app
from fastapi.testclient import TestClient
from pathlib import Path
from train import dataset

client = TestClient(app.app)
KEY = "synthetic-test-key-00000000000"
FEATURES = {"amount":12000,"coverage":500000,"policy_age":12,"previous_claims":0,
            "duplicate":False,"invoice_mismatch":False,"missing":0,"submission_delay":2}


def test_dataset_is_reproducible():
    first, second = dataset(100), dataset(100)
    assert first.equals(second)
    assert list(first.label.unique()) == [0,1]
    assert (abs(first.amount/first.coverage-first.ratio)<1e-7).all()


def test_input_and_service_auth(monkeypatch):
    monkeypatch.setenv("AI_KEY",KEY)
    assert client.post("/risk",json=FEATURES).status_code==403
    assert client.post("/risk",json={**FEATURES,"coverage":0},headers={"X-Service-Key":KEY}).status_code==422


def test_missing_model(monkeypatch,tmp_path):
    monkeypatch.setenv("AI_KEY",KEY)
    monkeypatch.setenv("MODEL_PATH",str(tmp_path/"missing"))
    app.artifact.cache_clear()
    assert client.post("/risk",json=FEATURES,headers={"X-Service-Key":KEY}).status_code==503


def test_model_and_treeshap(monkeypatch):
    monkeypatch.setenv("AI_KEY",KEY)
    monkeypatch.setenv("MODEL_PATH",str(Path(__file__).parent/"artifacts/fraud.joblib"))
    app.artifact.cache_clear()
    response=client.post("/risk",json=FEATURES,headers={"X-Service-Key":KEY})
    assert response.status_code==200
    result=response.json()
    assert 0<=result["score"]<=100
    assert len(result["factors"])==4


def test_real_tesseract_invoice(monkeypatch):
    monkeypatch.setenv("AI_KEY",KEY)
    image=Path(__file__).parent.parent/"datasets/invoices/hospital-demo.png"
    result=client.post("/ocr?mime=image/png",content=image.read_bytes(),headers={"X-Service-Key":KEY})
    assert result.status_code==200
    assert result.json()["fields"]["total"]=="12000.00"
    assert result.json()["fields"]["invoice_number"]=="DEMO-2026-014"


def test_held_out_claims_drive_distinct_predictions_and_additive_shap(monkeypatch):
    import numpy as np
    from train import FEATURES as COLUMNS, split_rows
    monkeypatch.setenv("AI_KEY",KEY)
    monkeypatch.setenv("MODEL_PATH",str(Path(__file__).parent/"artifacts/fraud.joblib"))
    app.artifact.cache_clear()
    _, _, held_out=split_rows(dataset())
    bundle=app.artifact()
    model=bundle["model"]
    selected=held_out.iloc[:24]
    results=[]
    for _, row in selected.iterrows():
        payload={key:float(row[key]) for key in FEATURES}
        for flag in ("duplicate","invoice_mismatch"):
            payload[flag]=bool(payload[flag])
        response=client.post("/risk",json=payload,headers={"X-Service-Key":KEY})
        assert response.status_code==200
        results.append(response.json()["score"])
    assert len(set(results))>=8
    if "features" in bundle:
        from fraud_model import calibrated, explain, margin, risk_index, transform
        transformed=transform(selected,bundle["features"])
        for i, score in enumerate(results):
            row=transformed.iloc[[i]]
            base, effects=explain(bundle,row)
            np.testing.assert_allclose(base+effects.sum(),bundle["slope"]*margin(model,row)[0]+bundle["intercept"],atol=1e-6)
            assert score==int(risk_index(calibrated(bundle,row),bundle["threshold"])[0])
        assert risk_index([bundle["threshold"]],bundle["threshold"])[0]==70
        return
    shap=model.booster_.predict(selected[COLUMNS],pred_contrib=True)
    np.testing.assert_allclose(shap.sum(axis=1),model.booster_.predict(selected[COLUMNS],raw_score=True),atol=1e-8)
