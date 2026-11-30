"""Exercise an isolated candidate store beside the actual canonical title/chapter DDL."""
import hashlib
import json
import sqlite3
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
SCHEMA = ROOT / "data/src/main/sqldelight/tachiyomi/data"
PROTOTYPE = Path(__file__).with_name("supplemental-candidate-store.sql")


def section_key(identity):
    # Versioned array encoding avoids concatenation delimiter collisions.
    return hashlib.sha256(json.dumps(
        ["supplemental-section-v1", *identity], ensure_ascii=False,
        separators=(",", ":"),
    ).encode()).hexdigest()


def open_db(path):
    db = sqlite3.connect(path)
    db.execute("PRAGMA foreign_keys=ON")
    return db


def insert_exact(db, table, row, key_columns):
    # Only fixed internal table/column names are passed by callers.
    placeholders = ", ".join("?" for _ in row)
    where = " AND ".join(f"{key}=?" for key in key_columns)
    key = row[:len(key_columns)]
    existing = db.execute(f"SELECT * FROM {table} WHERE {where}", key).fetchone()
    if existing is None:
        db.execute(f"INSERT INTO {table} VALUES ({placeholders})", row)
    elif existing != row:
        raise ValueError("candidate identity conflict")


def stage(db, identity, volume, ordinal, source, observed):
    # Non-shipping candidate staging only. No canonical chapter or Reader writes.
    key = section_key(identity)
    with db:
        insert_exact(db, "supplemental_section_candidate",
                     (key, *identity, volume, ordinal), ("section_key",))
        insert_exact(db, "supplemental_release_candidate",
                     (*source, key, *observed), ("source_provider", "hid", "language", "release_id"))
    return key


class SupplementalStoreTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.path = Path(self.temp.name) / "research.sqlite"
        self.db = open_db(self.path)
        self.addCleanup(lambda: self.db.close())
        for name, marker in (
            ("tsuzuki_titles.sq", "getTsuzukiTitleById:"),
            ("tsuzuki_canonical_chapters.sq", "getTsuzukiCanonicalChaptersByTitle:"),
        ):
            self.db.executescript((SCHEMA / name).read_text().split(marker)[0])
        self.db.executescript(PROTOTYPE.read_text())
        self.db.executemany("INSERT INTO tsuzuki_titles VALUES (?, ?, ?, 1, 1)",
                            [("title", "Fixture", "CONFIRMED"), ("other", "Other", "CONFIRMED")])
        self.db.execute("""INSERT INTO tsuzuki_canonical_chapters
            (id, canonical_title_id, display_number, type, confidence, created_at, updated_at)
            VALUES ('regular', 'title', '63', 'REGULAR', 1, 1, 1)""")
        self.db.commit()
        self.identity = ("title", "publisher", "work", "publisher", "edition", "final")
        self.source = ("source", "hid", "en", "release")
        self.observed = ("a" * 64, 66, "plus", 4)

    def stage(self, identity=None, source=None, observed=None, volume=17, ordinal=4):
        return stage(self.db, identity or self.identity, volume, ordinal,
                     source or self.source, observed or self.observed)

    def test_restart_and_idempotence(self):
        key = self.stage()
        self.db.close()
        self.db = open_db(self.path)
        self.assertEqual(self.stage(), key)
        self.assertEqual(self.db.execute("SELECT count(*) FROM supplemental_release_candidate").fetchone()[0], 1)
        self.assertEqual(self.db.execute("SELECT section_key FROM supplemental_release_candidate").fetchone()[0], key)

    def test_distinct_editions_and_languages(self):
        key = self.stage()
        other_edition = (*self.identity[:4], "color", self.identity[-1])
        color = self.stage(identity=other_edition, source=("source", "color-hid", "en", "release"))
        self.assertNotEqual(color, key)
        self.assertEqual(self.stage(source=("source", "hid", "pt-br", "release")), key)

    def test_conflict_rolls_back_new_section(self):
        self.stage()
        other = (*self.identity[:-1], "another")
        with self.assertRaises(ValueError):
            self.stage(identity=other, ordinal=3)
        self.assertEqual(self.db.execute("SELECT count(*) FROM supplemental_section_candidate").fetchone()[0], 1)

    def test_ordinal_collision(self):
        self.stage()
        with self.assertRaises(sqlite3.IntegrityError):
            self.stage(identity=(*self.identity[:-1], "another"), source=("source", "hid", "en", "other"))

    def test_changed_digest_does_not_overwrite(self):
        self.stage()
        with self.assertRaises(ValueError):
            self.stage(observed=("b" * 64, 66, "plus", 4))

    def test_unlinked_title_and_invalid_digest_fail(self):
        with self.assertRaises(sqlite3.IntegrityError):
            self.stage(identity=("missing", *self.identity[1:]))
        with self.assertRaises(sqlite3.IntegrityError):
            self.stage(observed=("invalid", 66, "plus", 4))
        self.assertEqual(self.db.execute("SELECT count(*) FROM supplemental_section_candidate").fetchone()[0], 0)

    def test_candidate_never_writes_canonical_chapter(self):
        before = self.db.execute("SELECT * FROM tsuzuki_canonical_chapters").fetchall()
        self.stage()
        self.assertEqual(self.db.execute("SELECT * FROM tsuzuki_canonical_chapters").fetchall(), before)
        self.assertEqual(self.db.execute("SELECT count(*) FROM tsuzuki_canonical_chapters").fetchone()[0], 1)

    def test_no_update_or_cascade_delete(self):
        self.stage()
        with self.assertRaises(sqlite3.IntegrityError):
            self.db.execute("UPDATE supplemental_release_candidate SET collection_number=67")
        with self.assertRaises(sqlite3.IntegrityError):
            self.db.execute("DELETE FROM tsuzuki_titles WHERE id='title'")


if __name__ == "__main__":
    unittest.main(verbosity=2)
