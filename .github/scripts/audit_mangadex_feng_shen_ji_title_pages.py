#!/usr/bin/env python3
"""Bounded exhaustive MangaDex title pages for Feng Shen Ji; creator and crosswalk validation."""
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

CASE="fv30c-29"
QUERIES=(("Feng Shen Ji",6),("The Legend and the Hero",3),("封神記",2),("封神纪",2),("Fengshenji",1),("Chronicles of the God's Order",2),("Fung San Gei",1))
PAGE_SIZE=100
REQUEST_BUDGET=17
MAX_BODY=2_000_000
RIVAL_IDS={"25ea1233-217d-4d96-9fbd-f8b94a3f0506","01e01102-53d1-4bdf-847b-90cfe5b6415d"}
TARGET_LINKS={"mal":"43913","kt":"23922","al":"73913"}
UUID=re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")


def norm(v):
    if not isinstance(v,str):
        return ""
    return "".join(c for c in unicodedata.normalize("NFKC",v).casefold() if c.isalnum())


def sha(s):
    return hashlib.sha256(s.encode()).hexdigest()


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self,req,fp,code,msg,headers,newurl):
        return None


def fetch(query,offset):
    assert query in {q for q,_ in QUERIES} and offset in range(0,700,100)
    params=[("title",query),("limit",PAGE_SIZE),("offset",offset),
            ("contentRating[]","safe"),("contentRating[]","suggestive"),
            ("includes[]","author"),("includes[]","artist"),("order[title]","asc")]
    url="https://api.mangadex.org/manga?"+urllib.parse.urlencode(params)
    req=urllib.request.Request(url,headers={"Accept":"application/json",
        "User-Agent":"Tsuzuki-Research/1.0 (public MangaDex title metadata only; github.com/jssantogit/tsuzuki)"})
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


def creator_matches(role,name):
    t={norm(x) for x in name.split()}
    if role=="AUTHOR":
        return t in ({"jianhe","zheng"},{"jian","he","zheng"}) or norm(name) in {"鄭健和","郑健和"}
    if role=="ARTIST":
        return t in ({"zhihui","deng"},{"zhi","hui","deng"}) or norm(name) in {"鄧志輝","邓志辉"}
    return False


def parse_row(row):
    if not isinstance(row,dict) or row.get("type")!="manga":
        raise ValueError("INVALID_MANGA_ROW")
    identity,attrs,rels=row.get("id"),row.get("attributes"),row.get("relationships")
    if not isinstance(identity,str) or not UUID.fullmatch(identity) or not isinstance(attrs,dict) or not isinstance(rels,list):
        raise ValueError("INVALID_MANGA_FIELDS")
    titles=sorted({v for item in [attrs.get("title"),*(attrs.get("altTitles") or [])]
                   if isinstance(item,dict) for v in item.values() if isinstance(v,str)})
    normalized={norm(v) for v in titles}
    links=attrs.get("links") or {}
    if not isinstance(links,dict):
        raise ValueError("INVALID_LINKS")
    links={k:links[k] for k in ("mal","kt","al","mu") if k in links}
    credits=[]
    for rel in rels:
        if not isinstance(rel,dict) or rel.get("type") not in ("author","artist"):
            continue
        pid=rel.get("id")
        name=(rel.get("attributes") or {}).get("name")
        if not isinstance(pid,str) or not UUID.fullmatch(pid) or not isinstance(name,str):
            raise ValueError("INVALID_CREDIT")
        credits.append(dict(role=rel["type"].upper(),personDigest=sha("mangadex-person:"+pid),name=name))
    author=any(c["role"]=="AUTHOR" and creator_matches("AUTHOR",c["name"]) for c in credits)
    artist=any(c["role"]=="ARTIST" and creator_matches("ARTIST",c["name"]) for c in credits)
    title=bool(normalized & {"fengshenji","封神記","封神纪","封神紀","thelegendandthehero","chroniclesofthegodsorder","fungsangei"})
    matching_link=any(links.get(k)==v for k,v in TARGET_LINKS.items())
    conflicting_link=any(k in links and links[k]!=v for k,v in TARGET_LINKS.items())
    crosswalk=matching_link and not conflicting_link
    if identity in RIVAL_IDS:
        classification="REJECTED_KNOWN_PART_II"
    elif conflicting_link and (title or matching_link):
        classification="CONFLICTING_CATALOG_CROSSWALK"
    elif crosswalk and author and artist:
        classification="CROSSWALK_AND_CREDITS_MATCH"
    elif crosswalk:
        classification="CROSSWALK_ONLY_REQUIRES_CREDIT_REVIEW"
    elif title and author and artist:
        classification="TITLE_AND_CREDITS_MATCH_CROSSWALK_MISSING"
    elif title:
        classification="TITLE_ONLY_CREDITS_UNCONFIRMED"
    else:
        classification="UNRELATED"
    return dict(hid="mangadex:"+identity,titles=titles,links=links,
        originalLanguage=attrs.get("originalLanguage"),contentRating=attrs.get("contentRating"),
        credits=credits,authorMatch=author,artistMatch=artist,titleMatch=title,
        crosswalkMatch=crosswalk,classification=classification)


def read_page(body,offset,total,seen):
    if not isinstance(body,dict) or body.get("result")!="ok":
        raise ValueError("INVALID_ENVELOPE")
    count,reported,rows=body.get("total"),body.get("offset"),body.get("data")
    if type(count) is not int or count<0 or reported!=offset or not isinstance(rows,list) or len(rows)>PAGE_SIZE:
        raise ValueError("INVALID_PAGINATION")
    if total is not None and count!=total:
        raise ValueError("CHANGED_TOTAL")
    if offset+len(rows)>count or (not rows and offset<count):
        raise ValueError("INCOMPLETE_PAGE")
    out=[]
    for row in rows:
        item=parse_row(row)
        if item["hid"] in seen:
            raise ValueError("DUPLICATE_ACROSS_PAGES")
        seen.add(item["hid"])
        if item["classification"]!="UNRELATED":
            out.append(item)
    return count,out,len(rows)


