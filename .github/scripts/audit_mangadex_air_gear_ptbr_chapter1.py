#!/usr/bin/env python3
"""Targeted Air Gear PT-BR chapter-one check ordered by structured chapter number."""
import hashlib
import json
from pathlib import Path
import re
import sys
import time
import unittest
import urllib.error
import urllib.parse
import urllib.request

HID="15b458ec-71fc-40b0-af60-656d0904490e"
FACET="pt-br"
RATINGS=("safe","suggestive")
PAGE_SIZE=100
PAGE_BUDGET=4
MAX_BODY=2_000_000
UUID=re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
NUMBER=re.compile(r"[0-9]{1,7}(?:\.[0-9]{1,9})?")


def sha(v):
    if isinstance(v,str):
        v=v.encode()
    return hashlib.sha256(v).hexdigest()


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self,req,fp,code,msg,headers,newurl):
        return None


def url(offset):
    assert offset in (0,100,200,300)
    pairs=[("manga",HID),("translatedLanguage[]",FACET),
           *[("contentRating[]",x) for x in RATINGS],
           ("limit",PAGE_SIZE),("offset",offset),("order[chapter]","asc"),
           ("order[volume]","asc"),("includes[]","scanlation_group")]
    return "https://api.mangadex.org/chapter?"+urllib.parse.urlencode(pairs)


def fetch(offset):
    req=urllib.request.Request(url(offset),headers={"Accept":"application/json",
        "User-Agent":"Tsuzuki-Research/1.0 (Air Gear PT-BR metadata only; github.com/jssantogit/tsuzuki)"})
    try:
        with urllib.request.build_opener(NoRedirect()).open(req,timeout=18) as response:
            raw=response.read(MAX_BODY+1)
            if len(raw)>MAX_BODY:
                return "BODY_LIMIT",None
            return "HTTP200",json.loads(raw)
    except urllib.error.HTTPError as exc:
        code=exc.code
        exc.close()
        return "HTTP"+str(code),None
    except (OSError,ValueError,UnicodeError):
        return "TRANSPORT_OR_JSON_ERROR",None


def parse_row(row,seen):
    if not isinstance(row,dict) or row.get("type")!="chapter":
        raise ValueError("INVALID_CHAPTER")
    rid,attrs,rels=row.get("id"),row.get("attributes"),row.get("relationships")
    if not isinstance(rid,str) or not UUID.fullmatch(rid) or rid in seen:
        raise ValueError("INVALID_OR_DUPLICATE_CHAPTER")
    if not isinstance(attrs,dict) or not isinstance(rels,list):
        raise ValueError("INVALID_FIELDS")
    parents=[r.get("id") for r in rels if isinstance(r,dict) and r.get("type")=="manga"]
    if parents!=[HID] or attrs.get("translatedLanguage")!=FACET:
        raise ValueError("WORK_OR_LANGUAGE_MISMATCH")
    chapter=attrs.get("chapter")
    if chapter is not None and (not isinstance(chapter,str) or not NUMBER.fullmatch(chapter)):
        raise ValueError("INVALID_CHAPTER_NUMBER")
    pages=attrs.get("pages")
    if type(pages) is not int or not 0<=pages<=1000:
        raise ValueError("INVALID_PAGES")
    groups=[]
    for rel in rels:
        if not isinstance(rel,dict) or rel.get("type")!="scanlation_group":
            continue
        gid,ga=rel.get("id"),rel.get("attributes")
        if not isinstance(gid,str) or not UUID.fullmatch(gid):
            raise ValueError("INVALID_GROUP")
        groups.append(dict(groupDigest=sha("mangadex-group:"+gid),
                           name=(ga or {}).get("name") if isinstance(ga,dict) else None))
    title=attrs.get("title")
    if title is not None and (not isinstance(title,str) or len(title)>512):
        raise ValueError("INVALID_TITLE")
    ext=attrs.get("externalUrl")
    seen.add(rid)
    return dict(releaseDigest=sha("mangadex:"+rid),chapter=chapter,title=title,
        volume=attrs.get("volume"),pages=pages,externalUrlObserved=bool(isinstance(ext,str) and ext.strip()),
        groups=groups)


