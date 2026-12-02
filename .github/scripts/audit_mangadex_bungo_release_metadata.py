#!/usr/bin/env python3
"""Bungo Stray Dogs exact MangaDex work and release metadata; no page or image access."""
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

CASE="fv30c-07"
HID="3fba42cf-2ad6-4c30-a7ab-46cb8149208a"
FACETS=("en","pt-br","pt","es")
RATINGS=("safe","suggestive")
PAGE_SIZE=100
PAGE_BUDGET=2
MAX_BODY=2_000_000
UUID=re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
NUMBER=re.compile(r"[0-9]{1,7}(?:\.[0-9]{1,9})?")


def sha(value):
    if isinstance(value,str):
        value=value.encode()
    return hashlib.sha256(value).hexdigest()


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self,req,fp,code,msg,headers,newurl):
        return None


def get_json(url):
    req=urllib.request.Request(url,headers={"Accept":"application/json",
        "User-Agent":"Tsuzuki-Research/1.0 (public Bungo Stray Dogs metadata only; github.com/jssantogit/tsuzuki)"})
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


def detail_url():
    return "https://api.mangadex.org/manga/"+HID+"?"+urllib.parse.urlencode(
        [("includes[]","author"),("includes[]","artist")])


def chapter_url(facet,offset):
    assert facet in FACETS and offset in (0,100)
    pairs=[("manga",HID),("translatedLanguage[]",facet),
           *[("contentRating[]",x) for x in RATINGS],
           ("limit",PAGE_SIZE),("offset",offset),("order[createdAt]","asc"),
           ("includes[]","scanlation_group")]
    return "https://api.mangadex.org/chapter?"+urllib.parse.urlencode(pairs)


def creator_name_match(name, expected):
    tokens={x for x in re.findall(r"[a-z0-9]+",name.casefold())}
    allowed=[set(expected)]
    if expected==("sango","harukawa"):
        allowed.append({"harukawa","35"})
    return tokens in allowed


def parse_detail(body):
    if not isinstance(body,dict) or body.get("result")!="ok" or not isinstance(body.get("data"),dict):
        raise ValueError("INVALID_DETAIL")
    row=body["data"]
    if row.get("id")!=HID or row.get("type")!="manga":
        raise ValueError("WRONG_WORK")
    attrs,rels=row.get("attributes"),row.get("relationships")
    if not isinstance(attrs,dict) or not isinstance(rels,list):
        raise ValueError("INVALID_WORK_FIELDS")
    titles={v for item in [attrs.get("title"),*(attrs.get("altTitles") or [])]
            if isinstance(item,dict) for v in item.values() if isinstance(v,str)}
    if not any("bungo stray dogs" in x.casefold() or "文豪ストレイドッグス" in x for x in titles):
        raise ValueError("TITLE_MISMATCH")
    credits=[]
    for rel in rels:
        if not isinstance(rel,dict) or rel.get("type") not in ("author","artist"):
            continue
        pid=rel.get("id")
        name=(rel.get("attributes") or {}).get("name")
        if not isinstance(pid,str) or not UUID.fullmatch(pid) or not isinstance(name,str):
            raise ValueError("INVALID_CREDIT")
        credits.append(dict(role=rel["type"].upper(),personDigest=sha("mangadex-person:"+pid),name=name))
    if not any(c["role"]=="AUTHOR" and creator_name_match(c["name"],("kafka","asagiri")) for c in credits):
        raise ValueError("AUTHOR_MISMATCH")
    if not any(c["role"]=="ARTIST" and creator_name_match(c["name"],("sango","harukawa")) for c in credits):
        raise ValueError("ARTIST_MISMATCH")
    links=attrs.get("links") or {}
    if not isinstance(links,dict):
        raise ValueError("INVALID_LINKS")
    return dict(hid="mangadex:"+HID,titles=sorted(titles),
        originalLanguage=attrs.get("originalLanguage"),contentRating=attrs.get("contentRating"),
        links={k:links[k] for k in ("mal","kt","al","mu") if k in links},
        credits=credits,identityAuthority="MANGADEX_DETAIL_CONFIRMED")


