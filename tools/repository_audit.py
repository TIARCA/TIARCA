#!/usr/bin/env python3
"""Read every tracked blob at a pinned baseline or exact current revision.

No checkout mutation and no execution of code being inspected. Findings are
candidates for human review, except verifiable format/integrity errors.
The full TSV/JSON reports are retained as Actions artifacts, not truncated logs.
"""
import argparse
import ast
import base64
import collections
import csv
import hashlib
import io
import json
import re
import struct
import subprocess
import tarfile
import xml.etree.ElementTree as ET
import zipfile
import zlib
from pathlib import Path, PurePosixPath

BASELINE = "93bb75f35eb6c97353ffa75d811831861163c8b8"
VENDOR_SHA256 = "1c4b4068d67061f2a2231ad2b5422e77acea1487ea9890f6320af614f4373dce"
VENDOR = "third_party/lua-5.5.1/"
BINARY = {".png", ".jpg", ".jpeg", ".ttf", ".jar"}
SOURCE = {".java", ".c", ".h", ".lua", ".py", ".sh", ".gradle", ".pro"}
PATTERNS = {
    "todo": re.compile(r"\b(?:TODO|FIXME|HACK|XXX)\b"),
    "limit-candidate": re.compile(r"\b(?:MAX_|LIMIT_|[A-Z_]*_LIMIT\b|[A-Z_]*_CAP\b|[A-Z_]*_TIMEOUT\b|[A-Z_]*_BUDGET\b)|\bLIMIT\s+\d+\b"),
    "legacy-candidate": re.compile(r"\b(?:legacy|deprecated|obsolete|compatibility)\b|@Deprecated", re.I),
    "ignored-error-candidate": re.compile(r"catch\s*\([^)]*\b(?:ignored|ignore)\b|except\s+(?:Exception|BaseException)\s*:"),
    "lifecycle-candidate": re.compile(r"\bfinalize\s*\(|\bnew\s+Thread\s*\(|\bExecutors\.new"),
    "security-review-candidate": re.compile(r"\b(?:setJavaScriptEnabled|addJavascriptInterface|setAllowFileAccess|HostnameVerifier|X509TrustManager|REQUEST_INSTALL_PACKAGES|usesCleartextTraffic|android:exported|PendingIntent\.FLAG_MUTABLE)\b"),
}
RESOURCE_REF = re.compile(r"\bR\.([a-z][a-z0-9_]*)\.([a-zA-Z0-9_]+)|(?<![\w:])@(?:\+)?([a-z][a-z0-9_]*)/([a-zA-Z0-9_.]+)")
LINK = re.compile(r"\]\(([^\s)]+)\)")
def git(*args):
    return subprocess.check_output(["git", *args])

def category(path):
    if path.startswith("third_party/"): return "vendor"
    if "/src/test/" in path or "/src/androidTest/" in path: return "test"
    if path.startswith("app/src/main/res/"): return "resources"
    if path.startswith("app/src/main/java/"): return "app-java"
    if path.startswith("chatlib/"): return "chatlib"
    if path.startswith("tools/"): return "tools"
    if path.startswith("docs/"): return "docs"
    return "other"

def inventory(revision):
    rows = []
    for line in git("ls-tree", "-r", "-z", "-l", "--full-tree", revision).split(b"\0"):
        if not line: continue
        meta, name = line.split(b"\t", 1)
        mode, kind, oid, length = meta.decode("ascii").split()
        path = name.decode("utf-8")
        if kind != "blob":
            raise ValueError(f"Uninventoried Git object: {path} ({kind})")
        rows.append(dict(path=path, blob_sha=oid, mode=mode, bytes=int(length), category=category(path)))
    return sorted(rows, key=lambda row: row["path"])

def strict_json(text):
    def pairs(items):
        result = {}
        for k, v in items:
            if k in result: raise ValueError("Duplicate JSON key: " + k)
            result[k] = v
        return result
    def invalid(value):
        raise ValueError("Non-standard JSON constant: " + value)
    return json.loads(text, object_pairs_hook=pairs, parse_constant=invalid)