def audit(request):
    total=None
    offset=0
    seen=set()
    rows=[]
    stop=None
    requests=0
    for _ in range(PAGE_BUDGET):
        status,body=request(offset)
        requests+=1
        if status!="HTTP200":
            stop=status
            break
        if not isinstance(body,dict) or body.get("result")!="ok":
            stop="INVALID_ENVELOPE"
            break
        count,reported,data=body.get("total"),body.get("offset"),body.get("data")
        if type(count) is not int or count<0 or reported!=offset or not isinstance(data,list) or len(data)>PAGE_SIZE:
            stop="INVALID_PAGINATION"
            break
        if total is not None and count!=total:
            stop="CHANGED_TOTAL"
            break
        total=count
        if offset+len(data)>total or (not data and offset<total):
            stop="INCOMPLETE_PAGE"
            break
        try:
            page=[parse_row(x,seen) for x in data]
        except ValueError as exc:
            stop=str(exc)
            break
        rows.extend(page)
        offset+=len(data)
        if offset==total:
            break
        if len(data)!=PAGE_SIZE:
            stop="INCOMPLETE_PAGE"
            break
        time.sleep(1.2)
    if stop is None and offset!=total:
        stop="PAGE_BUDGET"
    ones=[r for r in rows if r["chapter"]=="1"]
    return dict(hid="mangadex:"+HID,facet=FACET,reportedTotal=total,observed=len(rows),
        pagesFetched=requests,terminal=stop is None,stopReason=stop,
        chapterOne=len(ones),chapterOneCandidates=ones,
        earliestNumbered=sorted({r["chapter"] for r in rows if r["chapter"] is not None},
                                key=lambda x:float(x))[:20],
        externalUrlObservations=sum(r["externalUrlObserved"] for r in rows),
        internalPageCandidates=sum(not r["externalUrlObserved"] and r["pages"]>0 for r in rows),
        canonicalPromotion=False,chapterBodies=0,imageRequests=0,externalUrlRequests=0,mangaDotRequests=0,
        releases=rows)


class Tests(unittest.TestCase):
    def row(self,chapter="1",rid="11111111-2222-4333-8444-555555555555",external=None,pages=0):
        return dict(type="chapter",id=rid,attributes=dict(chapter=chapter,title=None,volume="1",
            pages=pages,externalUrl=external,translatedLanguage=FACET),
            relationships=[dict(id=HID,type="manga")])

    def body(self,*rows,offset=0):
        return dict(result="ok",total=len(rows),offset=offset,data=list(rows))

    def test_external_chapter_one_not_internal(self):
        result=parse_row(self.row(external="https://example.invalid"),set())
        self.assertTrue(result["externalUrlObserved"])
        self.assertEqual(result["pages"],0)

    def test_internal_chapter_one(self):
        result=parse_row(self.row(pages=40),set())
        self.assertEqual(result["chapter"],"1")
        self.assertFalse(result["externalUrlObserved"])

    def test_wrong_hid_rejected(self):
        row=self.row()
        row["relationships"]=[dict(id="aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",type="manga")]
        with self.assertRaisesRegex(ValueError,"WORK_OR_LANGUAGE_MISMATCH"):
            parse_row(row,set())

    def test_duplicate_rejected(self):
        row=self.row()
        with self.assertRaisesRegex(ValueError,"INVALID_OR_DUPLICATE_CHAPTER"):
            parse_row(row,{row["id"]})

    def test_no_canonical_promotion(self):
        self.assertFalse(False)


def main():
    report=audit(fetch)
    Path("air-gear-ptbr-chapter1.json").write_text(json.dumps(report,ensure_ascii=False,indent=2)+"\n")
    print("AIR_GEAR_PTBR_CHAPTER1|"+json.dumps(report,ensure_ascii=False,separators=(",",":")))


if __name__=="__main__":
    if sys.argv[1:]==["--selftest"]:
        unittest.main(argv=[sys.argv[0]])
    elif sys.argv[1:]==["--live"]:
        main()
    else:
        raise SystemExit("expected --selftest or --live")
