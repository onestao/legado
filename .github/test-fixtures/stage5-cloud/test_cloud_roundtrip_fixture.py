#!/usr/bin/env python3
"""Actual HTTP against independent fixture verifier; no Android claims."""
import base64
import datetime
import hashlib
import hmac
import http.client
import io
import json
import os
import pathlib
import subprocess
import sys
import tempfile
import time
import unittest
import urllib.parse
import zipfile
import xml.etree.ElementTree as ET
from cloud_roundtrip_fixture import Fixture, MAX_OBJECT, MAX_TOTAL

NAME = "backup2026-12-25-fixture phone.zip"
QUOTED = urllib.parse.quote(NAME, safe="-_.~")
S3_OBJECT = "/fixture-backup/private/" + QUOTED
S3_LIST = "/fixture-backup?list-type=2&prefix=private%2F&delimiter=%2F"
DAV_OBJECT = "/dav/legado/" + QUOTED
DAV_XML = b'<propfind xmlns="DAV:"><prop><resourcetype/></prop></propfind>'


def synthetic_zip(content=b"synthetic cross-worker payload"):
    output = io.BytesIO()
    with zipfile.ZipFile(output, "w", zipfile.ZIP_DEFLATED) as archive:
        info = zipfile.ZipInfo("fixture.json", date_time=(2026, 12, 25, 0, 0, 0))
        archive.writestr(info, content)
    return output.getvalue()


def sha(body):
    return hashlib.sha256(body).hexdigest()