def png(data):
    if data[:8] != b"\x89PNG\r\n\x1a\n": raise ValueError("PNG signature")
    offset, dimensions, ended = 8, None, False
    while offset + 12 <= len(data):
        size = struct.unpack_from(">I", data, offset)[0]
        end = offset + size + 12
        if end > len(data): raise ValueError("Truncated PNG chunk")
        tag = data[offset+4:offset+8]
        payload = data[offset+8:end-4]
        if zlib.crc32(tag+payload) & 0xffffffff != struct.unpack_from(">I", data, end-4)[0]:
            raise ValueError("PNG chunk CRC")
        if offset == 8:
            if tag != b"IHDR" or size != 13: raise ValueError("Missing PNG IHDR")
            dimensions = struct.unpack_from(">II", payload)
            if not all(dimensions): raise ValueError("Invalid PNG dimensions")
        offset = end
        if tag == b"IEND":
            if size or end != len(data): raise ValueError("Invalid PNG end")
            ended = True
            break
    if not ended: raise ValueError("Missing PNG IEND")
    return dimensions

def jpeg(data):
    if data[:2] != b"\xff\xd8" or data[-2:] != b"\xff\xd9":
        raise ValueError("JPEG SOI/EOI")
    pos = 2
    while pos < len(data):
        if data[pos] != 255: raise ValueError("JPEG marker")
        while pos < len(data) and data[pos] == 255: pos += 1
        if pos >= len(data): break
        marker = data[pos]; pos += 1
        if marker in (0xDA, 0xD9): break
        if marker == 1 or 0xD0 <= marker <= 0xD7: continue
        if pos + 2 > len(data): break
        length = struct.unpack_from(">H", data, pos)[0]
        if length < 2 or pos + length > len(data): raise ValueError("JPEG segment length")
        if marker in (0xc0,0xc1,0xc2,0xc3,0xc5,0xc6,0xc7,0xc9,0xca,0xcb,0xcd,0xce,0xcf):
            if length < 8: raise ValueError("JPEG SOF")
            h,w = struct.unpack_from(">HH",data,pos+3)
            if not w or not h: raise ValueError("JPEG dimensions")
            return w,h
        pos += length
    raise ValueError("Missing JPEG frame dimensions")

def font(data):
    if len(data) < 12 or data[:4] not in (b"\x00\x01\x00\x00", b"OTTO", b"true"):
        raise ValueError("Font signature")
    count = struct.unpack_from(">H",data,4)[0]
    if not count or 12 + count*16 > len(data): raise ValueError("Font directory")
    for pos in range(12,12+count*16,16):
        offset, size = struct.unpack_from(">II",data,pos+8)
        if offset + size > len(data): raise ValueError("Font table bounds")
    return count

def read_all(rows):
    # Git itself returns immutable blob bytes, including files absent from the
    # current checkout. Verify content hashes independently, not only paths.
    proc = subprocess.Popen(["git","cat-file","--batch"], stdin=subprocess.PIPE, stdout=subprocess.PIPE)
    try:
        for row in rows:
            proc.stdin.write((row["blob_sha"]+"\n").encode("ascii"))
            proc.stdin.flush()
            header = proc.stdout.readline().decode("ascii").split()
            if len(header)!=3 or header[0]!=row["blob_sha"] or header[1]!="blob":
                raise ValueError("Cannot read blob "+row["path"])
            length=int(header[2]); data=proc.stdout.read(length)
            if len(data)!=length or proc.stdout.read(1)!=b"\n" or length!=row["bytes"]:
                raise ValueError("Truncated blob "+row["path"])
            expected=hashlib.sha1(b"blob "+str(length).encode()+b"\0"+data).hexdigest()
            if expected!=row["blob_sha"]: raise ValueError("Git blob mismatch "+row["path"])
            yield row,data
        proc.stdin.close()
        if proc.wait()!=0: raise ValueError("git cat-file failed")
    finally:
        if proc.poll() is None: proc.kill();proc.wait()
        proc.stdout.close()

def module(path):
    if path.startswith("app/src/main/java/io/mrarm/irc/"):
        tail = path.removeprefix("app/src/main/java/io/mrarm/irc/")
        return "app/" + (tail.split("/")[0] if "/" in tail else "core")
    if path.startswith("app/src/test/java/io/mrarm/irc/"):
        tail = path.removeprefix("app/src/test/java/io/mrarm/irc/")
        return "test/" + (tail.split("/")[0] if "/" in tail else "core")
    return category(path)

