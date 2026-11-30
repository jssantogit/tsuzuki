import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import { pathToFileURL } from "node:url";
const ids = ["mangadex","mangadot","mangafire"];
for (const id of ids) {
  const folder = path.resolve("isolated-source-contracts",id);
  const manifest = JSON.parse(fs.readFileSync(path.join(folder,"manifest.json")));
  assert.equal(manifest.publication, undefined);
  assert.equal(Boolean(manifest.permissions.browser), id==="mangafire");
  assert.equal(Boolean(manifest.permissions.mangaAllChapterSnapshot), id==="mangadot");
  assert.deepEqual(manifest.contentLanguages,["en"]);
  const {createMangaAllLookupV2Candidate,SOURCE_ORDER} = await import(pathToFileURL(path.join(folder,"modules/v2-candidate.js")));
  assert.deepEqual(SOURCE_ORDER,[id]);
  let calls = 0;
  const adapters = Object.fromEntries(ids.map(source => [source,{
    async lookup() {
      assert.equal(source,id);
      calls++;
      throw Object.assign(new Error("source unavailable"),{httpStatus:403});
    },
    async chapters() { throw new Error("must not fetch chapter"); },
    async pages() { throw new Error("must not fetch pages"); },
  }]));
  const runtime = createMangaAllLookupV2Candidate(adapters);
  const result = await runtime.lookup({titles:["Synthetic work"],requestedLanguage:"en",diagnosticsVersion:2});
  assert.equal(calls,1);
  assert.equal(result.lookupComplete,false);
  assert.equal(result.eligibleForCanonicalBinding,false);
  assert.equal(result.eligibleForReader,false);
  assert.deepEqual(result.sourceStatuses.map(x=>x.source),[id]);
  for (const foreign of ids.filter(s=>s!==id)) {
    await assert.rejects(runtime.chapters({binding:{providerId:"app.tsuzuki.mangaall",externalWorkId:foreign+":1",facetId:"en"}}),/unknown source/i);
  }
  console.log("ISOLATED_SOURCE|"+id+"|failure_isolation=PASS|foreign_hid=REJECTED|network=NOT_RUN");
}
