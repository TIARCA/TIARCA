#!/usr/bin/env python3
import struct
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
import zlib
from repository_audit import strict_json,png,jpeg,font,category,apply_reviews,load_reviews,module

class AuditTests(unittest.TestCase):
    def test_strict_json(self):
        self.assertEqual(strict_json('{"a":1}'),{"a":1})
        for value in ('{"a":1,"a":2}','{"a":NaN}'):
            with self.assertRaises(ValueError):strict_json(value)
    def test_png(self):
        def chunk(tag,body):
            return struct.pack(">I",len(body))+tag+body+struct.pack(">I",zlib.crc32(tag+body)&0xffffffff)
        data=b"\x89PNG\r\n\x1a\n"+chunk(b"IHDR",struct.pack(">IIBBBBB",2,3,8,2,0,0,0))+chunk(b"IEND",b"")
        self.assertEqual(png(data),(2,3))
        with self.assertRaises(ValueError):png(data[:-1])
    def test_jpeg_and_font_reject_corrupt_files(self):
        with self.assertRaises(ValueError):jpeg(b"invalid")
        with self.assertRaises(ValueError):font(b"invalid")
    def test_categories(self):
        self.assertEqual(category("app/src/androidTest/java/Test.java"),"test")
        self.assertEqual(category("third_party/lua-5.5.1/lapi.c"),"vendor")
    def test_semantic_review_is_bound_to_exact_blob(self):
        path="app/src/main/java/io/mrarm/irc/config/Example.java"
        rows=[{"path":path,"blob_sha":"a"*40},
              {"path":path+"2","blob_sha":"b"*40},
              {"path":path+"3","blob_sha":"c"*40}]
        entries={path:{"blob_sha":"a"*40,"status":"partial","notes":"targeted review"},
                 path+"2":{"blob_sha":"d"*40,"status":"reviewed","notes":"old revision"}}
        totals=apply_reviews(rows,entries)
        self.assertEqual([r["semantic"] for r in rows],["partial","stale","pending"])
        self.assertEqual(totals["app/config"],{"partial":1,"stale":1,"pending":1,"total":3})
        self.assertEqual(module("app/src/test/java/io/mrarm/irc/config/T.java"),"test/config")
    def test_register_rejects_duplicate_and_unsubstantiated_entries(self):
        entry={"path":"file.java","blob_sha":"a"*40,"status":"reviewed","notes":"checked behavior"}
        with TemporaryDirectory() as temp:
            path=Path(temp)/"register.json"
            path.write_text(json.dumps([entry]),encoding="utf-8")
            self.assertEqual(load_reviews(path),{"file.java":entry})
            for invalid in ([entry,entry],[dict(entry,notes="")],[dict(entry,blob_sha="HEAD")]):
                path.write_text(json.dumps(invalid),encoding="utf-8")
                with self.assertRaises(ValueError):load_reviews(path)
if __name__=="__main__":unittest.main()
