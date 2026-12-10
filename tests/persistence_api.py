"""Record and recheck data through the API around an infrastructure restart."""
import argparse
import hashlib
import json
from pathlib import Path

from smoke_api import Client, draft, upload


def record(client):
    policy=client.call("/policies","POST",{"productId":"10000000-0000-0000-0000-000000000001"},201)
    claim="/claims/"+draft(client,policy["id"])["id"]
    doc=claim+"/documents/"+upload(client,claim)["id"]
    return {"claim":claim,"document":doc,"sha256":hashlib.sha256(client.call(doc)).hexdigest()}


def verify(client,manifest):
    assert client.call(manifest["claim"])["status"]=="DRAFT"
    assert hashlib.sha256(client.call(manifest["document"])).hexdigest()==manifest["sha256"]


if __name__=="__main__":
    parser=argparse.ArgumentParser()
    parser.add_argument("action",choices=["record","verify"])
    parser.add_argument("manifest",type=Path)
    args=parser.parse_args()
    client=Client().login("customer")
    if args.action=="record":
        args.manifest.write_text(json.dumps(record(client)))
    else:
        verify(client,json.loads(args.manifest.read_text()))
        print("Restart persistence verified: claim retained and evidence bytes unchanged")
