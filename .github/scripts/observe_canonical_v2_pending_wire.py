#!/usr/bin/env python3
"""Observe public metadata of the exact eight captured HIDs. No pages or approval."""
import hashlib
import json
import re
import time
from pathlib import Path
from observe_canonical_v2_source_wire import request, summarize, selftest, UUID, chapter_response

CASES = {
    "fv30a-28": "584ef075a7a62dba9acc44c6141d16827b24a78c8a3e1ede7cfe0b215c5972d6",
    "mk30-28": "66c354464c9bc3a46d588bc76c8fb21e3c450deb74297480c7a3e21bd80cc9e6",
    "fv30a-10": "5f6a064590c8fc1e813fbb3ce4a58cf86ae5eb430531c5919b8de1855b901104",
    "fv30c-14": "4199510a4addb3fcfe4823deb825a8effa617653b79ff614f9e0a48f2f4c8aed",
    "fv30c-29": "a507cab55c25ca730674e284229e53734c4ec7e716c127c1f3edb0ae07f484d0",
    "fv30c-26": "132ba8e2dbfb888f843bcc0afdf5b6d13ab073363f51f4231f8f56ad2a377515",
    "mk30-26": "16be8e68e479eb56b89fc4f318a24c2506fe3f9f6431f95528039e6234fa5d42",
    "mk30-25": "a71171ff32dd33a0309373df15c34fde05f0b7219685d2a0b68af70c9e619db3"
}
def one(root, name):
    matches = list(root.rglob(name))
    assert len(matches) == 1
    return matches[0]

def main():
    selftest()
    records = []
    blocked = set()
    for case, digest in sorted(CASES.items()):
        folder = Path("captures") / case
        raw = one(folder, "capture.json").read_bytes()
        receipt = json.loads(one(folder, "receipt.json").read_bytes())
        doc = json.loads(raw)
        assert hashlib.sha256(raw).hexdigest() == receipt["captureSha256"] == digest
        assert doc["caseId"] == receipt["caseId"] == case
        assert receipt["oracleStatus"] == "UNREVIEWED" and receipt["chapterCanonical"] == "NOT_EXECUTED"
        candidates = {r["hid"] for r in doc["discovery"]["candidates"]}
        inventories = doc["inventories"]
        assert len(inventories) <= 6 and len({r["hid"] for r in inventories}) == len(inventories)
        record = dict(caseId=case, captureSha256=digest, discoveryStop=doc["discovery"]["stop"],
                      candidateCount=len(candidates), observations=[])
        def add(hid, endpoint, result):
            record["observations"].append(dict(hid=hid, endpoint=endpoint, **result))
            if result.get("status") in ("HTTP403", "HTTP429"):
                blocked.add(hid.split(":",1)[0])
            time.sleep(1)
        for inv in inventories:
            binding = inv["hid"]
            assert binding in candidates and inv["facet"] == "en" and not inv["releases"]
            provider, hid = binding.split(":",1)
            if provider in blocked:
                add(binding,"SKIPPED_AFTER_REFUSAL",dict(status="NOT_RUN"))
                continue
            if provider == "mangadot":
                assert re.fullmatch(r"[1-9][0-9]{0,15}", hid)
                add(binding,"CHAPTER_LIST_EN",chapter_response(hid))
                continue
            assert provider == "mangadex" and UUID.fullmatch(hid)
            status, root = request("/manga/"+hid, [])
            attrs = root.get("data",{}).get("attributes",{}) if isinstance(root,dict) else {}
            rating = attrs.get("contentRating")
            if rating not in ("safe","suggestive","erotica","pornographic"):
                rating = "UNKNOWN"
            add(binding,"WORK_DETAIL",dict(contentRating=rating,**status))
            if provider in blocked:
                continue
            params = [("manga",hid),("includes[]","scanlation_group"),("contentRating[]","safe"),
                      ("contentRating[]","suggestive"),("order[chapter]","asc"),("limit",50),("offset",0)]
            status, root = request("/chapter",params+[("translatedLanguage[]","en")])
            counts = summarize(root,hid,"en") if root is not None else {}
            add(binding,"EXACT_EN_FILTER",dict(**status,**counts))
            if counts.get("total") == 0 and rating in ("safe","suggestive") and provider not in blocked:
                status, root = request("/chapter",params)
                counts = summarize(root,hid,None) if root is not None else {}
                add(binding,"LANGUAGE_SAMPLE",dict(**status,**counts))
        records.append(record)
        print("PENDING_WIRE|"+json.dumps(record,separators=(",",":")),flush=True)
    assert len(records)==8
    out=Path("pending-wire")
    out.mkdir(exist_ok=False)
    (out/"report.json").write_text(json.dumps(dict(scope="PUBLIC_METADATA_SAMPLE",cases=records,
        oracleStatus="UNREVIEWED",canonicalPromotion=False),indent=2)+"\n")
if __name__ == "__main__":
    main()
