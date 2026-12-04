// The router and adapter are extracted from the actual unsigned candidate.
// No live calls: the only transport is the deterministic sibling HTTP mock.
import assert from "node:assert/strict";
import { pathToFileURL } from "node:url";
const router = await import(pathToFileURL(process.argv[2]).href);
const dex = await import(pathToFileURL(process.argv[3]).href);
const work = "00000000-0000-0000-0000-000000000042";
const release = "aaaaaaaa-0000-0000-0000-000000000001";
const creator = "00000000-0000-0000-0000-000000000001";
const workId = "mangadex:" + work;
const chapterId = "mangadex:" + release;
const supported = process.argv[4] === "--expanded" ? ["en", "pt-br", "pt", "es"] : ["en", "pt-br"];
const manga = {type:"manga",id:work,attributes:{title:{en:"Work"},altTitles:[]}};
const chapter = lang => ({
  type:"chapter",id:release,attributes:{chapter:"1",translatedLanguage:lang,externalUrl:null},
  relationships:[{type:"manga",id:work}],
});
let calls = [];
let responseLanguage = "en";
let dotCalls = [];
globalThis.mangaDexFixture = async (path, params=[]) => {
  calls.push([path, params]);
  if (path === "/manga") return {data:[manga],total:1,offset:0};
  if (path === "/manga/" + work) return {data:{...manga,relationships:[
    {type:"author",id:creator,attributes:{name:"Writer"}},
  ]}};
  if (path === "/chapter") return {data:[chapter(responseLanguage)],total:1,offset:0};
  if (path === "/chapter/" + release) return {data:chapter(responseLanguage)};
  if (path === "/at-home/server/" + release) return {
    baseUrl:"https://uploads.mangadex.org",
    chapter:{hash:"0123456789abcdef",data:["one.png"]},
  };
  throw Error("Unexpected fixture request");
};
const dot = {
  lookup: async input => { dotCalls.push(input.requestedLanguage); return {items:[],nextCursor:null}; },
  chapters: async () => { throw Error("Unexpected MangaDot chapter"); },
  pages: async () => { throw Error("Unexpected MangaDot page"); },
};
const reading = router.createMangaAllReading({mangadex:dex,mangadot:dot});
for (const language of supported) {
  calls = []; dotCalls = []; responseLanguage = language;
  const binding = {externalWorkId:workId,facetId:language};
  const found = await reading.lookup({titles:["Work"],requestedLanguage:language,
    editorialEvidenceVersion:1,coverageEvidenceVersion:1});
  assert.equal(found.nextCursor,null);
  assert.equal(found.items.length,1);
  assert.equal(found.items[0].externalWorkId,workId);
  assert.equal(found.items[0].coverageOutcome,"OBSERVED");
  assert.deepEqual(dotCalls, ["en","pt-br"].includes(language) ? [language] : []);
  const inventory = await reading.chapters({binding});
  assert.equal(inventory.nextCursor,null);
  assert.deepEqual(inventory.items.map(x=>[x.providerChapterId,x.rawNumber,x.language]),[[chapterId,1,language]]);
  for (const [path, params] of calls.filter(([path])=>path==="/chapter")) {
    assert.deepEqual(params.filter(([k])=>k==="translatedLanguage[]"),[["translatedLanguage[]",language]],path);
  }
  const result = await reading.pages({binding,providerChapterId:chapterId,diagnosticsVersion:2});
  assert.equal(result.type,"page_list");
  assert.equal(result.pages.length,1);
  responseLanguage = language === "pt-br" ? "pt" : "pt-br";
  calls = [];
  await assert.rejects(reading.chapters({binding}),/chapter language mismatch/);
  const rejected = await reading.pages({binding,providerChapterId:chapterId,diagnosticsVersion:2});
  assert.deepEqual(rejected,{type:"page_failure",pageFailureStage:"CHAPTER_LANGUAGE_MISMATCH"});
  assert.equal(calls.some(([path])=>path.startsWith("/at-home/")),false);
}
for (const language of ["fr",...(["pt","es"].filter(x=>!supported.includes(x)))]) {
  calls = []; dotCalls = [];
  await assert.rejects(reading.lookup({titles:["Work"],requestedLanguage:language}),/unsupported lookup language/);
  await assert.rejects(reading.chapters({binding:{externalWorkId:workId,facetId:language}}),/unsupported language/);
  assert.deepEqual(calls,[]);
  assert.deepEqual(dotCalls,[]);
}
for (const language of ["pt","es"]) {
  await assert.rejects(reading.chapters({binding:{externalWorkId:"mangadot:42",facetId:language}}),/unsupported language/);
  await assert.rejects(reading.pages({binding:{externalWorkId:"mangadot:42",facetId:language},providerChapterId:"mangadot:uploads:1"}),/unsupported language/);
}
console.log("MANGADEX_LANGUAGE_CONTRACT|facets=" + supported.join(",") + "|coverage=PASS|inventory=PASS|delivery=PASS|crossLanguage=REJECTED");
