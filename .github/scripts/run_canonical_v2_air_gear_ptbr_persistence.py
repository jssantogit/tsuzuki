#!/usr/bin/env python3
"""Nonshipping Air Gear PT-BR exact 358-chapter SQLite/restart/Reader first-page gate."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import unittest
from tempfile import TemporaryDirectory
from unittest.mock import patch

from run_mangaall_frozen30_canonical_persistence import (
    APP, RUNNER, TEST, adb, parse_phase, parse_reader, collect_diagnostics,
    collect_acquisition, collect_lookup_failures, collect_option_rejections,
    collect_reader_failures, collect_required_credits, collect_catalog_search_failures,
    collect_catalog_verdicts,
    collect_evidence_ranges, collect_ranges, exact_mangadex_isolation,
    reject_incomplete_exact_source_rows, write_exact_collect_diagnostics,
    exact_provider_access_stop_observed,
)

CASE="fv30c-14"
COHORT="fv30c"
INDEX=14
SHARD=1
INDICES=frozenset((INDEX,))
FACET="pt-br"
OWNER="kitsu"
OWNER_ID="189"
HID="mangadex:15b458ec-71fc-40b0-af60-656d0904490e"
RELEASE="95039a93b87c406bab65c3fe325299e00b1512d779e70f43450786eca6f64b5a"
COUNT=358
MAPPED=358
PAGES=4
ASSETS=Path("app/src/androidTest/assets")
OUT=Path("air-gear-ptbr-persistence")
PACKAGE_SHA="f8e5940edfe7b365c5ff7804225f851d9e8ca9bd900f884b3de1c01868b2d9cd"


def sha(data):
    return hashlib.sha256(data).hexdigest()


def encode(obj):
    return (json.dumps(obj,ensure_ascii=False,indent=2)+"\n").encode()


def one(root,filename):
    matches=list(Path(root).rglob(filename))
    assert len(matches)==1,(str(root),filename,len(matches))
    raw=matches[0].read_bytes()
    assert 0<len(raw)<=4_000_000
    return raw


HID_DIGEST=sha(("provider-binding:"+sha(
    ("app.tsuzuki.mangaall\0"+FACET+"\0"+HID).encode()
)).encode())
OWNER_DIGEST=sha(f"{OWNER}:{OWNER_ID}".encode())


def check_evidence(metadata,ptbr,lock,plan,receipts):
    work=metadata["work"]
    assert metadata["caseId"]==CASE and work["hid"]==HID
    assert work["originalLanguage"]=="ja"
    assert work["links"]=={"mal":"74","kt":"189","al":"30074","mu":"xgxh48h"}
    assert {(c["role"],c["name"]) for c in work["credits"]}=={
        ("AUTHOR","Oogure Ito (Oh!great)"),("ARTIST","Oogure Ito (Oh!great)")}
    en=metadata["facets"]["en"]
    assert en["state"]=="TERMINAL" and en["total"]==3
    assert len(en["chapterOneCandidates"])==1
    assert all(r["externalUrlObserved"] and r["pages"]==0 for r in en["releases"])
    assert ptbr["hid"]==HID and ptbr["facet"]==FACET
    assert ptbr["reportedTotal"]==ptbr["observed"]==COUNT
    assert ptbr["pagesFetched"]==PAGES and ptbr["terminal"] is True and ptbr["stopReason"] is None
    assert ptbr["chapterOne"]==1 and len(ptbr["chapterOneCandidates"])==1
    chapter,=ptbr["chapterOneCandidates"]
    assert chapter["releaseDigest"]==RELEASE and chapter["chapter"]=="1"
    assert chapter["title"]=="Trick 1" and chapter["volume"]=="1"
    assert chapter["pages"]==62 and chapter["externalUrlObserved"] is False
    assert ptbr["externalUrlObservations"]==0 and ptbr["internalPageCandidates"]==COUNT
    assert ptbr["canonicalPromotion"] is False
    assert lock["cohort"]=="CANONICAL_DIAGNOSTIC_fv30c"
    assert [r["index"] for r in lock["works"]]==list(range(1,31))
    assert lock["works"][INDEX-1]==dict(index=INDEX,title="Air Gear",format="manga",
                                           originalLanguage="ja",catalog="shikimori")
    assert plan["scope"]=="HISTORICAL_CANDIDATE_READING_DIAGNOSTIC"
    assert plan["corpusSha256"]==receipts["corpusSha256"]
    assert [r["index"] for r in plan["works"]]==list(range(1,31))
    assert [r["index"] for r in receipts["works"]]==list(range(1,31))
    candidate,=[r for r in plan["works"] if r["index"]==INDEX]
    receipt,=[r for r in receipts["works"] if r["index"]==INDEX]
    assert candidate["eligible"] is True and candidate["catalog"]=="shikimori"
    assert candidate["query"]=="Air Gear"
    assert receipt["catalog"]=="shikimori" and receipt.get("identityDigest")
    assert receipt["creatorDigests"]==candidate["creatorDigests"]
    return candidate,receipt


def collect_inventory_evidence(log,indices):
    pattern=re.compile(
        r"MANGAALL_HID_INVENTORY\|index=([1-9][0-9]?)\|source=(mangadex|mangadot)"
        r"\|hid=([0-9a-f]{64})\|outcome=([A-Z_0-9]+)\|sourceOutcome=([A-Z_0-9]+)\|pages=(\d+)"
        r"\|observations=(\d+)\|mapped=(\d+)\|storedComplete=([01])"
        r"\|unmappedNumberless=(\d+)\|unmappedNumbered=(\d+)\|chapterOneReleaseDigests=([0-9a-f,]*)(?=\s|$)"
    )
    matches=list(pattern.finditer(log))
    count=log.count("MANGAALL_HID_INVENTORY|")
    if count==0:
        return dict(status="NOT_OBSERVED",rows=[])
    if count!=len(matches):
        return dict(status="INVALID",rows=[])
    rows={}
    for m in matches:
        idx,source,hid,outcome,source_outcome,pages,observations,mapped,stored_complete,unmapped_numberless,unmapped_numbered,digests=m.groups()
        idx=int(idx)
        ds=digests.split(",") if digests else []
        if idx not in set(indices) or (idx,source,hid) in rows or len(ds)!=len(set(ds)):
            return dict(status="INVALID",rows=[])
        page_count,observation_count,mapped_count,stored_value,numberless_count,numbered_count=map(
            int,(pages,observations,mapped,stored_complete,unmapped_numberless,unmapped_numbered))
        if (mapped_count>observation_count or min(page_count,observation_count,mapped_count,
            numberless_count,numbered_count)<0 or
            numberless_count+numbered_count!=observation_count-mapped_count):
            return dict(status="INVALID",rows=[])
        rows[(idx,source,hid)]=dict(index=idx,source=source,hidDigest=hid,outcome=outcome,
            sourceOutcome=source_outcome,pages=page_count,observations=observation_count,
            mapped=mapped_count,storedComplete=bool(stored_value),
            unmappedNumberless=numberless_count,unmappedNumbered=numbered_count,
            chapterOneReleaseDigests=ds)
    return dict(status="VALID",rows=[rows[k] for k in sorted(rows)])


def collect_release_evidence(log,inventory,reader_outcomes,restore_outcomes):
    pattern=re.compile(
        r"MANGAALL_READER_RELEASE\|index=([1-9][0-9]?)\|source=(mangadex|mangadot)"
        r"\|hid=([0-9a-f]{64})\|release=([0-9a-f]{64})(?=\s|$)"
    )
    matches=list(pattern.finditer(log))
    count=log.count("MANGAALL_READER_RELEASE|")
    if count!=len(matches) or count==0 or inventory.get("status")!="VALID":
        return dict(status="INVALID" if count else "NOT_OBSERVED",rows=[])
    rows=[]
    for m in matches:
        idx,source,hid,release=m.groups()
        idx=int(idx)
        if idx!=INDEX or reader_outcomes.get(idx)!="FIRST_PAGE_DECODED" or restore_outcomes.get(idx)!="RESTORED":
            return dict(status="INVALID",rows=[])
        candidates=[r for r in inventory["rows"] if r["index"]==idx and r["source"]==source and r["hidDigest"]==hid]
        if len(candidates)!=1:
            return dict(status="MISMATCH",rows=[])
        exact=inventory_supports_chapter_one(candidates[0]) and release in candidates[0]["chapterOneReleaseDigests"]
        rows.append(dict(index=idx,source=source,hidDigest=hid,releaseIdDigest=release,
                         outcome="FIRST_PAGE_DECODED",inventoryMatch="EXACT" if exact else "MISMATCH"))
    return dict(status="CORRELATED" if len(rows)==1 and rows[0]["inventoryMatch"]=="EXACT" else "MISMATCH",rows=rows)


def inventory_supports_chapter_one(row):
    return (row.get("sourceOutcome")=="TERMINAL_OBSERVED"
        and row.get("outcome")=="TERMINAL_MAPPED"
        and row.get("storedComplete") is True
        and row.get("unmappedNumberless")==0 and row.get("unmappedNumbered")==0)


def exact_inventory(inventory):
    rows=inventory.get("rows",[])
    if inventory.get("status")!="VALID" or len(rows)!=1:
        return False
    row=rows[0]
    return (row.get("index")==INDEX and row.get("source")=="mangadex"
        and row.get("hidDigest")==HID_DIGEST and inventory_supports_chapter_one(row)
        and row.get("pages")==PAGES and row.get("observations")==COUNT
        and row.get("mapped")==MAPPED and row.get("chapterOneReleaseDigests")==[RELEASE])


def stage():
    metadata=json.loads(one("inputs/metadata","air-gear-release-metadata.json"))
    ptbr=json.loads(one("inputs/ptbr","air-gear-ptbr-chapter1.json"))
    lock_raw,plan_raw,receipt_raw=(
        one("inputs/plan",f"mangaall-{COHORT}-reading-{name}.json")
        for name in ("lock","plan","receipts")
    )
    lock,plan,receipts=map(json.loads,(lock_raw,plan_raw,receipt_raw))
    candidate,old_receipt=check_evidence(metadata,ptbr,lock,plan,receipts)
    candidate=dict(candidate)
    candidate["catalog"]=OWNER
    # The fixed cohort's creator digests are retained; only the diagnostic
    # catalog namespace is replaced by the explicit MangaDex Kitsu crosswalk.
    receipt=dict(index=INDEX,catalog=OWNER,identityDigest=OWNER_DIGEST,
                 creatorDigests=candidate["creatorDigests"])
    plan["works"]=[candidate if r["index"]==INDEX else dict(index=r["index"],eligible=False)
                   for r in plan["works"]]
    receipts["works"]=[receipt if r["index"]==INDEX else dict(index=r["index"])
                       for r in receipts["works"]]
    new_plan=encode(plan)
    receipts["planSha256"]=sha(new_plan)
    ASSETS.mkdir(parents=True,exist_ok=True)
    for name,raw in (("lock",lock_raw),("plan",new_plan),("receipts",encode(receipts))):
        (ASSETS/f"mangaall-{COHORT}-reading-{name}.json").write_bytes(raw)
    package=one("inputs/package","mangaall-fv30-ja-unsigned-research.zip")
    assert sha(package)==PACKAGE_SHA
    (ASSETS/"mangaall-fv30-ja-unsigned-research.zip").write_bytes(package)
    OUT.mkdir(exist_ok=True)
    preflight=dict(caseId=CASE,facet=FACET,catalog=OWNER,ownerId=OWNER_ID,
        ownerEvidence="MANGADEX_DECLARED_KITSU_LINK_PENDING_LIVE_CATALOG_DETAIL",
        oldOwnerNamespace="shikimori",oldOwnerIdentityDigest=old_receipt["identityDigest"],
        corpusSha256=sha(lock_raw),planSha256=sha(new_plan),hidDigest=HID_DIGEST,
        releaseDigest=RELEASE,expectedObservations=COUNT,expectedMapped=MAPPED,
        expectedPages=PAGES,eligible=1,baseline=99,editionBinding="NOT_ESTABLISHED",
        canonicalSQLite="NOT_EXECUTED",reader="NOT_EXECUTED",oracleStatus="UNREVIEWED",
        canonicalPromotion=False,providerRequests=0)
    (OUT/"preflight.json").write_bytes(encode(preflight))
    print("AIR_GEAR_PTBR_PREFLIGHT|"+json.dumps(preflight,sort_keys=True))


def can_restart(collect):
    verdicts = collect.get("catalogVerdicts", [])
    return (collect.get("complete") is True
            and len(verdicts) == len(INDICES)
            and {row.get("index") for row in verdicts} == set(INDICES)
            and all(row.get("status") == "RESOLVED" for row in verdicts)
            and not exact_provider_access_stop_observed(collect)
            and exact_inventory(collect.get("readerInventory", {}))
            and exact_mangadex_isolation(collect, INDEX, OWNER) == "MANGADEX_ONLY")


def verdict(collect,restore,stopped):
    restart=bool(stopped and collect.get("pid") and restore.get("pid") and collect["pid"]!=restore["pid"])
    reader=restore.get("reader",{})
    release=reader.get("releaseEvidence",{})
    passed=bool(restart and can_restart(collect) and restore.get("complete") is True
        and reader.get("complete") is True and release.get("status")=="CORRELATED"
        and release.get("rows")==[dict(index=INDEX,source="mangadex",hidDigest=HID_DIGEST,
            releaseIdDigest=RELEASE,outcome="FIRST_PAGE_DECODED",inventoryMatch="EXACT")])
    return dict(caseId=CASE,facet=FACET,catalog=OWNER,ownerDigest=OWNER_DIGEST,
        hidDigest=HID_DIGEST,releaseDigest=RELEASE,restartObserved=restart,
        outcome="PASS" if passed else "RED",
        sourceIsolation=exact_mangadex_isolation(collect, INDEX, OWNER),
        providerAccessStopObserved=exact_provider_access_stop_observed(collect),
        canonicalSQLite="PASS" if passed else "NOT_VERIFIED",
        editionBinding="NOT_ESTABLISHED",oracleStatus="UNREVIEWED",
        canonicalPromotion=False,readerUI="NOT_TESTED",signed="NO",
        collect={k:v for k,v in collect.items() if k!="pid"},
        restore={k:v for k,v in restore.items() if k!="pid"})


def invoke(phase,preflight,inventory=None,*,checkpoint=None):
    args=["shell","am","instrument","-w","-r",
        "-e","mangaAllCanonicalOptIn","I_ACCEPT_FROZEN30_CANONICAL_RESEARCH",
        "-e","mangaAllCanonicalFacetOptIn","I_ACCEPT_EXACT_AIR_GEAR_PTBR",
        "-e","mangaAllCanonicalReadingFacet",FACET,
        "-e","mangaAllCanonicalPhase",phase,
        "-e","mangaAllCanonicalCatalog","explicit_plan",
        "-e","mangaAllCanonicalCohort",COHORT,
        "-e","mangaAllCanonicalOriginalLanguage","ja",
        "-e","mangaAllCanonicalCorpusSha256",preflight["corpusSha256"],
        "-e","mangaAllCanonicalPlanSha256",preflight["planSha256"],
        "-e","mangaAllFrozen30Shard",str(SHARD),
        "-e","mangaAllCanonicalInventoryProbe","1" if phase=="COLLECT" else "0",
        "-e","mangaAllCanonicalReaderProbe","1" if phase=="RESTORE" else "0",
        "-e","class",TEST,RUNNER]
    try:
        result=adb(*args,timeout=1850,check=False)
        raw=(result.stdout or "") + "\n" + (result.stderr or "")
        ok=result.returncode==0 and "INSTRUMENTATION_CODE: -1" in raw and "OK (1 test)" in raw
    except subprocess.SubprocessError:
        raw,ok="",False
    if phase == "COLLECT" and checkpoint is not None:
        write_exact_collect_diagnostics(checkpoint, raw, SHARD, INDICES, CASE, FACET, ok)
    owners={INDEX:OWNER}
    parsed=parse_phase(raw,SHARD,phase,ok,"explicit_plan",owners,INDICES,reading_facet=FACET)
    if phase=="COLLECT":
        parsed["readerInventory"]=collect_inventory_evidence(raw,INDICES)
        parsed["diagnostics"]=collect_diagnostics(raw,SHARD,INDICES)
        parsed["acquisition"]=collect_acquisition(raw,SHARD,INDICES)
        parsed["lookupFailures"]=collect_lookup_failures(raw,SHARD,INDICES)
        parsed["chapterFailures"]=collect_lookup_failures(raw,SHARD,INDICES,chapter=True)
        parsed["catalogSearchFailures"]=collect_catalog_search_failures(raw,SHARD,INDICES)
        parsed["catalogVerdicts"]=collect_catalog_verdicts(raw,SHARD,INDICES)
        parsed["requiredCredits"]=collect_required_credits(raw,SHARD,INDICES)
        parsed["ranges"]=collect_ranges(raw,SHARD,INDICES)
        parsed["evidenceRanges"]=collect_evidence_ranges(raw,SHARD,INDICES)
        parsed["optionRejections"]=collect_option_rejections(raw,SHARD,INDICES)
        reject_incomplete_exact_source_rows(raw, parsed)
    else:
        parsed["reader"]=parse_reader(raw,SHARD,parsed,ok,"explicit_plan",owners,INDICES)
        outcomes={r["index"]:r["status"] for r in parsed["reader"]["works"]}
        restored={r["index"]:r["status"] for r in parsed["works"]}
        parsed["reader"]["releaseEvidence"]=collect_release_evidence(raw,inventory,outcomes,restored)
        parsed["reader"]["complete"]=parsed["reader"]["complete"] and parsed["reader"]["releaseEvidence"]["status"]=="CORRELATED"
        parsed["readerFailures"]=collect_reader_failures(raw,SHARD,parsed["reader"],INDICES)
    return parsed


def run():
    assert os.environ.get("MANGAALL_AIR_GEAR_PTBR_LIVE")=="I_ACCEPT_EXACT_AIR_GEAR_PTBR"
    preflight=json.loads((OUT/"preflight.json").read_bytes())
    assert preflight["caseId"]==CASE and preflight["facet"]==FACET
    assert preflight["catalog"]==OWNER and preflight["ownerId"]==OWNER_ID
    assert preflight["releaseDigest"]==RELEASE and preflight["hidDigest"]==HID_DIGEST
    assert preflight["eligible"]==1 and preflight["canonicalPromotion"] is False
    assert preflight["editionBinding"]=="NOT_ESTABLISHED"
    assert sha((ASSETS/f"mangaall-{COHORT}-reading-lock.json").read_bytes())==preflight["corpusSha256"]
    assert sha((ASSETS/f"mangaall-{COHORT}-reading-plan.json").read_bytes())==preflight["planSha256"]
    assert sha((ASSETS/"mangaall-fv30-ja-unsigned-research.zip").read_bytes())==PACKAGE_SHA
    assert adb("shell","getprop","ro.kernel.qemu").stdout.strip()=="1"
    targets=[p for p in Path("app/build/outputs/apk/debug").rglob("*.apk")
             if p.name=="app-debug.apk" or "universal" in p.name]
    tests=list(Path("app/build/outputs/apk/androidTest/debug").rglob("*.apk"))
    assert len(targets)==len(tests)==1
    assert not (OUT/"verdict.json").exists()
    try:
        adb("install","-r",str(targets[0]))
        adb("install","-r",str(tests[0]))
        assert "Success" in adb("shell","pm","clear",APP).stdout
        collect=invoke("COLLECT",preflight,checkpoint=OUT/"collect-diagnostics.json")
        restore={}
        stopped=False
        if can_restart(collect):
            adb("shell","am","force-stop",APP)
            stopped=not adb("shell","pidof",APP,check=False).stdout.strip()
            if stopped:
                restore=invoke("RESTORE",preflight,collect["readerInventory"])
        report=verdict(collect,restore,stopped)
        (OUT/"verdict.json").write_bytes(encode(report))
        print("AIR_GEAR_PTBR_CANONICAL|"+report["outcome"]+"|promotions=0")
        print("AIR_GEAR_PTBR_RECEIPT|"+json.dumps(report,sort_keys=True))
        return report["outcome"]=="PASS"
    finally:
        adb("shell","am","force-stop",APP,check=False)
        cleanup=adb("shell","pm","clear",APP,check=False)
        assert cleanup.returncode==0 and "Success" in cleanup.stdout


class Tests(unittest.TestCase):
    def setUp(self):
        self.inventory=dict(status="VALID",rows=[dict(index=INDEX,source="mangadex",
            hidDigest=HID_DIGEST,outcome="TERMINAL_MAPPED",sourceOutcome="TERMINAL_OBSERVED",
            pages=PAGES,observations=COUNT,mapped=MAPPED,storedComplete=True,
            unmappedNumberless=0,unmappedNumbered=0,chapterOneReleaseDigests=[RELEASE])])

    def test_collect_retains_sanitized_refusal_when_phase_parser_crashes(self):
        raw = (
            f"INSTRUMENTATION_STATUS: stream=MANGAALL_CHAPTER_FAILURE|index={INDEX}"
            "|source=MANGADEX|code=PERMISSION_DENIED|category=HTTP|http=403|count=1\n"
            "PRIVATE_OUTPUT_MUST_NOT_BE_PERSISTED\n"
        )
        preflight = {"corpusSha256": "f" * 64, "planSha256": "e" * 64}
        with TemporaryDirectory() as output:
            checkpoint = Path(output) / "collect-diagnostics.json"
            with patch(__name__ + ".adb", return_value=subprocess.CompletedProcess([], 1, raw)) as mocked:
                with patch(__name__ + ".parse_phase", side_effect=TypeError("parser contract mismatch")):
                    with self.assertRaisesRegex(TypeError, "parser contract mismatch"):
                        invoke("COLLECT", preflight, checkpoint=checkpoint)
            mocked.assert_called_once()
            self.assertTrue(checkpoint.exists())
            self.assertEqual(json.loads(checkpoint.read_bytes()), {
                "caseId": CASE, "facet": FACET, "phase": "COLLECT",
                "diagnosticsOnly": True, "processOk": False,
                "lookupFailures": [], "catalogSearchFailures": [], "catalogVerdicts": [],
                "chapterFailures": [{"index": INDEX, "source": "MANGADEX",
                    "code": "PERMISSION_DENIED", "category": "HTTP", "http": 403, "count": 1}],
            })

    def test_invoke_validates_exact_collect_facet(self):
        for facet in ("en", "pt-br", None):
            with self.subTest(facet=facet):
                suffix = f"|facet={facet}" if facet is not None else ""
                raw = (
                    f"INSTRUMENTATION_STATUS: stream=MANGAALL_CANONICAL_PROCESS|phase=COLLECT|shard={SHARD}|pid=123{suffix}\n"
                    f"INSTRUMENTATION_STATUS: stream=MANGAALL_CANONICAL_PERSISTENCE|phase=COLLECT"
                    f"|index={INDEX}|outcome=COLLECTED|catalog={OWNER}\n"
                    "OK (1 test)\nINSTRUMENTATION_CODE: -1\n"
                )
                preflight = {"corpusSha256": "f" * 64, "planSha256": "e" * 64}
                with patch(__name__ + ".adb", return_value=subprocess.CompletedProcess([], 0, raw)) as mocked:
                    parsed = invoke("COLLECT", preflight)
                mocked.assert_called_once()
                self.assertEqual(parsed["complete"], facet == FACET)
                self.assertEqual(parsed["pid"], 123 if facet == FACET else None)
                self.assertEqual(parsed["works"], [{"index": INDEX, "catalog": OWNER, "status": "COLLECTED"}])

    def test_catalog_gate_does_not_claim_source_isolation_failure(self):
        collect = dict(
            processOk=True, invalid=0, complete=False,
            works=[dict(index=INDEX, catalog=OWNER, status="CATALOG_ATTESTED_CREDITS_CHANGED")],
            readerInventory=dict(status="NOT_OBSERVED", rows=[]),
            acquisition=[], diagnostics=[], lookupFailures=[], chapterFailures=[],
        )
        report = verdict(collect, {}, False)
        self.assertEqual(report["sourceIsolation"], "NOT_EXERCISED")
        self.assertEqual(report["outcome"], "RED")
        self.assertEqual(report["canonicalSQLite"], "NOT_VERIFIED")
        self.assertFalse(report["canonicalPromotion"])

    def test_restart_requires_positive_mangadex_isolation(self):
        collect = dict(
            processOk=True, invalid=0, complete=True, pid=100,
            works=[dict(index=INDEX, catalog=OWNER, status="COLLECTED")],
            readerInventory=self.inventory, acquisition=[dict(index=INDEX, source="MANGADEX")],
            diagnostics=[dict(index=INDEX, dotOptions=0)], lookupFailures=[], chapterFailures=[],
            catalogVerdicts=[dict(index=INDEX, status="RESOLVED", candidates=1, reasons=[])],
        )
        self.assertTrue(can_restart(collect))
        for status in ("CATALOG_UNVERIFIED", "CATALOG_INCOMPLETE"):
            unverified = dict(
                collect,
                works=[dict(index=INDEX, catalog=OWNER, status=status)],
                catalogVerdicts=[dict(
                    index=INDEX,
                    status=status,
                    candidates=1,
                    reasons=[dict(reason="CREATOR_MISSING_OR_PARTIAL", count=1)],
                )],
            )
            self.assertFalse(can_restart(unverified))
            self.assertEqual(verdict(unverified, {}, False)["outcome"], "RED")
        self.assertFalse(can_restart(dict(collect, acquisition=[])))
        self.assertFalse(can_restart(dict(collect, invalid=1)))
        self.assertFalse(can_restart(dict(collect, diagnostics=[])))
        self.assertFalse(can_restart(dict(collect, ranges=[dict(index=INDEX, source="mangadot")])))
        for other in ("MANGADOT", "UNKNOWN"):
            with self.subTest(source=other):
                wrong = dict(collect, chapterFailures=[dict(index=INDEX, source=other)])
                self.assertFalse(can_restart(wrong))
                self.assertEqual(verdict(wrong, {}, False)["sourceIsolation"], "FAILED")

    def test_access_stop_blocks_restart_even_with_exact_inventory(self):
        collect = dict(
            processOk=True, invalid=0, complete=True, pid=100,
            works=[dict(index=INDEX, catalog=OWNER, status="COLLECTED")],
            readerInventory=self.inventory, acquisition=[dict(index=INDEX, source="MANGADEX")],
            diagnostics=[dict(index=INDEX, dotOptions=0)], lookupFailures=[], chapterFailures=[],
            catalogVerdicts=[dict(index=INDEX, status="RESOLVED", candidates=1, reasons=[])],
        )
        for lane in ("lookupFailures", "chapterFailures"):
            for code, category, http in (
                ("SOURCE_READ_ERROR", "HTTP", 401),
                ("SOURCE_READ_ERROR", "HTTP", 403),
                ("SOURCE_READ_ERROR", "HTTP", 429),
                ("SOURCE_READ_ERROR", "CAPTCHA", 0),
                ("AUTH_REQUIRED", "NONE", 0),
                ("PERMISSION_DENIED", "NONE", 0),
                ("NETWORK_POLICY", "NONE", 0),
            ):
                with self.subTest(lane=lane, code=code, category=category, http=http):
                    row = dict(index=INDEX, source="MANGADEX", code=code, category=category, http=http, count=1)
                    refused = dict(collect, **{lane: [row]})
                    self.assertFalse(can_restart(refused))
                    report = verdict(refused, {}, False)
                    self.assertEqual(report["sourceIsolation"], "MANGADEX_ONLY")
                    self.assertTrue(report["providerAccessStopObserved"])
                    self.assertEqual(report["outcome"], "RED")
        transient = dict(collect, chapterFailures=[dict(
            index=INDEX, source="MANGADEX", code="TIMEOUT", category="NONE", http=0, count=1,
        )])
        self.assertTrue(can_restart(transient))
        self.assertFalse(verdict(transient, {}, False)["providerAccessStopObserved"])

    def test_exact_inventory(self):
        self.assertTrue(exact_inventory(self.inventory))

    def test_wrong_release_rejected(self):
        self.inventory["rows"][0]["chapterOneReleaseDigests"]=["f"*64]
        self.assertFalse(exact_inventory(self.inventory))

    def test_wrong_source_rejected(self):
        self.inventory["rows"][0]["source"]="mangadot"
        self.assertFalse(exact_inventory(self.inventory))

    def test_incomplete_inventory_rejected(self):
        self.inventory["rows"][0]["mapped"]=357
        self.assertFalse(exact_inventory(self.inventory))

    def test_unmapped_chapter_rejected(self):
        row=self.inventory["rows"][0]
        row["mapped"]=MAPPED-1
        row["unmappedNumberless"]=1
        self.assertFalse(exact_inventory(self.inventory))

    def test_incomplete_evidence_storage_rejected(self):
        self.inventory["rows"][0]["storedComplete"]=False
        self.assertFalse(exact_inventory(self.inventory))

    def test_inventory_parser_preserves_terminal_counts(self):
        marker=(f"INSTRUMENTATION_STATUS: stream=MANGAALL_HID_INVENTORY|index={INDEX}|source=mangadex"
            f"|hid={HID_DIGEST}|outcome=TERMINAL_MAPPED|sourceOutcome=TERMINAL_OBSERVED"
            f"|pages={PAGES}|observations={COUNT}|mapped={MAPPED}|storedComplete=1"
            f"|unmappedNumberless=0|unmappedNumbered=0|chapterOneReleaseDigests={RELEASE}\n")
        parsed=collect_inventory_evidence(marker,INDICES)
        self.assertEqual(parsed["status"],"VALID")
        self.assertTrue(parsed["rows"][0]["storedComplete"])
        self.assertEqual(parsed["rows"][0]["unmappedNumbered"],0)

    def test_wrong_page_count_rejected(self):
        self.inventory["rows"][0]["pages"]=3
        self.assertFalse(exact_inventory(self.inventory))

    def test_kitsu_owner_digest(self):
        self.assertEqual(OWNER_DIGEST,sha(b"kitsu:189"))


if __name__=="__main__":
    if sys.argv[1:]==["--selftest"]:
        unittest.main(argv=[sys.argv[0]])
    elif sys.argv[1:]==["--stage"]:
        stage()
    elif sys.argv[1:]==["--run"]:
        raise SystemExit(0 if run() else 1)
    else:
        raise SystemExit("expected --selftest, --stage or --run")
