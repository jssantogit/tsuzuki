"""Bounded public bibliographic diagnostics; never reads credentials or account data."""

import json
import urllib.error
import urllib.request

HEADERS = {
    "Accept": "application/vnd.api+json, application/json",
    "User-Agent": "Tsuzuki-catalog-validation/1.0 (github.com/jssantogit/tsuzuki)",
}


def fetch(url, payload=None):
    try:
        req = urllib.request.Request(
            url,
            data=json.dumps(payload).encode() if payload is not None else None,
            headers={**HEADERS, **({"Content-Type": "application/json"} if payload is not None else {})},
        )
        with urllib.request.urlopen(req, timeout=15) as response:
            raw = response.read(2_000_001)
            if len(raw) > 2_000_000:
                return None, "OVERSIZE"
            return json.loads(raw), str(response.status)
    except urllib.error.HTTPError as exc:
        return None, f"HTTP_{exc.code}"
    except (OSError, ValueError):
        return None, "UNAVAILABLE"


def emit(**fields):
    print(json.dumps(fields, ensure_ascii=False, sort_keys=True), flush=True)


def link_summary(resource, name):
    value = resource.get("relationships", {}).get(name, {})
    return {"data": value.get("data"), "next": bool(value.get("links", {}).get("next"))}


for name, kitsu_id in (("Naruto", "35"), ("Bleach", "37"), ("One Piece", "38")):
    rest, status = fetch(f"https://kitsu.app/api/edge/manga/{kitsu_id}?include=staff.person")
    if rest is not None:
        row = rest.get("data") or {}
        included = rest.get("included") or []
        emit(
            provider="kitsu-rest",
            work=name,
            status=status,
            owner=(row.get("type"), row.get("id")),
            subtype=row.get("attributes", {}).get("subtype"),
            staff=link_summary(row, "staff"),
            included=[
                {
                    "type": item.get("type"),
                    "id": item.get("id"),
                    "role": item.get("attributes", {}).get("role"),
                    "name": item.get("attributes", {}).get("name"),
                    "person": link_summary(item, "person"),
                    "manga": link_summary(item, "manga"),
                }
                for item in included[:64]
            ],
        )
    else:
        emit(provider="kitsu-rest", work=name, status=status)
    gql, status = fetch(
        "https://kitsu.app/api/graphql",
        {
            "query": "query Credits($id: ID!) { findMangaById(id: $id) { id subtype staff(first: 32) { nodes { role person { name } } pageInfo { hasNextPage } } } }",
            "variables": {"id": kitsu_id},
        },
    )
    result = ((gql or {}).get("data") or {}).get("findMangaById")
    emit(
        provider="kitsu-graphql",
        work=name,
        status=status,
        credits=result,
        errors=[str(item.get("message", ""))[:300] for item in (gql or {}).get("errors", [])[:4]],
    )

for name, bgm_id in (("Bleach", 10134), ("One Piece", 3510)):
    row, status = fetch(f"https://api.bgm.tv/v0/subjects/{bgm_id}")
    if row is None:
        emit(provider="bangumi", work=name, status=status)
        continue
    emit(
        provider="bangumi",
        work=name,
        status=status,
        owner=row.get("id"),
        name=row.get("name"),
        date=row.get("date"),
        platform=row.get("platform"),
        volumes=row.get("volumes"),
        chapters=row.get("eps"),
        infobox=[
            {"key": field.get("key"), "value": field.get("value")}
            for field in row.get("infobox", [])
            if field.get("key") in {"作者", "作画", "原作", "原作者", "連載", "连载", "開始", "开始", "発売日", "发售日", "出版日", "連載開始", "连载开始", "掲載誌", "出版社", "别名"}
        ][:24],
    )