def load_reviews(path):
    if path is None:
        return {}
    data = strict_json(path.read_text(encoding="utf-8"))
    if not isinstance(data, list):
        raise ValueError("Semantic register must be a list")
    reviews = {}
    for entry in data:
        if not isinstance(entry, dict) or set(entry) != {"path", "blob_sha", "status", "notes"}:
            raise ValueError("Invalid semantic register entry")
        name, sha, status, notes = (entry[key] for key in ("path", "blob_sha", "status", "notes"))
        if (not isinstance(name, str) or not name or name in reviews
                or not isinstance(sha, str) or not re.fullmatch(r"[0-9a-f]{40}", sha)
                or status not in ("partial", "reviewed", "reviewed-open")
                or not isinstance(notes, str) or not notes.strip()):
            raise ValueError("Invalid or duplicate semantic register entry: " + str(name))
        reviews[name] = entry
    return reviews

def apply_reviews(rows, reviews):
    for row in rows:
        row["module"] = module(row["path"])
        review = reviews.get(row["path"])
        row["semantic"] = "pending"
        row["semantic_notes"] = ""
        if review:
            row["semantic"] = (review["status"] if review["blob_sha"] == row["blob_sha"] else "stale")
            row["semantic_notes"] = review["notes"]
    totals = collections.defaultdict(collections.Counter)
    for row in rows:
        totals[row["module"]][row["semantic"]] += 1
    return {name: dict(counts, total=sum(counts.values())) for name, counts in sorted(totals.items())}

