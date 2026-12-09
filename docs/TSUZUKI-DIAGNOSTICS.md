# Tsuzuki diagnostics v2

Tsuzuki records a small, local structured trace for supported operations. It augments Mihon's existing Logcat and crash handling; it does not upload diagnostics or replace the reading and crash pipeline.

## Structured event schema

The JSONL schema is version `2`. Each event record requires `schemaVersion`, `recordType`, `timestampMillis`, `severity`, `subsystem`, `name`, `sessionId`, `stage`, `outcome`, and `attributes`; `operationId`, `durationMillis`, and `attempt` are optional. `severity` and `subsystem` use uppercase enum names. Event name, stage, and outcome use lowercase underscore form, such as `source_resolve_started`, `preferred_sources`, and `not_found_with_source_failures`. Safe-code attributes retain their uppercase enum code names. Overflow records use `recordType: "dropped_events"` and a count.

The current event names cover source resolution: start, mapping reuse, preferred-source selection, search start/completion/failure, match evaluation, mapping-confirmation failure, and resolution completion. Outcomes distinguish successful resolution, reuse, confirmation, empty results, source failures, typed failures, thrown failures, and cancellation. The resolver's user-facing result semantics remain unchanged.

Production source resolution requires the real `StructuredDiagnosticRecorder` through dependency injection; the no-op recorder is test-only fallback behavior and must not be a default on an injected production constructor.

Attributes are allowlisted: numeric source IDs and bounded counts, booleans for broaden/reuse/auto-confirm/ambiguity, language tags, pseudonymous canonical/Mihon references, confidence values/buckets, fixed error categories, and HTTP status. Typed reading-source failures are mapped to those fixed categories, with bounded HTTP status preserved when available. The sanitizer rejects an invalid schema, UUID, timestamp, duration, or attempt and drops unknown or invalid attributes. It accepts no exception text or arbitrary message. The same sanitized JSON encoding is used for structured Logcat lines and persisted history.

Each process gets a random UUID session ID and a private random salt. Canonical-title and Mihon references use separate salted SHA-256 inputs; they are stable within that recorder process and change after restart. They do not expose the original IDs and are not intended to correlate records across app launches.

## Storage, loss, and incognito

Structured history is stored in the app's private `noBackupFilesDir`. The writer is best effort, uses a bounded queue, and retains at most 5 MiB for up to 3 days. Old records are evicted first. Queue saturation is counted when possible. A crash, full queue, storage error, or bounded export flush can lose recent events; diagnostics must never block or fail the operation being observed.

Incognito mode disables persistent structured history. If reading the preference fails, persistence is disabled. Incognito does not suppress the sanitized Logcat line, which follows Android's normal Logcat retention behavior. The export omits stored structured history while incognito is enabled.

## HTTP and export privacy

Verbose HTTP logging emits only recognized request methods, response status/duration, a fixed allowlist of header names with all values redacted, and bounded body byte counts. URLs, body contents, unrecognized headers, and failure details are suppressed.

The existing Advanced settings export remains one shareable text file. It includes app/device debug information, problematic extension information, an explicit exception when supplied, structured history, and supplemental Logcat. Logcat capture has a 10-second timeout, a 4,000-line request limit, and a 512 KiB output cap. Timeout, nonzero exit, start failure, stuck process, truncation, and incomplete reads are marked; partial output is retained where available. A Logcat failure does not prevent report composition.

The structured section and HTTP logger have the guarantees above. The legacy explicit exception remains verbatim, and supplemental Mihon Logcat can still contain third-party free text or other sensitive content. The export is not wholly sanitized. Review the report before sharing it.

## Physical export smoke

Before merge, validate on a physical device with the tested APK and record its commit SHA, device/Android version, steps, and result:

1. Record a resolver operation and export from the existing Advanced settings flow; verify debug/device data, extensions when applicable, structured history, and supplemental Logcat appear in one shareable text file.
2. Exercise an unavailable Logcat command or equivalent test condition and confirm the report still opens with a fixed partial/unavailable marker.
3. Enable incognito, record an event, export, and confirm the structured history section contains no persisted event from that period.
4. Inspect the structured and verbose HTTP sections for absence of a known test title, URL, credential, cookie, or token. Treat the legacy exception and Logcat sections according to their separate privacy limits above.


