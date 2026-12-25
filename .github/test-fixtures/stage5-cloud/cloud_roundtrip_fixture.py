#!/usr/bin/env python3
"""Disposable SYNTHETIC loopback cloud for two independent test workers."""
import argparse
import base64
import datetime as dt
import hashlib
import hmac
import http.server
import json
import os
import pathlib
import re
import signal
import tempfile
import threading
import uuid
import urllib.parse as urlparse
import xml.etree.ElementTree as ET
from email.utils import format_datetime

ACCESS, SECRET = "fixture-access", "fixture-secret"
USER, PASSWORD = "fixture-user", "fixture-password"
REGION, BUCKET, PREFIX = "us-east-1", "fixture-backup", "private/"
DAV_BASE, DAV_ROOT = "/dav/", "/dav/legado/"
MAX_OBJECT, MAX_TOTAL = 64 * 1024 * 1024, 128 * 1024 * 1024
MAX_XML, MAX_CONTROL, MAX_OBJECTS = 64 * 1024, 8 * 1024, 128
CHUNK = 64 * 1024
EMPTY_SHA = hashlib.sha256(b"").hexdigest()
BASIC = "Basic " + base64.b64encode(f"{USER}:{PASSWORD}".encode()).decode()
DAV = "{DAV:}"


class Failure(Exception):
    def __init__(self, status, category):
        super().__init__(category)  # no raw path, credentials, headers or request body
        self.status, self.category = status, category


def utcnow():
    return dt.datetime.now(dt.timezone.utc).replace(microsecond=0)


def sha_file(path):
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for chunk in iter(lambda: source.read(CHUNK), b""):
            digest.update(chunk)
    return digest.hexdigest()


def atomic_json(path, value):
    descriptor, name = tempfile.mkstemp(prefix=".state-", dir=path.parent)
    try:
        with os.fdopen(descriptor, "w", encoding="utf-8") as target:
            json.dump(value, target, ensure_ascii=False, sort_keys=True)
            target.write("\n")
        os.replace(name, path)
    finally:
        if os.path.exists(name):
            os.unlink(name)


def decoded_component(raw):
    try:
        value = urlparse.unquote(raw, encoding="utf-8", errors="strict")
    except UnicodeError:
        raise Failure(400, "invalid_path")
    if not value or value in (".", "..") or len(value) > 255 or any(
        c in "/\\" or ord(c) < 32 or ord(c) == 127 for c in value
    ):
        raise Failure(400, "invalid_path")
    return value


def backup_name(raw):
    value = decoded_component(raw)
    if not value.startswith("backup") or not value.lower().endswith(".zip"):
        raise Failure(404, "unknown_object")
    return value


def quote_name(name):
    return urlparse.quote(name, safe="-_.~")


def signed_hmac(key, value):
    return hmac.new(key, value.encode("utf-8"), hashlib.sha256).digest()


