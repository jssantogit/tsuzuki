#!/usr/bin/env python3
"""Reconcile the frozen 13 pending cases; no source traffic or approval."""
import hashlib
import json
import re
from pathlib import Path

CASES = {
    "fv30b-17": "31de70b311f6c97c44f2642ca08591462a81de3722defd432e4b92a00743d5c2",
    "fv30c-01": "3e0e7bc23158a61b17af064626d9d694e9068c7b8f46541d44bb0927e4af0102",
    "fv30c-02": "38d0be98575b4d650ee74f8deb4df39abf27a488b74d27af0efc4de9686b672e",
    "fv30c-07": "9f6beae241a30d6971b271500d9915e440453373e46256d0e0500f6a36cda7fd",
}
QUEUE_SHA = "58663ee27472e4127c5bfbeb615d284a68baa7e2f71692f97f2f1c2d7b2c990b"
MATRIX_SHA = "7948ba33eadb3f7ba16f0d323b46e7b894091ffd0516e58b4cf8f6c4ad38ac96"


def one(root, name):
    found = list(Path(root).rglob(name))
    assert len(found) == 1, (root, name)
    data = found[0].read_bytes()
    assert 0 < len(data) <= 4_000_000
    return data


def sha(data):
    return hashlib.sha256(data).hexdigest()


def producer_digest(hid):
    return sha(("provider-binding:" + sha(("app.tsuzuki.mangaall\0en\0" + hid).encode())).encode())


# Independent publisher references: corroborate the work, not a provider HID or release.
BIBLIOGRAPHY = {
    "fv30a-10": {
        "nativeTitle": "やはり俺の青春ラブコメはまちがっている。@comic",
        "englishTitle": "My Youth Romantic Comedy Is Wrong, As I Expected @ comic",
        "englishCreator": "Wataru Watari / Naomichi Io",
        "editionFormat": "MANGA",
        "sources": ["https://yenpress.com/series/my-youth-romantic-comedy-is-wrong-as-i-expected-comic-manga"],
    },
    "fv30b-17": {
        "nativeTitle": "ラブ★コン", "nativeCreator": "中原アヤ",
        "englishTitle": "Love★Com", "englishCreator": "Aya Nakahara",
        "sources": [
            "https://betsuma.shueisha.co.jp/memories/series/author/nakahara/lovecom.html",
            "https://www.viz.com/love-com",
            "https://www.viz.com/vizmanga/chapters/love-com",
        ],
    },
    "fv30c-01": {
        "englishTitle": "No Game No Life",
        "englishCreator": "Yuu Kamiya / Mashiro Hiiragi",
        "englishPublisher": "Seven Seas Entertainment",
        "editionFormat": "MANGA",
        "sources": [
            "https://sevenseasentertainment.com/series/no-game-no-life/",
            "https://sevenseasentertainment.com/books/no-game-no-life-vol-1/",
        ],
    },
    "fv30c-02": {
        "englishTitle": "Log Horizon",
        "englishCreator": "Mamare Touno / Kazuhiro Hara",
        "englishPublisher": "Yen Press",
        "editionFormat": "MANGA",
        "sources": [
            "https://yenpress.com/series/log-horizon-manga",
            "https://yenpress.com/titles/9780316383066-log-horizon-vol-1-manga",
        ],
    },
    "fv30c-07": {
        "englishTitle": "Bungo Stray Dogs",
        "englishCreator": "Kafka Asagiri / Sango Harukawa",
        "englishPublisher": "Yen Press",
        "editionFormat": "MANGA",
        "sources": [
            "https://yenpress.com/series/bungo-stray-dogs",
            "https://yenpress.com/titles/9780316554701-bungo-stray-dogs-vol-1",
        ],
    },
    "fv30c-14": {
        "nativeTitle": "エア・ギア", "nativeCreator": "大暮維人",
        "englishTitle": "Air Gear", "englishCreator": "Oh!Great",
        "sources": [
            "https://www.kodansha.co.jp/comic/products/0000011641",
            "https://kodansha.us/series/air-gear/",
        ],
    },
    "mk30-27": {
        "nativeTitle": "내 ID는 강남미인!", "nativeCreator": "기맹기",
        "englishPublisher": "WEBTOON (NAVER WEBTOON)",
        "englishTitle": "My ID is Gangnam Beauty!", "englishCreator": "Maenggi Ki",
        "sources": [
            "https://series.naver.com/comic/detail.series?productNo=2250367",
            "https://www.kmas.or.kr/archive/comics/2017024535",
            "https://www.webtoons.com/en/drama/my-id-is-gangnam-beauty/list?title_no=3064",
        ],
    },
}
ALTERNATE_SOURCE_AVAILABILITY = {
    "mk30-27": {
        "webtoonEnglish": {
            "platform": "WEBTOON",
            "language": "en",
            "seriesStatus": "COMPLETED",
            "publicBrowserEpisodeCount": 9,
            "episodeOneListed": True,
            "additionalEpisodesPrompt": "APP_REQUIRED",
            "fullSeriesCoverage": "NOT_PROVEN_IN_BROWSER",
            "readerPagesDecoded": False,
            "providerIntegration": "NOT_IMPLEMENTED",
            "url": "https://www.webtoons.com/en/drama/my-id-is-gangnam-beauty/list?title_no=3064",
        },
        "naverOriginal": {
            "platform": "NAVER SERIES",
            "language": "ko",
            "seriesStatus": "COMPLETED",
            "totalEpisodes": 87,
            "freeEpisodes": 11,
            "accessModel": "FREE_PREVIEW_AND_PAID_RENTAL_OR_PURCHASE",
            "providerIntegration": "NOT_IMPLEMENTED",
            "url": "https://series.naver.com/comic/detail.series?productNo=2250367",
        },
        "authority": "OFFICIAL_PLATFORM_EVIDENCE_ONLY",
        "providerBinding": "NONE",
        "readerAcceptance": "NOT_RUN",
    },
}