## Diagnostics v2 — Wave 1

Wave 1 turns artwork and metadata debugging into correlated traces without widening the privacy surface.

- every structured event may carry a random `workflowId`, `operationId`, `parentOperationId`, and a closed `workflow` enum;
- canonical artwork resolution records observation count, selected provider, presence/absence of artwork, and total duration;
- provider metadata resolution records provider-safe results and duration without titles, URLs, response bodies, or exception text;
- the shared cover component exposes only candidate index/count, request-data presence, fallback, success, and failure signals;
- Continue Reading, canonical Detail, and unified Library emit the same safe image-load trace;
- invariant codes are closed enums; the first guard detects a resolved candidate list that loses request data before rendering;
- recorder health counters distinguish sanitizer rejection and sink failures from a genuinely empty diagnostic history;
- exports begin with a deterministic summary of workflows, failures, invariant violations, dropped events, slow operations, and recorder health;
- App tests scan critical production source for the exact optional/NoOp DI defaults that caused the post-PR #55 artwork/diagnostics wiring regression.

Wave 1 does not add free-form diagnostic messages and does not log manga titles, URLs, credentials, cookies, provider responses, or image request payloads.


## Diagnostics v2 — Wave 2

Wave 2 extends the same correlated, allowlisted diagnostics contract across the reading runtime.

- provider Library refreshes record provider-safe start/fetch/completion events, projected item counts, and duration;
- ContentBinding resolution records bounded Add-on identifiers, persisted-binding hits/misses, resolved binding counts, and duration;
- source-artwork recovery reports a closed invariant when persisted ContentBindings exist but none can be restored into a materialized reading candidate;
- chapter refresh records start, reconciled evidence count, completion, timeout/cancellation, and duration;
- canonical Reader preparation records download-cache hit/miss, selected Add-on, selection-required counts, ready/unavailable/failure outcomes, and duration;
- the actual Reader chapter loader records page-ready count and load duration, including cancellation and failure;
- Reader progress emits bounded checkpoints instead of one event per page, plus completion/history timing;
- canonical downloads record cache reuse, content-option selection requirements, completion/failure, and duration.

Wave 2 deliberately records operational counts and closed identifiers only. Chapter labels, manga titles, source URLs, page URLs, local file paths, provider response content, and exception messages remain outside the structured event schema.

## Diagnostics v2 — Wave 3

Wave 3 adds an explicit reproduction workflow around the structured diagnostics from Waves 1 and 2.

- Advanced settings can start or stop a user-controlled detailed capture. A capture lasts at most 15 minutes by default and expires automatically; its small control state survives process recreation.
- while a detailed capture is active, Reader progress diagnostics can record each progress checkpoint instead of the normal sampled cadence;
- the structured-history section of the next export is scoped to the active or most recently completed capture window. Supplemental Logcat remains independently bounded by line/byte limits and is not time-filtered by the capture window;
- exports include a safe local runtime snapshot with counts for installed/enabled Add-ons, registered integrations, connected account providers, canonical titles, and external Library memberships, plus existing verbose/incognito/extension state;
- the recorder retains only the most recent sanitized structured event as process-local crash context, exposing closed subsystem/event/stage/outcome values and short workflow/operation references;
- the human-readable summary groups events by correlated workflow, reports per-workflow event/operation/failure counts and maximum observed duration, and keeps the global failure/invariant/slow-operation summary from Wave 1;
- a completed capture remains the structured export scope until a newer capture starts, allowing the user to stop reproduction first and export immediately afterward.

The capture feature does not enable remote telemetry and does not relax the structured-event allowlist. It does not persist raw titles, queries, URLs, page content, local file paths, credentials, cookies, tokens, provider bodies, or arbitrary exception text.

### Wave 3 validation checkpoint

