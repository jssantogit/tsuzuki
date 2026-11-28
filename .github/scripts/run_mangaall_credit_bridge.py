#!/usr/bin/env python3
"""Read-only audit of specific prior acquisition failures, no chapter live."""
import argparse
import json
import re
from pathlib import Path
from run_mangaall_fv30_reading import read_plan, slices
from run_mangaall_pending13_credit_audit import parse
from run_mangaall_malkitsu30 import stage_mal_client_id
from run_mangaall_frozen30_canonical_persistence import APP, RUNNER, TEST, adb
from stage_mangaall_credit_bridge import FOCUS

OUT=Path("credit-bridge-results")
SCOPE="FV_MK_PUBLIC_CREDIT_DIAGNOSTIC_NOT_READING"

def run(cohort, shard, lang):
    rows,digest,plan_digest,owners=read_plan(cohort)
    assert set(owners)==FOCUS[cohort]
    indices=slices(rows,owners)[shard,lang]
    assert adb("shell","getprop","ro.kernel.qemu").stdout.strip()=="1"
    targets=[p for p in Path("app/build/outputs/apk/debug").rglob("*.apk")
             if p.name=="app-debug.apk" or "universal" in p.name]
    tests=list(Path("app/build/outputs/apk/androidTest/debug").rglob("*.apk"))
    assert len(targets)==len(tests)==1
    folder=OUT/cohort/f"shard-{shard}-{lang}"
    folder.mkdir(parents=True,exist_ok=True)
    try:
        adb("install","-r",str(targets[0]))
        adb("install","-r",str(tests[0]))
        assert "Success" in adb("shell","pm","clear",APP).stdout
        adb("shell","cmd","connectivity","airplane-mode","disable")
        if any(owners[i]=="mal" for i in indices):
            stage_mal_client_id()
        result=adb("shell","am","instrument","-w","-r",
                   "-e","mangaAllCanonicalOptIn","I_ACCEPT_FROZEN30_CANONICAL_RESEARCH",
                   "-e","mangaAllCanonicalPhase","CREDIT_AUDIT",
                   "-e","mangaAllCreditAuditOptIn","PUBLIC_CREDITS_ONLY",
                   "-e","mangaAllCanonicalCatalog","explicit_plan",
                   "-e","mangaAllCanonicalCohort",cohort,
                   "-e","mangaAllCanonicalOriginalLanguage",lang,
                   "-e","mangaAllCanonicalCorpusSha256",digest,
                   "-e","mangaAllCanonicalPlanSha256",plan_digest,
                   "-e","mangaAllFrozen30Shard",str(shard),
                   "-e","class",TEST,RUNNER,check=False,timeout=1850)
        report=parse(result.stdout,shard,owners,explicit_indices=indices)
        report.update(scope=SCOPE,cohort=cohort,originalLanguage=lang,corpusSha256=digest,
                      planSha256=plan_digest,processOk=result.returncode==0 and
                      "INSTRUMENTATION_CODE: -1" in result.stdout and "OK (1 test)" in result.stdout)
        (folder/"verdict.json").write_text(json.dumps(report,ensure_ascii=False,indent=2)+"\n")
        for row in report["works"]:
            print("CREDIT_BRIDGE|"+json.dumps(row,ensure_ascii=False,separators=(",",":")))
        return report["processOk"] and report["invalid"]==0 and [r["index"] for r in report["works"]]==sorted(indices) and all(r["status"]=="IDENTITY_AUDITED" for r in report["outcomes"])
    finally:
        adb("shell","am","force-stop",APP,check=False)
        adb("shell","pm","clear",APP,check=False)

def aggregate():
    works=[]
    valid=True
    for cohort,focus in FOCUS.items():
        rows,digest,plan_digest,owners=read_plan(cohort)
        assert set(owners)==focus
        for (shard,lang),indices in slices(rows,owners).items():
            path=OUT/cohort/f"shard-{shard}-{lang}"/"verdict.json"
            if not path.is_file():
                valid=False
                continue
            doc=json.loads(path.read_text())
            assert doc["scope"]==SCOPE and doc["cohort"]==cohort
            assert doc["corpusSha256"]==digest and doc["planSha256"]==plan_digest
            assert doc["expected"]==sorted(indices)
            valid &= doc["processOk"] and doc["invalid"]==0
            valid &= [r["index"] for r in doc["works"]]==sorted(indices)
            valid &= all(r["status"]=="IDENTITY_AUDITED" for r in doc["outcomes"])
            works.extend(dict(cohort=cohort,**r) for r in doc["works"])
    OUT.mkdir(exist_ok=True)
    complete=valid and len(works)==15
    (OUT/"summary.json").write_text(json.dumps(dict(scope=SCOPE,complete=complete,observed=len(works),
        expected=15,reading="NOT_RUN",works=works),ensure_ascii=False,indent=2)+"\n")
    print(f"CREDIT_BRIDGE|complete={complete}|observations={len(works)}/15|reading=NOT_RUN")
    return complete

if __name__=="__main__":
    p=argparse.ArgumentParser()
    p.add_argument("--aggregate",action="store_true")
    p.add_argument("--cohort",choices=tuple(FOCUS))
    p.add_argument("--shard",type=int,choices=range(3))
    p.add_argument("--profile",choices=("ja","ko","zh"))
    a=p.parse_args()
    raise SystemExit(0 if (aggregate() if a.aggregate else run(a.cohort,a.shard,a.profile)) else 1)
