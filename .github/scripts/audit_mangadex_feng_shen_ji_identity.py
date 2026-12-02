#!/usr/bin/env python3
"""Verify the original Feng Shen Ji MangaDex HID and four language inventories; metadata only."""
from collections import Counter
import hashlib
import json
from pathlib import Path
import re
import sys
import time
import unicodedata
import unittest
import urllib.error
import urllib.parse
import urllib.request

CASE = "fv30c-29"
HID = "25ea1233-217d-4d96-9fbd-f8b94a3f0506"
RIVAL_HID = "01e01102-53d1-4bdf-847b-90cfe5b6415d"
FACETS = ("en", "pt-br", "pt", "es")
RATINGS = ("safe", "suggestive")
PAGE_SIZE = 100
PAGE_BUDGET = 3
REQUEST_BUDGET = 13
MAX_BODY = 2_000_000
UUID = re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
NUMBER = re.compile(r"[0-9]{1,7}(?:\.[0-9]{1,9})?")
EXPECTED_LINKS = {"mal":"43913","kt":"23922","al":"73913"}


def norm(value):
    if not isinstance(value,str):
        return ""
    text=unicodedata.normalize("NFKC",value).casefold()
    return "".join(c for c in text if c.isalnum())


def sha(value):
    if isinstance(value,str):
        value=value.encode()
    return hashlib.sha256(value).hexdigest()


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self,req,fp,code,msg,headers,newurl):
        return None


def get_json(url):
    req=urllib.request.Request(url,headers={"Accept":"application/json",
        "User-Agent":"Tsuzuki-Research/1.0 (public MangaDex metadata only; github.com/jssantogit/tsuzuki)"})
    try:
        with urllib.request.build_opener(NoRedirect()).open(req,timeout=20) as response:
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


def detail_url():
    params=urllib.parse.urlencode([("includes[]","author"),("includes[]","artist")])
    return f"https://api.mangadex.org/manga/{HID}?{params}"


def chapter_url(facet,offset):
    assert facet in FACETS and offset in (0,100,200)
    params=[
        ("manga",HID),("translatedLanguage[]",facet),
        *[("contentRating[]",x) for x in RATINGS],
        ("limit",PAGE_SIZE),("offset",offset),("order[createdAt]","asc"),
        ("includes[]","scanlation_group"),
    ]
    return "https://api.mangadex.org/chapter?"+urllib.parse.urlencode(params)


def parse_detail(body):
    if not isinstance(body,dict) or body.get("result")!="ok" or not isinstance(body.get("data"),dict):
        raise ValueError("INVALID_DETAIL_ENVELOPE")
    row=body["data"]
    if row.get("id")!=HID or row.get("type")!="manga":
        raise ValueError("WRONG_DETAIL_IDENTITY")
    attrs,rels=row.get("attributes"),row.get("relationships")
    if not isinstance(attrs,dict) or not isinstance(rels,list):
        raise ValueError("INVALID_DETAIL_FIELDS")
    titles={norm(v) for item in [attrs.get("title"),*(attrs.get("altTitles") or [])]
            if isinstance(item,dict) for v in item.values()}-{""}
    title_match = bool(titles & {"fengshenji","封神記","封神纪","封神紀","thelegendandthehero","thelegendandthehero2"})
    links=attrs.get("links") or {}
    if not isinstance(links,dict):
        raise ValueError("INVALID_CROSSWALK")
    selected={k:links.get(k) for k in ("mal","kt","al") if links.get(k) is not None}
    if selected!=EXPECTED_LINKS:
        raise ValueError("CROSSWALK_MISMATCH")
    if not title_match and selected!=EXPECTED_LINKS:
        raise ValueError("TARGET_TITLE_AND_CROSSWALK_MISMATCH")
    if attrs.get("originalLanguage") not in ("zh","zh-hk","zh-tw"):
        raise ValueError("ORIGINAL_LANGUAGE_MISMATCH")
    if attrs.get("contentRating") not in ("safe","suggestive"):
        raise ValueError("CONTENT_RATING_MISMATCH")
    credits=[]
    for rel in rels:
        if not isinstance(rel,dict) or rel.get("type") not in ("author","artist"):
            continue
        pid=rel.get("id")
        detail=rel.get("attributes")
        name=detail.get("name") if isinstance(detail,dict) else None
        if not isinstance(pid,str) or not UUID.fullmatch(pid) or not isinstance(name,str):
            raise ValueError("INVALID_CREDIT")
        credits.append(dict(role=rel["type"].upper(),personDigest=sha("mangadex-person:"+pid),name=name))
    def creator_match(role,name):
        tokens={norm(x) for x in name.split()}
        if role=="AUTHOR":
            return tokens in ({"jianhe","zheng"},{"jian","he","zheng"})
        if role=="ARTIST":
            return tokens in ({"zhihui","deng"},{"zhi","hui","deng"})
        return False
    if not any(c["role"]=="AUTHOR" and creator_match(c["role"],c["name"]) for c in credits):
        raise ValueError("AUTHOR_CREDIT_MISMATCH")
    if not any(c["role"]=="ARTIST" and creator_match(c["role"],c["name"]) for c in credits):
        raise ValueError("ARTIST_CREDIT_MISMATCH")
    return dict(hid="mangadex:"+HID,titleAliases=sorted(titles),
        originalLanguage=attrs["originalLanguage"],contentRating=attrs["contentRating"],
        catalogLinks=selected,credits=credits,titleMatch=title_match,
        identityAuthority="MANGADEX_DETAIL_CONFIRMED_BY_CROSSWALK_AND_CREDITS")