The Wave 3 implementation is complete on the stacked diagnostics branch. The final validation gate is a full CI v2.1 run on the complete Wave 1 → Wave 2 → Wave 3 tree. No APK is requested by this checkpoint.

## Logs UI and bootstrap crash recovery

Advanced settings expose a dedicated **Logs** screen instead of mixing log controls with unrelated advanced options.

The primary workflow is explicit:

1. **Start logs** starts a detailed structured capture for up to 15 minutes.
2. **Stop logs** closes the active capture and preserves that window for export.
3. **Clear logs** clears Tsuzuki's persisted structured history, capture-window state, in-process crash context, recorder health counters, the last persisted uncaught crash, and stale shared report files.
4. **Share logs** creates the normal bounded `tsuzuki_logs.txt` report.

The Logs screen intentionally keeps this four-action workflow focused; the old standalone verbose-logging switch is not part of the new Logs UI.

Clearing Tsuzuki logs does **not** claim to erase Android's system Logcat buffers. Logcat is collected on demand during export using the existing bounded collector.

### Crashes during application startup

The uncaught-exception handler is installed from `Application.attachBaseContext`, before normal application graph creation. Process detection keeps this bootstrap path compatible with Android 8 and explicitly excludes the `:error_handler` process. The handler synchronously writes one bounded latest-crash record under the private no-backup application directory before delegating to Android's previous uncaught-exception handler.

The emergency `CrashActivity` runs in the existing `:error_handler` process but no longer extends `BaseActivity`, calls `appGraph`, or uses the normal graph-backed Compose setup. Its emergency share file is served by a dedicated `CrashFileProvider` in that same process, so sharing does not need to start the broken main process. The application process explicitly skips graph initialization for `:error_handler`. This keeps the crash screen usable when dependency injection or another early bootstrap step is itself the failure.

The emergency crash screen can share the persisted stack trace without requiring the main application graph. After a later successful launch, the regular **Share logs** report also includes that latest persisted uncaught-crash record until the user clears it or a newer uncaught crash replaces it.

The persistent crash record is local-only and bounded to one latest stack trace. It is never uploaded automatically. Like the pre-existing explicit exception and supplemental Logcat sections, a stack trace may contain third-party free text; users should review a report before sharing it.

## Collections query diagnostics

Collections/List Builder execution uses the same local-only structured diagnostic pipeline. The runtime records only the execution boundary needed to investigate provider/filter failures:

- `collection_query_planned` identifies that a provider-backed query reached an executable plan;
- `collection_execution_completed` records success, partial bounded-scan completion, cache miss, rejection, provider failure, or cancellation;
- attributes are limited to the allowlisted provider id and bounded result item count;
- the query AST, filter text, List name, manga titles, lookup search text, provider response bodies, URLs, credentials, and exception messages are not recorded.

Draft Preview and persisted List execution share the same planner/runtime, so the diagnostic outcome describes the same execution contract for both paths. A residual scan that reaches its provider-defined budget is reported as a partial result rather than provider exhaustion.


## Catalog rating projection diagnostics (2026-12-06)

Catalog and Search now emit bounded traces to distinguish provider acquisition/enrichment from native-detail-backed search suppression, cross-shelf corroborated deduplication, title-first grouping, and final UI publication. These events are observability only: they do not alter provider selection, identity reconciliation, rating matching, aggregation, grouping, ordering, or rendering.

