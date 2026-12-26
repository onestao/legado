#!/usr/bin/env python3
"""Test verifier logic only using disposable synthetic XML/PNG parser fixtures.

None of these files is a QA screenshot, application frame, or Gradle test report.
They are generated under a TemporaryDirectory and discarded, never uploaded.
"""
import pathlib
import random
import re
import runpy
import shutil
import struct
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET
import zlib

SCRIPT = pathlib.Path(__file__).with_name("compose-qa-verify.py")
DEFS = runpy.run_path(str(SCRIPT))
GROUPS = DEFS["GROUPS"]
CORE = DEFS["CORE"]
CAPTURES = DEFS["CAPTURES"]
MAIN_CAPTURE_DIMS = DEFS["MAIN_CAPTURE_DIMS"]


def fixture_png(w=64,h=64):
    """A small valid parser fixture with deterministic bytes, not a native preview."""
    rng = random.Random(1924)
    def chunk(tag, data):
        return (struct.pack(">I", len(data)) + tag + data
                + struct.pack(">I", zlib.crc32(tag + data) & 0xffffffff))
    raw = b"".join(b"\0" + bytes(rng.randrange(256) for _ in range(w * 3)) for _ in range(h))
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b""))


def write_report(folder, full_names, filename="TEST-fixture.xml", status=None, root_status=None):
    root = ET.Element("testsuite", tests=str(len(full_names)), failures="0", errors="0", skipped="0")
    if root_status:
        root.set(root_status, "1")
    for name in full_names:
        cls, method = name.rsplit(".", 1)
        case = ET.SubElement(root, "testcase", classname=cls, name=method)
        if status:
            ET.SubElement(case, status)
    ET.ElementTree(root).write(folder / filename, encoding="utf-8")


class GateTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="qa-verifier-only-")
        self.base = pathlib.Path(self.temp.name)
        self.xml = self.base / "xml"
        self.images = self.base / "previews"
        self.xml.mkdir()
        self.images.mkdir()
        self.visual = GROUPS["stage4-a"][0]

    def tearDown(self):
        self.temp.cleanup()

    def cli(self, *args):
        return subprocess.run([sys.executable, str(SCRIPT), *map(str, args)],
                              stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=10)

    def native(self, name, group="stage4-a"):
        cls, method = name.rsplit(".", 1)
        return self.cli("native", self.base, cls, method, group)

    def assertFails(self, result, text=None):
        self.assertNotEqual(result.returncode, 0, result.stdout)
        if text:
            self.assertIn(text, result.stdout)

    def test_exact_group_counts_and_mismatch(self):
        for group, count in {"stage4-a": 8, "stage4-b": 11, "stage4-c": 12, "stage4-d": 8, "stage4-e": 9}.items():
            listed = self.cli("methods", group)
            self.assertEqual(listed.returncode, 0, listed.stdout)
            self.assertEqual(len(set(listed.stdout.splitlines())), count)
        self.assertFails(self.cli("methods", "stage4-x"))
        write_report(self.xml, [self.visual])
        self.assertFails(self.native(self.visual, "stage4-d"), "not in exact")

    def test_phase6_exact_visual_and_xml_only_contracts(self):
        phase_groups=DEFS["PHASE6_GROUPS"]
        captures=DEFS["PHASE6_CAPTURES"]
        xml_only=DEFS["PHASE6_XML_ONLY"]
        self.assertEqual({g:len(v) for g,v in phase_groups.items()}, {"stage6-a":6,"stage6-b":6,"stage6-c":5,"stage6-d":6})
        self.assertEqual(len(captures),13)
        self.assertEqual(len(xml_only),10)
        self.assertEqual(sum(map(len,captures.values())),16)
        for group,names in phase_groups.items():
            listed=self.cli("methods",group)
            self.assertEqual(listed.returncode,0)
            self.assertEqual(listed.stdout.splitlines(),list(names))
            for method in names:
                for image in self.images.iterdir(): image.unlink()
                write_report(self.xml,[method])
                self.assertFails(self.native(method,"stage4-a"),"not in exact")
                expected=captures.get(method,{})
                if method in xml_only:
                    self.assertFalse(expected)
                    self.assertEqual(self.native(method,group).returncode,0)
                    (self.images/"unexpected.png").write_bytes(fixture_png())
                    self.assertFails(self.native(method,group),"wrong exact Phase6 capture")
                    (self.images/"unexpected.png").unlink()
                else:
                    self.assertTrue(expected)
                    self.assertFails(self.native(method,group),"no actual PNG")
                    for name,size in expected.items():
                        (self.images/name).write_bytes(fixture_png(*size))
                    self.assertEqual(self.native(method,group).returncode,0)
                    for name,(w,h) in expected.items():
                        (self.images/name).unlink()
                        self.assertFails(self.native(method,group))
                        (self.images/name).write_bytes(fixture_png(w-1,h))
                        self.assertFails(self.native(method,group),"invalid exact screenshot size")
                        (self.images/name).write_bytes(fixture_png(w,h))
                    (self.images/"unexpected.png").write_bytes(fixture_png())
                    self.assertFails(self.native(method,group),"wrong exact Phase6 capture")
                    (self.images/"unexpected.png").unlink()
                write_report(self.xml,[method],status="skipped")
                self.assertFails(self.native(method,group),"failed/error/skipped")

    def test_phase6_source_declarations_missing_or_renamed_rejected(self):
        verify=DEFS["validate_phase6_source"]
        actual=SCRIPT.parent.parent.parent
        verify(actual)
        for rel in set(DEFS["PHASE6_SOURCE_FILES"].values()):
            dest=self.base/rel
            dest.parent.mkdir(parents=True,exist_ok=True)
            shutil.copy2(actual/rel,dest)
        verify(self.base)
        source=self.base/DEFS["PHASE6_SOURCE_FILES"][DEFS["RSS_FAILURE"]]
        value=source.read_text()
        source.write_text(value.replace("actualClosedRoomLoadFailureAndRetryStayExplicit","wrongTestName"))
        with self.assertRaisesRegex(ValueError,"wrong exact Phase6 source method declarations"):
            verify(self.base)

    def test_phase6_ef_exact_visual_and_xml_only_contracts(self):
        phase_groups=DEFS["PHASE6_EF_GROUPS"]
        captures=DEFS["PHASE6_EF_CAPTURES"]
        xml_only=DEFS["PHASE6_EF_XML_ONLY"]
        self.assertEqual({g:len(v) for g,v in phase_groups.items()}, {"stage6-e":5,"stage6-f":3})
        self.assertEqual(len(captures),6)
        self.assertEqual(len(xml_only),2)
        self.assertEqual(sum(map(len,captures.values())),6)
        for group,names in phase_groups.items():
            listed=self.cli("methods",group)
            self.assertEqual(listed.returncode,0)
            self.assertEqual(listed.stdout.splitlines(),list(names))
            for method in names:
                for image in self.images.iterdir(): image.unlink()
                write_report(self.xml,[method])
                self.assertFails(self.native(method,"stage6-a"),"not in exact")
                expected=captures.get(method,{})
                if method in xml_only:
                    self.assertFalse(expected)
                    self.assertEqual(self.native(method,group).returncode,0)
                    (self.images/"unexpected.png").write_bytes(fixture_png())
                    self.assertFails(self.native(method,group),"wrong exact Phase6 capture")
                    (self.images/"unexpected.png").unlink()
                else:
                    self.assertEqual(len(expected),1)
                    self.assertFails(self.native(method,group),"no actual PNG")
                    for name,size in expected.items():
                        path=self.images/name
                        frame=fixture_png(*size)
                        path.write_bytes(frame)
                        self.assertEqual(self.native(method,group).returncode,0)
                        path.unlink()
                        self.assertFails(self.native(method,group))
                        path.write_bytes(fixture_png(size[0]-1,size[1]))
                        self.assertFails(self.native(method,group),"invalid exact screenshot size")
                        path.write_bytes(frame)
                    (self.images/"unexpected.png").write_bytes(fixture_png())
                    self.assertFails(self.native(method,group),"wrong exact Phase6 capture")
                    (self.images/"unexpected.png").unlink()
                write_report(self.xml,[method],status="skipped")
                self.assertFails(self.native(method,group),"failed/error/skipped")

    def test_phase6_ef_source_declarations_missing_or_renamed_rejected(self):
        verify=DEFS["validate_phase6_ef_source"]
        actual=SCRIPT.parent.parent.parent
        verify(actual)
        for rel in set(DEFS["PHASE6_EF_SOURCE_FILES"].values()):
            dest=self.base/rel
            dest.parent.mkdir(parents=True,exist_ok=True)
            shutil.copy2(actual/rel,dest)
        verify(self.base)
        for cls, rel in DEFS["PHASE6_EF_SOURCE_FILES"].items():
            source=self.base/rel
            value=source.read_text()
            first=next(n.rsplit(".",1)[1] for names in DEFS["PHASE6_EF_GROUPS"].values()
                       for n in names if n.rsplit(".",1)[0]==cls)
            source.write_text(value.replace(first,"wrongTestName"))
            with self.assertRaisesRegex(ValueError,"wrong exact Phase6 source method declarations"):
                verify(self.base)
            source.write_text(value)
            verify(self.base)

    def test_reader_glass_exact_new_receipts_and_source(self):
        group="reader-glass"
        names=DEFS["READER_GLASS_GROUPS"][group]
        captures=DEFS["READER_GLASS_CAPTURES"]
        self.assertEqual((len(names),len(captures),len(DEFS["READER_GLASS_XML_ONLY"])),(7,3,4))
        self.assertEqual(self.cli("methods",group).stdout.splitlines(),list(names))
        DEFS["validate_reader_glass_source"](SCRIPT.parent.parent.parent)
        for method in names:
            for image in self.images.iterdir(): image.unlink()
            write_report(self.xml,[method])
            self.assertFails(self.native(method,"stage6-a"),"not in exact")
            expected=captures.get(method,{})
            if expected:
                self.assertFails(self.native(method,group),"no actual PNG")
                for name,size in expected.items():
                    (self.images/name).write_bytes(fixture_png(size[0]-1,size[1]))
                    self.assertFails(self.native(method,group),"invalid exact screenshot size")
                    (self.images/name).write_bytes(fixture_png(*size))
            self.assertEqual(self.native(method,group).returncode,0)
            (self.images/"unexpected.png").write_bytes(fixture_png())
            self.assertFails(self.native(method,group),"wrong exact Phase6 capture")
            (self.images/"unexpected.png").unlink()
            write_report(self.xml,[method],status="skipped")
            self.assertFails(self.native(method,group),"failed/error/skipped")

    def test_appearance_and_batch_exact_evidence(self):
        groups=DEFS["APPEARANCE_GROUPS"]
        captures=DEFS["APPEARANCE_CAPTURES"]
        self.assertEqual({g:len(v) for g,v in groups.items()},
                         {"appearance-ui":13,"appearance-policy":13,"ai-batch-ui":4})
        self.assertEqual((len(captures),len(DEFS["APPEARANCE_XML_ONLY"]),sum(map(len,captures.values()))),(15,15,27))
        DEFS["validate_appearance_source"](SCRIPT.parent.parent.parent)
        for group,names in groups.items():
            self.assertEqual(self.cli("methods",group).stdout.splitlines(),list(names))
            for method in names:
                for image in self.images.iterdir(): image.unlink()
                write_report(self.xml,[method])
                self.assertFails(self.native(method,"reader-glass"),"not in exact")
                expected=captures.get(method,{})
                for name,size in expected.items():
                    (self.images/name).write_bytes(fixture_png(*size))
                self.assertEqual(self.native(method,group).returncode,0)
                (self.images/"unexpected.png").write_bytes(fixture_png())
                self.assertFails(self.native(method,group),"wrong exact Phase6 capture")
                (self.images/"unexpected.png").unlink()
                if expected:
                    first=next(iter(expected))
                    (self.images/first).unlink()
                    self.assertFails(self.native(method,group))
                # Put the original exact files back before the skipped case.
                for name,size in expected.items():
                    (self.images/name).write_bytes(fixture_png(*size))
                write_report(self.xml,[method],status="skipped")
                self.assertFails(self.native(method,group),"failed/error/skipped")

    def test_phase4_main_exact_before_after_and_lifecycle_only(self):
        main=GROUPS["stage4-e"]
        visual=main[0]
        write_report(self.xml,[visual])
        names=CAPTURES[visual]
        first=next(iter(names))
        (self.images / first).write_bytes(fixture_png(*MAIN_CAPTURE_DIMS[visual][first]))
        self.assertFails(self.native(visual,"stage4-e"), "missing exact")
        for name in names:
            (self.images/name).write_bytes(fixture_png(*MAIN_CAPTURE_DIMS[visual][name]))
        self.assertEqual(self.native(visual,"stage4-e").returncode,0)
        for w,h in ((359,63),(360,62),(360,64)):
            (self.images/first).write_bytes(fixture_png(w,h))
            self.assertFails(self.native(visual,"stage4-e"),"invalid exact screenshot size")
        (self.images/first).write_bytes(fixture_png(*MAIN_CAPTURE_DIMS[visual][first]))
        self.assertEqual(self.native(visual,"stage4-e").returncode,0)
        # Same dimensions in a different method do not inherit Main's exception.
        write_report(self.xml,[self.visual])
        for f in self.images.iterdir(): f.unlink()
        (self.images/first).write_bytes(fixture_png(360,63))
        self.assertFails(self.native(self.visual),"invalid screenshot size")
        for image in self.images.iterdir(): image.unlink()
        write_report(self.xml,[main[-1]])
        self.assertEqual(self.native(main[-1],"stage4-e").returncode,0)
        write_report(self.xml,[visual])
        self.assertFails(self.native(visual,"stage4-e"),"no actual PNG")

    def test_phase4_device_evidence_contract_rejects_missing_and_fake_metrics(self):
        import runpy
        defs=runpy.run_path(str(SCRIPT.with_name("verify-phase4-device.py")))
        files, methods, verify=defs["FILES"],defs["METHODS"],defs["verify_phase4"]
        calls=[]
        def status(log,case):
            calls.append((log,case))
        # Parser fixture only; never written to production device-results directories.
        profile="realDockTintAlpha=0.44 realLocalTintAlpha=0.35 sourceBounds=[ff000000, ffffffff] localFill=ff000000 localInk=ffffffff"
        data={"g1-compose":"actual sameRect=IntRect(0,0,100,100) chromaticPixels=20 rgbDelta=0.5 captureCount=1 successfulDraws=2 PASS",
              "g1-main":"\n".join(f"{e} sameRect=Rect actual chromatic A/B=Fringe(before=1, after=30, increased=20, delta=0.5)\n{e} real 5 tabs; press/drag/cancel/route/tap/off; static raw=1 PASS" for e in defs["MAIN_ENGINES"])}
        def observation(chromatic,pressure=0,angle=45):
            return f"Observation(sample=PlayerLensDeviceSnapshot(sampleAvailable=true, actualChromatic={chromatic}, pressure={pressure}, lightAngle={angle}), coverReady=true)"
        for key in defs["B_PREFIXES"]:
            positive=key.endswith("-illustrated")
            data[key]="\n".join((profile,
                f"rect=Rect roi=9188 changed=18 chromaticDeltaPixels={9 if positive else 0} maxChromaticDelta={3 if positive else 2}",
                "before="+observation("false"), "after="+observation("true"),
                f"coverGradientPreflight illustrated={str(positive).lower()} scale=1.0 probes=32 strong={24 if positive else 0} quadrants={('[0, 2]' if positive else '[]')} maxGradient={96 if positive else 0}",
                "ordinaryFallbackPixel=ff000000 expected=ff010101 delta=1"))
            if positive:
                for stage in ("press","drag"):
                    data[key]+=f"\nrealSpecular stage={stage} changedRim=12 sectorLumaDelta=[0.0, 0.75, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0] directionalSpread=0.75"
                data[key]+="\nrealHeld="+observation("true",.8,45)+"\nrealDrag="+observation("true",.8,90)
            else:
                marker="OFFSET_NEUTRAL_CONTROL" if key=="player-tts" else "CENTERED_CONTROL"
                data[key]+=f"\n{marker} chromaticPixels=0 originalPositiveThreshold=9 positiveGate=NOT_APPLICABLE"
        for key,names in files.items():
            for name in names:
                f=self.base/"pixelcopy"/name
                f.parent.mkdir(parents=True,exist_ok=True)
                if name.endswith(".png"): f.write_bytes(fixture_png())
                else: f.write_text(data[key])
        verify(self.base,status)
        self.assertEqual(calls,[(f"instrumentation-{key}.txt",{case}) for key,case in methods.items()])
        missing=self.base/"pixelcopy"/files["g1-main"][0]
        missing.unlink()
        with self.assertRaises(AssertionError): verify(self.base,status)
        missing.write_bytes(fixture_png())
        metric=self.base/"pixelcopy"/files["g1-compose"][-1]
        metric.write_text(data["g1-compose"].replace("rgbDelta=0.5","rgbDelta=0.1"))
        with self.assertRaises(AssertionError): verify(self.base,status)
        metric.write_text(data["g1-compose"])
        # Synthetic positive fixture includes every exact new actual capture name;
        # each missing one must independently reject the complete evidence suite.
        for key, prefix in (("player-tts","tts-MATERIAL_EXPRESSIVE-light"),
                            ("player-audio","audio-MIUIX-dark")):
            for tail in ("narrow","default-cover-paused"):
                name=f"player-optics/{prefix}-{tail}.png"
                self.assertIn(name,files[key])
                capture=self.base/"pixelcopy"/name
                capture.unlink()
                with self.assertRaises(AssertionError): verify(self.base,status)
                capture.write_bytes(fixture_png())
            metric=self.base/"pixelcopy"/files[key][-1]
            for invalid in ("", profile+"\n"+profile,
                            "realDockTintAlpha=NaN realLocalTintAlpha=0.35 sourceBounds=[ff000000, ffffffff] localFill=ff000000 localInk=ffffffff",
                            "realDockTintAlpha=Infinity realLocalTintAlpha=0.35 sourceBounds=[ff000000, ffffffff] localFill=ff000000 localInk=ffffffff",
                            "realDockTintAlpha=1.1 realLocalTintAlpha=0.35 sourceBounds=[ff000000, ffffffff] localFill=ff000000 localInk=ffffffff",
                            "realDockTintAlpha=-0.1 realLocalTintAlpha=0.35 sourceBounds=[ff000000, ffffffff] localFill=ff000000 localInk=ffffffff",
                            "realDockTintAlpha=0.44 realLocalTintAlpha=0.35 sourceBounds=[ff000000, ff000000] localFill=ff000000 localInk=ffffffff",
                            "realDockTintAlpha=0.44 realLocalTintAlpha=0.35 sourceBounds=[ff000000, xyz] localFill=ff000000 localInk=ffffffff",
                            "realDockTintAlpha=0.44 realLocalTintAlpha=0.35 sourceBounds=[ff000000, 0ff000000] localFill=ff000000 localInk=ffffffff"):
                metric.write_text(data[key].replace(profile,invalid,1))
                with self.assertRaises(AssertionError): verify(self.base,status)
            metric.write_text(data[key])
        for key in ("player-tts-illustrated","player-audio-illustrated"):
            metric=self.base/"pixelcopy"/files[key][-1]
            original=data[key]
            # Verify the expanded debug schema against the original measured gates.
            debug_suffix = ", sourceCurrentStatic=true, sourceCaptureState=source=3 captured=3 planCurrent=true dynamic=false frozen=false deferred=false last=geometry=false content=true dynamic=false"
            expanded = re.sub(r"(lightAngle=[^,)]+)\)",r"\1"+debug_suffix+")",original)
            metric.write_text(expanded)
            verify(self.base,status)
            held_line = next(line for line in expanded.splitlines() if line.startswith("realHeld="))
            for malformed in (expanded.replace(held_line,held_line.replace("captured=3", "captured=bad"),1),
                              expanded.replace("lightAngle=90", "lightAngle=45",1),
                              expanded.replace(held_line,held_line.replace("pressure=0.8", "pressure=0.7"),1)):
                metric.write_text(malformed)
                with self.assertRaises(AssertionError): verify(self.base,status)
            metric.write_text(original)
            for old,new in (
                ("chromaticDeltaPixels=9","chromaticDeltaPixels=8"),
                ("changed=18 ","changed=17 "),
                ("realLocalTintAlpha=0.35","realLocalTintAlpha=NaN"),
                ("strong=24","strong=23"),
                ("quadrants=[0, 2]","quadrants=[0, 0]"),
                ("changedRim=12","changedRim=11"),
                ("directionalSpread=0.75","directionalSpread=0.1"),
                ("realDrag=","notRealDrag="),
                ("lightAngle=90","lightAngle=45"),
                ("ordinaryFallbackPixel=ff000000","ordinaryFallbackPixel=ffffffff"),
                ("actualChromatic=true","actualChromatic=false"),
            ):
                self.assertIn(old,original)
                metric.write_text(original.replace(old,new,1))
                with self.assertRaises(AssertionError): verify(self.base,status)
            metric.write_text(original+"\n"+original.splitlines()[1])
            with self.assertRaises(AssertionError): verify(self.base,status)
            for invalid in ("CENTERED_CONTROL", "OFFSET_NEUTRAL_CONTROL"):
                metric.write_text(original+f"\n{invalid} chromaticPixels=9 originalPositiveThreshold=9 positiveGate=NOT_APPLICABLE")
                with self.assertRaises(AssertionError): verify(self.base,status)
                metric.write_text(original+f"\n{invalid} malformed")
                with self.assertRaises(AssertionError): verify(self.base,status)
            metric.write_text(original)
            for name in files[key]:
                capture=self.base/"pixelcopy"/name
                original_bytes=capture.read_bytes()
                capture.unlink()
                with self.assertRaises(AssertionError): verify(self.base,status)
                capture.write_bytes(original_bytes)
        for key in ("player-tts","player-audio"):
            metric=self.base/"pixelcopy"/files[key][-1]
            marker="OFFSET_NEUTRAL_CONTROL" if key=="player-tts" else "CENTERED_CONTROL"
            swapped="CENTERED_CONTROL" if key=="player-tts" else "OFFSET_NEUTRAL_CONTROL"
            original=data[key]
            marker_line=next(line for line in original.splitlines() if line.startswith(marker))
            for invalid in (original.replace(marker,"MISSING_CONTROL"),
                            original.replace(marker,swapped),
                            original+"\n"+marker_line,
                            original+"\n"+marker_line.replace(marker,swapped),
                            original+f"\n{marker} malformed",
                            original.replace("chromaticPixels=0","chromaticPixels=1"),
                            original.replace("originalPositiveThreshold=9","originalPositiveThreshold=8")):
                metric.write_text(invalid)
                with self.assertRaises(AssertionError): verify(self.base,status)
            metric.write_text(data[key].replace("changed=18 ","changed=17 "))
            with self.assertRaises(AssertionError): verify(self.base,status)
            metric.write_text(data[key])
        verify(self.base,status)

    def test_optical_workflow_exact_nine_method_status_contract(self):
        import collections, re, textwrap
        defs=runpy.run_path(str(SCRIPT.with_name("verify-phase4-device.py")))
        workflow_dir=SCRIPT.parent.parent/"workflows"
        parsers=[]
        for name in ("visual-device-smoke.yml","visual-device-diagnostic.yml"):
            workflow=(workflow_dir/name).read_text()
            start=workflow.index("          def verify(log, expected):")
            end=workflow.index("          def verify_files(names):",start)
            parsers.append(textwrap.dedent(workflow[start:end]))
            self.assertEqual(workflow.count("total=9 if"),1)
            for group,(cls,method) in defs["METHODS"].items():
                self.assertEqual(workflow.count(f"'{group}:{cls}#{method}'"),1)
        self.assertEqual(parsers[0],parsers[1])
        env={"collections":collections,"re":re,"out":self.base}
        exec(compile(parsers[0],"<actual workflow status verifier>","exec"),env)
        status=env["verify"]
        def log_for(case):
            cls,method=case
            attrs=f"INSTRUMENTATION_STATUS: class={cls}\nINSTRUMENTATION_STATUS: test={method}\nINSTRUMENTATION_STATUS: numtests=1\nINSTRUMENTATION_STATUS: current=1\n"
            return attrs+"INSTRUMENTATION_STATUS_CODE: 1\n"+attrs+"INSTRUMENTATION_STATUS_CODE: 0\nOK (1 test)\nINSTRUMENTATION_CODE: -1\n"
        for group,case in defs["METHODS"].items():
            name=f"instrumentation-{group}.txt"
            log=self.base/name
            (self.base/(name+".exit")).write_text("0\n0\n0\n")
            clean=log_for(case)
            log.write_text(clean)
            status(name,{case})
            for invalid in (clean.replace("STATUS_CODE: 0","STATUS_CODE: -2"),clean.replace("STATUS_CODE: 0","STATUS_CODE: -3"),clean.replace("current=1","current=2"),clean+clean):
                log.write_text(invalid)
                with self.assertRaises(AssertionError): status(name,{case})
            log.unlink()
            with self.assertRaises(OSError): status(name,{case})
            log.write_text(clean)
        self.assertEqual(len(defs["METHODS"]),6)

    def test_known_worker_marker_scope_freshness_and_nonjava_rejected(self):
        import os
        import time
        defs=runpy.run_path(str(SCRIPT.with_name("native-qa-known-worker.py")))
        method=sorted(defs["METHODS"])[0]
        head="1"*40
        out=self.base/"compose-native-stage4-b-results"/method
        out.mkdir(parents=True)
        marker=out/"native-known-worker.tsv"
        pid=os.getpid()  # parser fixture process only; never enumerate /proc
        ticks=(pathlib.Path("/proc/self/stat").read_text().rsplit(")",1)[1].split())[19]
        began=int(time.time())-1
        marker.write_text(f"{head}\t{method}\t{pid}\t{ticks}\n")
        self.assertEqual(defs["read_marker"](self.base,out,method,head,began),(pid,ticks))
        with self.assertRaises(ValueError): defs["verify_known_worker"](self.base,pid,ticks)
        for invalid in (f"{'2'*40}\t{method}\t{pid}\t{ticks}\n",
                        f"{head}\twrong.method\t{pid}\t{ticks}\n",
                        f"{head}\t{method}\t1\t{ticks}\n",
                        f"{head}\t{method}\t{pid}\t{ticks}\nextra"):
            marker.write_text(invalid)
            with self.assertRaises(ValueError):defs["read_marker"](self.base,out,method,head,began)
        marker.write_text(f"{head}\t{method}\t{pid}\t{ticks}\n")
        with self.assertRaises(ValueError):defs["read_marker"](self.base,self.base,method,head,began)
        os.utime(marker,(began-5,began-5))
        with self.assertRaises(ValueError):defs["read_marker"](self.base,out,method,head,began)
        marker.unlink()
        with self.assertRaises(OSError):defs["read_marker"](self.base,out,method,head,began)

    def test_png_alone_never_passes_and_xml_must_match(self):
        (self.images / "fixture.png").write_bytes(fixture_png())
        self.assertEqual(self.native(self.visual).returncode, 3)
        write_report(self.xml, [GROUPS["stage4-a"][1]])
        self.assertFails(self.native(self.visual), "unexpected testcase")
        write_report(self.xml, [self.visual, self.visual])
        self.assertFails(self.native(self.visual), "exactly one")

    def test_native_skip_or_failure_rejected_even_with_png(self):
        (self.images / "fixture.png").write_bytes(fixture_png())
        for status in ("failure", "error", "skipped", "assumption"):
            write_report(self.xml, [self.visual], status=status)
            self.assertFails(self.native(self.visual))
        write_report(self.xml, [self.visual], root_status="skipped")
        self.assertFails(self.native(self.visual), "skipped")

    def test_valid_fixture_png_and_missing_or_corrupt_png(self):
        write_report(self.xml, [self.visual])
        self.assertFails(self.native(self.visual), "no actual PNG")
        f = self.images / "fixture.png"
        f.write_bytes(fixture_png())
        self.assertEqual(self.native(self.visual).returncode, 0)
        f.write_bytes(fixture_png()[:-12])
        self.assertFails(self.native(self.visual), "incomplete screenshot")
        f.write_bytes(b"\x89PNG\r\n\x1a\n" + b"X" * 2048)
        self.assertFails(self.native(self.visual))

    def test_real_view_capture_contract_requires_three_independent_names(self):
        method, names = next(iter(CAPTURES.items()))
        write_report(self.xml, [method])
        (self.images / "unrelated.png").write_bytes(fixture_png())
        self.assertFails(self.native(method, "stage4-b"), "missing exact independently drawn")
        for name in sorted(names)[:-1]:
            (self.images / name).write_bytes(fixture_png())
        self.assertFails(self.native(method, "stage4-b"), "missing exact independently drawn")
        (self.images / sorted(names)[-1]).write_bytes(fixture_png())
        self.assertEqual(self.native(method, "stage4-b").returncode, 0)

    def test_existing_backup_and_only_exact_lifecycle_xml_only(self):
        backup = DEFS["BACKUP_XML_ONLY"]
        write_report(self.xml, [backup])
        self.assertEqual(self.native(backup, "stage2").returncode, 0)
        old_visual = "io.legado.app.ui.book.read.config.NativeBgmManagementMigrationTest.materialActualBgmRoomAndScope"
        write_report(self.xml, [old_visual])
        self.assertFails(self.native(old_visual, "stage2"), "no actual PNG")
        lifecycle = GROUPS["stage4-d"][0]
        write_report(self.xml, [lifecycle])
        self.assertEqual(self.native(lifecycle, "stage4-d").returncode, 0)
        self.assertFails(self.native(self.visual, "stage4-d"))
        write_report(self.xml, [lifecycle], status="skipped")
        self.assertFails(self.native(lifecycle, "stage4-d"))

    def prepare_core(self):
        for cls, names in CORE.items():
            write_report(self.xml, [f"{cls}.{name}" for name in sorted(names)],
                         filename=f"TEST-{cls}.xml")

    def test_core_requires_exact_fresh_full_reports(self):
        self.prepare_core()
        output = self.base / "result"
        output.mkdir()
        passed = self.cli("core", self.xml, output)
        self.assertEqual(passed.returncode, 0, passed.stdout)
        self.assertEqual(passed.stdout.count("PASS exact executed core method"), 16)
        self.assertFails(self.cli("core", self.xml, output), "stale core")
        cls, names = next(iter(CORE.items()))
        write_report(self.xml, [f"{cls}.{name}" for name in sorted(names)[1:]],
                     filename=f"TEST-{cls}.xml")
        new = self.base / "result2"
        new.mkdir()
        self.assertFails(self.cli("core", self.xml, new), "missing, duplicate")
        write_report(self.xml, [f"{cls}.{name}" for name in sorted(names)],
                     filename=f"TEST-{cls}.xml", status="skipped")
        another = self.base / "result3"
        another.mkdir()
        self.assertFails(self.cli("core", self.xml, another), "skipped")


    def test_supplier_preset_exact_receipts(self):
        groups=DEFS["PROVIDER_PRESET_GROUPS"]
        captures=DEFS["PROVIDER_PRESET_CAPTURES"]
        self.assertEqual({g:len(v) for g,v in groups.items()},
                         {"provider-preset-ui":3,"provider-preset-policy":13})
        self.assertEqual((len(captures),len(DEFS["PROVIDER_PRESET_XML_ONLY"]),sum(map(len,captures.values()))),(2,14,4))
        DEFS["validate_provider_preset_source"](SCRIPT.parent.parent.parent)
        for group,names in groups.items():
            self.assertEqual(self.cli("methods",group).stdout.splitlines(),list(names))
            for method in names:
                for image in self.images.iterdir(): image.unlink()
                write_report(self.xml,[method])
                self.assertFails(self.native(method,"reader-glass"),"not in exact")
                expected=captures.get(method,{})
                for name,size in expected.items():
                    (self.images/name).write_bytes(fixture_png(*size))
                self.assertEqual(self.native(method,group).returncode,0)
                write_report(self.xml,[method],status="skipped")
                self.assertFails(self.native(method,group),"failed/error/skipped")
                write_report(self.xml,[method])
                (self.images/"unexpected.png").write_bytes(fixture_png())
                self.assertFails(self.native(method,group),"wrong exact Phase6 capture")
                (self.images/"unexpected.png").unlink()
                if expected:
                    first=next(iter(expected))
                    (self.images/first).unlink()
                    self.assertFails(self.native(method,group),"wrong exact Phase6 capture")


    def test_player_catalog_stability_requires_real_receipts(self):
        group="player-catalog-ui"
        methods=DEFS["PLAYER_CATALOG_GROUPS"][group]
        captures=DEFS["PLAYER_CATALOG_CAPTURES"]
        self.assertEqual((len(methods),sum(map(len,captures.values()))),(3,6))
        DEFS["validate_player_catalog_source"](SCRIPT.parent.parent.parent)
        self.assertEqual(self.cli("methods",group).stdout.splitlines(),list(methods))
        for method in methods:
            for image in self.images.iterdir(): image.unlink()
            write_report(self.xml,[method])
            for name,size in captures.get(method,{}).items():
                (self.images/name).write_bytes(fixture_png(*size))
            self.assertEqual(self.native(method,group).returncode,0)
            if method in captures:
                first=next(iter(captures[method]))
                (self.images/first).unlink()
                self.assertFails(self.native(method,group),"wrong exact Phase6 capture")
            else:
                (self.images/"unexpected.png").write_bytes(fixture_png())
                self.assertFails(self.native(method,group),"wrong exact Phase6 capture")


    def test_engine_archive_stability_requires_real_receipts(self):
        group="engine-archive-ui"
        methods=DEFS["ENGINE_ARCHIVE_GROUPS"][group]
        captures=DEFS["ENGINE_ARCHIVE_CAPTURES"]
        self.assertEqual((len(methods),sum(map(len,captures.values()))),(2,4))
        DEFS["validate_engine_archive_source"](SCRIPT.parent.parent.parent)
        self.assertEqual(self.cli("methods",group).stdout.splitlines(),list(methods))
        for method in methods:
            for image in self.images.iterdir(): image.unlink()
            write_report(self.xml,[method])
            for name,size in captures.get(method,{}).items():
                (self.images/name).write_bytes(fixture_png(*size))
            self.assertEqual(self.native(method,group).returncode,0)
            if method in captures:
                first=next(iter(captures[method]))
                (self.images/first).unlink()
                self.assertFails(self.native(method,group),"wrong exact Phase6 capture")
            else:
                (self.images/"unexpected.png").write_bytes(fixture_png())
                self.assertFails(self.native(method,group),"wrong exact Phase6 capture")


    def test_role_popup_scope_requires_actual_exact_receipts(self):
        group="role-popup-ui"
        methods=DEFS["ROLE_UX_GROUPS"][group]
        captures=DEFS["ROLE_UX_CAPTURES"]
        self.assertEqual((len(methods),sum(map(len,captures.values()))),(3,4))
        DEFS["validate_role_ux_source"](SCRIPT.parent.parent.parent)
        self.assertEqual(self.cli("methods",group).stdout.splitlines(),list(methods))
        for method in methods:
            for image in self.images.iterdir(): image.unlink()
            write_report(self.xml,[method],filename="TEST-"+method.rsplit(".",1)[0]+".xml")
            for name,size in captures.get(method,{}).items():
                (self.images/name).write_bytes(fixture_png(*size))
            result=self.native(method,group)
            self.assertEqual(result.returncode,0,result.stdout)
            if method in captures:
                first=next(iter(captures[method]))
                (self.images/first).unlink()
                self.assertFails(self.native(method,group),"wrong exact Phase6 capture")
            else:
                (self.images/"unexpected.png").write_bytes(fixture_png())
                self.assertFails(self.native(method,group),"wrong exact Phase6 capture")

    def test_player_underlap_stability_requires_real_receipts(self):
        group="player-underlap-ui"
        methods=DEFS["PLAYER_UNDERLAP_GROUPS"][group]
        captures=DEFS["PLAYER_UNDERLAP_CAPTURES"]
        self.assertEqual((len(methods),sum(map(len,captures.values()))),(3,2))
        DEFS["validate_player_underlap_source"](SCRIPT.parent.parent.parent)
        self.assertEqual(self.cli("methods",group).stdout.splitlines(),list(methods))
        for method in methods:
            for image in self.images.iterdir(): image.unlink()
            write_report(self.xml,[method],filename="TEST-"+method.rsplit(".",1)[0]+".xml")
            for name,size in captures.get(method,{}).items():
                (self.images/name).write_bytes(fixture_png(*size))
            result=self.native(method,group)
            self.assertEqual(result.returncode,0,result.stdout)
            if method in captures:
                first=next(iter(captures[method]))
                (self.images/first).unlink()
                self.assertFails(self.native(method,group),"no actual PNG evidence")
            else:
                (self.images/"unexpected.png").write_bytes(fixture_png())
                self.assertFails(self.native(method,group),"wrong exact Phase6 capture")


    def test_predictive_exact_source_and_empty_capture_contract(self):
        q=DEFS
        q["validate_predictive_source"](SCRIPT.parent.parent.parent)
        self.assertEqual({g:len(ms) for g,ms in q["PREDICTIVE_GROUPS"].items()},
            {"predictive-binding":8,"predictive-main":4,"predictive-rate":3,"predictive-player":2,"predictive-search":5})
        self.assertEqual(len(q["PREDICTIVE_XML_ONLY"]),22)
        self.assertFalse(q["PREDICTIVE_XML_ONLY"] & set(q["EXACT_NATIVE_CAPTURES"]))
        self.assertEqual(sorted(map(len,q["PREDICTIVE_CORE"].values())),[3,3,6])
        for group,methods in q["PREDICTIVE_GROUPS"].items():
            self.assertEqual(self.cli("methods",group).stdout.splitlines(),list(methods))
            for method in methods:
                for old in self.xml.iterdir(): old.unlink()
                cls,_=method.rsplit(".",1)
                write_report(self.xml,[method],filename=f"TEST-{cls}.xml")
                self.assertEqual(self.native(method,group).returncode,0)
        # Source fixtures are exact copies of declarations, not execution evidence.
        for cls,rel in q["PREDICTIVE_SOURCE_FILES"].items():
            target=self.base/rel
            target.parent.mkdir(parents=True,exist_ok=True)
            shutil.copy2(SCRIPT.parent.parent.parent/rel,target)
        q["validate_predictive_source"](self.base)
        source=self.base/q["PREDICTIVE_SOURCE_FILES"][q["PREDICTIVE_RATE"]]
        original=source.read_text()
        source.write_text(original.replace("materialGlobalRateNativeProgressCancelAndCommit","renamedFixture"))
        with self.assertRaisesRegex(ValueError,"wrong exact predictive source method"):
            q["validate_predictive_source"](self.base)
        source.write_text(original)
        source.write_text(original.replace("    private fun verify(", "    @Test fun unlistedFixture() {}\n    private fun verify("))
        with self.assertRaisesRegex(ValueError,"wrong exact predictive source method"):
            q["validate_predictive_source"](self.base)

    def test_predictive_worker_rejects_missing_extra_wrong_and_skipped_receipts(self):
        group="predictive-main"
        method=DEFS["PREDICTIVE_GROUPS"][group][0]
        cls,_=method.rsplit(".",1)
        name=f"TEST-{cls}.xml"
        self.assertFails(self.native(method,group),"no fresh JUnit XML")
        write_report(self.xml,[method],filename=name,status="skipped")
        self.assertFails(self.native(method,group),"failed/error/skipped")
        write_report(self.xml,[method],filename=name,root_status="failures")
        self.assertFails(self.native(method,group),"wrong exact predictive XML counters")
        write_report(self.xml,[method,method],filename=name)
        self.assertFails(self.native(method,group),"wrong exact predictive XML counters")
        write_report(self.xml,[method],filename=name)
        write_report(self.xml,[],filename="TEST-unexpected.xml")
        self.assertFails(self.native(method,group),"wrong exact predictive XML report file")
        (self.xml/"TEST-unexpected.xml").unlink()
        (self.images/"unrequested.png").write_bytes(fixture_png())
        self.assertFails(self.native(method,group),"wrong exact Phase6 capture")
        (self.images/"unrequested.png").unlink()
        self.assertFails(self.native(method,"predictive-binding"),"method not in exact")
        self.assertEqual(self.native(method,group).returncode,0)


if __name__ == "__main__":
    unittest.main(verbosity=2)
