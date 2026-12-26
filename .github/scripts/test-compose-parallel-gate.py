#!/usr/bin/env python3
"""Pure verifier rejection tests; these are never Android product evidence."""
import json
from pathlib import Path
import runpy
import tempfile
import unittest

G = runpy.run_path(str(Path(__file__).with_name("compose-parallel-gate.py")))
I = {"head": "a"*40, "tree": "b"*40, "run": "123", "attempt": "1",
     "version_name": "3.26.12251659debug", "version_code": "29969819", "abi": "arm64-v8a"}
HEADER = "method\tgradle_exit\tverification_exit\twall_seconds\toutcome\n"
M = "io.legado.app.ui.main.NativeMainChromeInteractionTest.themeRepeatedUpdatesAndEngineSwitchKeepOneLiveSubtree"

class FailClosedTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        self.addCleanup(self.tmp.cleanup)

    def group(self, rows):
        G["save"](self.root / "run-identity.json", I)
        old = {k: I[k] for k in ("head","version_name","version_code","abi")}
        old.update(resources="true",gate="stage4-e")
        (self.root/"identity.txt").write_text("".join(f"{k}={v}\n" for k,v in old.items()))
        (self.root/"matrix.tsv").write_text(HEADER + rows)
        (self.root/M).mkdir()

    def test_stale_attempt_rejected(self):
        G["save"](self.root/"run-identity.json", {**I,"attempt":"2"})
        with self.assertRaisesRegex(ValueError,"mismatched provenance"):
            G["actual_identity"](self.root/"run-identity.json",I)

    def test_missing_rows_rejected(self):
        self.group("")
        with self.assertRaisesRegex(ValueError,"missing or duplicate"):
            G["verify_group"](self.root,"stage4-e",[M],I)

    def test_duplicate_rows_rejected(self):
        self.group((f"{M}\t0\t0\t1s\tPASS\n")*2)
        with self.assertRaisesRegex(ValueError,"missing or duplicate"):
            G["verify_group"](self.root,"stage4-e",[M],I)

    def test_timeout_false_green_rejected(self):
        self.group(f"{M}\t124\t0\t1s\tPASS\n")
        with self.assertRaisesRegex(ValueError,"failed/skipped/timed out"):
            G["verify_group"](self.root,"stage4-e",[M],I)

    def test_missing_worker_rejected(self):
        self.group(f"{M}\t0\t0\t1s\tPASS\n")
        with self.assertRaisesRegex(ValueError,"unfinished"):
            G["verify_group"](self.root,"stage4-e",[M],I)

    def test_missing_apk_rejected(self):
        with self.assertRaisesRegex(ValueError,"exactly one APK"):
            G["apk_entry"](self.root)

    def test_duplicate_apk_rejected(self):
        (self.root/"one.apk").write_bytes(b"fixture")
        (self.root/"two.apk").write_bytes(b"fixture")
        with self.assertRaisesRegex(ValueError,"exactly one APK"):
            G["apk_entry"](self.root)

    def test_core_missing_report_rejected(self):
        G["save"](self.root/"run-identity.json",I)
        with self.assertRaisesRegex(ValueError,"unexpected core reports"):
            G["verify_core"](self.root,G["AI_CORE"],I)

    def test_sleep_timer_requires_four_fresh_methods_and_no_skips(self):
        import xml.etree.ElementTree as ET
        G["save"](self.root / "run-identity.json", I)
        cls,methods=next(iter(G["TIMER_CORE"].items()))
        path=self.root/f"TEST-{cls}.xml"
        suite=ET.Element("testsuite",tests="4",failures="0",errors="0",skipped="0")
        for method in sorted(methods):
            ET.SubElement(suite,"testcase",classname=cls,name=method)
        ET.ElementTree(suite).write(path)
        self.assertEqual(len(G["verify_core"](self.root,G["TIMER_CORE"],I)),4)
        ET.SubElement(suite[0],"skipped")
        ET.ElementTree(suite).write(path)
        with self.assertRaisesRegex(ValueError,"failed/skipped"):
            G["verify_core"](self.root,G["TIMER_CORE"],I)
        suite.remove(suite[0]);ET.ElementTree(suite).write(path)
        with self.assertRaises(ValueError):
            G["verify_core"](self.root,G["TIMER_CORE"],I)

    def test_playback_policies_require_both_exact_classes(self):
        import xml.etree.ElementTree as ET
        G["save"](self.root / "run-identity.json", I)
        expected=G["PLAYBACK_CORE"]
        self.assertEqual(sorted(map(len,expected.values())),[4,5])
        for cls,methods in expected.items():
            suite=ET.Element("testsuite",tests=str(len(methods)),failures="0",errors="0",skipped="0")
            for method in sorted(methods):
                ET.SubElement(suite,"testcase",classname=cls,name=method)
            ET.ElementTree(suite).write(self.root/f"TEST-{cls}.xml")
        self.assertEqual(len(G["verify_core"](self.root,expected,I)),9)
        (self.root/f"TEST-{next(iter(G['WAKE_CORE']))}.xml").unlink()
        with self.assertRaisesRegex(ValueError,"unexpected core reports"):
            G["verify_core"](self.root,expected,I)

    def test_chapter_and_role_core_exact_classes_identity_and_profile_fail_closed(self):
        import xml.etree.ElementTree as ET
        G["save"](self.root/"run-identity.json",I)
        expected=G["CHAPTER_CORE"]
        self.assertEqual(sorted(map(len,expected.values())),[3,4,4,5])
        profile={"task":":app:testAppDebugUnitTest","resources":False,"gradle_java":17,
                 "test_java":17,"isolation":"existing-core-invocation","identity":I}
        G["save"](self.root/"execution-profile.json",profile)
        (self.root/"gradle-java.txt").write_text('openjdk version "17.0.1"')
        for cls,methods in expected.items():
            suite=ET.Element("testsuite",tests=str(len(methods)),failures="0",errors="0",skipped="0")
            for method in sorted(methods):
                ET.SubElement(suite,"testcase",classname=cls,name=method)
            ET.ElementTree(suite).write(self.root/f"TEST-{cls}.xml")
        self.assertEqual(len(G["verify_chapter_core"](self.root,I)),16)
        path=self.root/f"TEST-{cls}.xml"
        original=path.read_bytes()
        ET.SubElement(suite[0],"skipped")
        ET.ElementTree(suite).write(path)
        with self.assertRaisesRegex(ValueError,"failed/skipped"):
            G["verify_chapter_core"](self.root,I)
        path.write_bytes(original)
        (self.root/"TEST-extra.xml").write_bytes(original)
        with self.assertRaisesRegex(ValueError,"unexpected core reports"):
            G["verify_chapter_core"](self.root,I)
        (self.root/"TEST-extra.xml").unlink()
        profile["resources"]=True
        (self.root/"execution-profile.json").write_text(json.dumps(profile))
        with self.assertRaisesRegex(ValueError,"wrong chapter core execution profile"):
            G["verify_chapter_core"](self.root,I)
        profile["resources"]=False
        (self.root/"execution-profile.json").write_text(json.dumps(profile))
        path.unlink()
        with self.assertRaisesRegex(ValueError,"unexpected core reports"):
            G["verify_chapter_core"](self.root,I)

    def test_exact_gate_counts(self):
        self.assertEqual({k:len(v) for k,v in G["GROUPS"].items()},
                         {"stage2":18,"stage4-a":8,"stage4-b":11,"stage4-c":12,"stage4-d":8,"stage4-e":9})
        self.assertEqual(sum(map(len,G["AI_CORE"].values())),9)
        self.assertEqual(sum(map(len,G["QA"]["CORE"].values())),16)

    def test_phase6_additive_counts_preserve_legacy_diagnostic(self):
        qa = G["QA"]
        self.assertEqual({k:len(v) for k,v in qa["PHASE6_GROUPS"].items()},
                         {"stage6-a":6,"stage6-b":6,"stage6-c":5,"stage6-d":6})
        self.assertEqual(sum(map(len,G["GROUPS"].values())),66)
        legacy = {n if n.startswith("io.legado.app.") else G["OLD_PREFIX"]+n
                  for names in G["GROUPS"].values() for n in names}
        new = {n for names in qa["PHASE6_GROUPS"].values() for n in names}
        self.assertEqual(len(legacy|new),89)
        self.assertEqual(qa["PHASE6_GROUPS"]["stage6-b"][-1],
                         qa["RSS_FAILURE"]+".actualClosedRoomLoadFailureAndRetryStayExplicit")

    def test_missing_phase6_group_rejects_full_new_source_acceptance(self):
        with self.assertRaises(FileNotFoundError):
            G["verify_phase6_native"](self.root,I,set())

    def test_phase6_group_attempt_mismatch_rejected(self):
        g = self.root / "legado-compose-native-stage6-a"
        g.mkdir()
        G["save"](g / "run-identity.json", {**I,"attempt":"2"})
        with self.assertRaisesRegex(ValueError,"mismatched provenance"):
            G["verify_phase6_native"](self.root,I,set())

    def test_phase6_ef_additive_exact_counts_preserve_all_prior(self):
        qa=G["QA"]
        self.assertEqual({k:len(v) for k,v in qa["PHASE6_EF_GROUPS"].items()},
                         {"stage6-e":5,"stage6-f":3})
        legacy={n if n.startswith("io.legado.app.") else G["OLD_PREFIX"]+n
                for names in G["GROUPS"].values() for n in names}
        abcd={n for names in qa["PHASE6_GROUPS"].values() for n in names}
        ef={n for names in qa["PHASE6_EF_GROUPS"].values() for n in names}
        self.assertEqual((len(legacy),len(abcd),len(ef),len(legacy|abcd|ef)),(66,23,8,97))
        self.assertEqual((len(qa["PHASE6_EF_CAPTURES"]),len(qa["PHASE6_EF_XML_ONLY"])),(6,2))

    def test_phase6_ef_requires_both_complete_same_attempt_receipts(self):
        # Disposable parser fixtures only, not Android screenshots/worker outputs.
        qa=G["QA"]
        helpers=runpy.run_path(str(Path(__file__).with_name("test-compose-qa-gates.py")))
        with self.assertRaises(FileNotFoundError):
            G["verify_phase6_ef_native"](self.root,I,set())
        for group,methods in qa["PHASE6_EF_GROUPS"].items():
            directory=self.root / ("legado-compose-native-"+group)
            directory.mkdir()
            G["save"](directory/"run-identity.json",I)
            old={k:I[k] for k in ("head","version_name","version_code","abi")}
            old.update(resources="true",gate=group)
            (directory/"identity.txt").write_text("".join(f"{k}={v}\n" for k,v in old.items()))
            (directory/"matrix.tsv").write_text(HEADER+"".join(f"{m}\t0\t0\t1s\tPASS\n" for m in methods))
            for method in methods:
                out=directory/method
                (out/"xml").mkdir(parents=True)
                (out/"previews").mkdir()
                (out/"gradle-finished").touch()
                helpers["write_report"](out/"xml",[method])
                for name,size in qa["PHASE6_EF_CAPTURES"].get(method,{}).items():
                    (out/"previews"/name).write_bytes(helpers["fixture_png"](*size))
            if group=="stage6-e":
                with self.assertRaises(FileNotFoundError):
                    G["verify_phase6_ef_native"](self.root,I,set())
        expected={m for methods in qa["PHASE6_EF_GROUPS"].values() for m in methods}
        self.assertEqual(G["verify_phase6_ef_native"](self.root,I,set()),expected)
        with self.assertRaisesRegex(ValueError,"duplicate Phase6 E/F methods"):
            G["verify_phase6_ef_native"](self.root,I,{next(iter(expected))})
        f=self.root/"legado-compose-native-stage6-f"
        # Deliberately corrupt this disposable receipt; production save() remains exclusive-create.
        (f/"run-identity.json").write_text(json.dumps({**I,"attempt":"2"}))
        with self.assertRaisesRegex(ValueError,"mismatched provenance"):
            G["verify_phase6_ef_native"](self.root,I,set())

    def test_reader_glass_is_required_and_rejects_mixed_attempt_or_prior_method(self):
        qa=G["QA"]
        helpers=runpy.run_path(str(Path(__file__).with_name("test-compose-qa-gates.py")))
        group="reader-glass"
        methods=qa["READER_GLASS_GROUPS"][group]
        self.assertEqual((len(methods), len(qa["READER_GLASS_CAPTURES"])),(7,3))
        with self.assertRaises(FileNotFoundError):
            G["verify_reader_glass"](self.root,I,set())
        d=self.root / ("legado-compose-native-"+group)
        d.mkdir()
        G["save"](d/"run-identity.json",I)
        old={k:I[k] for k in ("head","version_name","version_code","abi")}
        old.update(resources="true",gate=group)
        (d/"identity.txt").write_text("".join(f"{k}={v}\n" for k,v in old.items()))
        (d/"matrix.tsv").write_text(HEADER+"".join(f"{m}\t0\t0\t1s\tPASS\n" for m in methods))
        for method in methods:
            out=d/method
            (out/"xml").mkdir(parents=True)
            (out/"previews").mkdir()
            (out/"gradle-finished").touch()
            helpers["write_report"](out/"xml",[method])
            for name,size in qa["READER_GLASS_CAPTURES"].get(method,{}).items():
                (out/"previews"/name).write_bytes(helpers["fixture_png"](*size))
        self.assertEqual(G["verify_reader_glass"](self.root,I,set()),set(methods))
        with self.assertRaisesRegex(ValueError,"duplicate reader glass"):
            G["verify_reader_glass"](self.root,I,{methods[0]})
        (d/"run-identity.json").write_text(json.dumps({**I,"attempt":"2"}))
        with self.assertRaisesRegex(ValueError,"mismatched provenance"):
            G["verify_reader_glass"](self.root,I,set())


    def test_appearance_and_ai_exact_groups_required_with_same_attempt(self):
        qa=G["QA"]
        helpers=runpy.run_path(str(Path(__file__).with_name("test-compose-qa-gates.py")))
        with self.assertRaises(FileNotFoundError):
            G["verify_appearance"](self.root,I,set())
        for group,methods in qa["APPEARANCE_GROUPS"].items():
            d=self.root / ("legado-compose-native-"+group)
            d.mkdir()
            G["save"](d/"run-identity.json",I)
            old={k:I[k] for k in ("head","version_name","version_code","abi")}
            old.update(resources="true",gate=group)
            (d/"identity.txt").write_text("".join(f"{k}={v}\n" for k,v in old.items()))
            (d/"matrix.tsv").write_text(HEADER+"".join(f"{m}\t0\t0\t1s\tPASS\n" for m in methods))
            for method in methods:
                out=d/method
                (out/"xml").mkdir(parents=True)
                (out/"previews").mkdir()
                (out/"gradle-finished").touch()
                helpers["write_report"](out/"xml",[method])
                for name,size in qa["APPEARANCE_CAPTURES"].get(method,{}).items():
                    (out/"previews"/name).write_bytes(helpers["fixture_png"](*size))
        expected={m for group in qa["APPEARANCE_GROUPS"].values() for m in group}
        self.assertEqual(G["verify_appearance"](self.root,I,set()),expected)
        with self.assertRaisesRegex(ValueError,"duplicate additive appearance"):
            G["verify_appearance"](self.root,I,{next(iter(expected))})
        (self.root/"legado-compose-native-ai-batch-ui"/"run-identity.json").write_text(json.dumps({**I,"attempt":"2"}))
        with self.assertRaisesRegex(ValueError,"mismatched provenance"):
            G["verify_appearance"](self.root,I,set())

    def test_supplier_preset_gates_same_attempt_and_distinct_methods(self):
        qa=G["QA"]
        helpers=runpy.run_path(str(Path(__file__).with_name("test-compose-qa-gates.py")))
        with self.assertRaises(FileNotFoundError):
            G["verify_provider_presets"](self.root,I,set())
        for group,methods in qa["PROVIDER_PRESET_GROUPS"].items():
            d=self.root / ("legado-compose-native-"+group)
            d.mkdir()
            G["save"](d/"run-identity.json",I)
            old={k:I[k] for k in ("head","version_name","version_code","abi")}
            old.update(resources="true",gate=group)
            (d/"identity.txt").write_text("".join(f"{k}={v}\n" for k,v in old.items()))
            (d/"matrix.tsv").write_text(HEADER+"".join(f"{m}\t0\t0\t1s\tPASS\n" for m in methods))
            for method in methods:
                out=d/method
                (out/"xml").mkdir(parents=True)
                (out/"previews").mkdir()
                (out/"gradle-finished").touch()
                helpers["write_report"](out/"xml",[method])
                for name,size in qa["PROVIDER_PRESET_CAPTURES"].get(method,{}).items():
                    (out/"previews"/name).write_bytes(helpers["fixture_png"](*size))
        expected={m for group in qa["PROVIDER_PRESET_GROUPS"].values() for m in group}
        self.assertEqual(G["verify_provider_presets"](self.root,I,set()),expected)
        with self.assertRaisesRegex(ValueError,"duplicate additive supplier"):
            G["verify_provider_presets"](self.root,I,{next(iter(expected))})
        (self.root/"legado-compose-native-provider-preset-policy"/"run-identity.json").write_text(json.dumps({**I,"attempt":"2"}))
        with self.assertRaisesRegex(ValueError,"mismatched provenance"):
            G["verify_provider_presets"](self.root,I,set())


    def test_player_catalog_exact_same_attempt(self):
        qa=G["QA"]
        helpers=runpy.run_path(str(Path(__file__).with_name("test-compose-qa-gates.py")))
        group="player-catalog-ui"
        methods=qa["PLAYER_CATALOG_GROUPS"][group]
        with self.assertRaises(FileNotFoundError):
            G["verify_player_catalog"](self.root,I,set())
        d=self.root/("legado-compose-native-"+group)
        d.mkdir()
        G["save"](d/"run-identity.json",I)
        old={k:I[k] for k in ("head","version_name","version_code","abi")}
        old.update(resources="true",gate=group)
        (d/"identity.txt").write_text("".join(f"{k}={v}\n" for k,v in old.items()))
        (d/"matrix.tsv").write_text(HEADER+"".join(f"{m}\t0\t0\t1s\tPASS\n" for m in methods))
        for method in methods:
            out=d/method
            (out/"xml").mkdir(parents=True)
            (out/"previews").mkdir()
            (out/"gradle-finished").touch()
            helpers["write_report"](out/"xml",[method])
            for name,size in qa["PLAYER_CATALOG_CAPTURES"].get(method,{}).items():
                (out/"previews"/name).write_bytes(helpers["fixture_png"](*size))
        self.assertEqual(G["verify_player_catalog"](self.root,I,set()),set(methods))
        with self.assertRaisesRegex(ValueError,"duplicate player catalog"):
            G["verify_player_catalog"](self.root,I,{methods[0]})
        (d/"run-identity.json").write_text(json.dumps({**I,"attempt":"2"}))
        with self.assertRaisesRegex(ValueError,"mismatched provenance"):
            G["verify_player_catalog"](self.root,I,set())


    def test_engine_archive_exact_same_attempt(self):
        qa=G["QA"]
        helpers=runpy.run_path(str(Path(__file__).with_name("test-compose-qa-gates.py")))
        group="engine-archive-ui"
        methods=qa["ENGINE_ARCHIVE_GROUPS"][group]
        with self.assertRaises(FileNotFoundError):
            G["verify_engine_archive"](self.root,I,set())
        d=self.root/("legado-compose-native-"+group)
        d.mkdir()
        G["save"](d/"run-identity.json",I)
        old={k:I[k] for k in ("head","version_name","version_code","abi")}
        old.update(resources="true",gate=group)
        (d/"identity.txt").write_text("".join(f"{k}={v}\n" for k,v in old.items()))
        (d/"matrix.tsv").write_text(HEADER+"".join(f"{m}\t0\t0\t1s\tPASS\n" for m in methods))
        for method in methods:
            out=d/method
            (out/"xml").mkdir(parents=True)
            (out/"previews").mkdir()
            (out/"gradle-finished").touch()
            helpers["write_report"](out/"xml",[method])
            for name,size in qa["ENGINE_ARCHIVE_CAPTURES"].get(method,{}).items():
                (out/"previews"/name).write_bytes(helpers["fixture_png"](*size))
        self.assertEqual(G["verify_engine_archive"](self.root,I,set()),set(methods))
        with self.assertRaisesRegex(ValueError,"duplicate engine archive"):
            G["verify_engine_archive"](self.root,I,{methods[0]})
        (d/"run-identity.json").write_text(json.dumps({**I,"attempt":"2"}))
        with self.assertRaisesRegex(ValueError,"mismatched provenance"):
            G["verify_engine_archive"](self.root,I,set())


    def test_player_underlap_exact_same_attempt(self):
        qa=G["QA"]
        helpers=runpy.run_path(str(Path(__file__).with_name("test-compose-qa-gates.py")))
        group="player-underlap-ui"
        methods=qa["PLAYER_UNDERLAP_GROUPS"][group]
        with self.assertRaises(FileNotFoundError):
            G["verify_player_underlap"](self.root,I,set())
        d=self.root/("legado-compose-native-"+group)
        d.mkdir()
        G["save"](d/"run-identity.json",I)
        old={k:I[k] for k in ("head","version_name","version_code","abi")}
        old.update(resources="true",gate=group)
        (d/"identity.txt").write_text("".join(f"{k}={v}\n" for k,v in old.items()))
        (d/"matrix.tsv").write_text(HEADER+"".join(f"{m}\t0\t0\t1s\tPASS\n" for m in methods))
        for method in methods:
            out=d/method
            (out/"xml").mkdir(parents=True)
            (out/"previews").mkdir()
            (out/"gradle-finished").touch()
            helpers["write_report"](out/"xml",[method],filename="TEST-"+method.rsplit(".",1)[0]+".xml")
            for name,size in qa["PLAYER_UNDERLAP_CAPTURES"].get(method,{}).items():
                (out/"previews"/name).write_bytes(helpers["fixture_png"](*size))
        (d/"gradle-java.txt").write_text('openjdk version "17.0.1"')
        (d/"test-java.txt").write_text('openjdk version "21.0.1"')
        self.assertEqual(G["verify_player_underlap"](self.root,I,set()),set(methods))
        with self.assertRaisesRegex(ValueError,"duplicate player underlap"):
            G["verify_player_underlap"](self.root,I,{methods[0]})
        (d/"run-identity.json").write_text(json.dumps({**I,"attempt":"2"}))
        with self.assertRaisesRegex(ValueError,"mismatched provenance"):
            G["verify_player_underlap"](self.root,I,set())


    def test_predictive_core_receipt_missing_extra_skipped_and_profile_rejected(self):
        import xml.etree.ElementTree as ET
        expected=G["PREDICTIVE_CORE"]
        G["save"](self.root/"run-identity.json",I)
        (self.root/"gradle-java.txt").write_text('openjdk version "17.0.1"')
        profile={"task":":app:testAppDebugUnitTest","resources":False,"gradle_java":17,"test_java":17,
                 "isolation":"existing-core-invocation","identity":I}
        G["save"](self.root/"execution-profile.json",profile)
        for cls,methods in expected.items():
            suite=ET.Element("testsuite",tests=str(len(methods)),failures="0",errors="0",skipped="0")
            for name in sorted(methods):
                ET.SubElement(suite,"testcase",classname=cls,name=name)
            ET.ElementTree(suite).write(self.root/f"TEST-{cls}.xml")
        self.assertEqual(len(G["verify_predictive_core"](self.root,I)),12)
        extra=self.root/"TEST-unexpected.xml"
        extra.write_text("<testsuite/>")
        with self.assertRaisesRegex(ValueError,"unexpected core reports"):
            G["verify_predictive_core"](self.root,I)
        extra.unlink()
        (self.root/"execution-profile.json").write_text(json.dumps({**profile,"test_java":21}))
        with self.assertRaisesRegex(ValueError,"wrong predictive core execution profile"):
            G["verify_predictive_core"](self.root,I)
        (self.root/"execution-profile.json").write_text(json.dumps(profile))
        cls=next(iter(expected))
        out=self.root/f"TEST-{cls}.xml"
        original=out.read_bytes()
        suite=ET.fromstring(original)
        ET.SubElement(suite[0],"skipped")
        ET.ElementTree(suite).write(out)
        with self.assertRaisesRegex(ValueError,"failed/skipped"):
            G["verify_predictive_core"](self.root,I)
        out.write_bytes(original)
        out.unlink()
        with self.assertRaisesRegex(ValueError,"unexpected core reports"):
            G["verify_predictive_core"](self.root,I)

    def test_predictive_native_requires_all_four_same_attempt_exact_worker_profiles(self):
        qa=G["QA"]
        helpers=runpy.run_path(str(Path(__file__).with_name("test-compose-qa-gates.py")))
        with self.assertRaises(FileNotFoundError):
            G["verify_predictive_native"](self.root,I,set())
        for group,methods in qa["PREDICTIVE_GROUPS"].items():
            d=self.root/f"legado-compose-native-{group}"
            d.mkdir()
            G["save"](d/"run-identity.json",I)
            G["save"](d/"execution-profile.json",G["predictive_profile"](group,I))
            (d/"gradle-java.txt").write_text('openjdk version "17.0.1"')
            (d/"test-java.txt").write_text('openjdk version "21.0.1"')
            old={k:I[k] for k in ("head","version_name","version_code","abi")}
            old.update(resources="true",gate=group)
            (d/"identity.txt").write_text("".join(f"{k}={v}\n" for k,v in old.items()))
            (d/"matrix.tsv").write_text(HEADER+"".join(f"{m}\t0\t0\t1s\tPASS\n" for m in methods))
            for method in methods:
                out=d/method
                (out/"xml").mkdir(parents=True)
                (out/"previews").mkdir()
                (out/"gradle-finished").touch()
                cls,_=method.rsplit(".",1)
                helpers["write_report"](out/"xml",[method],filename=f"TEST-{cls}.xml")
        expected=qa["PREDICTIVE_XML_ONLY"]
        self.assertEqual(G["verify_predictive_native"](self.root,I,set()),expected)
        self.assertEqual(len(expected),21)
        with self.assertRaisesRegex(ValueError,"duplicate additive predictive"):
            G["verify_predictive_native"](self.root,I,{next(iter(expected))})
        d=self.root/"legado-compose-native-predictive-main"
        profile=G["predictive_profile"]("predictive-main",I)
        (d/"execution-profile.json").write_text(json.dumps({**profile,"main_shell":False}))
        with self.assertRaisesRegex(ValueError,"wrong predictive native execution profile"):
            G["verify_predictive_native"](self.root,I,set())
        (d/"execution-profile.json").write_text(json.dumps(profile))
        (d/"test-java.txt").write_text('openjdk version "17.0.1"')
        with self.assertRaisesRegex(ValueError,"wrong predictive native Java"):
            G["verify_predictive_native"](self.root,I,set())
        (d/"test-java.txt").write_text('openjdk version "21.0.1"')
        (d/"run-identity.json").write_text(json.dumps({**I,"attempt":"2"}))
        with self.assertRaisesRegex(ValueError,"mismatched provenance"):
            G["verify_predictive_native"](self.root,I,set())
        (d/"run-identity.json").write_text(json.dumps(I))
        matrix=(d/"matrix.tsv").read_text()
        (d/"matrix.tsv").write_text(matrix+matrix.splitlines(keepends=True)[1])
        with self.assertRaisesRegex(ValueError,"missing or duplicate matrix rows"):
            G["verify_predictive_native"](self.root,I,set())


if __name__ == "__main__":
    unittest.main()
