#!/usr/bin/env python3
"""Narrow host-only regression: LocalQa.java + its Java harness, no Android doubles.

Only javac/java run. Existing catalog bytes are read on the host; fixture/classes
live in an automatically cleaned temp directory. No APK, device or network work.
"""
import hashlib
import json
from pathlib import Path
import struct
import subprocess
import tempfile
import unittest

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
SOURCE = HERE.parent / "src/com/xiaobai/core"
CATALOG = ROOT / "device/data/xiaobai-qa.json"


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


class LocalQaTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix="local-qa-host-")
        cls.addClassCleanup(cls.temp.cleanup)
        cls.work = Path(cls.temp.name)
        cls.classes = cls.work / "classes"
        cls.classes.mkdir()
        cls.empty_sources = cls.work / "empty-sourcepath"
        cls.empty_sources.mkdir()
        paths = [*SOURCE.glob("*.java"), CATALOG, HERE / "LocalQaHarness.java", Path(__file__)]
        cls.hashes = {path: digest(path) for path in paths}
        command = ["javac", "-encoding", "UTF-8", "--release", "8", "-Xlint:all,-options", "-Werror",
                   "-sourcepath", str(cls.empty_sources), "-classpath", str(cls.classes),
                   "-d", str(cls.classes), str(SOURCE / "LocalQa.java"), str(HERE / "LocalQaHarness.java")]
        result = subprocess.run(command, capture_output=True, text=True, timeout=30)
        if result.returncode:
            raise AssertionError(result.stdout + result.stderr)

    @classmethod
    def tearDownClass(cls):
        for path, expected in cls.hashes.items():
            if digest(path) != expected:
                raise AssertionError("host regression changed input: " + str(path))

    def run_java(self, case, *args):
        result = subprocess.run(["java", "-Xmx64m", "-cp", str(self.classes),
                                 "com.xiaobai.core.LocalQaHarness", case, *map(str, args)],
                                capture_output=True, text=True, timeout=15)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn(case + " OK checks=", result.stdout)
        return result.stdout

    def test_empty_canonical_alias_and_metadata(self):
        self.run_java("basic")

    def test_conservative_normalization_and_unicode(self):
        self.run_java("normalization")

    def test_no_substring_negation_quote_or_command_rewrite(self):
        self.run_java("conservative")

    def test_invalid_queries_and_raw_length_guard(self):
        self.run_java("invalid-query")

    def test_invalid_catalog_fields(self):
        self.run_java("invalid-entry")

    def test_exact_field_entry_and_alias_limits(self):
        self.run_java("field-limits")

    def test_exact_index_key_limit_and_overflow(self):
        self.run_java("key-limit")

    def test_exact_total_text_limit_and_atomic_failure(self):
        self.run_java("text-limit")

    def test_duplicate_collapse_and_cross_row_conflict(self):
        self.run_java("collisions")

    def test_defensive_copies_readonly_map_and_no_query_growth(self):
        self.run_java("immutable")

    def test_concurrent_readers(self):
        self.run_java("concurrent")

    def test_all_345_entries_and_761_catalog_aliases(self):
        # Parse only in the host test adapter, not in the production Java index.
        rows = json.loads(CATALOG.read_text(encoding="utf-8"))
        self.assertEqual(len(rows), 345)
        self.assertEqual(sum(len(row["keywords"]) for row in rows), 761)
        self.assertEqual(len({key for row in rows for key in [row["question"], *row["keywords"]]}), 761)
        fixture = self.work / "qa-fixture.bin"
        with fixture.open("wb") as output:
            def integer(value):
                output.write(struct.pack(">i", value))

            def string(value):
                encoded = value.encode("utf-8")
                integer(len(encoded))
                output.write(encoded)

            integer(len(rows))
            for row in rows:
                self.assertEqual(set(row), {"question", "keywords", "answer", "face"})
                string(row["question"])
                string(row["answer"])
                integer(row["face"])
                integer(len(row["keywords"]))
                for keyword in row["keywords"]:
                    string(keyword)
        result = self.run_java("catalog", fixture)
        self.assertIn("entries=345 keys=761 canonical_hits=345 alias_hits=761 total_chars=25153", result)

    def test_dependency_and_output_surface(self):
        source = (SOURCE / "LocalQa.java").read_text(encoding="utf-8")
        imports = {line.strip() for line in source.splitlines() if line.startswith("import ")}
        self.assertEqual(imports, {"import java.util." + name + ";"
                                  for name in ("Collections", "Map", "Set", "TreeMap", "TreeSet")})
        for dependency in ("android.", "org.json", "java.io.", "java.nio.", "java.net.", "System.",
                           "Runtime.", "Thread", "Decision", "LocalRouter"):
            self.assertNotIn(dependency, source)
        self.assertEqual({path.name for path in self.classes.rglob("*.class")},
                         {"LocalQa.class", "LocalQa$Entry.class", "LocalQaHarness.class"})


if __name__ == "__main__":
    unittest.main(verbosity=2)
