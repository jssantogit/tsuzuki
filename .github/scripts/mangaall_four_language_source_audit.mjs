#!/usr/bin/env node
// Live source-side metadata audit only. No proxy, cookies, credentials, images,
// native Host grant simulation, retries after access refusal, or publication.
import assert from 'node:assert/strict';
import { readFile, writeFile } from 'node:fs/promises';
import { resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import { setTimeout as sleep } from 'node:timers/promises';

const [planPath, fixturePath, source, output] = process.argv.slice(2);
assert.ok(['mangadex', 'mangadot'].includes(source));
const plan = JSON.parse(await readFile(planPath, 'utf8'));
assert.equal(plan.scope, 'MANGAALL_FOUR_LANGUAGE_AUDIT_PLAN_ONLY');
assert.equal(plan.hostSha, 'e09fc3bc9ac456c78b62efc3f3f7880212759c61');
assert.equal(plan.providerSha, 'f25cae4abb5920abeedc5ae1b4991d3b0a9934db');
assert.equal(plan.live, 'NOT_RUN');
assert.equal(plan.promotion, false);
assert.equal(plan.works.length, 142);
assert.equal(new Set(plan.works.map(w => w.workKey)).size, 142);
const isDex = source === 'mangadex';
const facets = isDex ? ['en', 'pt-br', 'pt', 'es'] : ['en', 'pt-br'];
const planned = plan.rows.filter(r => r.source === source && r.status === 'NOT_RUN');
assert.equal(planned.length, 142 * facets.length);
const manifest = JSON.parse(await readFile(resolve(fixturePath, 'manifest.json'), 'utf8'));
assert.equal(manifest.version.code, 11);
assert.equal(manifest.publication, undefined);
const modulePath = resolve(fixturePath, 'modules/sources', source, 'modules', source + '.js');
const adapter = await import(pathToFileURL(modulePath).href);
assert.equal(typeof adapter.lookup, 'function');
assert.equal(typeof adapter.chapters, 'function');

const MAX_REQUESTS = isDex ? 2200 : 750;
const MAX_LOOKUP_PAGES = isDex ? 2 : 3;
const MAX_CHAPTER_PAGES = isDex ? 3 : 1;
const MAX_BYTES = 2 * 1024 * 1024;
const MIN_GAP_MS = 1100;
const origin = isDex ? 'https://api.mangadex.org' : 'https://mangadot.net';
const startedAt = Date.now();
const MAX_WALL_MS = isDex ? 52 * 60_000 : 24 * 60_000;
const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const dotId = /^[1-9][0-9]{0,15}$/;
let requests = 0, lastStart = 0, stopped = null, lastResponse = null;
const statuses = {};
const rows = [];
const count = (obj, key) => { obj[key] = (obj[key] || 0) + 1; };
const normal = value => String(value ?? '').normalize('NFKC').trim().replace(/\s+/g, ' ').toLowerCase();
const validWork = id => typeof id === 'string' && id.startsWith(source + ':') &&
  (isDex ? uuid : dotId).test(id.slice(source.length + 1));
const validChapter = id => typeof id === 'string' && (isDex
  ? id.startsWith('mangadex:') && uuid.test(id.slice(9))
  : /^mangadot:(uploads|chapters):[1-9][0-9]{0,15}$/.test(id));

function pathAllowed(url) {
  if (url.origin !== origin || url.username || url.password || url.hash) return false;
  if (isDex) return url.pathname === '/manga' || url.pathname === '/chapter' ||
    (url.pathname.startsWith('/manga/') && uuid.test(url.pathname.slice(7)));
  return url.pathname === '/api/search' || /^\/api\/manga\/[1-9][0-9]{0,15}\/chapters\/list$/.test(url.pathname);
}

async function limitedBody(response) {
  const reader = response.body?.getReader();
  if (!reader) return '';
  const parts = []; let length = 0;
  try {
    while (true) {
      const {done, value} = await reader.read();
      if (done) break;
      length += value.byteLength;
      if (length > MAX_BYTES) throw Error('RESPONSE_SIZE_LIMIT');
      parts.push(Buffer.from(value));
    }
    return Buffer.concat(parts).toString('utf8');
  } finally {
    await reader.cancel().catch(() => {});
  }
}

globalThis.tsuzuki = {http: {async request(method, rawUrl, rawHeaders, body) {
  if (stopped) throw Error(stopped);
  const url = new URL(rawUrl);
  assert.equal(method, 'GET');
  assert.ok(body == null);
  assert.ok(pathAllowed(url), 'DENIED_PATH');
  if (requests >= MAX_REQUESTS || Date.now() - startedAt >= MAX_WALL_MS) {
    stopped = 'BUDGET_EXHAUSTED'; throw Error(stopped);
  }
  await sleep(Math.max(0, MIN_GAP_MS - (Date.now() - lastStart)));
  lastStart = Date.now(); requests++;
  lastResponse = null;
  // A truthful, stable audit identity; no browser impersonation or cookie replay.
  const response = await fetch(url, {
    method: 'GET', redirect: 'manual',
    headers: {Accept: 'application/json', 'User-Agent': 'Tsuzuki-MangaAll-Audit/1.0 (+https://github.com/jssantogit/tsuzuki)'},
    signal: AbortSignal.timeout(12_000),
  });
  count(statuses, String(response.status));
  lastResponse = {status: response.status};
  if ([401, 403, 429].includes(response.status)) {
    stopped = 'ACCESS_STOP_HTTP_' + response.status;
    await response.body?.cancel();
    throw Error(stopped);
  }
  if (response.status >= 300 && response.status < 400) {
    stopped = 'REDIRECT_STOP';
    await response.body?.cancel();
    throw Error(stopped);
  }
  const ct = response.headers.get('content-type') || '';
  if (response.ok && !/application\/(?:[^;]+\+)?json/i.test(ct)) {
    stopped = 'NON_JSON_ACCESS_STOP';
    await response.body?.cancel();
    throw Error(stopped);
  }
  if (!response.ok) {
    await response.body?.cancel();
    return JSON.stringify({statusCode: response.status, body: ''});
  }
  const text = await limitedBody(response);
  // Keep only row counts, not upstream bodies, in diagnostics.
  if (!isDex && /\/chapters\/list$/.test(url.pathname)) {
    try {
      const raw = JSON.parse(text);
      if (Array.isArray(raw)) {
        lastResponse.rawRows = raw.length;
        lastResponse.rawUnnumbered = raw.filter(x => x?.chapter_number == null ||
          String(x.chapter_number).trim() === '').length;
        lastResponse.rawUnknownLanguage = raw.filter(x => x?.language == null).length;
        lastResponse.rawForeignLanguage = raw.filter(x => x?.language != null &&
          String(x.language).toLowerCase() !== url.searchParams.get('lang')).length;
      }
    } catch { /* The real adapter rejects malformed JSON. */ }
  }
  return JSON.stringify({statusCode: response.status, body: text});
}}};

function failure() {
  if (stopped) return stopped;
  if (lastResponse?.status >= 400) return 'SOURCE_HTTP_' + lastResponse.status;
  return 'SOURCE_OR_CONTRACT_FAILURE';
}

async function lookup(work) {
  let cursor = null, terminal = false, error = null;
  const found = new Map(), seen = new Set();
  for (let n = 0; n < MAX_LOOKUP_PAGES; n++) {
    try {
      const page = await adapter.lookup({titles: [work.title], cursor,
        requestedLanguage: 'en', editorialEvidenceVersion: 1});
      assert.ok(Array.isArray(page.items) && page.items.length <= 256);
      for (const item of page.items) {
        assert.ok(validWork(item.externalWorkId));
        if ([item.title, ...(Array.isArray(item.aliases) ? item.aliases : [])]
          .some(x => normal(x) === normal(work.title))) {
          found.set(item.externalWorkId, item);
        }
      }
      if (page.nextCursor == null) { terminal = true; break; }
      assert.equal(typeof page.nextCursor, 'string');
      assert.ok(!seen.has(page.nextCursor), 'CURSOR_LOOP');
      seen.add(page.nextCursor); cursor = page.nextCursor;
    } catch { error = failure(); break; }
  }
  return {found: [...found.values()], terminal, error};
}

async function inventory(candidate, facet) {
  let cursor = null, terminal = false, error = null, unnumbered = 0,
    unknownLanguage = 0, numberOne = 0, pages = 0, rawRows = null,
    rawUnnumbered = null, rawUnknownLanguage = null, rawForeignLanguage = null;
  const seen = new Set(), cursors = new Set();
  for (let n = 0; n < MAX_CHAPTER_PAGES; n++) {
    try {
      const page = await adapter.chapters({binding: {providerId: 'app.tsuzuki.mangaall',
        externalWorkId: candidate.externalWorkId, facetId: facet}, cursor});
      assert.ok(Array.isArray(page.items) && page.items.length <= 16000);
      // Validate the whole page before admitting its counts.
      const pageIds = new Set();
      for (const item of page.items) {
        assert.ok(validChapter(item.providerChapterId));
        assert.ok(!seen.has(item.providerChapterId) && !pageIds.has(item.providerChapterId));
        pageIds.add(item.providerChapterId);
        assert.ok(item.language == null || item.language === facet);
        assert.ok(item.rawNumber == null || (Number.isFinite(item.rawNumber) && item.rawNumber >= 0));
      }
      if (page.nextCursor != null) {
        assert.equal(typeof page.nextCursor, 'string');
        assert.ok(!cursors.has(page.nextCursor), 'CURSOR_LOOP');
      }
      if (!isDex) {
        rawRows = lastResponse?.rawRows ?? null;
        rawUnnumbered = lastResponse?.rawUnnumbered ?? null;
        rawUnknownLanguage = lastResponse?.rawUnknownLanguage ?? null;
        rawForeignLanguage = lastResponse?.rawForeignLanguage ?? null;
      }
      for (const item of page.items) {
        seen.add(item.providerChapterId);
        if (item.rawNumber == null) unnumbered++;
        if (item.language == null) unknownLanguage++;
        if (item.rawNumber === 1 && item.language === facet) numberOne++;
      }
      pages++;
      if (page.nextCursor == null) { terminal = true; break; }
      cursors.add(page.nextCursor); cursor = page.nextCursor;
    } catch { error = failure(); break; }
  }
  // Legacy Dot source adapter is NOT the native Host snapshot. Its filtered
  // rows can never establish complete observed upstream inventory.
  const complete = isDex && terminal && error == null;
  return {terminalCursor: terminal, inventoryComplete: complete, error, pages,
    observedRows: seen.size, unnumbered, unknownLanguage, chapterOneRows: numberOne,
    rawRows, rawUnnumbered, rawUnknownLanguage, rawForeignLanguage};
}

async function checkpoint() {
  await writeFile(output, JSON.stringify({
    schemaVersion: 1, scope: 'LIVE_SOURCE_METADATA_DIAGNOSTIC_ONLY',
    source, hostContractSha: plan.hostSha, providerSha: plan.providerSha,
    transport: isDex ? 'STAGED_UNSIGNED_CODE11_DEX_ADAPTER' : 'STAGED_LEGACY_DOT_ADAPTER_NOT_NATIVE_HOST',
    canonical: 'NOT_VERIFIED', installedGrant: 'NOT_TESTED',
    reader: 'NOT_TESTED', promotion: false,
    requestCount: requests, httpStatuses: statuses, stopped, rows,
  }, null, 2) + '\n');
}

for (const work of plan.works) {
  let result = {found: [], terminal: false, error: stopped};
  const start = Date.now(), before = requests;
  if (!stopped) result = await lookup(work);
  const lookupMillis = Date.now() - start, lookupRequests = requests - before;
  const candidate = result.found.length === 1 ? result.found[0] : null;
  for (const [index, facet] of facets.entries()) {
    let inv = null;
    const began = Date.now(), prior = requests;
    // Only one exact source HID may be inspected; do not choose between rivals.
    // This is observed source metadata, NOT catalog identity or Reader authority.
    if (candidate && !stopped) inv = await inventory(candidate, facet);
    const status = inv
      ? (inv.error ? 'INVENTORY_PARTIAL_OR_FAILED' : inv.inventoryComplete ? 'SOURCE_TERMINAL' : 'SOURCE_PARTIAL')
      : stopped ? 'NOT_RUN_' + stopped
        : result.found.length > 1 ? 'AMBIGUOUS_SOURCE_HIDS'
          : result.error ? 'LOOKUP_PARTIAL_OR_FAILED'
            : result.terminal ? 'NO_EXACT_TITLE_OBSERVED' : 'LOOKUP_BOUNDED';
    rows.push({
      workKey: work.workKey, source, facet, status,
      lookupTerminal: result.terminal, lookupError: result.error,
      exactCandidateCount: result.found.length, candidateHid: candidate?.externalWorkId ?? null,
      sourceCreditCount: Array.isArray(candidate?.authors) ? candidate.authors.length : 0,
      identity: 'NOT_VERIFIED', edition: 'NOT_VERIFIED',
      lookupRequests: index === 0 ? lookupRequests : 0,
      lookupMillis: index === 0 ? lookupMillis : 0,
      lookupShared: index !== 0, inventoryRequests: requests - prior,
      inventoryMillis: Date.now() - began, inventory: inv,
    });
  }
  await checkpoint();
  console.log('MANGAALL_AUDIT|' + source + '|work=' + work.workKey +
    '|rows=' + rows.length + '|requests=' + requests + '|stop=' + (stopped ?? 'NONE'));
}
assert.equal(rows.length, planned.length);
assert.equal(new Set(rows.map(r => r.workKey + ':' + r.facet)).size, planned.length);
await checkpoint();
console.log('MANGAALL_SOURCE_METADATA|source=' + source + '|rows=' + rows.length +
  '|requests=' + requests + '|canonical=NOT_VERIFIED|promotion=FALSE');
