"""Populate a dedicated demo installation with synthetic claims through public APIs."""
import sys
from pathlib import Path

sys.path.insert(0,str(Path(__file__).resolve().parents[1]/"tests"))
from smoke_api import Client, draft, upload, wait


def main():
    customer=Client().login("customer")
    officer=Client().login("claims_officer")
    analyst=Client().login("fraud_analyst")
    admin=Client().login("admin")
    product=customer.call("/products")
    policies={item["category"]:customer.call("/policies","POST",{"productId":item["id"]},201)["id"] for item in product}
    previous=next(row["setting_value"] for row in admin.call("/admin/settings") if row["name"]=="high_risk")
    admin.call("/admin/settings/high_risk","PATCH",{"value":100})
    try:
        for outcome in ("SETTLED","REJECTED","ADDITIONAL_INFORMATION_REQUIRED","DRAFT"):
            claim="/claims/"+draft(customer,policies["HEALTH"])["id"]
            if outcome=="DRAFT":
                continue
            upload(customer,claim)
            customer.call(claim+"/submit","POST")
            wait(customer,claim,"UNDER_REVIEW")
            if outcome=="ADDITIONAL_INFORMATION_REQUIRED":
                officer.call(claim+"/request-information","POST",{"reason":"Please attach the synthetic discharge summary."})
                continue
            approved=11000 if outcome=="SETTLED" else 0
            officer.call(claim+"/decision","POST",{"status":"APPROVED" if approved else "REJECTED",
                "amount":approved,"reason":"Synthetic demonstration outcome."})
            if approved:
                officer.call(claim+"/settle","POST")
        admin.call("/admin/settings/high_risk","PATCH",{"value":1})
        flagged="/claims/"+draft(customer,policies["HEALTH"])["id"]
        upload(customer,flagged)
        customer.call(flagged+"/submit","POST")
        wait(customer,flagged,"FRAUD_REVIEW")
        assert any(row["claim_id"]==flagged.split("/")[-1] for row in analyst.call("/fraud/alerts"))
    finally:
        admin.call("/admin/settings/high_risk","PATCH",{"value":previous})
    print("Created synthetic policies and five workflow examples.")


if __name__=="__main__":
    if sys.argv[1:]!=["--demo-only"]:
        raise SystemExit("Run with --demo-only and DEMO_PASSWORD against a dedicated demo database.")
    main()