def parse_release(row,facet,seen):
    if not isinstance(row,dict) or row.get("type")!="chapter":
        raise ValueError("INVALID_CHAPTER")
    rid,attrs,rels=row.get("id"),row.get("attributes"),row.get("relationships")
    if not isinstance(rid,str) or not UUID.fullmatch(rid) or rid in seen:
        raise ValueError("INVALID_OR_DUPLICATE_CHAPTER")
    if not isinstance(attrs,dict) or not isinstance(rels,list):
        raise ValueError("INVALID_CHAPTER_FIELDS")
    parents=[r.get("id") for r in rels if isinstance(r,dict) and r.get("type")=="manga"]
    if parents!=[HID] or attrs.get("translatedLanguage")!=facet:
        raise ValueError("WORK_OR_LANGUAGE_MISMATCH")
    chapter=attrs.get("chapter")
    if chapter is not None and (not isinstance(chapter,str) or not NUMBER.fullmatch(chapter)):
        raise ValueError("INVALID_CHAPTER_NUMBER")
    title=attrs.get("title")
    if title is not None and (not isinstance(title,str) or len(title)>512):
        raise ValueError("INVALID_TITLE")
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
    ext=attrs.get("externalUrl")
    seen.add(rid)
    return dict(releaseDigest=sha("mangadex:"+rid),chapter=chapter,title=title,volume=volume,
        language=facet,pages=pages,createdAt=attrs.get("createdAt"),publishAt=attrs.get("publishAt"),
        externalUrlObserved=bool(isinstance(ext,str) and ext.strip()),
        groups=sorted(groups,key=lambda x:(x["name"] or "",x["groupDigest"])))


def parse_page(body,facet,offset,total,seen):
    if not isinstance(body,dict) or body.get("result")!="ok":
        raise ValueError("INVALID_PAGE_ENVELOPE")
    count,reported,rows=body.get("total"),body.get("offset"),body.get("data")
    if type(count) is not int or count<0 or reported!=offset or not isinstance(rows,list) or len(rows)>PAGE_SIZE:
        raise ValueError("INVALID_PAGINATION")
    if total is not None and count!=total:
        raise ValueError("CHANGED_TOTAL")
    if offset+len(rows)>count or (not rows and offset<count):
        raise ValueError("INCOMPLETE_PAGE")
    return count,[parse_release(r,facet,seen) for r in rows]



def detail_diagnostic(body):
    try:
        data=body.get("data",{})
        attrs=data.get("attributes",{})
        rels=data.get("relationships",[])
        credits=[]
        for rel in rels:
            if isinstance(rel,dict) and rel.get("type") in ("author","artist"):
                credits.append(dict(role=rel.get("type"),name=(rel.get("attributes") or {}).get("name")))
        return dict(id=data.get("id"),titles=attrs.get("title"),altTitles=attrs.get("altTitles"),
                    links=attrs.get("links"),originalLanguage=attrs.get("originalLanguage"),
                    contentRating=attrs.get("contentRating"),credits=credits)
    except (AttributeError,TypeError):
        return dict(status="UNREADABLE")