AIR_CAPTURE_SHA = "1cbdd8218cb3b38110cf35dc39da2cc3637a9e2fbe9ebbd419aeaa2ccc1929ec"
assert {"fv30b-17", "fv30c-01", "fv30c-02", "fv30c-07"} <= BIBLIOGRAPHY.keys()


def release_evidence(release):
    # Old captures did not serialize rawNumber, scanlationGroup or releaseDateMillis.
    # Missing fields are not zeros, inferred ordinals, or proof of identical releases.
    return dict(
        releaseIdDigest=sha(release["id"].encode()),
        label=release["label"],
        title=release.get("title"),
        volume=release.get("volume"),
        reportedLanguage=release.get("reportedLanguage"),
        rawNumber=release.get("rawNumber"),
        scanlationGroup=release.get("scanlationGroup"),
        releaseDateMillis=release.get("releaseDateMillis"),
        canonicalAssignment="NOT_EXECUTED",
    )


def audit_air_gear():
    root = Path("inputs/air-gear")
    raw = one(root, "capture.json")
    request_raw = one(root, "request.json")
    capture = json.loads(raw)
    request = json.loads(request_raw)
    receipt = json.loads(one(root, "receipt.json"))
    assert sha(raw) == AIR_CAPTURE_SHA == receipt["captureSha256"]
    assert capture["requestSha256"] == sha(request_raw)
    assert capture["caseId"] == request["caseId"] == receipt["caseId"] == "fv30c-14"
    assert capture["packageSha256"] == receipt["packageSha256"]
    assert receipt["oracleStatus"] == "UNREVIEWED"
    assert receipt["chapterCanonical"] == receipt["reader"] == "NOT_EXECUTED"
    inventories = capture["inventories"]
    assert len(inventories) == 2
    dex = next(x for x in inventories if x["hid"] == "mangadex:15b458ec-71fc-40b0-af60-656d0904490e")
    dot = next(x for x in inventories if x["hid"] == "mangadot:727")
    assert all(x["facet"] == "en" and x["provider"] == "app.tsuzuki.mangaall" for x in inventories)
    assert dex["stop"] == "TERMINAL" and len(dex["releases"]) == 3
    assert len({x["id"] for x in dex["releases"]}) == 3
    assert sorted(x["rawNumber"] for x in dex["releases"]) == [1, 2, 3]
    assert dot["stop"] == "SOURCE_FAILURE" and not dot["releases"]
    assert receipt["snapshotFailures"] == [dict(operation="START", stage="TRANSPORT", failure="HOST_SERVICE")]
    assert not receipt["snapshotFailureOverflow"]
    chapter_one = [release_evidence(x) for x in dex["releases"] if x["rawNumber"] == 1]
    assert len(chapter_one) == 1
    return dict(
        captureSha256=AIR_CAPTURE_SHA,
        source="MANGADEX",
        hid=dex["hid"],
        inventoryStop=dex["stop"],
        releaseCount=len(dex["releases"]),
        chapterOneCandidates=chapter_one,
        mangaDotFailure=dot["failure"],
        snapshotFailures=receipt["snapshotFailures"],
        nextAction="REVIEW_EXACT_WORK_AND_CHAPTER_BEFORE_READER",
    )



