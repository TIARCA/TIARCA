#!/usr/bin/env python3
import struct
import unittest
import zlib
from repository_audit import strict_json,png,jpeg,font,category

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
if __name__=="__main__":unittest.main()
