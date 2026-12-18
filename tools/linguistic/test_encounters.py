"""Run the reader's actual history SQL against synthetic in-memory locations, without Room."""
from pathlib import Path
import re
import sqlite3
import unittest

SRC = Path(__file__).resolve().parents[2] / "app/src/main/java/com/hanreader/app"
HISTORY = (SRC / "reader/WordHistory.kt").read_text(encoding="utf-8")
QUERIES = dict((name, literal.strip('"')) for literal, name in re.findall(
    r'@Query\(("""[^"]*"""|"[^"]*")\)\s+abstract\s+(?:suspend\s+)?fun\s+(\w+)', HISTORY))
DAY = 86_400_000
FIRST = 1_700_000_000_000


class EncounterTests(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.row_factory = sqlite3.Row
        self.db.execute("PRAGMA foreign_keys = ON")
        self.db.execute("CREATE TABLE books(id INTEGER PRIMARY KEY)")
        self.db.execute("INSERT INTO books VALUES (1), (2)")
        # Use the app's migrations, including the nullable field added for old encounters.
        sql = (SRC / "Storage.kt").read_text(encoding="utf-8")
        for statement in re.findall(r'db\.execSQL\("([^"]+)"\)', sql):
            if statement.startswith(("CREATE TABLE IF NOT EXISTS `reading_fragments`",
                                     "CREATE TABLE IF NOT EXISTS `word_encounters`",
                                     "ALTER TABLE word_encounters ")):
                self.db.execute(statement)
        for index in (1, 2):
            self.db.execute("""INSERT INTO reading_fragments
                (id, sourceKey, bookId, title, chapterTitle, chapter, block, textStart, text)
                VALUES (?, ?, ?, 'test', 'test', 1, 0, 0, 'charge charge charge')""",
                (str(index), f"book:{index}", index))

    def position(self, key, book=1, offset=0, language="en-US", unassisted=None):
        self.db.execute("""INSERT OR IGNORE INTO word_encounters
            (id, fragmentId, language, lemma, original, start, end, firstSeen, lookups, firstWithoutHint)
            VALUES (?, ?, ?, 'charge', 'charge', ?, ?, ?, 0, ?)""",
            (key, str(book), language, offset, offset + 6, FIRST, unassisted))

    def lookup(self, key, increment=1, word=None, reading=None, meaning=None):
        self.db.execute(QUERIES["updateLookup"], dict(id=key, increment=increment,
                                                      word=word, reading=reading, meaning=meaning))

    def test_daily_review_uses_the_same_occurrence_for_a_corrected_phrase(self):
        self.db.execute("CREATE TABLE book_words(bookId INTEGER, word TEXT, ignored INTEGER)")
        self.position("a")
        self.position("b", offset=7)
        self.lookup("a", 1, "charge up", "verb", "зарядить")
        self.lookup("b", 1, "charge up", "verb", "зарядить")
        self.lookup("a", 0, "charge up", "verb", "подзарядить")
        params = dict(language="en-US", since=0, midnight=FIRST, tomorrow=FIRST + DAY)
        row = self.db.execute(QUERIES["recentWords"], params).fetchone()
        self.assertEqual((row["lemma"], row["assistedPlaces"]), ("charge up", 2))
        query = QUERIES["recentExample"]
        example = self.db.execute(query, dict(params, lemma="charge up")).fetchone()
        self.assertEqual((example["lookupReading"], example["lookupMeaning"], example["lookups"]),
                         ("verb", "подзарядить", 1))
        self.assertIsNone(self.db.execute(query, dict(params, lemma="charge")).fetchone())

    def counts(self, method="adaptiveHistory"):
        row = self.db.execute(QUERIES[method], dict(language="en-US", lemmas="charge")).fetchone()
        return tuple(row[field] for field in ("encounters", "lookups", "unassisted", "unassistedDays"))

    def test_revisits_and_repeated_taps_do_not_create_adaptive_evidence(self):
        self.position("a", unassisted=FIRST)
        self.position("a", unassisted=FIRST + 2 * DAY)
        self.assertEqual(self.counts(), (1, 0, 1, 1))
        for _ in range(3):
            self.lookup("a")
        self.assertEqual(self.counts(), (1, 1, 0, 0))
        self.assertEqual(self.counts("familiarity"), (1, 3, 0, 0))

    def test_missing_help_history_and_later_hint_removal(self):
        self.position("old")
        self.assertEqual(self.counts(), (1, 0, 0, 0))
        for day in (0, 2):
            self.db.execute(QUERIES["markWithoutHint"], dict(id="old", at=FIRST + DAY * day))
        self.assertEqual(self.db.execute("SELECT firstWithoutHint FROM word_encounters").fetchone()[0], FIRST)
        self.position("help", offset=7)
        self.lookup("help")
        self.db.execute(QUERIES["markWithoutHint"], dict(id="help", at=FIRST + 2 * DAY))
        self.assertIsNone(self.db.execute(
            "SELECT firstWithoutHint FROM word_encounters WHERE id = 'help'").fetchone()[0])
        self.assertEqual(self.counts(), (2, 1, 1, 1))

    def test_cross_book_days_language_and_deletion(self):
        self.position("a", unassisted=FIRST)
        self.position("b", offset=7, unassisted=FIRST)
        self.position("c", book=2, unassisted=FIRST + 2 * DAY)
        self.position("other", book=2, language="es-ES", unassisted=FIRST + 4 * DAY)
        self.assertEqual(self.counts(), (3, 0, 3, 2))
        self.db.execute("DELETE FROM books WHERE id = 2")
        self.assertEqual(self.counts(), (2, 0, 2, 1))

    def test_scoped_places_require_the_right_language_and_no_lookup(self):
        self.position("a", unassisted=FIRST)
        query = QUERIES["adaptivePlaces"]
        self.assertIsNone(self.db.execute(query, dict(language="es-ES", ids="a")).fetchone())
        self.assertIsNone(self.db.execute(query, dict(language="en-US", ids="b")).fetchone())
        args = dict(language="en-US", ids="a")
        self.assertIsNotNone(self.db.execute(query, args).fetchone()["unassistedDay"])
        self.lookup("a")
        self.assertIsNone(self.db.execute(query, args).fetchone()["unassistedDay"])

    def test_dictionary_panel_separates_places_taps_and_days(self):
        self.position("a", unassisted=FIRST)
        self.position("b", offset=7, unassisted=FIRST)
        self.position("c", book=2, unassisted=FIRST + 2 * DAY)
        for _ in range(4):
            self.lookup("a")
        row = self.db.execute(QUERIES["evidence"], dict(language="en-US", lemma="charge")).fetchone()
        self.assertEqual(dict(row), dict(encounters=3, lookups=4, lookupPlaces=1, sources=2,
                                         unassisted=2, unassistedDays=2))