- `catalog_provider_selected` records allowlisted integration provider codes and whether each provider is actually selected by the surface. Catalog's legacy base lookup selects the first active search/discovery provider; Search can select all active providers.
- `catalog_provider_result` records the selected provider's bounded result count, duration, and closed outcome (`SUCCEEDED`, `EMPTY`, `FAILED`, `THREW`, `TIMEOUT`, `CANCELLED`, or `PARTIAL`). `query_index` identifies the request slot without storing a query: Catalog Discover uses `0=trending` and `1=popular`; Search Discover uses the `DiscoverKind` enum order (`TRENDING`, `POPULAR`, `TOP_RATED`, `FAVORITES`, `RECENTLY_UPDATED`).
- `cache_lookup` records a base-search cache hit separately from provider activity, using the existing bounded cache-status code and item count. Timeout outcomes include coroutine, socket, and Java timeout exceptions; cancellation remains a separate outcome.
- `rating_provider_result` records per-item identity-resolution and rating-match outcomes only during the explicitly started detailed capture.
- `catalog_item_snapshot` records the native row's pseudonymous reference, allowlisted provider code, external-ID count, identity-conflict flag, score-source counts, verified/corroborated evidence counts, and Tsuzuki Rating presence/source count.
- `catalog_identity_link` records a process-session pseudonym for each provider-published external identity. Raw provider work IDs and external IDs are never written.
- `catalog_presentation_projected` records aggregate input/visible/suppressed counts. During detailed capture, `catalog_projection_member` links each suppressed row to its chosen representative across native-detail-backed search and cross-shelf/title-first projections. It distinguishes score sources retained through an exact verified crosswalk from score evidence discarded by presentation-only suppression. Source counts are row-level and include the suppressed row's sources even when the same provider is also present on the representative. A suppressed Tsuzuki Rating aggregate is flagged separately because the aggregate object itself is not merged by the crosswalk step; the final render snapshot shows whether a later refresh recomputed it.
- `catalog_render_ready` records aggregate render counts and, during detailed capture, the final visible item snapshots immediately before state publication.

**Privacy:** `provider_id` is the allowlisted integration code (for example, `mal` or `kitsu`), not a work ID. Native catalog IDs and external identity IDs are represented only by process-session pseudonyms. No raw title, search query, provider payload, URL, rating value, vote total, local path, credential, or exception message is recorded. Per-item snapshots and identity links require the existing user-started, time-bounded Logs capture; ordinary events contain only allowlisted provider codes, aggregate counts, bounded durations/outcomes, cache status, and numeric query indices. No remote telemetry is added.

**Physical smoke:** start Logs before testing; search one affected work at a time in Catalog and Search, then open its Details surface as a control. Stop Logs and export. Correlate the same `catalog_item_ref` across acquisition, rating, projection, and render events. The sequence distinguishes: no provider result, failed/empty rating lookup, rejected identity, rating evidence suppressed by a different representative, rating lost after projection, or a complete render-ready object (which would move the investigation to UI presentation). Numeric rating values are intentionally not logged.

## Provider candidate diagnostics — issue #176 (opt-in)

When the user starts **Logs → Start logs** (a bounded diagnostic capture), the MangaFire lookup now emits one `provider_reading_candidate` event per returned work candidate (up to 20 per query, up to three source-observed title variants). Each event includes its query index, candidate index, Provider ID, public source work ID, source title, up to three aliases, source title URL, a closed match/rejection reason, and **only if supplied by the source** the optional `provider_work_chapter_count`. Missing chapter count means **unknown**, not zero. Do not calculate totals from a number, chapter numbering, first page, or a search hit. If the MangaFire package does not supply a chapter count, no field appears.

Reasons are `SELECTED` (chosen by the evaluator; persistence can still lose to a concurrent edit), `PRIMARY_MATCH_BLOCKED`, `ALIAS_MATCH_BLOCKED`, `ALTERNATE_EDITION`, `FACET_MISMATCH`, and `TITLE_MISMATCH`. The existing summary reports binding counts and whether a lookup was rejected. Timeout stages now distinguish `lookup` from `read`; an exhausted 20-second collection budget must not be mislabeled as chapter transport timeout when no binding exists. These events are **observability only**: no automatic binding threshold is relaxed.

**Privacy exception to the Wave 1–3 baseline:** only while the explicitly started capture remains active, source titles, public MangaFire work IDs, public title URLs, and aliases can be included in local structured history, sanitized Logcat, and the exported report. Normal (non-capture) events remain pseudonymized and contain counts only. The sanitizer permits bounded printable text and only HTTPS `mangafire.to/title/...` URLs with no query strings, fragments, userinfo, or credentials. It rejects other URLs and malformed identity values. Captures expire and can be stopped or cleared through the existing Logs UI; clearing does not erase the Android system Logcat buffer. Review the export before sharing, since source titles reveal reading interests. No network call is added to enrich diagnostics and no remote telemetry is enabled.