def audit_historical_reader(case, row, inventories):
    # The old Reader receipts identify a binding and ordinal, not a release ID.
    # A shared HID or equal count never proves which release was decoded.
    cohort, index = case.split("-")
    index = int(index)
    raw = one(Path("inputs/reader") / cohort, "verdict.json")
    doc = json.loads(raw)
    assert row["provenance"]["receiptSha256"] == sha(raw)
    assert row["provenance"]["run"] == 46164646793
    assert row["provenance"]["artifact"] == (15271935229 if cohort == "fv30b" else 15270899455)
    assert doc["schemaVersion"] == 1 and doc["cohort"] == cohort
    assert doc["scope"] == "EXPLICIT_HID_READER_DIAGNOSTIC_NOT_EDITION_GATE"
    assert doc["restartObserved"] is True and doc["originalLanguage"] == "ja"
    assert doc["readerUI"] == "NOT_TESTED" and doc["inventory"] == "NOT_PROVEN"
    collect, restore = doc["collect"], doc["restore"]
    choices = [x for x in collect["explicitChoices"] if x["index"] == index]
    assert len(choices) == 1
    choice = choices[0]
    assert choice["hids"] == row["declaredHids"] and choice["rivals"] == row["rivals"]
    old = [dict(source=x["source"], hidDigest=x["hid"], outcome=x["outcome"],
                pages=x["pages"], observations=x["observations"], mapped=x["mapped"])
           for x in collect["hidInventory"] if x["index"] == index]
    options = [dict(source=x["source"], hidDigest=x["hid"], ordinal=x["ordinal"], outcome=x["outcome"])
               for x in restore["explicitReads"] if x["index"] == index]
    assert old == row["inventories"] and options == row["explicitOptions"]
    assert len(options) == choice["options"]
    assert sorted(x["ordinal"] for x in options) == list(range(1, len(options) + 1))
    assert len({x["hidDigest"] for x in old}) == len(old)
    assert all(x["outcome"] in ("FIRST_PAGE_DECODED", "PREPARATION_FAILED") for x in options)
    assert sum(x["outcome"] == "FIRST_PAGE_DECODED" for x in options) == row["decoded"]
    old_by_hid = {x["hidDigest"]: x for x in old}
    current_by_hid = {producer_digest(x["hid"]): x for x in inventories}
    expected = set(old_by_hid) | {x["hidDigest"] for x in options}
    assert set(current_by_hid) <= expected
    result = []
    for digest in sorted(expected):
        prior = old_by_hid.get(digest)
        current = current_by_hid.get(digest)
        reads = [x for x in options if x["hidDigest"] == digest]
        sources = {x["source"] for x in reads}
        if prior:
            sources.add(prior["source"])
        if current:
            sources.add(current["hid"].split(":", 1)[0])
        assert len(sources) == 1
        source = sources.pop()
        if current is None:
            state = "NOT_REOBSERVED"
        elif current["stop"] != "TERMINAL":
            state = "INCOMPLETE_REOBSERVATION"
        elif prior is None:
            state = "TERMINAL_NO_PRIOR_INVENTORY"
        elif len(current["releases"]) == prior["observations"]:
            state = "TERMINAL_EQUAL_COUNT_NOT_RELEASE_IDENTITY"
        else:
            state = "TERMINAL_CHANGED_COUNT"
        result.append(dict(hidDigest=digest, source=source, historicalInventory=prior,
                           historicalReaderOptions=reads, currentObservation=state,
                           currentReleaseCount=len(current["releases"]) if current else None,
                           releaseCorrelation="UNAVAILABLE_OLD_RECEIPT_HAS_NO_RELEASE_ID",
                           canonicalPromotion=False))
    return dict(historicalReceiptSha256=sha(raw), restartObserved=True,
                decoded=row["decoded"], options=len(options), hids=result,
                releaseCorrelation="NOT_PROVEN", editorialIdentity="UNREVIEWED")



