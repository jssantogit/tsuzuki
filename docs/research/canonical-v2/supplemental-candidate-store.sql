-- Research prototype only. Not a SQLDelight migration or Reader grant.
CREATE TABLE supplemental_section_candidate (
    section_key TEXT NOT NULL PRIMARY KEY,
    canonical_title_id TEXT NOT NULL REFERENCES tsuzuki_titles(id) ON DELETE RESTRICT,
    work_provider TEXT NOT NULL,
    work_id TEXT NOT NULL,
    edition_provider TEXT NOT NULL,
    edition_id TEXT NOT NULL,
    section_id TEXT NOT NULL,
    volume INTEGER NOT NULL CHECK(volume BETWEEN 1 AND 1000000),
    ordinal INTEGER NOT NULL CHECK(ordinal BETWEEN 1 AND 1000000),
    UNIQUE(canonical_title_id, work_provider, work_id, edition_provider, edition_id, section_id),
    UNIQUE(canonical_title_id, work_provider, work_id, edition_provider, edition_id, volume, ordinal)
);

CREATE TABLE supplemental_release_candidate (
    source_provider TEXT NOT NULL,
    hid TEXT NOT NULL,
    language TEXT NOT NULL CHECK(length(language) > 0),
    release_id TEXT NOT NULL,
    section_key TEXT NOT NULL REFERENCES supplemental_section_candidate(section_key) ON DELETE RESTRICT,
    capture_sha256 TEXT NOT NULL CHECK(length(capture_sha256) = 64 AND capture_sha256 NOT GLOB '*[^0-9a-f]*'),
    collection_number INTEGER NOT NULL CHECK(collection_number BETWEEN 1 AND 1000000),
    sequence_name TEXT NOT NULL CHECK(length(sequence_name) > 0),
    sequence_number INTEGER NOT NULL CHECK(sequence_number BETWEEN 1 AND 1000000),
    PRIMARY KEY(source_provider, hid, language, release_id)
);

-- Conflict is an error, not an automatic editorial reclassification.
CREATE TRIGGER supplemental_section_candidate_immutable
BEFORE UPDATE ON supplemental_section_candidate
BEGIN
    SELECT RAISE(ABORT, 'immutable section candidate');
END;
CREATE TRIGGER supplemental_release_candidate_immutable
BEFORE UPDATE ON supplemental_release_candidate
BEGIN
    SELECT RAISE(ABORT, 'immutable release candidate');
END;