def parse_chapter(row,facet,seen):
    if not isinstance(row,dict) or row.get("type")!="chapter":
        raise ValueError("INVALID_CHAPTER")
    rid,attrs,rels=row.get("id"),row.get("attributes"),row.get("relationships")
    if not isinstance(rid,str) or not UUID.fullmatch(rid) or rid in seen:
        raise ValueError("INVALID_OR_DUPLICATE_CHAPTER_ID")
    if not isinstance(attrs,dict) or not isinstance(rels,list):
        raise ValueError("INVALID_CHAPTER_FIELDS")
    parents=[r.get("id") for r in rels if isinstance(r,dict) and r.get("type")=="manga"]
    if parents!=[HID] or attrs.get("translatedLanguage")!=facet:
        raise ValueError("CHAPTER_WORK_OR_LANGUAGE_MISMATCH")
    chapter=attrs.get("chapter")
    if chapter is not None and (not isinstance(chapter,str) or not NUMBER.fullmatch(chapter)):
        raise ValueError("UNSUPPORTED_CHAPTER_NUMBER")
    title=attrs.get("title")
    if title is not None and (not isinstance(title,str) or len(title)>512):
        raise ValueError("INVALID_CHAPTER_TITLE")
    volume=attrs.get("volume")
    if volume is not None and (not isinstance(volume,str) or len(volume)>64):
        raise ValueError("INVALID_VOLUME")
    pages=attrs.get("pages")
    if type(pages) is not int or not 0<=pages<=1000:
        raise ValueError("INVALID_PAGE_COUNT")
    groups=[]
    for rel in rels:
        if not isinstance(rel,dict) or rel.get("type")!="scanlation_group":
            continue
        gid,ga=rel.get("id"),rel.get("attributes")
        if not isinstance(gid,str) or not UUID.fullmatch(gid):
            raise ValueError("INVALID_GROUP_ID")
        name=ga.get("name") if isinstance(ga,dict) else None
        if name is not None and (not isinstance(name,str) or len(name)>256):
            raise ValueError("INVALID_GROUP_NAME")
        groups.append(dict(groupDigest=sha("mangadex-group:"+gid),name=name))
    external=attrs.get("externalUrl")
    seen.add(rid)
    return dict(releaseDigest=sha("mangadex:"+rid),chapter=chapter,title=title,volume=volume,
        language=facet,pages=pages,createdAt=attrs.get("createdAt"),publishAt=attrs.get("publishAt"),
        externalUrlObserved=bool(isinstance(external,str) and external.strip()),
        groups=sorted(groups,key=lambda x:(x["name"] or "",x["groupDigest"])))