class State:
    def __init__(self, directory, backend):
        self.directory = pathlib.Path(directory)
        self.directory.mkdir(mode=0o700, parents=False, exist_ok=False)
        self.blobs = self.directory / "objects"
        self.blobs.mkdir(mode=0o700)
        self.backend = backend
        self.objects, self.collections = {}, {"/", DAV_BASE}
        self.lock = threading.RLock()
        self.slots = threading.BoundedSemaphore(8)
        self.reserved_bytes = 0
        self.trap_hits = 0
        self.events = 0
        self.server_url = self.trap_url = ""
        self.control = self.directory / "fault.json"
        self.write_state()

    def write_state(self):
        atomic_json(self.directory / "state.json", {
            "backend": self.backend, "collections": sorted(self.collections),
            "objects": {key: {k: v for k, v in value.items() if k != "path"}
                        | {"file": str(value["path"].relative_to(self.directory))}
                        for key, value in self.objects.items()},
            "trap_hits": self.trap_hits,
        })

    def record(self, method, route, status, category, size=None, digest=None):
        # No raw request target, query, body, headers or authentication in logs.
        with self.lock:
            if self.events >= 10_000:
                raise Failure(503, "fixture_event_limit")
            self.events += 1
            event = {"seq": self.events, "backend": self.backend, "method": method,
                     "route": route, "status": status, "category": category}
            if size is not None:
                event["size"] = size
            if digest is not None:
                event["sha256"] = digest
            with (self.directory / "events.jsonl").open("a", encoding="utf-8") as output:
                output.write(json.dumps(event, sort_keys=True) + "\n")

    def fact(self, name):
        with self.lock:
            value = self.objects.get(name)
            return dict(value) if value else None

    def reserve(self, size):
        with self.lock:
            retained = sum(path.stat().st_size for path in self.blobs.glob("*.blob"))
            if retained + self.reserved_bytes + size > MAX_TOTAL:
                raise Failure(507, "fixture_capacity")
            self.reserved_bytes += size

    def release(self, size):
        with self.lock:
            self.reserved_bytes -= size

    def publish(self, name, staged, size, digest, if_match=None, if_none_match=None):
        # Independently verify bytes retained on disk, not just received header.
        if staged.stat().st_size != size or sha_file(staged) != digest:
            raise Failure(500, "fixture_disk_verification")
        with self.lock:
            old = self.objects.get(name)
            # Validate conditions while holding the same lock that publishes.
            if if_none_match not in (None, "*"):
                raise Failure(400, "invalid_validator")
            if if_none_match == "*" and old is not None:
                raise Failure(412, "validator_mismatch")
            if if_match is not None and (old is None or old["etag"] != if_match):
                raise Failure(412, "validator_mismatch")
            if old is None and len(self.objects) >= MAX_OBJECTS:
                raise Failure(507, "fixture_capacity")
            # Versioned owned files ensure a reader holding prior metadata still
            # sees exactly its corresponding bytes during the two worker runs.
            if len(list(self.blobs.glob("*.blob"))) >= MAX_OBJECTS:
                raise Failure(507, "fixture_generation_limit")
            physical = self.blobs / f"{uuid.uuid4().hex}.blob"
            os.replace(staged, physical)
            value = {"path": physical, "size": size, "sha256": digest,
                     "etag": f'"fixture-{uuid.uuid4().hex}"', "modified": utcnow().isoformat()}
            self.objects[name] = value
            self.write_state()
            return dict(value), old is None

    def fault(self, method, route):
        # Runner-owned local control, never an unauthenticated HTTP admin route.
        with self.lock:
            if not self.control.exists():
                return None
            with self.control.open("rb") as control:
                raw = control.read(MAX_CONTROL + 1)
            if len(raw) > MAX_CONTROL:
                raise Failure(500, "invalid_fixture_control")
            try:
                value = json.loads(raw)
                kind = value["kind"]
                if kind not in {"status", "redirect", "truncate_get", "truncate_put",
                                "accepted_then_error", "foreign_listing"}:
                    raise ValueError()
                if value.get("method") not in {"HEAD", "PUT", "GET", "PROPFIND", "MKCOL"}:
                    raise ValueError()
                if value.get("route") not in {"bucket", "collection", "object", None}:
                    raise ValueError()
                if kind in {"status", "accepted_then_error"} and value.get("status") not in {
                    401, 403, 409, 412, 429, 500, 503, 202, 207
                }:
                    raise ValueError()
                if kind == "redirect" and value.get("status") not in {301, 307, 308}:
                    raise ValueError()
            except (ValueError, KeyError, TypeError, json.JSONDecodeError):
                raise Failure(500, "invalid_fixture_control")
            if value["method"] != method or value.get("route") not in (None, route):
                return None
            if value.get("once", True):
                self.control.unlink()
            return value

    def config(self):
        value = {"backend": self.backend, "endpoint": self.server_url,
                 "fault_file": str(self.control), "state_file": str(self.directory / "state.json"),
                 "max_object_bytes": MAX_OBJECT, "trap_endpoint": self.trap_url}
        if self.backend == "s3":
            value.update(access_key=ACCESS, secret_key=SECRET, region=REGION,
                         bucket=BUCKET, prefix=PREFIX.rstrip("/"), path_style=True)
        else:
            value.update(webdav_url=self.server_url + DAV_BASE,
                         webdav_dir="legado", webdav_account=USER, webdav_password=PASSWORD)
        atomic_json(self.directory / "config.json", value)