def audit_mk27():
    # This independently pinned report joins the initial/repeated Android
    # inventory and wire observations. A 403 is not a zero chapter count.
    raw = one("inputs/mk27", "report.json")
    report = json.loads(raw)
    assert report["caseId"] == "mk30-27"
    assert report["initialSha256"] == "57f37d1d6750d6001f2a784e06315d0845e6e93d95321e49e09c29282d39bcde"
    assert report["repeatSha256"] == "c5f02fc194bb85a5ab1d5a703d13047e0a9535cc316b27904a7dbe200bc1b654"
    assert report["wireSha256"] == "75c58ecdbf8ce7e1fbe220abd9c1ef16c839d0396807798567229a4677d01ad7"
    assert report["chapterCanonical"] == report["reader"] == "NOT_EXECUTED"
    assert report["oracleStatus"] == "UNREVIEWED"
    assert report["nextAction"] == "ALTERNATE_SOURCE_OR_NEW_EVIDENCE"
    sources = {x["hid"].split(":", 1)[0]: x for x in report["sources"]}
    assert len(report["sources"]) == len(sources) == 2
    dex, dot = sources["mangadex"], sources["mangadot"]
    assert dex["hid"] == "mangadex:eb22200f-2167-4dbe-8e4e-3f2966437771"
    assert dex["diagnosis"] == "EMPTY_UNDER_ALLOWED_RATINGS_CONFIRMED"
    assert dex["firstStop"] == dex["repeatStop"] == "TERMINAL"
    assert dex["androidFailure"] is None
    assert dex["wire"] == [
        dict(endpoint="WORK_DETAIL", status="HTTP200", total=None),
        dict(endpoint="EXACT_EN_FILTER", status="HTTP200", total=0),
        dict(endpoint="LANGUAGE_SAMPLE", status="HTTP200", total=0),
    ]
    assert dot["hid"] == "mangadot:5839"
    assert dot["diagnosis"] == "ACQUISITION_BLOCKED_IN_WIRE_ENVIRONMENT"
    assert dot["firstStop"] == dot["repeatStop"] == "SOURCE_FAILURE"
    assert dot["androidFailure"]["code"] == "HOST_ERROR"
    assert dot["androidFailure"]["httpStatus"] is None
    assert dot["wire"] == [dict(endpoint="CHAPTER_LIST_EN", status="HTTP403", total=None)]
    return dict(reportSha256=sha(raw), historicalRun=46417723219,
                sources=report["sources"], chapterCanonical="NOT_EXECUTED",
                reader="NOT_EXECUTED", nextAction=report["nextAction"],
                authorization="NOT_ESTABLISHED")



def correlate_delivery(rows, air):
    raw = one("inputs/delivery", "delivery-report.json")
    report = json.loads(raw)
    assert report["pageRequests"] == report["externalUrlRequests"] == report["canonicalPromotions"] == 0
    assert report["reader"] == "NOT_EXECUTED"
    lovely = next(r for r in rows if r["caseId"] == "fv30b-17")
    air_row = next(r for r in rows if r["caseId"] == "fv30c-14")
    expected = {
        "fv30b-17": (CASES["fv30b-17"], lovely["inventories"][0]["chapterOneReleaseEvidence"]),
        "fv30c-14": (air["captureSha256"], air["chapterOneCandidates"]),
    }
    observations = report["rows"]
    assert len(observations) == 3
    assert len({(x["case"], x["releaseIdDigest"]) for x in observations}) == 3
    for record in (lovely, air_row):
        case = record["caseId"]
        digest, candidates = expected[case]
        matches = [x for x in observations if x["case"] == case]
        assert {x["releaseIdDigest"] for x in matches} == {x["releaseIdDigest"] for x in candidates}
        assert all(x["captureSha256"] == digest and x["httpStatus"] == 200 for x in matches)
        assert all(x["state"] in {"NO_EXTERNAL_URL_OBSERVED", "EXTERNAL_DELIVERY_ONLY"} for x in matches)
        record["exactDeliveryEvidence"] = dict(
            reportSha256=sha(raw), run=46740465177, rows=matches,
            reader="NOT_EXECUTED", historicalReaderOrdinalCorrelation="NOT_PROVEN",
        )
        external = sum(x["state"] == "EXTERNAL_DELIVERY_ONLY" for x in matches)
        assert external == 1
        record["nextDiagnosticAction"] = (
            "REVIEW_REMAINING_DIRECT_DELIVERY_CANDIDATE" if len(matches) > external
            else "ALTERNATE_AUTHORIZED_SOURCE_OR_NEW_EVIDENCE"
        )
    return rows


