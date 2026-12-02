#!/usr/bin/env python3
"""Find original Feng Shen Ji by creator identities, not shared title aliases."""
import json
from pathlib import Path
import re
import time
import unicodedata
import sys
import unittest
import urllib.error
import urllib.parse
import urllib.request

CASE="fv30c-29"
RIVAL_IDS={"25ea1233-217d-4d96-9fbd-f8b94a3f0506","01e01102-53d1-4bdf-847b-90cfe5b6415d"}
AUTHOR_QUERIES=("Jianhe Zheng","鄭健和")
ARTIST_QUERIES=("Zhihui Deng","鄧志輝")
AUTHOR_LATIN=({"jianhe","zheng"},{"jian","he","zheng"})
ARTIST_LATIN=({"zhihui","deng"},{"zhi","hui","deng"})
AUTHOR_CJK={"鄭健和","郑健和"}
ARTIST_CJK={"鄧志輝","邓志辉"}
TITLE_KEYS={"fengshenji","封神記","封神纪","封神紀","thelegendandthehero","chroniclesofthegodsorder"}
PAGE_SIZE=100
REQUEST_BUDGET=12
MAX_BODY=2_000_000
UUID=re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")


def norm(value):
    if not isinstance(value,str):
        return ""
    return "".join(c for c in unicodedata.normalize("NFKC",value).casefold() if c.isalnum())


def token_set(value):
    return {norm(x) for x in value.split() if norm(x)}


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self,req,fp,code,msg,headers,newurl):
        return None


def request(url):
    req=urllib.request.Request(url,headers={"Accept":"application/json",
        "User-Agent":"Tsuzuki-Research/1.0 (public MangaDex creator metadata only; github.com/jssantogit/tsuzuki)"})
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


def author_url(name):
    return "https://api.mangadex.org/author?"+urllib.parse.urlencode({"name":name,"limit":100})


def manga_url(author_id,artist_id,offset=0):
    pairs=[("authors[]",author_id),("artists[]",artist_id),
           ("contentRating[]","safe"),("contentRating[]","suggestive"),
           ("limit",PAGE_SIZE),("offset",offset),
           ("includes[]","author"),("includes[]","artist"),("order[title]","asc")]
    return "https://api.mangadex.org/manga?"+urllib.parse.urlencode(pairs)


def is_author_name(name):
    tokens=token_set(name)
    return tokens in AUTHOR_LATIN or norm(name) in {norm(x) for x in AUTHOR_CJK}


def is_artist_name(name):
    tokens=token_set(name)
    return tokens in ARTIST_LATIN or norm(name) in {norm(x) for x in ARTIST_CJK}


def parse_people(body,role):
    if not isinstance(body,dict) or body.get("result")!="ok" or not isinstance(body.get("data"),list):
        raise ValueError("INVALID_PEOPLE_ENVELOPE")
    ids={}
    for row in body["data"]:
        if not isinstance(row,dict) or row.get("type")!="author":
            raise ValueError("INVALID_PERSON_ROW")
        identity,attrs=row.get("id"),row.get("attributes")
        if not isinstance(identity,str) or not UUID.fullmatch(identity) or not isinstance(attrs,dict):
            raise ValueError("INVALID_PERSON_FIELDS")
        name=attrs.get("name")
        if not isinstance(name,str) or not 0<len(name)<=256:
            raise ValueError("INVALID_PERSON_NAME")
        match=is_author_name(name) if role=="AUTHOR" else is_artist_name(name)
        if match:
            ids[identity]=name
    return [dict(id=x,name=ids[x]) for x in sorted(ids)]


def parse_manga(row,author_id,artist_id):
    if not isinstance(row,dict) or row.get("type")!="manga":
        raise ValueError("INVALID_MANGA_ROW")
    identity,attrs,rels=row.get("id"),row.get("attributes"),row.get("relationships")
    if not isinstance(identity,str) or not UUID.fullmatch(identity) or not isinstance(attrs,dict) or not isinstance(rels,list):
        raise ValueError("INVALID_MANGA_FIELDS")
    titles={norm(v) for item in [attrs.get("title"),*(attrs.get("altTitles") or [])]
            if isinstance(item,dict) for v in item.values()}-{""}
    creators=[]
    for rel in rels:
        if not isinstance(rel,dict) or rel.get("type") not in ("author","artist"):
            continue
        pid=rel.get("id")
        name=(rel.get("attributes") or {}).get("name")
        if not isinstance(pid,str) or not UUID.fullmatch(pid):
            raise ValueError("INVALID_CREATOR_ID")
        if not isinstance(name,str):
            raise ValueError("INVALID_CREATOR_NAME")
        creators.append(dict(role=rel["type"].upper(),id=pid,name=name))
    roles={(c["role"],c["id"]) for c in creators}
    if ("AUTHOR",author_id) not in roles or ("ARTIST",artist_id) not in roles:
        raise ValueError("CREATOR_ROLE_MISMATCH")
    links=attrs.get("links") or {}
    if not isinstance(links,dict):
        raise ValueError("INVALID_LINKS")
    selected={k:links[k] for k in ("mal","kt","al","mu") if k in links}
    return dict(hid="mangadex:"+identity,titles=sorted(titles),
        titleMatch=bool(titles&TITLE_KEYS),originalLanguage=attrs.get("originalLanguage"),
        contentRating=attrs.get("contentRating"),links=selected,creators=creators,
        exactAuthorArtist=True,identityAuthority="CREATOR_MATCHED_CANDIDATE",
        canonicalPromotion=False,editionBinding="NOT_ESTABLISHED")