class Handler(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    @property
    def state(self):
        return self.server.state

    def setup(self):
        super().setup()
        self.connection.settimeout(15)

    def log_message(self, *_):
        pass

    def one_header(self, name):
        found = self.headers.get_all(name, [])
        if len(found) != 1:
            raise Failure(403, "authorization")
        return found[0]

    def authenticate(self, raw_path, query):
        authorization = self.one_header("Authorization")
        expected_host = urlparse.urlsplit(self.state.server_url).netloc
        if self.one_header("Host") != expected_host:
            raise Failure(403, "origin")
        if self.state.backend == "webdav":
            if not hmac.compare_digest(authorization, BASIC):
                raise Failure(401, "authorization")
            return None
        # Independently recompute SigV4, including real body hash in canonical
        # request. Never accept arbitrary strings or UNSIGNED-PAYLOAD.
        match = re.fullmatch(
            r"AWS4-HMAC-SHA256 Credential=([^/,]+)/([0-9]{8})/([^/,]+)/s3/aws4_request, "
            r"SignedHeaders=([^,]+), Signature=([a-f0-9]{64})", authorization)
        if not match:
            raise Failure(403, "authorization")
        access, date, region, signed, signature = match.groups()
        if access != ACCESS or region != REGION or signed != "host;x-amz-content-sha256;x-amz-date":
            raise Failure(403, "authorization")
        payload_hash = self.one_header("x-amz-content-sha256")
        timestamp = self.one_header("x-amz-date")
        if not re.fullmatch(r"[a-f0-9]{64}", payload_hash) or timestamp[:8] != date:
            raise Failure(403, "authorization")
        try:
            instant = dt.datetime.strptime(timestamp, "%Y%m%dT%H%M%SZ").replace(tzinfo=dt.timezone.utc)
        except ValueError:
            raise Failure(403, "authorization")
        if abs((utcnow() - instant).total_seconds()) > 900:
            raise Failure(403, "authorization")
        if self.command != "PUT" and payload_hash != EMPTY_SHA:
            raise Failure(403, "payload_hash")
        canonical_query = "&".join(f"{k}={v}" for k, v in
                                   sorted((quote_name(k), quote_name(v)) for k, v in query))
        canonical_headers = "".join(f"{key}:{' '.join(self.one_header(key).split())}\n"
                                    for key in signed.split(";"))
        canonical = "\n".join((self.command, raw_path, canonical_query,
                               canonical_headers, signed, payload_hash))
        scope = f"{date}/{REGION}/s3/aws4_request"
        to_sign = "\n".join(("AWS4-HMAC-SHA256", timestamp, scope,
                             hashlib.sha256(canonical.encode()).hexdigest()))
        key = signed_hmac(signed_hmac(signed_hmac(signed_hmac(
            ("AWS4" + SECRET).encode(), date), REGION), "s3"), "aws4_request")
        if not hmac.compare_digest(signed_hmac(key, to_sign).hex(), signature):
            raise Failure(403, "authorization")
        return payload_hash

    def route(self, parsed, query):
        path = parsed.path
        if parsed.scheme or parsed.netloc or parsed.fragment or not path.startswith("/"):
            raise Failure(400, "invalid_path")
        if self.state.backend == "s3":
            if path in (f"/{BUCKET}", f"/{BUCKET}/") and self.command == "GET":
                params = dict(query)
                if len(params) != len(query) or set(params) - {"list-type", "prefix", "delimiter"}:
                    raise Failure(400, "invalid_query")
                if params and (params.get("list-type") != "2" or params.get("prefix") not in
                               (PREFIX, PREFIX + "background/") or params.get("delimiter", "/") != "/"):
                    raise Failure(400, "invalid_query")
                return "bucket", params.get("prefix", PREFIX)
            root = f"/{BUCKET}/{PREFIX}"
            if not query and path.startswith(root) and self.command in {"HEAD", "PUT", "GET"}:
                return "object", backup_name(path[len(root):])
        else:
            if not query and path in (DAV_BASE, DAV_ROOT, DAV_ROOT + "background/") and self.command in {"PROPFIND", "MKCOL"}:
                return "collection", path
            if not query and path.startswith(DAV_ROOT) and self.command in {"PUT", "GET"}:
                return "object", backup_name(path[len(DAV_ROOT):])
        raise Failure(404, "outside_fixture_route")

    def length(self, required=False, maximum=MAX_OBJECT):
        values = self.headers.get_all("Content-Length", [])
        if self.headers.get("Transfer-Encoding") is not None or len(values) > 1:
            raise Failure(400, "invalid_body")
        if not values:
            if required:
                raise Failure(411, "length_required")
            return 0
        if not re.fullmatch(r"[0-9]{1,15}", values[0]):
            raise Failure(400, "invalid_body")
        value = int(values[0])
        if value > maximum:
            raise Failure(413, "body_too_large")
        return value

    def response(self, code, body=b"", headers=None, declared=None):
        self.send_response(code)
        self.send_header("Connection", "close")
        self.send_header("Content-Length", str(len(body) if declared is None else declared))
        for key, value in (headers or {}).items():
            self.send_header(key, str(value))
        self.end_headers()
        if self.command != "HEAD" and body:
            self.wfile.write(body)
        self.close_connection = True

    def no_body(self):
        if self.length(maximum=MAX_XML):
            raise Failure(400, "unexpected_body")

    def stage_put(self, expected_sha, fault):
        size = self.length(required=True)
        if size < 1:
            raise Failure(400, "empty_object")
        self.state.reserve(size)
        target = None
        digest = hashlib.sha256()
        count = 0
        try:
            descriptor, name = tempfile.mkstemp(prefix=".upload-", dir=self.state.blobs)
            target = pathlib.Path(name)
            with os.fdopen(descriptor, "wb") as output:
                while count < size:
                    amount = min(CHUNK, size - count)
                    if fault and fault["kind"] == "truncate_put":
                        amount = min(amount, max(1, size // 2) - count)
                        if amount <= 0:
                            raise Failure(400, "truncated_upload_fixture")
                    chunk = self.rfile.read(amount)
                    if not chunk:
                        raise Failure(400, "truncated_upload")
                    output.write(chunk)
                    digest.update(chunk)
                    count += len(chunk)
                    if fault and fault["kind"] == "truncate_put" and count >= max(1, size // 2):
                        raise Failure(400, "truncated_upload_fixture")
            if count != size:
                raise Failure(400, "truncated_upload")
            actual = digest.hexdigest()
            if expected_sha is not None and not hmac.compare_digest(actual, expected_sha):
                raise Failure(403, "payload_hash")
            return target, size, actual
        except BaseException:
            if target is not None:
                target.unlink(missing_ok=True)
            self.state.release(size)
            raise

    def send_object(self, item, fault):
        if item is None:
            raise Failure(404, "missing")
        if self.headers.get("If-Match") not in (None, item["etag"]):
            raise Failure(412, "validator_mismatch")
        headers = {"ETag": item["etag"], "Last-Modified": format_datetime(dt.datetime.fromisoformat(item["modified"]), usegmt=True),
                   "Content-Type": "application/octet-stream"}
        if self.command == "HEAD":
            self.response(200, headers=headers, declared=item["size"])
            return
        self.send_response(200)
        for key, value in headers.items():
            self.send_header(key, value)
        self.send_header("Content-Length", str(item["size"]))
        self.send_header("Connection", "close")
        self.end_headers()
        remaining = item["size"]
        if fault and fault["kind"] == "truncate_get":
            remaining = max(0, remaining // 2)
        with item["path"].open("rb") as source:
            while remaining:
                chunk = source.read(min(CHUNK, remaining))
                if not chunk:
                    raise Failure(500, "fixture_retained_file_short")
                self.wfile.write(chunk)
                remaining -= len(chunk)
        self.close_connection = True

    def list_s3(self, prefix, fault):
        node = ET.Element("ListBucketResult")
        ET.SubElement(node, "IsTruncated").text = "false"
        with self.state.lock:
            items = sorted(self.state.objects.items()) if prefix == PREFIX else []
        if fault and fault["kind"] == "foreign_listing":
            items = [("foreign/backup.zip", {"size": 8, "etag": '"foreign"', "modified": utcnow().isoformat()})]
        for name, item in items:
            entry = ET.SubElement(node, "Contents")
            ET.SubElement(entry, "Key").text = name if name.startswith("foreign/") else PREFIX + name
            ET.SubElement(entry, "Size").text = str(item["size"])
            ET.SubElement(entry, "ETag").text = item["etag"]
            ET.SubElement(entry, "LastModified").text = item["modified"].replace("+00:00", "Z")
        return ET.tostring(node, encoding="utf-8", xml_declaration=True)

    def list_dav(self, path, fault):
        if self.headers.get("Depth") not in ("0", "1"):
            raise Failure(400, "invalid_depth")
        count = self.length(required=True, maximum=MAX_XML)
        raw = self.rfile.read(count)
        if len(raw) != count or b"<!DOCTYPE" in raw.upper():
            raise Failure(400, "invalid_propfind")
        try:
            if ET.fromstring(raw).tag != DAV + "propfind":
                raise ValueError()
        except (ET.ParseError, ValueError):
            raise Failure(400, "invalid_propfind")
        with self.state.lock:
            if path not in self.state.collections:
                raise Failure(404, "missing_collection")
            entries = [(path, None)]
            if self.headers.get("Depth") == "1" and path == DAV_ROOT:
                entries.extend((p, None) for p in sorted(self.state.collections)
                               if p == DAV_ROOT + "background/")
                entries.extend((DAV_ROOT + quote_name(n), v) for n, v in sorted(self.state.objects.items()))
        if fault and fault["kind"] == "foreign_listing":
            entries = [(self.state.trap_url + "/outside/", None)]
        ET.register_namespace("d", "DAV:")
        node = ET.Element(DAV + "multistatus")
        for href, item in entries:
            response = ET.SubElement(node, DAV + "response")
            ET.SubElement(response, DAV + "href").text = href
            stat = ET.SubElement(response, DAV + "propstat")
            prop = ET.SubElement(stat, DAV + "prop")
            rt = ET.SubElement(prop, DAV + "resourcetype")
            if item is None:
                ET.SubElement(rt, DAV + "collection")
            else:
                ET.SubElement(prop, DAV + "getcontentlength").text = str(item["size"])
                ET.SubElement(prop, DAV + "getetag").text = item["etag"]
                ET.SubElement(prop, DAV + "getlastmodified").text = format_datetime(dt.datetime.fromisoformat(item["modified"]), usegmt=True)
            ET.SubElement(stat, DAV + "status").text = "HTTP/1.1 200 OK"
        return ET.tostring(node, encoding="utf-8", xml_declaration=True)

    def dispatch(self):
        if not self.state.slots.acquire(blocking=False):
            self.response(503, b"synthetic fixture busy")
            return
        try:
            self.dispatch_owned()
        finally:
            self.state.slots.release()

    def dispatch_owned(self):
        route = "unverified"
        try:
            parsed = urlparse.urlsplit(self.path)
            query = urlparse.parse_qsl(parsed.query, keep_blank_values=True, strict_parsing=True)
            expected = self.authenticate(parsed.path, query)
            route, key = self.route(parsed, query)
            fault = self.state.fault(self.command, route)
            if fault and fault["kind"] == "status":
                raise Failure(fault["status"], "injected_status")
            if fault and fault["kind"] == "redirect":
                self.state.record(self.command, route, fault["status"], "redirect_fixture")
                self.response(fault["status"], headers={"Location": self.state.trap_url + "/outside"})
                return
            if self.command == "PUT":
                if self.state.backend == "webdav" and DAV_ROOT not in self.state.collections:
                    raise Failure(409, "missing_collection")
                staged, size, digest = self.stage_put(expected, fault)
                try:
                    item, created = self.state.publish(key, staged, size, digest,
                        self.headers.get("If-Match"), self.headers.get("If-None-Match"))
                finally:
                    staged.unlink(missing_ok=True)
                    self.state.release(size)
                if fault and fault["kind"] == "accepted_then_error":
                    code = fault["status"]
                    category = "stored_but_not_acknowledged"
                else:
                    code = 200 if self.state.backend == "s3" else (201 if created else 204)
                    category = "stored"
                # Record known server-side store and intended status before
                # client can observe response; client receipt is separately
                # asserted. A transport failure is recorded independently.
                self.state.record(self.command, route, code, category, size, digest)
                self.response(code, headers={"ETag": item["etag"]})
            elif self.command == "PROPFIND":
                body = self.list_dav(key, fault)
                self.response(207, body, {"Content-Type": "application/xml"})
                self.state.record(self.command, route, 207, "listing")
            elif self.command == "MKCOL":
                self.no_body()
                with self.state.lock:
                    if key in self.state.collections:
                        raise Failure(405, "collection_exists")
                    parent = key.rstrip("/").rsplit("/", 1)[0] + "/"
                    if parent not in self.state.collections:
                        raise Failure(409, "missing_parent")
                    self.state.collections.add(key)
                    self.state.write_state()
                self.response(201)
                self.state.record(self.command, route, 201, "created_collection")
            elif route == "bucket":
                self.no_body()
                self.response(200, self.list_s3(key, fault), {"Content-Type": "application/xml"})
                self.state.record(self.command, route, 200, "listing")
            else:
                self.no_body()
                item = self.state.fact(key)
                self.send_object(item, fault)
                self.state.record(self.command, route, 200,
                                  "truncated_get_fixture" if fault and fault["kind"] == "truncate_get" else "object",
                                  item["size"], item["sha256"])
        except Failure as error:
            self.state.record(self.command, route, error.status, error.category)
            self.response(error.status, b"synthetic fixture rejected request")
        except (ValueError, UnicodeError):
            self.response(400, b"synthetic fixture invalid request")
            self.state.record(self.command, route, 400, "invalid_request")
        except (OSError, TimeoutError):
            self.close_connection = True
            self.state.record(self.command, route, 0, "transport_closed")

    do_GET = do_HEAD = do_PUT = do_PROPFIND = do_MKCOL = dispatch


class Trap(http.server.BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def reject(self):
        state = self.server.state
        with state.lock:
            state.trap_hits += 1
            state.write_state()
        self.send_response(403)
        self.send_header("Content-Length", "0")
        self.send_header("Connection", "close")
        self.end_headers()
        self.close_connection = True

    do_GET = do_HEAD = do_PUT = do_PROPFIND = do_MKCOL = reject


class SafeServer(http.server.ThreadingHTTPServer):
    def handle_error(self, request, client_address):
        # Do not let an unexpected exception dump a request/header/URI.
        print("synthetic fixture handler failed", flush=True)


class Fixture:
    def __init__(self, directory, backend):
        self.state = State(directory, backend)
        self.server = SafeServer(("127.0.0.1", 0), Handler)
        self.trap = SafeServer(("127.0.0.1", 0), Trap)
        for server in (self.server, self.trap):
            server.state = self.state
            server.daemon_threads = True
        self.state.server_url = f"http://127.0.0.1:{self.server.server_port}"
        self.state.trap_url = f"http://127.0.0.1:{self.trap.server_port}"
        self.threads = [threading.Thread(target=s.serve_forever, daemon=True) for s in (self.server, self.trap)]
        for thread in self.threads:
            thread.start()
        self.state.config()  # ready only after both listeners exist

    def close(self):
        for server in (self.server, self.trap):
            server.shutdown()
            server.server_close()
        for thread in self.threads:
            thread.join(5)

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self.close()


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--backend", choices=("s3", "webdav"), required=True)
    parser.add_argument("--directory", type=pathlib.Path, required=True, help="fresh private runner directory")
    args = parser.parse_args()
    stopped = threading.Event()
    signal.signal(signal.SIGTERM, lambda *_: stopped.set())
    signal.signal(signal.SIGINT, lambda *_: stopped.set())
    with Fixture(args.directory, args.backend):
        print("synthetic cloud fixture ready", flush=True)
        stopped.wait()


if __name__ == "__main__":
    main()