def signed_headers(config, method, path, body, payload_digest=None):
    # Independent client signer. Do NOT import fixture canonical/signature helper.
    uri = urllib.parse.urlsplit(path)
    timestamp = datetime.datetime.now(datetime.timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    day = timestamp[:8]
    region = config["region"]
    host = urllib.parse.urlsplit(config["endpoint"]).netloc
    content_hash = payload_digest if payload_digest is not None else sha(body)
    values = {"host": host, "x-amz-content-sha256": content_hash, "x-amz-date": timestamp}
    keys = sorted(values.keys())
    canonical_headers = "".join(key + ":" + values[key] + "\n" for key in keys)
    encode = lambda value: urllib.parse.quote(value, safe="~-_.")
    parameters = sorted((encode(k), encode(v)) for k, v in
                        urllib.parse.parse_qsl(uri.query, keep_blank_values=True))
    query = "&".join(k + "=" + v for k, v in parameters)
    signed = ";".join(keys)
    canonical_request = "\n".join([method, uri.path, query, canonical_headers, signed, content_hash])
    scope = f"{day}/{region}/s3/aws4_request"
    string_to_sign = "\n".join(["AWS4-HMAC-SHA256", timestamp, scope,
                                hashlib.sha256(canonical_request.encode("utf-8")).hexdigest()])
    key = ("AWS4" + config["secret_key"]).encode("utf-8")
    for part in (day, region, "s3", "aws4_request"):
        key = hmac.new(key, part.encode("utf-8"), hashlib.sha256).digest()
    signature = hmac.new(key, string_to_sign.encode("utf-8"), hashlib.sha256).hexdigest()
    values["Authorization"] = (f"AWS4-HMAC-SHA256 Credential={config['access_key']}/{scope}, "
                               f"SignedHeaders={signed}, Signature={signature}")
    return values


def headers(config, method, path, body=b""):
    if config["backend"] == "s3":
        return signed_headers(config, method, path, body)
    auth = base64.b64encode((config["webdav_account"] + ":" + config["webdav_password"]).encode()).decode()
    return {"Authorization": "Basic " + auth}


def request(config, method, path, body=b"", extra=None, auth_headers=None):
    endpoint = urllib.parse.urlsplit(config["endpoint"])
    connection = http.client.HTTPConnection(endpoint.hostname, endpoint.port, timeout=5)
    try:
        h = auth_headers if auth_headers is not None else headers(config, method, path, body)
        h = dict(h) | (extra or {})
        connection.request(method, path, body, h)
        response = connection.getresponse()
        return response.status, dict(response.getheaders()), response.read()
    finally:
        connection.close()


def propfind(config, path, depth="0"):
    return request(config, "PROPFIND", path, DAV_XML, {"Depth": depth})


def config_for(fixture):
    return json.loads((fixture.state.directory / "config.json").read_text())


def state(config):
    return json.loads(pathlib.Path(config["state_file"]).read_text())


def fault(config, kind, method, route, status=None):
    value = {"kind": kind, "method": method, "route": route}
    if status is not None:
        value["status"] = status
    destination = pathlib.Path(config["fault_file"])
    staged = destination.with_name("fault-write.tmp")
    staged.write_text(json.dumps(value))
    os.replace(staged, destination)


def worker_a(config):
    data = synthetic_zip()
    if config["backend"] == "s3":
        assert request(config, "HEAD", S3_OBJECT)[0] == 404
        result = request(config, "PUT", S3_OBJECT, data)
        assert result[0] == 200
    else:
        assert propfind(config, "/dav/")[0] == 207
        assert propfind(config, "/dav/legado/")[0] == 404
        assert request(config, "MKCOL", "/dav/legado/")[0] == 201
        assert propfind(config, "/dav/legado/")[0] == 207
        result = request(config, "PUT", DAV_OBJECT, data)
        assert result[0] == 201
    return {"sha256": sha(data), "size": len(data)}


def worker_b(config):
    # Fresh client only knows fixture config and actual remote list.
    if config["backend"] == "s3":
        status, _, xml = request(config, "GET", S3_LIST)
        assert status == 200
        entry, = ET.fromstring(xml).findall("Contents")
        key = entry.findtext("Key")
        assert key == "private/" + NAME
        target = "/fixture-backup/" + urllib.parse.quote(key, safe="/-_.~")
        etag = entry.findtext("ETag")
        assert request(config, "HEAD", target)[0] == 200
    else:
        status, _, xml = propfind(config, "/dav/legado/", "1")
        assert status == 207
        entries = ET.fromstring(xml).findall("{DAV:}response")
        entry, = [e for e in entries if e.findtext("{DAV:}href").endswith(".zip")]
        target = entry.findtext("{DAV:}href")
        assert target == DAV_OBJECT
        etag = entry.findtext(".//{DAV:}getetag")
    status, response_headers, body = request(config, "GET", target, extra={"If-Match": etag})
    assert status == 200 and response_headers["ETag"] == etag
    with zipfile.ZipFile(io.BytesIO(body)) as archive:
        assert archive.read("fixture.json") == b"synthetic cross-worker payload"
    return {"sha256": sha(body), "size": len(body)}


class FixtureTest(unittest.TestCase):
    def setup_backend(self, backend, directory):
        return Fixture(pathlib.Path(directory) / backend, backend)

    def assert_stored(self, config, data):
        info = state(config)["objects"][NAME]
        path = pathlib.Path(config["state_file"]).parent / info["file"]
        self.assertEqual(info["sha256"], sha(data))
        self.assertEqual(info["size"], len(data))
        self.assertEqual(path.read_bytes(), data)
        self.assertEqual(list(path.parent.glob(".upload-*")), [])
        return info

    def assert_redacted(self, config):
        events = (pathlib.Path(config["state_file"]).parent / "events.jsonl").read_text()
        for sensitive in ("fixture-secret", "fixture-password", "fixture-access", "fixture-user",
                          "Authorization", "synthetic cross-worker payload", NAME):
            self.assertNotIn(sensitive, events)
        self.assertEqual(state(config)["trap_hits"], 0)

    def test_real_s3_verified_signature_payload_and_retained_bytes(self):
        with tempfile.TemporaryDirectory() as tmp, self.setup_backend("s3", tmp) as fixture:
            config = config_for(fixture)
            self.assertEqual(worker_a(config), worker_b(config))
            original = synthetic_zip()
            old = self.assert_stored(config, original)
            bad = signed_headers(config, "PUT", S3_OBJECT, original)
            previous = bad["Authorization"][-1]
            bad["Authorization"] = bad["Authorization"][:-1] + ("1" if previous == "0" else "0")
            self.assertEqual(request(config, "PUT", S3_OBJECT, original, auth_headers=bad)[0], 403)
            signed_for_original_path = signed_headers(config,"PUT",S3_OBJECT,original)
            self.assertEqual(request(config,"PUT","/fixture-backup/private/backup-second.zip",original,
                                     auth_headers=signed_for_original_path)[0],403)
            signed_for_original_query = signed_headers(config,"GET",S3_LIST,b"")
            self.assertEqual(request(config,"GET",S3_LIST.replace("private%2F","private%2Fbackground%2F"),
                                     auth_headers=signed_for_original_query)[0],403)
            different = synthetic_zip(b"changed")
            authentic_for_other_bytes = signed_headers(config, "PUT", S3_OBJECT, different)
            self.assertEqual(request(config, "PUT", S3_OBJECT, original, auth_headers=authentic_for_other_bytes)[0], 403)
            self.assertEqual(request(config, "GET", S3_OBJECT, extra={"If-Match": '"wrong"'})[0], 412)
            self.assertEqual(request(config, "PUT", S3_OBJECT, different, extra={"If-Match": '"wrong"'})[0], 412)
            self.assertEqual(request(config, "PUT", S3_OBJECT, different, extra={"If-None-Match": "*"})[0], 412)
            self.assertEqual(request(config, "PUT", "/fixture-backup/foreign/" + QUOTED, original)[0], 404)
            self.assertEqual(request(config, "PUT", "/fixture-backup/private/backup%2Ffile.zip", original)[0], 400)
            self.assertEqual(request(config, "PUT", S3_OBJECT, b"", extra={"Content-Length": str(MAX_OBJECT+1)})[0], 413)
            self.assertEqual(self.assert_stored(config, original), old)
            self.assert_redacted(config)

    def test_real_webdav_basic_root_collection_and_retained_bytes(self):
        with tempfile.TemporaryDirectory() as tmp, self.setup_backend("webdav", tmp) as fixture:
            config = config_for(fixture)
            self.assertEqual(request(config, "MKCOL", "/dav/unrequested/")[0], 404)
            self.assertEqual(worker_a(config), worker_b(config))
            original = synthetic_zip()
            old = self.assert_stored(config, original)
            self.assertEqual(request(config, "PUT", DAV_OBJECT, original, extra={"Authorization": "Basic invalid"})[0], 401)
            self.assertEqual(request(config, "GET", "/other/" + QUOTED)[0], 404)
            self.assertEqual(request(config, "PUT", "/dav/legado/backup%2Ffile.zip", original)[0], 400)
            self.assertEqual(request(config, "GET", DAV_OBJECT, extra={"If-Match": '"wrong"'})[0], 412)
            self.assertEqual(request(config, "PUT", DAV_OBJECT, original, extra={"If-Match": '"wrong"'})[0], 412)
            self.assertEqual(propfind(config, "/dav/legado/", "infinity")[0], 400)
            self.assertEqual(self.assert_stored(config, original), old)
            self.assert_redacted(config)

    def test_both_protocols_faults_no_unjustified_commit_and_explicit_ambiguous_store(self):
        for backend, object_path in (("s3", S3_OBJECT), ("webdav", DAV_OBJECT)):
            with self.subTest(backend=backend), tempfile.TemporaryDirectory() as tmp, self.setup_backend(backend, tmp) as fixture:
                config = config_for(fixture)
                worker_a(config)
                original, new = synthetic_zip(), synthetic_zip(b"new content")
                old = self.assert_stored(config, original)
                for status in (401, 403, 429, 503):
                    fault(config, "status", "PUT", "object", status)
                    self.assertEqual(request(config, "PUT", object_path, new)[0], status)
                    self.assertEqual(self.assert_stored(config, original), old)
                fault(config, "redirect", "PUT", "object", 307)
                code, h, _ = request(config, "PUT", object_path, new)
                self.assertEqual(code, 307)
                self.assertEqual(h["Location"], config["trap_endpoint"] + "/outside")
                self.assertEqual(self.assert_stored(config, original), old)
                fault(config, "truncate_put", "PUT", "object")
                self.assertEqual(request(config, "PUT", object_path, new)[0], 400)
                self.assertEqual(self.assert_stored(config, original), old)
                fault(config, "truncate_get", "GET", "object")
                with self.assertRaises(http.client.IncompleteRead):
                    request(config, "GET", object_path)
                self.assertEqual(self.assert_stored(config, original), old)
                if backend == "s3":
                    fault(config, "foreign_listing", "GET", "bucket")
                    response = request(config, "GET", S3_LIST)
                    self.assertIn(b"foreign/backup.zip", response[2])
                else:
                    fault(config, "foreign_listing", "PROPFIND", "collection")
                    response = propfind(config, "/dav/legado/")
                    self.assertIn(config["trap_endpoint"].encode(), response[2])
                self.assertEqual(self.assert_stored(config, original), old)
                fault(config, "accepted_then_error", "PUT", "object", 503)
                status, _, _ = request(config, "PUT", object_path, new)
                self.assertEqual(status, 503)
                self.assert_stored(config, new)  # real bytes accepted despite no acknowledgement
                events = (fixture.state.directory / "events.jsonl").read_text()
                self.assertIn("stored_but_not_acknowledged", events)
                self.assert_redacted(config)

    def test_disk_budget_reservation_refuses_extra_and_releases_owned_stage(self):
        with tempfile.TemporaryDirectory() as tmp, self.setup_backend("s3", tmp) as fixture:
            config = config_for(fixture)
            fixture.state.reserve(MAX_TOTAL)
            try:
                self.assertEqual(request(config, "PUT", S3_OBJECT, synthetic_zip())[0], 507)
                self.assertEqual(state(config)["objects"], {})
            finally:
                fixture.state.release(MAX_TOTAL)
            self.assertEqual(request(config, "PUT", S3_OBJECT, synthetic_zip())[0], 200)
            self.assert_stored(config, synthetic_zip())
            self.assertEqual(fixture.state.reserved_bytes, 0)

    def test_cli_retains_real_bytes_between_two_separate_client_processes(self):
        scripts = pathlib.Path(__file__).resolve().parent
        for backend in ("s3", "webdav"):
            with self.subTest(backend=backend), tempfile.TemporaryDirectory() as tmp:
                directory = pathlib.Path(tmp) / backend
                server = subprocess.Popen([sys.executable, str(scripts / "cloud_roundtrip_fixture.py"),
                                           "--backend", backend, "--directory", str(directory)],
                                          stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
                try:
                    for _ in range(100):
                        if (directory / "config.json").is_file():
                            break
                        self.assertIsNone(server.poll())
                        time.sleep(.05)
                    config_path = directory / "config.json"
                    self.assertTrue(config_path.is_file())
                    self.assertEqual(config_path.stat().st_mode & 0o777, 0o600)
                    self.assertEqual(directory.stat().st_mode & 0o777, 0o700)
                    def run_worker(name):
                        result = subprocess.run([sys.executable, __file__, "--worker", name, str(config_path)],
                                                capture_output=True, text=True, timeout=10, check=True)
                        return json.loads(result.stdout)
                    a = run_worker("a")
                    b = run_worker("b")
                    self.assertEqual(a, b)
                    config = json.loads(config_path.read_text())
                    self.assert_stored(config, synthetic_zip())
                    self.assert_redacted(config)
                finally:
                    server.terminate()
                    stdout, stderr = server.communicate(timeout=10)
                    self.assertEqual(server.returncode, 0)
                    self.assertNotIn("fixture-password", stdout + stderr)
                    self.assertNotIn("fixture-secret", stdout + stderr)


if __name__ == "__main__":
    if len(sys.argv) == 4 and sys.argv[1] == "--worker":
        config = json.loads(pathlib.Path(sys.argv[3]).read_text())
        result = worker_a(config) if sys.argv[2] == "a" else worker_b(config)
        print(json.dumps(result))
    else:
        unittest.main()
