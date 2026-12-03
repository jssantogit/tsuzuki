// Nonshipping synthetic contract; no HTTP or upstream selector assumptions.
"use strict";
function validateCatalogPage(input, expected, previous = { cursors: [], locators: [] }) {
  const fail = (reason) => ({ status: "REJECTED", reason, items: [], nextCursor: null, terminal: false });
  if (!expected || expected.provider !== "animeplanet" || typeof expected.scope !== "string" || !expected.scope.trim()) return fail("INVALID_SCOPE");
  if (!input || input.provider !== expected.provider || input.scope !== expected.scope || input.requestCursor !== expected.cursor) return fail("SCOPE_MISMATCH");
  if (!["COMPLETE_PAGE", "PARTIAL", "ACCESS_REFUSED", "RATE_LIMITED", "SOURCE_ERROR"].includes(input.status)) return fail("UNKNOWN_STATUS");
  if (input.status !== "COMPLETE_PAGE") return fail(input.status);
  if (!Array.isArray(input.items) || typeof input.terminal !== "boolean") return fail("INVALID_ENVELOPE");
  if (input.terminal !== (input.nextCursor === null)) return fail("CURSOR_CONTRADICTION");
  if (!input.terminal && (typeof input.nextCursor !== "string" || !input.nextCursor.trim() || input.nextCursor === input.requestCursor || previous.cursors.includes(input.nextCursor))) return fail("CURSOR_LOOP_OR_INVALID");
  if (!input.terminal && input.items.length === 0) return fail("EMPTY_NONTERMINAL");
  const seen = new Set(previous.locators);
  const items = [];
  for (const item of input.items) {
    if (!item || typeof item.title !== "string" || !item.title.trim() || typeof item.sourceLocator !== "string" || !item.sourceLocator.trim()) return fail("INVALID_ITEM");
    // An opaque locator is scoped to this provider, never interpreted as a stable
    // canonical ID. No title-based merge or inferred crosswalk is performed.
    if (seen.has(item.sourceLocator)) return fail("DUPLICATE_LOCATOR");
    if (Object.keys(item).some(k => !["sourceLocator", "title", "format", "aliases", "chapterCount", "volumeCount"].includes(k))) return fail("UNRECOGNIZED_FIELD");
    if (item.format !== undefined && !["MANGA", "MANHWA", "MANHUA", "OTHER", "UNKNOWN"].includes(item.format)) return fail("INVALID_FORMAT");
    if (item.aliases !== undefined && (!Array.isArray(item.aliases) || item.aliases.some(a => typeof a !== "string" || !a.trim()))) return fail("INVALID_ALIASES");
    for (const key of ["chapterCount", "volumeCount"]) if (item[key] !== undefined && item[key] !== null && (!Number.isSafeInteger(item[key]) || item[key] < 0)) return fail("INVALID_COUNT");
    seen.add(item.sourceLocator);
    items.push({ provider: expected.provider, sourceLocator: item.sourceLocator, title: item.title, format: item.format ?? "UNKNOWN", aliases: item.aliases ?? [], chapterCount: item.chapterCount ?? null, volumeCount: item.volumeCount ?? null });
  }
  return { status: "ACCEPTED", items, terminal: input.terminal, nextCursor: input.nextCursor };
}
module.exports = { validateCatalogPage };