def audit(request):
    requests=0
    result=[]
    seen_global={}
    stop=None
    for query,budget in QUERIES:
        total=None
        offset=0
        seen=set()
        found={}
        pages=0
        state="NOT_STARTED"
        for page in range(budget):
            if requests>=REQUEST_BUDGET:
                stop=state="REQUEST_BUDGET"
                break
            status,body=request(query,offset)
            requests+=1
            if status!="HTTP200":
                stop=state=status
                break
            try:
                total,items,raw_count=read_page(body,offset,total,seen)
            except ValueError as exc:
                stop=state=str(exc)
                break
            pages+=1
            for item in items:
                old=found.get(item["hid"])
                if old and old!=item:
                    stop=state="CHANGED_MANGA_METADATA"
                    break
                found[item["hid"]]=item
                prev=seen_global.get(item["hid"])
                if prev and prev!=item:
                    stop=state="CROSS_QUERY_METADATA_CONFLICT"
                    break
                seen_global[item["hid"]]=item
            if stop:
                break
            offset+=raw_count
            if offset==total:
                state="TERMINAL"
                break
            if raw_count!=PAGE_SIZE:
                stop=state="INCOMPLETE_PAGE"
                break
            state="PAGE_BUDGET"
            time.sleep(1.2)
        result.append(dict(query=query,state=state,pages=pages,observed=len(seen),total=total,
                           relevant=list(found.values())))
        if stop:
            break
        time.sleep(1.2)
    return dict(caseId=CASE,queries=result,requests=requests,stopReason=stop,
        candidates=list(seen_global.values()),chapterRequests=0,imageRequests=0,
        externalUrlRequests=0,mangaDotRequests=0,canonicalPromotions=0)


class Tests(unittest.TestCase):
    def row(self,rid="11111111-2222-4333-8444-555555555555",title="Feng Shen Ji"):
        return dict(type="manga",id=rid,attributes=dict(title={"en":title},altTitles=[],
            links={"mal":"43913","kt":"23922","al":"73913"},originalLanguage="zh-hk",
            contentRating="safe"),relationships=[
                dict(type="author",id="aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",attributes={"name":"Jianhe Zheng"}),
                dict(type="artist",id="bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",attributes={"name":"Zhihui Deng"})])

    def body(self,*rows,offset=0):
        return dict(result="ok",total=len(rows),offset=offset,data=list(rows))

    def test_exact_creator_crosswalk(self):
        item=parse_row(self.row())
        self.assertEqual(item["classification"],"CROSSWALK_AND_CREDITS_MATCH")

    def test_one_matching_id_cannot_override_rival_ids(self):
        row=self.row()
        for links in (
                {"mal":"43913","kt":"23924","al":"73915"},
                {"mal":"43915","kt":"23922"},
                {"mal":"43915","kt":"23924","al":"73915"},
        ):
            with self.subTest(links=links):
                row["attributes"]["links"]=links
                item=parse_row(row)
                self.assertTrue(item["authorMatch"] and item["artistMatch"] and item["titleMatch"])
                self.assertFalse(item["crosswalkMatch"])
                self.assertEqual(item["classification"],"CONFLICTING_CATALOG_CROSSWALK")
        row["attributes"]["links"]={"mal":"43913"}
        self.assertEqual(parse_row(row)["classification"],"CROSSWALK_AND_CREDITS_MATCH")

    def test_part_two_rejected(self):
        row=self.row("25ea1233-217d-4d96-9fbd-f8b94a3f0506","Feng Shen Ji II")
        row["attributes"]["links"]={"mu":"ygzojjg"}
        row["relationships"]=[
            dict(type="author",id="aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",attributes={"name":"Cheng Kin Wo"}),
            dict(type="artist",id="bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",attributes={"name":"Tang Chi Fai"})]
        self.assertEqual(parse_row(row)["classification"],"REJECTED_KNOWN_PART_II")

    def test_title_only_not_promoted(self):
        row=self.row()
        row["attributes"]["links"]={}
        row["relationships"]=[]
        self.assertEqual(parse_row(row)["classification"],"TITLE_ONLY_CREDITS_UNCONFIRMED")

    def test_duplicate_page_rejected(self):
        with self.assertRaisesRegex(ValueError,"DUPLICATE_ACROSS_PAGES"):
            read_page(self.body(self.row(),self.row()),0,None,set())

    def test_changed_total_rejected(self):
        with self.assertRaisesRegex(ValueError,"CHANGED_TOTAL"):
            read_page(dict(result="ok",total=2,offset=100,data=[self.row("22222222-2222-4333-8444-555555555555")]),
                      100,1,set())

    def test_no_promotion(self):
        report=audit(lambda q,o:("HTTP200",self.body()))
        self.assertEqual(report["canonicalPromotions"],0)
        self.assertEqual(report["chapterRequests"],0)


def main():
    report=audit(fetch)
    Path("feng-shen-ji-title-pages.json").write_text(json.dumps(report,ensure_ascii=False,indent=2)+"\n")
    print("FENG_SHEN_JI_TITLE_PAGES|"+json.dumps(report,ensure_ascii=False,separators=(",",":")))


if __name__=="__main__":
    if sys.argv[1:]==["--selftest"]:
        unittest.main(argv=[sys.argv[0]])
    elif sys.argv[1:]==["--live"]:
        main()
    else:
        raise SystemExit("expected --selftest or --live")