def audit(request):
    status,body=request("DETAIL",None)
    requests=1
    if status!="HTTP200":
        return dict(caseId=CASE,hid="mangadex:"+HID,detailStatus=status,facets={},
            requests=requests,stopReason=status,chapterBodies=0,imageRequests=0,
            externalUrlRequests=0,mangaDotRequests=0,canonicalPromotions=0)
    try:
        work=parse_detail(body)
    except ValueError as exc:
        return dict(caseId=CASE,hid="mangadex:"+HID,detailStatus="INVALID",detailError=str(exc),detailDiagnostic=detail_diagnostic(body),
            facets={},requests=requests,stopReason=str(exc),chapterBodies=0,imageRequests=0,
            externalUrlRequests=0,mangaDotRequests=0,canonicalPromotions=0)
    facets={}
    stop=None
    for facet in FACETS:
        total=None
        offset=0
        seen=set()
        releases=[]
        for _ in range(PAGE_BUDGET):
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
            time.sleep(1.2)
        if stop:
            break
        if offset!=total:
            stop="PAGE_BUDGET"
            break
        ones=[r for r in releases if r["chapter"]=="1"]
        label_only=[r for r in releases if r["chapter"] is None and r["title"] and
                    re.search(r"(?:chapter|cap[ií]tulo)\s*1(?:\D|$)",r["title"],re.I)]
        facets[facet]=dict(facet=facet,total=total,observed=len(releases),state="TERMINAL",
            numbered=sum(r["chapter"] is not None for r in releases),
            unnumbered=sum(r["chapter"] is None for r in releases),
            chapterOne=len(ones),chapterOneCandidates=ones,
            labelOnlyChapterOneCandidates=[dict(releaseDigest=r["releaseDigest"],title=r["title"],
                volume=r["volume"],pages=r["pages"],groups=r["groups"]) for r in label_only],
            externalUrlObservations=sum(r["externalUrlObserved"] for r in releases),
            releases=releases)
        time.sleep(1.2)
    return dict(caseId=CASE,hid="mangadex:"+HID,detailStatus="CONFIRMED",work=work,
        facets=facets,requests=requests,stopReason=stop,chapterBodies=0,imageRequests=0,
        externalUrlRequests=0,mangaDotRequests=0,canonicalPromotions=0)


class Tests(unittest.TestCase):
    def row(self,facet="en",chapter=None,rid="11111111-2222-4333-8444-555555555555"):
        return dict(type="chapter",id=rid,attributes=dict(chapter=chapter,title="Chapter 1",
            volume="1",translatedLanguage=facet,pages=30,externalUrl=None),
            relationships=[dict(id=HID,type="manga")])

    def body(self,*rows,offset=0):
        return dict(result="ok",total=len(rows),offset=offset,data=list(rows))

    def test_unnumbered_is_not_chapter_one(self):
        row=parse_release(self.row(), "en", set())
        self.assertIsNone(row["chapter"])

    def test_exact_number_one(self):
        row=parse_release(self.row(chapter="1"),"en",set())
        self.assertEqual(row["chapter"],"1")

    def test_wrong_parent_rejected(self):
        row=self.row()
        row["relationships"]=[dict(id="aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",type="manga")]
        with self.assertRaisesRegex(ValueError,"WORK_OR_LANGUAGE_MISMATCH"):
            parse_release(row,"en",set())

    def test_wrong_language_rejected(self):
        with self.assertRaisesRegex(ValueError,"WORK_OR_LANGUAGE_MISMATCH"):
            parse_release(self.row("en"),"pt-br",set())

    def test_duplicate_release_rejected(self):
        row=self.row()
        with self.assertRaisesRegex(ValueError,"INVALID_OR_DUPLICATE_CHAPTER"):
            parse_release(row,"en",{row["id"]})

    def test_external_url_not_exported(self):
        row=self.row()
        row["attributes"]["externalUrl"]="https://example.invalid"
        result=parse_release(row,"en",set())
        self.assertTrue(result["externalUrlObserved"])
        self.assertNotIn("externalUrl",result)


def main():
    report=audit(lambda facet,offset:get_json(detail_url() if facet=="DETAIL" else chapter_url(facet,offset)))
    Path("bungo-release-metadata.json").write_text(json.dumps(report,ensure_ascii=False,indent=2)+"\n")
    print("BUNGO_RELEASE_METADATA|"+json.dumps(report,ensure_ascii=False,separators=(",",":")))


if __name__=="__main__":
    if sys.argv[1:]==["--selftest"]:
        unittest.main(argv=[sys.argv[0]])
    elif sys.argv[1:]==["--live"]:
        main()
    else:
        raise SystemExit("expected --selftest or --live")