def reconcile_language_facets(rows):
    # The report was independently captured from the official MangaDex API.
    # Its artifact and run are pinned by CI. No fresh source requests here.
    raw = one("inputs/facets", "facet-report.json")
    doc = json.loads(raw)
    assert doc["source"] == "MANGADEX_OFFICIAL_API" and doc["ratings"] == ["safe"]
    assert doc["facets"] == ["pt-br", "pt", "es"]
    assert doc["mangaDotRequests"] == doc["imageRequests"] == doc["externalUrlRequests"] == doc["canonicalPromotions"] == 0
    assert doc["requests"] == 21 and doc["stopReason"] is None
    expected = {
        "fv30a-10": "mangadex:23b51846-bec4-41e4-a9a2-a034064d01eb",
        "fv30a-28": "mangadex:e499ff53-68d3-4c1a-8dbf-3cea42fca501",
        "fv30c-26": "mangadex:52ed62f8-2baf-4d7d-8948-dad4041fbab6",
        "mk30-25": "mangadex:06393a20-e247-4e4d-9f12-2a160f464f87",
        "mk30-26": "mangadex:b2df3b97-06b4-4544-8ec3-79bc41dfa03b",
        "mk30-27": "mangadex:eb22200f-2167-4dbe-8e4e-3f2966437771",
        "mk30-28": "mangadex:922d3987-3cb9-4c42-a510-db10795cafc0",
    }
    by_pair = {(x["caseId"], x["facet"]): x for x in doc["rows"]}
    assert len(doc["rows"]) == len(by_pair) == 21
    assert set(by_pair) == {(case, facet) for case in expected for facet in doc["facets"]}
    positive = []
    for row in rows:
        case = row["caseId"]
        if case not in expected:
            continue
        facets = [by_pair[case, facet] for facet in doc["facets"]]
        for item in facets:
            assert item["hid"] == expected[case]
            assert item["state"] == "TERMINAL"
            assert item["observed"] == item["reportedTotal"]
            assert 0 <= item["chapterOne"] <= item["numbered"] <= item["observed"]
            assert item["oracleStatus"] == "UNREVIEWED"
            assert item["reader"] == "NOT_EXECUTED" and item["canonicalPromotion"] is False
            assert len(set(item["chapterOneReleaseDigests"])) == item["chapterOne"]
            assert all(re.fullmatch(r"[0-9a-f]{64}", d) for d in item["chapterOneReleaseDigests"])
            assert sum(item["chapterOneDelivery"].values()) == item["chapterOne"]
            if item["chapterOne"]:
                positive.append((case, item["facet"]))
                assert item["finding"] == "CHAPTER_ONE_METADATA_OBSERVED"
            else:
                assert item["observed"] == 0 and item["finding"] == "NO_ROWS_FOR_EXACT_FACET"
        row["mangaDexAdditionalFacetEvidence"] = dict(
            provenanceRun=46774002920, reportSha256=sha(raw),
            ratingFilter=["safe"], inventoryScope="EXACT_HID_AND_FACET",
            facets=facets, reader="NOT_EXECUTED",
            nextAction=("EXACT_ANDROID_FACET_CAPTURE" if any(x["chapterOne"] for x in facets)
                        else "ALTERNATE_AUTHORIZED_SOURCE_OR_NEW_EVIDENCE"))
    assert positive == [("fv30a-10", "pt-br")]
    recovered = by_pair["fv30a-10", "pt-br"]
    assert recovered["chapterOneReleaseDigests"] == [
        "bb9f149b05def04d672cb08e7b4aeec661a754079d78b688b90cb5513f58fe83"]
    assert recovered["chapterOneDelivery"] == {"NO_EXTERNAL_URL_OBSERVED": 1}
    print("PENDING_FACET_REPLAY|works=7|facets=21|terminal=21|chapter_one_pairs=1|promotions=0")
    return rows


