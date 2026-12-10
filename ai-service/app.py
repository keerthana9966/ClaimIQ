import os
import re
import secrets
import shutil
import subprocess
from functools import lru_cache
from pathlib import Path
from tempfile import TemporaryDirectory
from typing import Literal

import joblib
import pandas as pd
from PIL import Image
from fastapi import Depends, FastAPI, Header, HTTPException, Request
from pydantic import BaseModel, Field

from train import FEATURES
from fraud_model import calibrated, explain, risk_index, transform

app = FastAPI(title="ClaimIQ private intelligence", docs_url=None, redoc_url=None, openapi_url=None)
MAX_FILE = 8 * 1024 * 1024


def internal(x_service_key: str = Header(default="")):
    key = os.getenv("AI_KEY", "")
    if len(key) < 24 or not secrets.compare_digest(key.encode(), x_service_key.encode()):
        raise HTTPException(403,"Service authentication required")


class Features(BaseModel):
    amount: float = Field(gt=0, le=1e12)
    coverage: float = Field(gt=0, le=1e12)
    policy_age: int = Field(ge=0, le=100000)
    previous_claims: int = Field(ge=0)
    duplicate: bool
    invoice_mismatch: bool
    missing: int = Field(ge=0)
    submission_delay: int = Field(ge=0, le=100000)
    high_threshold: int = Field(default=70, ge=1, le=100)


@lru_cache
def artifact():
    path = Path(os.getenv("MODEL_PATH","artifacts/fraud.joblib"))
    if not path.is_file():
        raise HTTPException(503,"Model artifact unavailable")
    return joblib.load(path)


@app.get("/health")
def health():
    return {"status":"up"}


@app.get("/ready")
def ready():
    if len(os.getenv("AI_KEY",""))<24:
        raise HTTPException(503,"Internal service key is not configured")
    if not all(shutil.which(tool) for tool in ("tesseract","pdftotext","pdftoppm")):
        raise HTTPException(503,"OCR tools unavailable")
    artifact()
    return {"status":"ready"}


@app.post("/risk",dependencies=[Depends(internal)])
def risk(body: Features):
    bundle = artifact()
    values = body.model_dump()
    if "features" in bundle:
        row = transform([values], bundle["features"])
        score = int(risk_index(calibrated(bundle, row), bundle["threshold"])[0])
        _, effects = explain(bundle, row)
        factors = zip(row.columns, effects)
        detail = "SHAP values explain calibrated log-odds. The displayed score is a review-priority index."
    else:
        values.update(ratio=body.amount/body.coverage, duplicate=int(body.duplicate), invoice_mismatch=int(body.invoice_mismatch))
        row = pd.DataFrame([{feature:values[feature] for feature in FEATURES}])
        model = bundle["model"]
        score = round(float(model.predict_proba(row)[0,1])*100)
        effects = model.booster_.predict(row,pred_contrib=True)[0][:-1]
        factors = zip(FEATURES,effects)
        detail = "Contributions are TreeSHAP values on the log-odds scale."
    ranked = sorted(factors,key=lambda pair:abs(pair[1]),reverse=True)[:4]
    return {"score":score,"category":"HIGH" if score>=body.high_threshold else "MEDIUM" if score>=30 else "LOW",
            "factors":[{"feature":feature,"log_odds_contribution":round(float(effect),4)} for feature,effect in ranked],
            "model_version":bundle["version"],"explanation":"Synthetic-data model signal for human review. "+detail}


def parse_invoice(text):
    patterns = {
        "invoice_number":r"(?im)^invoice\s*(?:number|no\.?|#)\s*[:#]?\s*([\w/-]+)",
        "invoice_date":r"(?im)^(?:invoice\s+)?date\s*:\s*([\d./-]+)",
        "merchant":r"(?im)^(?:merchant|hospital|vendor)\s*:\s*(.+)",
        "total":r"(?im)^(?:grand\s+)?total(?:\s+amount)?\s*:\s*(?:INR|₹|Rs\.?)?\s*([\d,.]+)",
        "tax":r"(?im)^(?:gst|tax)\s*:\s*(?:INR|₹|Rs\.?)?\s*([\d,.]+)",
        "reference":r"(?im)^(?:policy|claim)\s+(?:reference|number)\s*:\s*([\w/-]+)",
    }
    fields = {}
    for field, pattern in patterns.items():
        match = re.search(pattern,text)
        if match:
            fields[field] = match.group(1).strip()[:250]
    return fields


def command(arguments):
    return subprocess.run(arguments,check=True,capture_output=True,timeout=12).stdout.decode(errors="replace")


@app.post("/ocr",dependencies=[Depends(internal)])
async def ocr(request: Request, mime: Literal["application/pdf","image/png","image/jpeg"]):
    data = bytearray()
    async for part in request.stream():
        data.extend(part)
        if len(data)>MAX_FILE:
            raise HTTPException(413,"Evidence exceeds the size limit")
    from starlette.concurrency import run_in_threadpool
    return await run_in_threadpool(extract,data,mime)


def extract(data,mime):
    with TemporaryDirectory() as directory:
        path=Path(directory)/"document"
        path.write_bytes(data)
        try:
            if mime=="application/pdf":
                text=command(["pdftotext","-f","1","-l","3","-layout",str(path),"-"])
                if not text.strip():
                    command(["pdftoppm","-f","1","-l","1","-scale-to","1800","-singlefile","-png",str(path),str(path)])
                    text=command(["tesseract",str(path)+".png","stdout"])
            else:
                with Image.open(path) as image:
                    if image.width*image.height>24_000_000:
                        raise HTTPException(422,"Image exceeds OCR pixel limit")
                    image.thumbnail((2200,2200))
                    image.convert("RGB").save(str(path)+".png")
                text=command(["tesseract",str(path)+".png","stdout"])
        except (OSError,ValueError,Image.DecompressionBombError,subprocess.SubprocessError) as error:
            raise HTTPException(422,"Document could not be read") from error
        return {"fields":parse_invoice(text),"verification":"UNREVIEWED"}


@app.post("/pdf-pages",dependencies=[Depends(internal)])
async def pdf_pages(request: Request):
    data=bytearray()
    async for part in request.stream():
        data.extend(part)
        if len(data)>MAX_FILE:
            raise HTTPException(413,"PDF exceeds the size limit")
    if not data.startswith(b"%PDF-"):
        raise HTTPException(422,"Invalid PDF signature")
    from starlette.concurrency import run_in_threadpool
    return await run_in_threadpool(extract_pdf_pages,data)


def extract_pdf_pages(data):
    with TemporaryDirectory() as directory:
        path=Path(directory)/"knowledge.pdf"
        path.write_bytes(data)
        try:
            pages=command(["pdftotext","-layout","-f","1","-l","30",str(path),"-"]).split("\f")
        except (OSError,subprocess.SubprocessError) as error:
            raise HTTPException(422,"Text could not be extracted from this PDF") from error
        return {"pages":[{"page":index+1,"text":page.strip()[:12000]}
                         for index,page in enumerate(pages) if page.strip()]}