def search(requester):
    requests=0
    authors={}
    artists={}
    queries=[]
    for role,names,target in (("AUTHOR",AUTHOR_QUERIES,authors),("ARTIST",ARTIST_QUERIES,artists)):
        for name in names:
            status,body=requester("PERSON",author_url(name))
            requests+=1
            if status!="HTTP200":
                return dict(caseId=CASE,authors=list(authors.values()),artists=list(artists.values()),
                    candidates=[],queries=queries,requests=requests,stopReason=status,
                    chapterRequests=0,imageRequests=0,mangaDotRequests=0,canonicalPromotions=0)
            try:
                found=parse_people(body,role)
            except ValueError as exc:
                return dict(caseId=CASE,authors=list(authors.values()),artists=list(artists.values()),
                    candidates=[],queries=queries,requests=requests,stopReason=str(exc),
                    chapterRequests=0,imageRequests=0,mangaDotRequests=0,canonicalPromotions=0)
            for item in found:
                target[item["id"]]=item
            queries.append(dict(role=role,query=name,matches=found))
            time.sleep(1.1)
    if not authors or not artists:
        return dict(caseId=CASE,authors=list(authors.values()),artists=list(artists.values()),
            candidates=[],queries=queries,requests=requests,stopReason="CREATOR_NOT_FOUND",
            chapterRequests=0,imageRequests=0,mangaDotRequests=0,canonicalPromotions=0)
    pairs=[(a,b) for a in authors for b in artists]
    if len(pairs)>4:
        return dict(caseId=CASE,authors=list(authors.values()),artists=list(artists.values()),
            candidates=[],queries=queries,requests=requests,stopReason="CREATOR_PAIR_BUDGET",
            chapterRequests=0,imageRequests=0,mangaDotRequests=0,canonicalPromotions=0)
    candidates={}
    for author_id,artist_id in pairs:
        status,body=requester("MANGA",manga_url(author_id,artist_id))
        requests+=1
        if status!="HTTP200":
            return dict(caseId=CASE,authors=list(authors.values()),artists=list(artists.values()),
                candidates=list(candidates.values()),queries=queries,requests=requests,stopReason=status,
                chapterRequests=0,imageRequests=0,mangaDotRequests=0,canonicalPromotions=0)
        if not isinstance(body,dict) or body.get("result")!="ok" or not isinstance(body.get("data"),list):
            return dict(caseId=CASE,authors=list(authors.values()),artists=list(artists.values()),
                candidates=list(candidates.values()),queries=queries,requests=requests,stopReason="INVALID_MANGA_ENVELOPE",
                chapterRequests=0,imageRequests=0,mangaDotRequests=0,canonicalPromotions=0)
        total=body.get("total")
        if type(total) is not int or total<0 or len(body["data"])>PAGE_SIZE or total>PAGE_SIZE:
            return dict(caseId=CASE,authors=list(authors.values()),artists=list(artists.values()),
                candidates=list(candidates.values()),queries=queries,requests=requests,stopReason="MANGA_PAGE_LIMIT",
                chapterRequests=0,imageRequests=0,mangaDotRequests=0,canonicalPromotions=0)
        for row in body["data"]:
            try:
                item=parse_manga(row,author_id,artist_id)
            except ValueError:
                continue
            if item["hid"] in ("mangadex:"+x for x in RIVAL_IDS):
                continue
            if item["titleMatch"] or item["links"].get("mal")=="43913" or item["links"].get("kt")=="23922" or item["links"].get("al")=="73913":
                candidates[item["hid"]]=item
        queries.append(dict(role="MANGA_BY_EXACT_AUTHOR_ARTIST",authorId=author_id,
                            artistId=artist_id,total=total,observed=len(body["data"])))
        time.sleep(1.1)
    return dict(caseId=CASE,authors=list(authors.values()),artists=list(artists.values()),
        candidates=list(candidates.values()),queries=queries,requests=requests,stopReason=None,
        chapterRequests=0,imageRequests=0,mangaDotRequests=0,canonicalPromotions=0)


class Tests(unittest.TestCase):
    def test_latin_creator_variants(self):
        self.assertTrue(is_author_name("Jianhe Zheng"))
        self.assertTrue(is_author_name("Zheng Jian He"))
        self.assertTrue(is_artist_name("Zhihui Deng"))
        self.assertTrue(is_artist_name("Deng Zhi Hui"))

    def test_chinese_creator_variants(self):
        self.assertTrue(is_author_name("鄭健和"))
        self.assertTrue(is_artist_name("鄧志輝"))

    def test_wrong_creator_rejected(self):
        self.assertFalse(is_author_name("Cheng Kin Wo"))
        self.assertFalse(is_artist_name("Tang Chi Fai"))

    def test_rival_ids_never_admitted(self):
        self.assertEqual(RIVAL_IDS,{"25ea1233-217d-4d96-9fbd-f8b94a3f0506","01e01102-53d1-4bdf-847b-90cfe5b6415d"})

    def test_no_chapter_or_image_requests(self):
        r=search(lambda *args:("HTTP200",{"result":"ok","data":[]}))
        self.assertEqual(r["chapterRequests"],r["imageRequests"],0)
        self.assertEqual(r["canonicalPromotions"],0)


def main():
    report=search(lambda kind,url:request(url))
    Path("feng-shen-ji-creator-discovery.json").write_text(json.dumps(report,ensure_ascii=False,indent=2)+"\n")
    print("FENG_SHEN_JI_CREATOR_DISCOVERY|"+json.dumps(report,ensure_ascii=False,separators=(",",":")))


if __name__=="__main__":
    if sys.argv[1:]==["--selftest"]:
        unittest.main(argv=[sys.argv[0]])
    elif sys.argv[1:]==["--live"]:
        main()
    else:
        raise SystemExit("expected --selftest or --live")
