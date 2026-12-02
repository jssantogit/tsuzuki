"""Inspect only exact public work-linked creator metadata."""
import json
import urllib.request
import urllib.error

def get(url):
    try:
        req = urllib.request.Request(url, headers={
            "Accept": "application/json, application/vnd.api+json",
            "User-Agent": "Tsuzuki-catalog-validation/1.0 (github.com/jssantogit/tsuzuki)",
        })
        with urllib.request.urlopen(req, timeout=12) as resp:
            data = resp.read(2_000_001)
            if len(data) > 2_000_000:
                return None
            return json.loads(data)
    except (OSError, ValueError):
        return None

def emit(**kw):
    print(json.dumps(kw, ensure_ascii=False), flush=True)

for title, subject, mu in (("Bleach", 10134, 70994361491), ("One Piece", 3510, 55099564912)):
    people = get(f"https://api.bgm.tv/v0/subjects/{subject}/persons")
    if isinstance(people, list):
        for person in people[:16]:
            if person.get("relation") not in {"作者", "原作", "作画"}:
                continue
            pid = person.get("id")
            if not isinstance(pid, int) or pid <= 0:
                continue
            detail = get(f"https://api.bgm.tv/v0/persons/{pid}") or {}
            emit(provider="bangumi", title=title, relation=person.get("relation"), id=pid,
                 name=person.get("name"), detail_id=detail.get("id"), detail_name=detail.get("name"),
                 infobox=[row for row in detail.get("infobox", []) if row.get("key") in {"别名", "英文名", "罗马字", "罗马音", "日文名", "中文名"}][:12])
    else:
        emit(provider="bangumi", title=title, status="no-list")
    row = get(f"https://api.mangaupdates.com/v1/series/{mu}") or {}
    for credit in row.get("authors", [])[:8]:
        pid = credit.get("author_id")
        if not isinstance(pid, int) or pid <= 0:
            continue
        detail = get(f"https://api.mangaupdates.com/v1/authors/{pid}") or {}
        emit(provider="mangaupdates", title=title, work_id=row.get("series_id"),
             credit=credit.get("name"), id=pid, detail_id=detail.get("author_id"),
             name=detail.get("name"), associated=detail.get("associated", [])[:32])