**Smoke requirement:** start Logs first, open an unbound title, wait for chapter refresh, stop Logs, and share. Confirm that candidate events include each ID/title/URL/reason, normal diagnostics contain no raw candidates, and any absent source-reported chapter count is shown as unavailable rather than assumed.

## MangaFire lookup-to-Reader provenance (issue #176, follow-up to #181)

An ambiguous title lookup (multiple independent source HIDs matching the same canonical title or active integration alias) is **incomplete** inventory collection, not a completed empty inventory. No binding is created, no chapters are fabricated and downstream reconciliation must not treat the absent snapshot as authoritative deletion of previous support. A genuinely completed search with no work matching is still a completed empty lookup, distinguishable from network failure and unresolved identity.

Each lookup outcome records a closed `lookup_decision` code, without raw names: `SELECTED`, `NO_MATCH`, `MULTIPLE_PRIMARY_IDENTITIES`, or `AMBIGUOUS_EDITION`. The value is a classification of the individual search; it does **not** certify an edition. During the explicitly started Logs capture, every result also carries the actual searched `provider_lookup_title` (bounded/sanitized, opt-in only), source title, HID, URL, aliases, language, and version code. This lets investigators identify which query matched which source record.

When an existing MangaFire binding is reused, or a newly discovered binding is accepted, the detailed capture emits `provider_reading_binding` with its exact HID and pseudonymous canonical title reference. This works even when no lookup runs, so a reused Neverland-like binding no longer becomes unidentifiable in the log. Reading each page emits `provider_reading_page_detail` with a 1-based page index, item count, numeric chapter range multiplied by 1000 (to preserve decimals), and first/last chapter IDs **only when strictly numeric**. The `provider_reading_page` aggregate event still reports total page/observation count. `partial_evidence_count` in the summary records source-attested provisional observations retained on timeout, not a complete snapshot.

All sensitive title/HID/page samples require the temporary user-triggered capture, use strict bounded sanitization, and are included only in the local export. Normal diagnostics contain closed outcome codes and counts only. The numbers and chapter IDs are provenance **for debugging**, not authority to invent missing chapters, bind a duplicate edition or open Reader pages without identity checks. If MangaFire supplies no `chapterCount` in lookup, that field remains absent (unknown).

**Next smoke:** start Logs before opening the work, check candidate and binding events for the same pseudonymous canonical title ref, then inspect lookup decision, per-page ranges and summary for timeout/reconciliation. No extra diagnostic APK should be needed to distinguish duplicate HIDs, wrong source binding, missing early pages or a stalled pagination stage.

### #176 — rastreabilidade do detalhe editorial e timeout por consulta (31/10/2026)

Uma captura detalhada iniciada pelo usuário registra `provider_reading_lookup_attempt` em cada consulta. O evento inicial identifica o índice da consulta, o provider, sua versão e o título pesquisado **somente para MangaFire sob captura detalhada**. A conclusão traz resultado, total de candidatos e duração monotônica; no erro traz `provider_error_code`. Um início sem conclusão, seguido de `provider_reading_evidence stage=lookup outcome=timeout`, identifica qual consulta excedeu o prazo de 20s. Os logs normais não armazenam texto pesquisado.

Cada `provider_reading_candidate` pode incluir `provider_detail_outcome`, um código fechado vindo do Provider: `NOT_NEEDED`, `SKIPPED_IRRELEVANT`, `BUDGET_EXHAUSTED`, `VERIFIED_WITH_ALIASES`, `VERIFIED_NO_ALIASES`, `IDENTITY_MISMATCH`, `INVALID_RESPONSE`, `CHALLENGE_BLOCKED` ou `DETAIL_FAILED`. `http_status` numérico 100–599 aparece apenas se uma chamada de detalhe fracassou com status conhecido. O HTTP 403 e o challenge HTML com HTTP 200 ficam separados de ausência real de metadados. Nenhum erro de transporte livre, corpo HTTP, cookie, cabeçalho ou segredo entra nesses eventos. O código de detalhe é evidência operacional, **não autoridade de vínculo editorial**.

