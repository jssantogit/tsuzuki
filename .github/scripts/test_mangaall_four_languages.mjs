import assert from "node:assert/strict";
import { pathToFileURL } from "node:url";
import { join } from "node:path";
const root = process.argv[2];
const { chapters } = await import(pathToFileURL(join(root, "modules/sources/mangadex/modules/mangadex.js")));
const work = "11111111-2222-4333-8444-555555555555";
const chapter = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee";
const languages = ["pt-br", "pt", "en", "es"];
let requested, reported, calls = 0;
globalThis.tsuzuki = { http: { async request(method, raw) {
    calls++;
    const url = new URL(raw);
    assert.equal(method, "GET");
    assert.equal(url.origin, "https://api.mangadex.org");
    assert.equal(url.pathname, "/chapter");
    assert.equal(url.searchParams.get("manga"), work);
    assert.deepEqual(url.searchParams.getAll("translatedLanguage[]"), [requested]);
    return JSON.stringify({statusCode: 200, body: JSON.stringify({
        result: "ok", response: "collection", total: 1, offset: 0, limit: 100,
        data: [{id: chapter, type: "chapter", attributes: {chapter: "1", translatedLanguage: reported},
            relationships: [{type: "manga", id: work}]}]
    })});
}}};
for (requested of languages) {
    const input = {binding: {externalWorkId: "mangadex:" + work, facetId: requested}};
    reported = requested;
    const page = await chapters(input);
    assert.equal(page.items.length, 1);
    assert.equal(page.items[0].language, requested);
    for (reported of languages.filter(x => x !== requested)) {
        await assert.rejects(chapters(input), /chapter language mismatch/);
    }
}
const before = calls;
await assert.rejects(chapters({binding: {externalWorkId: "mangadex:" + work, facetId: "es-la"}}), /unsupported language/);
assert.equal(calls, before);
console.log("MANGAALL_FOUR_LANGUAGE_WIRE|4=PASS|crossFacet=REJECTED|es-la=REJECTED");
