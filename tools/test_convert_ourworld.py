"""Synthetic fixtures only. Run with: python -m unittest discover -s tools"""
import hashlib
from pathlib import Path
import sqlite3
from tempfile import TemporaryDirectory
import unittest

from convert_ourworld import convert, split_body


def build_fixture(path):
    db = sqlite3.connect(path)
    try:
        db.executescript("""
            PRAGMA user_version=15;
            CREATE TABLE copies(id TEXT PRIMARY KEY, name TEXT, prompt TEXT);
            CREATE TABLE threads(id TEXT PRIMARY KEY,copy_id TEXT,title TEXT,story_order INTEGER,updated INTEGER);
            CREATE TABLE messages(id INTEGER PRIMARY KEY,thread_id TEXT,role TEXT,body TEXT,complete INTEGER);
            INSERT INTO copies VALUES('a','孤岛','PRIVATE_PROMPT'),('b','其他副本','DO_NOT_EXPORT');
            INSERT INTO threads VALUES('t2','a','第二章',2,10),('t1','a','第一章',1,30),('other','b','另一章',1,30);
            INSERT INTO messages VALUES
              (1,'other','assistant','OTHER_COPY',1),
              (2,'t2','assistant','归航',1),
              (3,'t1','user','USER_INPUT',1),
              (4,'t1','assistant','风起🌊',1),
              (5,'t1','assistant','UNFINISHED',0),
              (6,'t1','assistant','潮平',1);
        """)
        db.commit()
    finally:
        db.close()


class Migration(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.db = Path(temp.name, "样书.db")
        self.book = Path(temp.name, "单书.wbook")
        build_fixture(self.db)

    def test_order_scope_and_read_only(self):
        before = self.db.read_bytes()
        self.assertEqual((2, 3), convert(self.db, 1, self.book))
        self.assertEqual(before, self.db.read_bytes())
        raw = self.book.read_bytes()
        self.assertEqual(raw[:8], b"WRTBOOK\n")
        self.assertEqual(raw[-32:], hashlib.sha256(raw[:-32]).digest())
        for private in [b"PRIVATE_PROMPT", b"USER_INPUT", b"UNFINISHED", b"OTHER_COPY"]:
            self.assertNotIn(private, raw)
        self.assertLess(raw.index("风起🌊\n\n潮平".encode()), raw.index("归航".encode()))

    def test_never_overwrite(self):
        self.book.write_bytes(b"existing")
        with self.assertRaises(FileExistsError):
            convert(self.db, 1, self.book)
        self.assertEqual(b"existing", self.book.read_bytes())

    def test_bad_copy_version_or_wal(self):
        with self.assertRaises(ValueError):
            convert(self.db, 77, self.book)
        db = sqlite3.connect(self.db)
        db.execute("PRAGMA user_version=16")
        db.close()
        with self.assertRaises(ValueError):
            convert(self.db, 1, self.book)
        Path(str(self.db) + "-wal").write_bytes(b"not merged")
        with self.assertRaisesRegex(ValueError, "日志"):
            convert(self.db, 1, self.book)
        self.assertFalse(self.book.exists())

    def test_unicode_split(self):
        self.assertEqual(["甲" * 249_999, "🌊乙"], list(split_body("甲" * 249_999 + "🌊乙")))
