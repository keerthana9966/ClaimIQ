"""Run against an isolated stack deliberately pointing the worker at an unavailable AI service."""
from smoke_api import Client, draft, wait

customer=Client().login("customer")
officer=Client().login("claims_officer")
policy=customer.call("/policies","POST",{"productId":"10000000-0000-0000-0000-000000000001"},201)["id"]
route="/claims/"+draft(customer,policy)["id"]
customer.call(route+"/submit","POST")
wait(customer,route,"UNDER_REVIEW")
assessment=officer.call(route+"/assessment")
assert assessment["state"]=="PENDING_MANUAL" and not assessment.get("score")
officer.call(route+"/decision","POST",{"status":"REJECTED","amount":0,"reason":"Reviewed manually in outage fixture"})
assert customer.call(route)["status"]=="REJECTED"
print("AI outage smoke passed: retries exhausted, manual review remained available without a score")