def inspect(rows, output, vendor_archive, revision=BASELINE, reviews=None):
    findings=[]; texts={}; resources=collections.defaultdict(set)
    refs=collections.defaultdict(set); duplicates=collections.defaultdict(list)
    fingerprint=collections.defaultdict(list)
    def finding(path,kind,detail,line=None,severity="candidate"):
        findings.append(dict(path=path,kind=kind,line=line,detail=detail,severity=severity))
    upstream=None
    upstream_error=None
    if vendor_archive:
        try:
            raw=Path(vendor_archive).read_bytes()
            if hashlib.sha256(raw).hexdigest()!=VENDOR_SHA256:
                raise ValueError("Upstream Lua archive checksum mismatch")
            with tarfile.open(fileobj=io.BytesIO(raw),mode="r:gz") as tar:
                upstream={PurePosixPath(member.name).name:tar.extractfile(member).read()
                          for member in tar.getmembers() if member.isfile() and
                          member.name.startswith("lua-5.5.1/src/") and
                          PurePosixPath(member.name).suffix in (".c",".h")}
        except (OSError,ValueError,tarfile.TarError) as error:
            upstream_error=str(error)
    for row,data in read_all(rows):
        path=row["path"]; ext=PurePosixPath(path).suffix.lower()
        checks=["git_blob_sha1","byte_count"]; row.update(checks=checks,semantic="pending")
        duplicates[row["blob_sha"]].append(path)
        try:
            if row["mode"] not in ("100644","100755"):
                finding(path,"file-mode",row["mode"])
            if ext in BINARY:
                if ext==".png": row["dimensions"]=png(data);checks.append("png_chunks_crc_dimensions")
                elif ext in (".jpg",".jpeg"): row["dimensions"]=jpeg(data);checks.append("jpeg_markers_dimensions")
                elif ext==".ttf": row["font_tables"]=font(data);checks.append("font_table_bounds")
                else:
                    with zipfile.ZipFile(io.BytesIO(data)) as jar:
                        if jar.testzip() is not None: raise ValueError("JAR CRC")
                        row["jar_entries"]=len(jar.namelist());checks.append("jar_zip_crc")
            else:
                text=data.decode("utf-8",errors="strict")
                if "\0" in text: raise ValueError("Unexpected NUL in text")
                checks.append("utf8");texts[path]=text
                if ext==".xml":
                    root=ET.fromstring(text);checks.append("xml_parse")
                    match=re.match(r"app/src/(?:main|debug|fdroid)/res/([^/]+)/(.+)",path)
                    if match:
                        folder, leaf=match.groups();typ=folder.split("-")[0]
                        if typ=="values":
                            for child in root:
                                name=child.attrib.get("name")
                                if not name: continue
                                item_type=child.attrib.get("type") if child.tag=="item" else child.tag
                                if item_type in ("string-array","integer-array"):item_type="array"
                                if item_type=="declare-styleable":item_type="styleable"
                                if item_type:resources[(item_type,name)].add(path)
                        else:resources[(typ,leaf.split(".")[0])].add(path)
                elif ext==".json":strict_json(text);checks.append("json_parse_unique_keys")
                elif ext==".py":ast.parse(text,filename=path);checks.append("python_ast")
                elif ext==".sh" or path=="gradlew":
                    result=subprocess.run(["bash","-n"],input=data,capture_output=True)
                    if result.returncode:raise ValueError("Shell syntax: "+result.stderr.decode("utf-8",errors="replace"))
                    checks.append("bash_syntax")
                elif ext==".base64":base64.b64decode("".join(text.split()),validate=True);checks.append("base64_decode")
                if ext in SOURCE or ext==".xml":
                    checks.append("review_candidate_scan")
                    for number,line in enumerate(text.splitlines(),1):
                        for kind,pattern in PATTERNS.items():
                            if pattern.search(line):
                                finding(path,kind,line.strip()[:240],number)
                    if ext in SOURCE and row["category"] not in ("vendor","test"):
                        # Exact normalized multi-line blocks only. These are
                        # candidates; no semantic clone or dead-code claim.
                        lines=[(i,line.strip()) for i,line in enumerate(text.splitlines(),1)
                               if line.strip() and not line.strip().startswith(("//","/*","*","#","--"))]
                        for i in range(len(lines)-7):
                            block="\n".join(line for _,line in lines[i:i+8])
                            if len(block)>=160:
                                fingerprint[hashlib.sha256(block.encode()).hexdigest()].append((path,lines[i][0]))
                        checks.append("normalized_8_line_clone_scan")
                if ext==".md":
                    checks.append("relative_link_candidates")
                    for number,line in enumerate(text.splitlines(),1):
                        for dest in LINK.findall(line):
                            if dest.startswith(("http:","https:","mailto:","#","/")):continue
                            refs[path].add(dest.split("#",1)[0])
            if path.startswith(VENDOR) and ext in (".c",".h"):
                if upstream_error:
                    finding(path,"upstream-verification-error",upstream_error,severity="error")
                elif upstream is None:
                    finding(path,"upstream-not-verified","Pinned upstream archive unavailable",severity="not-verified")
                else:
                    if upstream.get(PurePosixPath(path).name)!=data:
                        raise ValueError("Vendored source differs from checksum-verified upstream")
                    checks.append("lua_upstream_exact_bytes")
        except (ValueError,UnicodeError,ET.ParseError,SyntaxError,struct.error,zipfile.BadZipFile) as error:
            finding(path,"format-or-integrity",str(error),severity="error")
        row["automated"]="examined"

    tracked=set(texts)|{row["path"] for row in rows}
    # Register non-XML Android resource files as definitions too.
    for row in rows:
        match=re.match(r"app/src/(?:main|debug|fdroid)/res/([^/]+)/(.+)",row["path"])
        if match and not match.group(1).startswith("values"):
            resources[(match.group(1).split("-")[0],match.group(2).split(".")[0])].add(row["path"])
    use=collections.Counter()
    for path,text in texts.items():
        if PurePosixPath(path).suffix in (".java",".xml",".gradle",".yml",".lua",".json"):
            for m in RESOURCE_REF.finditer(text):
                kind,name=(m.group(1),m.group(2)) if m.group(1) else (m.group(3),m.group(4))
                use[(kind,name)]+=1
    # Missing static references are NOT proof of dead resources: manifests,
    # getIdentifier, JNI, styles, qualifiers and generated code need review.
    for (kind,name),paths in sorted(resources.items()):
        if kind in ("id","styleable","attr","style"):continue
        if not use[(kind,name)]:
            for path in sorted(paths):
                finding(path,"unreferenced-resource-candidate",kind+"/"+name)
    import posixpath
    for path,dests in refs.items():
        for dest in sorted(dests):
            normalized=posixpath.normpath(posixpath.join(posixpath.dirname(path),dest))
            if normalized not in tracked and not any(p.startswith(normalized.rstrip("/")+"/") for p in tracked):
                finding(path,"relative-link-candidate",dest)
    clones=[dict(hash=key,locations=loc) for key,loc in fingerprint.items()
            if len({path for path,_ in loc})>1]
    duplicate_files=[paths for paths in duplicates.values() if len(paths)>1]
    by_path=collections.defaultdict(list)
    for f in findings:
        by_path[f["path"]].append(f)
    for row in rows:
        own=by_path[row["path"]]
        row["findings"]=len(own)
        row["automated"]="error" if any(f["severity"]=="error" for f in own) else "examined"
    modules=apply_reviews(rows, reviews or {})
    output.mkdir(parents=True,exist_ok=True)
    (output/"modules.json").write_text(json.dumps(modules,ensure_ascii=False,indent=2),encoding="utf-8")
    removed_reviews=sorted(set(reviews or {})-{row["path"] for row in rows})
    (output/"removed-review-paths.json").write_text(json.dumps(removed_reviews,indent=2),encoding="utf-8")
    (output/"coverage.json").write_text(json.dumps(rows,ensure_ascii=False,indent=2),encoding="utf-8")
    (output/"findings.json").write_text(json.dumps(findings,ensure_ascii=False,indent=2),encoding="utf-8")
    (output/"clones.json").write_text(json.dumps(clones,ensure_ascii=False,indent=2),encoding="utf-8")
    (output/"identical-files.json").write_text(json.dumps(duplicate_files,ensure_ascii=False,indent=2),encoding="utf-8")
    with (output/"coverage.tsv").open("w",encoding="utf-8",newline="") as stream:
        writer=csv.writer(stream,delimiter="\t")
        writer.writerow(["path","blob_sha","mode","bytes","category","automated","checks","findings","semantic","module","semantic_notes"])
        for row in rows:
            writer.writerow([row[k] for k in ("path","blob_sha","mode","bytes","category","automated")]+
                            [",".join(row["checks"]),row["findings"],row["semantic"],row["module"],row["semantic_notes"]])
    summary=dict(baseline=BASELINE,revision=revision,files=len(rows),bytes=sum(r["bytes"] for r in rows),
                 categories=dict(collections.Counter(r["category"] for r in rows)),
                 automated_examined=len(rows),
                 semantic_reviewed=sum(r["semantic"] in ("reviewed","reviewed-open") for r in rows),
                 semantic_statuses=dict(collections.Counter(r["semantic"] for r in rows)),
                 removed_review_paths=len(removed_reviews),
                 findings=dict(collections.Counter(f["kind"] for f in findings)),
                 severities=dict(collections.Counter(f["severity"] for f in findings)),
                 duplicate_blob_groups=len(duplicate_files),clone_block_groups=len(clones))
    (output/"summary.json").write_text(json.dumps(summary,indent=2),encoding="utf-8")
    print("AUDIT_SUMMARY "+json.dumps(summary,sort_keys=True))
    for f in findings:
        if f["severity"]!="candidate":
            print("AUDIT_"+f["severity"].upper()+" "+json.dumps(f,ensure_ascii=False))
    return 1 if summary["severities"].get("error") else 0