def parse_page(body,facet,offset,total,seen):
    if not isinstance(body,dict) or body.get("result")!="ok":
        raise ValueError("INVALID_CHAPTER_ENVELOPE")
    count,reported_offset,rows=body.get("total"),body.get("offset"),body.get("data")
    if type(count) is not int or count<0 or reported_offset!=offset or not isinstance(rows,list) or len(rows)>PAGE_SIZE:
        raise ValueError("INVALID_PAGINATION")
    if total is not None and count!=total:
        raise ValueError("CHANGED_TOTAL")
    if offset+len(rows)>count or (not rows and offset<count):
        raise ValueError("INCOMPLETE_PAGE")
    return count,[parse_chapter(row,facet,seen) for row in rows]


def summarize(facet,releases,total):
    numbered=[r for r in releases if r["chapter"] is not None]
    ones=[r for r in releases if r["chapter"]=="1"]
    counts=Counter(r["chapter"] for r in numbered)
    duplicate_numbers=sorted(k for k,v in counts.items() if v>1)
    numbers=sorted({int(x) for x in counts if re.fullmatch(r"\d+",x)})
    ranges=[min(numbers),max(numbers)] if numbers else []
    inventory=sorted((r["releaseDigest"],r["chapter"] or "",r["volume"] or "",r["language"]) for r in releases)
    return dict(facet=facet,total=total,observed=len(releases),state="TERMINAL",
        numbered=len(numbered),unnumbered=sum(r["chapter"] is None for r in releases),
        chapterZero=sum(r["chapter"]=="0" for r in releases),chapterOne=len(ones),
        chapterOneCandidates=[{k:r[k] for k in ("releaseDigest","title","volume","pages","externalUrlObserved","groups")}
                              for r in ones],
        duplicateChapterNumbers=duplicate_numbers,numberRange=ranges,
        missingNumbersWithinRange=([n for n in range(ranges[0],ranges[1]+1) if str(n) not in counts]
                                   if ranges else []),
        externalUrlObservations=sum(r["externalUrlObserved"] for r in releases),
        inventoryDigest=sha(json.dumps(inventory,separators=(",",":"))),
        releases=releases)



def detail_diagnostic(body):
    try:
        data=body.get("data",{})
        attrs=data.get("attributes",{})
        rels=data.get("relationships",[])
        credits=[]
        for rel in rels:
            if isinstance(rel,dict) and rel.get("type") in ("author","artist"):
                name=(rel.get("attributes") or {}).get("name")
                credits.append(dict(role=rel.get("type"),name=name))
        return dict(
            returnedId=data.get("id"),returnedType=data.get("type"),
            titles=attrs.get("title"),altTitles=attrs.get("altTitles"),
            links=attrs.get("links"),originalLanguage=attrs.get("originalLanguage"),
            contentRating=attrs.get("contentRating"),credits=credits,
        )
    except (AttributeError,TypeError):
        return dict(status="UNREADABLE_DETAIL")


def audit(request):
    requests=0
    status,body=request("DETAIL",None)
    requests+=1
    if status!="HTTP200":
        return dict(caseId=CASE,hid="mangadex:"+HID,detailStatus=status,facets={},
                    requests=requests,stopReason=status,chapterBodies=0,imageRequests=0,
                    externalUrlRequests=0,mangaDotRequests=0,canonicalPromotions=0)
    try:
        work=parse_detail(body)
    except ValueError as exc:
        return dict(caseId=CASE,hid="mangadex:"+HID,detailStatus="INVALID",detailError=str(exc),detailDiagnostic=detail_diagnostic(body),expectedLinks=EXPECTED_LINKS,facets={},
                    requests=requests,stopReason=str(exc),chapterBodies=0,imageRequests=0,
                    externalUrlRequests=0,mangaDotRequests=0,canonicalPromotions=0)
    facets={}
    stop=None
    for facet in FACETS:
        total=None
        offset=0
        seen=set()
        releases=[]
        for page in range(PAGE_BUDGET):
            status,body=request(facet,offset)
            requests+=1
            if status!="HTTP200":
                stop=status
                break
            try:
                total,rows=parse_page(body,facet,offset,total,seen)
            except ValueError as exc:
                stop=str(exc)
                break
            releases.extend(rows)
            offset+=len(rows)
            if offset==total:
                break
            if len(rows)!=PAGE_SIZE:
                stop="INCOMPLETE_PAGE"
                break
            time.sleep(1.25)
        if stop:
            break
        if offset!=total:
            stop="PAGE_BUDGET"
            break
        facets[facet]=summarize(facet,releases,total)
        time.sleep(1.25)
    return dict(caseId=CASE,hid="mangadex:"+HID,detailStatus="CONFIRMED",work=work,
        facets=facets,requests=requests,stopReason=stop,chapterBodies=0,imageRequests=0,
        externalUrlRequests=0,mangaDotRequests=0,canonicalPromotions=0,
        rival=dict(hid="mangadex:"+RIVAL_HID,links={"mal":"43915","kt":"23924","al":"73915"},
                   relation="FENG_SHEN_JI_II_DISTINCT"))