def main():
    raw_queue = one("inputs/queue", "queue.json")
    assert sha(raw_queue) == QUEUE_SHA
    queue = json.loads(raw_queue)
    assert (queue["historicalVerified"], queue["eligible"]) == (99, 112)
    pending = {r["caseId"]: r for r in queue["pending"]}
    assert len(pending) == len(queue["pending"]) == 13
    assert all(r["oracleStatus"] == "UNREVIEWED" and r["canonicalPromotion"] is False for r in pending.values())
    # The reconciliation artifact also includes the original input reports.
    # Only the top-level generated report is the audited output.
    audit_raw = Path("inputs/eight/report.json").read_bytes()
    assert 0 < len(audit_raw) <= 4_000_000
    audit = json.loads(audit_raw)
    assert audit["baseline"] == dict(historicalVerified=99, eligible=112, pending=13)
    assert audit["auditNetworkRequests"] == audit["newCanonicalPromotions"] == 0
    eight = {r["caseId"]: r for r in audit["auditedCases"]}
    assert len(eight) == len(audit["auditedCases"]) == 8
    assert set(eight) == {k for k, r in pending.items() if r["nextAction"] == "REVIEW_PRIOR_FAILURE_RECEIPTS"}
    assert not set(CASES) & set(eight)
    assert set(pending) - set(CASES) - set(eight) == {"mk30-27"}
    air = audit_air_gear()
    mk27 = audit_mk27()
    assert set(ALTERNATE_SOURCE_AVAILABILITY) == {"mk30-27"}
    availability = ALTERNATE_SOURCE_AVAILABILITY["mk30-27"]
    assert availability["webtoonEnglish"]["publicBrowserEpisodeCount"] == 9
    assert availability["webtoonEnglish"]["fullSeriesCoverage"] == "NOT_PROVEN_IN_BROWSER"
    assert availability["naverOriginal"]["totalEpisodes"] == 87
    assert availability["naverOriginal"]["freeEpisodes"] == 11
    rows = []
    for case, row in sorted(pending.items()):
        record = dict(caseId=case, title=row["title"], historicalNextAction=row["nextAction"],
                      oracleStatus="UNREVIEWED", canonicalPromotion=False)
        if case in BIBLIOGRAPHY:
            record["externalBibliography"] = BIBLIOGRAPHY[case]
            record["bibliographyScope"] = "WORK_ONLY_NOT_PROVIDER_BINDING"
        if case in eight:
            prior = eight[case]
            assert prior["title"] == row["title"] and prior["promotion"] is False
            record.update(evidenceClass="EIGHT_CASE_RECONCILIATION",
                          interpretation=prior["interpretation"], sourceWire=prior["sourceWire"],
                          historicalReaderGateVerified=prior["historicalReceipt"]["readerGateVerified"])
            if case == "fv30c-14":
                record["exactChapterCandidateEvidence"] = air
        elif case in CASES:
            root = Path("inputs/editorial") / case
            raw = one(root, "capture.json")
            capture = json.loads(raw)
            reqraw = one(root, "request.json")
            request = json.loads(reqraw)
            receipt = json.loads(one(root, "receipt.json"))
            assert sha(raw) == CASES[case] == receipt["captureSha256"]
            assert capture["caseId"] == receipt["caseId"] == request["caseId"] == case
            assert sha(reqraw) == capture["requestSha256"]
            assert receipt["queueSha256"] == QUEUE_SHA and receipt["matrixSha256"] == MATRIX_SHA
            assert capture["packageSha256"] == receipt["packageSha256"]
            assert receipt["oracleStatus"] == "UNREVIEWED"
            assert receipt["chapterCanonical"] == receipt["reader"] == "NOT_EXECUTED"
            discovery = capture["discovery"]
            assert discovery["provider"] == "app.tsuzuki.mangaall" and discovery["language"] == "en"
            assert discovery["queries"] == request["queries"]
            expected = {x["hidDigest"] for x in row["inventories"] + row["explicitOptions"]}
            assert expected == set(request["expectedDigests"])
            recovered = set(capture["recoveredDigests"])
            missing = set(capture["missingDigests"])
            assert recovered <= expected and missing == expected - recovered
            assert receipt["expected"] == len(expected) and receipt["recovered"] == len(recovered)
            candidates = {x["hid"] for x in discovery["candidates"]}
            inventories = capture["inventories"]
            assert len(inventories) == len(recovered)
            assert {producer_digest(x["hid"]) for x in inventories} == recovered
            assert all(x["hid"] in candidates and x["facet"] == "en" for x in inventories)
            assert [dict(hidDigest=producer_digest(x["hid"]),stop=x["stop"],releases=len(x["releases"]))
                    for x in inventories] == receipt["inventories"]
            historical_reader = audit_historical_reader(case, row, inventories)
            summaries = []
            for inv in inventories:
                releases = inv["releases"]
                assert len({x["id"] for x in releases}) == len(releases)
                # Only literal label candidates, not normalized/canonical chapter assignment.
                chapter_one = [x for x in releases if re.match(r"^Ch\. 1(?:\s|$)", x["label"])]
                labels = [x["label"] for x in chapter_one]
                summaries.append(dict(hid=inv["hid"], stop=inv["stop"], releases=len(releases),
                                      chapterOneLabelCandidates=labels,
                                      chapterOneReleaseEvidence=[release_evidence(x) for x in chapter_one],
                                      failure=inv.get("failure")))
            record.update(evidenceClass="EDITORIAL_CAPTURE", expectedHistoricalHids=len(expected),
                          recoveredHistoricalHids=len(recovered), missingHistoricalHids=len(missing),
                          discoveryStop=discovery["stop"], inventories=summaries,
                          historicalReaderEvidence=historical_reader)
        else:
            record.update(evidenceClass="ALTERNATE_SOURCE_TRIAGE",
                          interpretation="MangaDex terminal empty under allowed filters; MangaDot wire refusal and uncorrelated Android Host error.",
                          alternateSourceEvidence=mk27,
                          alternateSourceAvailability=ALTERNATE_SOURCE_AVAILABILITY[case])
        rows.append(record)
    correlate_delivery(rows, air)
    reconcile_language_facets(rows)
    for record in rows:
        print("PENDING_MATRIX|" + json.dumps(record, ensure_ascii=False, separators=(",", ":")))
    lovely = next(r for r in rows if r["caseId"] == "fv30b-17")
    lovely_candidates = lovely["inventories"][0]["chapterOneReleaseEvidence"]
    assert len(lovely_candidates) == 2
    assert len({x["releaseIdDigest"] for x in lovely_candidates}) == 2
    assert all(x["canonicalAssignment"] == "NOT_EXECUTED" for x in lovely_candidates)
    assert len(rows) == 13 and all(not r["canonicalPromotion"] for r in rows)
    assert sum(r.get("expectedHistoricalHids", 0) for r in rows) == 10
    assert sum(r.get("recoveredHistoricalHids", 0) for r in rows) == 4
    assert sum(x["releases"] for r in rows for x in r.get("inventories", [])) == 74
    reader = [r["historicalReaderEvidence"] for r in rows if "historicalReaderEvidence" in r]
    assert len(reader) == 4 and sum(r["options"] for r in reader) == 16
    assert sum(r["decoded"] for r in reader) == 15
    assert sum(len(r["hids"]) for r in reader) == 10
    assert all(r["releaseCorrelation"] == "NOT_PROVEN" for r in reader)
    print("HISTORICAL_READER_SUMMARY|works=4|options=16|decoded=15|hids=10|release_correlations=0")
    Path("report.json").write_text(json.dumps(dict(baseline=99, eligible=112, cases=rows,
        auditNetworkRequests=0, newCanonicalPromotions=0), indent=2, ensure_ascii=False)+"\n")
    print("PENDING_MATRIX_SUMMARY|cases=13|eight=8|editorial=4|alternate_source=1|promotions=0")


if __name__ == "__main__":
    main()