**Compatibilidade negociada:** o Host antigo usa `ignoreUnknownKeys=false`. Por isso, o MangaFire só emite `detailOutcome/detailHttpStatus` quando o Host inclui `diagnosticsVersion: 1` em `reading.lookup`. Sem o campo, retorna exatamente o formato legado **com a correção de aliases ativa**. O Host novo solicita a versão opcional e aceita code7 sem esses metadados. Assim a correção do provider pode ser testada sobre a APK atual sem `MALFORMED_RESULT`; a nova instrumentação estará disponível quando houver uma APK compatível. A publicação ainda requer assinatura, versão monotônica e smoke de integridade/Reader.

O mesmo raciocínio cobre o passo seguinte ao vínculo: `provider_reading_chapter_attempt` marca cada página de capítulos como `started` e, quando houver resposta, `succeeded` ou `failed`. Registra índice 1-based, HID apenas sob captura detalhada/allowlist, quantidade, duração monotônica e `provider_error_code`. Um `started` sem resposta mais um timeout em estágio `read` identifica a página bloqueada. Cursor opaco, labels de capítulos, resposta HTTP e títulos não são serializados; `provider_reading_page_detail` continua documentando somente páginas efetivamente recebidas.

Erros antes de haver candidatos também deixam de ser achatados indiscriminadamente: o gateway mantém os códigos `PACKAGE_INVALID`, `MALFORMED_REQUEST`, `SOURCE_TOO_LARGE`, `SOURCE_READ_ERROR`, `INVOCATION_CONFLICT` e `HOST_ERROR` separadamente de `SCRIPT_ERROR`, `TIMEOUT`, `RUNTIME_DIED` e `MALFORMED_RESULT`. O `provider_error_code` existente carrega apenas o identificador fechado do resultado, nunca stack trace, nome de arquivo, caminho privado ou resposta HTTP.


### #176 — falhas da busca antes de qualquer candidato

A busca de `reading.lookup` pode falhar **antes** do primeiro HID retornar, como nos 403 do MangaFire. Um Provider atualizado, ao receber `diagnosticsVersion:1`, devolve um envelope de falha com `items:[]` e `lookupFailureCode` fechado (`CHALLENGE_BLOCKED`, `HTTP_ERROR`, `INVALID_RESPONSE` ou `UNCLASSIFIED_ERROR`) e `lookupHttpStatus` somente quando o código HTTP 100–599 é observado. **Esse envelope nunca equivale a resultado vazio:** o gateway Host recusa candidatos/cursor junto com falha, valida o código e status, e o transforma em `ProviderCallResult.Failure` com `SOURCE_READ_ERROR`, sem confirmar inventário ou criar binding.

Na captura detalhada `provider_reading_lookup_attempt` encerrada em `failed`, os atributos `error_category` e `http_status` distinguem desafio (`CAPTCHA`, HTTP 403 ou HTML com HTTP 200), erro HTTP comum (`HTTP`), resposta malformada (`MALFORMED_RESPONSE`) e erro não classificado (`UNKNOWN`). Um `started` sem resposta permanece identificável pelo índice da consulta e timeout do Host. Nunca registrar a mensagem livre de exceção, URL assinada, cookies, stack trace ou corpo da resposta.

Compatibilidade: o Provider antigo continua lançando a exceção para Host sem negociação; o Host novo aceita payloads legados sem esses campos e trata falhas do runtime com o código já existente. O novo envelope só é emitido mediante opt-in. Um provider que emita `lookupFailureCode` e candidatos simultaneamente é `MALFORMED_RESULT`, não busca parcial aproveitável. Testes cobrem 403, 503, JSON malformado, desafio HTML HTTP 200, host legado, envelope contraditório e sanitização do log.