class Tests(unittest.TestCase):
    def row(self,facet="en",chapter="1",rid="11111111-2222-4333-8444-555555555555"):
        return dict(type="chapter",id=rid,attributes=dict(chapter=chapter,title="Chapter 1",volume="1",
            translatedLanguage=facet,pages=40,externalUrl=None),relationships=[dict(id=HID,type="manga")])

    def body(self,*rows,offset=0):
        return dict(result="ok",total=len(rows),offset=offset,data=list(rows))

    def test_chapter_one_digest_and_language(self):
        seen=set()
        row=parse_chapter(self.row("pt-br"),"pt-br",seen)
        self.assertEqual(row["chapter"],"1")
        self.assertFalse(row["externalUrlObserved"])

    def test_wrong_hid_rejected(self):
        row=self.row()
        row["relationships"]=[dict(id=RIVAL_HID,type="manga")]
        with self.assertRaisesRegex(ValueError,"CHAPTER_WORK_OR_LANGUAGE_MISMATCH"):
            parse_chapter(row,"en",set())

    def test_wrong_language_rejected(self):
        with self.assertRaisesRegex(ValueError,"CHAPTER_WORK_OR_LANGUAGE_MISMATCH"):
            parse_chapter(self.row("en"),"es",set())

    def test_duplicate_chapter_id_rejected(self):
        row=self.row()
        seen={row["id"]}
        with self.assertRaisesRegex(ValueError,"INVALID_OR_DUPLICATE_CHAPTER_ID"):
            parse_chapter(row,"en",seen)

    def test_page_total_change_rejected(self):
        seen=set()
        parse_page(self.body(self.row()),"en",0,None,seen)
        with self.assertRaisesRegex(ValueError,"CHANGED_TOTAL"):
            parse_page(dict(result="ok",total=2,offset=100,data=[self.row(rid="22222222-2222-4333-8444-555555555555",chapter="2")]),
                       "en",100,1,seen)

    def test_external_url_not_exported(self):
        row=self.row()
        row["attributes"]["externalUrl"]="https://example.invalid"
        out=parse_chapter(row,"en",set())
        self.assertTrue(out["externalUrlObserved"])
        self.assertNotIn("externalUrl",out)

    def test_no_canonical_promotion(self):
        report=audit(lambda f,o:("HTTP200",dict(result="ok",data={"id":HID,"type":"manga",
            "attributes":dict(title={"en":"Feng Shen Ji","zh":"封神記"},altTitles=[],links=EXPECTED_LINKS,
            originalLanguage="zh",contentRating="safe"),"relationships":[]})) if f=="DETAIL"
            else ("HTTP200",self.body()))
        self.assertEqual(report["canonicalPromotions"],0)


def main():
    report=audit(lambda facet,offset: get_json(detail_url() if facet=="DETAIL" else chapter_url(facet,offset)))
    Path("feng-shen-ji-mangadex-identity.json").write_text(json.dumps(report,ensure_ascii=False,indent=2)+"\n")
    print("FENG_SHEN_JI_IDENTITY|"+json.dumps(report,ensure_ascii=False,separators=(",",":")))


if __name__=="__main__":
    if sys.argv[1:]==["--selftest"]:
        unittest.main(argv=[sys.argv[0]])
    elif sys.argv[1:]==["--live"]:
        main()
    else:
        raise SystemExit("expected --selftest or --live")