def main():
    parser=argparse.ArgumentParser()
    parser.add_argument("--baseline",default=BASELINE)
    parser.add_argument("--manifest",type=Path,required=True)
    parser.add_argument("--output",type=Path,required=True)
    parser.add_argument("--vendor-archive")
    parser.add_argument("--current",action="store_true",help="Scan exact HEAD instead of baseline")
    parser.add_argument("--semantic-register",type=Path)
    args=parser.parse_args()
    if args.baseline!=BASELINE:raise ValueError("Audit baseline changed; create a new inventory explicitly")
    rows=inventory(args.baseline)
    with args.manifest.open(encoding="utf-8",newline="") as stream:
        expected=list(csv.DictReader(stream,delimiter="\t"))
    actual=[{k:str(v) for k,v in row.items()} for row in rows]
    if actual!=expected:raise ValueError("Tracked-file inventory differs from pinned manifest")
    if args.current:
        revision=git("rev-parse","HEAD").decode("ascii").strip()
        return inspect(inventory(revision),args.output,args.vendor_archive,revision,
                       load_reviews(args.semantic_register))
    if args.semantic_register:
        parser.error("--semantic-register requires --current")
    return inspect(rows,args.output,args.vendor_archive)

if __name__=="__main__":
    raise SystemExit(main())
