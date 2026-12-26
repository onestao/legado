#!/usr/bin/env python3
"""Policy/parser contracts only. No app execution or release evidence."""
import json
from pathlib import Path
import runpy
import subprocess
import tempfile
import unittest
from unittest.mock import patch

HERE=Path(__file__).resolve().parent
T=runpy.run_path(str(HERE/"compose-tier.py"))
G=T["G"]
S=runpy.run_path(str(HERE/"compose-stage5-gate.py"))
I={"head":"a"*40,"tree":"b"*40,"run":"123","attempt":"1",
   "version_name":"3.26.12251659debug","version_code":"29969819","abi":"arm64-v8a"}
LEAF=T["BASE"]+"main/MainChromeGesturePolicy.kt"
READER=T["READER_LEAF"]
SIMPLE="package fixture\ninternal fun value()=12\n"
CHANGED=SIMPLE.replace("12","14")
M=G["STAGE2_DEDUP_METHOD"]
CLS,CASE=M.rsplit(".",1)
OTHER="actualTypedProviderConflictAndStaleRouteKeepLocalNoGatewayRequest"

class Tier(unittest.TestCase):
    def test_single_leaf_preview_and_explicit_full(self):
        self.assertEqual(T["classify"]([("M",LEAF,SIMPLE,CHANGED)],"auto"),
                         ("development-preview",["stage4-e"]))
        self.assertEqual(T["classify"]([("M",LEAF,SIMPLE,CHANGED)],"full"),("full",[]))

    def test_multiple_leaves_escalate_module_without_downgrade(self):
        reader="internal val size=1\n/** The chapter DAO's indices */\nval page=2"
        changes=[("M",LEAF,SIMPLE,CHANGED),("M",READER,reader,reader.replace("size=1","size=3"))]
        expected=("module",["reader-glass","stage4-b","stage4-c","stage4-e"])
        self.assertEqual(T["classify"](changes,"development-preview"),expected)
        self.assertEqual(T["classify"](changes,"module"),expected)

    def test_shared_unknown_rename_delete_and_test_changes_full(self):
        paths=["app/src/main/java/io/legado/app/help/config/AppConfig.kt",
            "app/src/main/java/io/legado/app/lib/theme/UiDesignPreferences.kt",
            "app/src/main/java/io/legado/app/help/storage/Restore.kt","app/build.gradle",
            T["BASE"]+"book/audio/AudioPlayerSeekPolicy.kt",
            ".github/workflows/cloud-ci.yml","app/src/test/java/Fixture.kt","app/src/main/res/values/colors.xml"]
        for path in paths:
            for requested in ("auto","development-preview","module"):
                with self.subTest(path=path,requested=requested):
                    self.assertEqual(T["classify"]([("M",LEAF,SIMPLE,CHANGED),("M",path,SIMPLE,CHANGED)],requested),("full",[]))
        for stat in ("A","D","R","T"):
            self.assertEqual(T["classify"]([(stat,LEAF,SIMPLE,CHANGED)],"auto"),("full",[]))

    def test_leaf_symbol_and_reader_non_typography_full(self):
        for after in (CHANGED+"\nimport x.y",CHANGED.replace("value","newValue"),CHANGED+"\nfoo()"):
            self.assertFalse(T["safe_leaf"](LEAF,SIMPLE,after))
        before="internal val size=1\n/** The chapter DAO's indices */\nval page=2"
        self.assertTrue(T["safe_leaf"](READER,before,before.replace("size=1","size=3")))
        self.assertFalse(T["safe_leaf"](READER,before,before.replace("page=2","page=3")))

    def test_real_git_ancestry_and_changed_paths(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp)
            def git(*args):return subprocess.check_output(["git","-C",tmp,*args],text=True).strip()
            git("init","-q");git("config","user.email","fixture@example.invalid");git("config","user.name","Fixture")
            target=root/LEAF;target.parent.mkdir(parents=True);target.write_text(SIMPLE)
            git("add",".");git("commit","-qm","base");base=git("rev-parse","HEAD")
            target.write_text(CHANGED);git("commit","-qam","leaf");head=git("rev-parse","HEAD")
            def in_fixture(*args,**kw):
                return subprocess.check_output(["git","-C",tmp,*args]).decode().strip() if not kw.get("raw") else subprocess.check_output(["git","-C",tmp,*args])
            gl=T["source_changes"].__globals__
            real_run=subprocess.run
            def fixture_run(args,**kw):
                return real_run([args[0],"-C",tmp,*args[1:]] if args[0]=="git" else args,**kw)
            with patch.dict(gl,{"git":in_fixture}),patch.object(subprocess,"run",fixture_run):
                self.assertEqual(T["source_changes"](base,head),[("M",LEAF,SIMPLE,CHANGED)])
                with self.assertRaisesRegex(ValueError,"base is not ancestor"):
                    T["source_changes"](head,base)

    def test_receipt_rejects_missing_or_extra_artifacts_before_counting(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp);pl={"native":{"stage4-e":[]},"core":{},"identity":I}
            (root/"plan.json").write_text(json.dumps(pl));(root/"core").mkdir()
            with self.assertRaisesRegex(ValueError,"unexpected/missing"):
                T["receipt"](root,pl)
            (root/"compose-native-stage4-e-results").mkdir();(root/"full-acceptance.txt").write_text("not allowed")
            with self.assertRaisesRegex(ValueError,"unexpected/missing"):
                T["receipt"](root,pl)

    def test_no_preview_can_emit_release_marker(self):
        self.assertEqual(T["classify"]([],"development-preview"),("full",[]))
        self.assertEqual(len(T["exact_core"]()),7)
        self.assertEqual(sum(map(len,T["exact_core"]().values())),25)

class Dedup(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory();self.addCleanup(self.tmp.cleanup)
        self.root=Path(self.tmp.name)
        self.old=self.root/"legado-compose-native-stage2";self.old.mkdir()
        self.new=self.root/"legado-compose-stage5-two";self.new.mkdir()
        self.ref=self.old/"stage5-dedup-ref.txt";self.ref.write_text(M+"\n")
        (self.old/"gradle-java.txt").write_text('openjdk version "17.0.1"')
        (self.old/"test-java.txt").write_text('openjdk version "21.0.1"')
        self.profile={"task":":app:testAppDebugUnitTest","resources":True,"gradle_java":17,"test_java":21,
             "abi":"arm64-v8a","build_cache":False,"kotlin_incremental":False,
             "isolation":"fresh-class-worker","identity":I}
        self.profile_file=self.new/"execution-profile.json";self.profile_file.write_text(json.dumps(self.profile))

    def test_wrong_duplicate_and_wrong_execution_config_rejected(self):
        self.ref.write_text(M+".other\n")
        with self.assertRaisesRegex(ValueError,"invalid exact duplicate"):
            G["verify_stage2_modern"](self.root,I)
        self.ref.write_text(M+"\n")
        for k,v in (("resources",False),("test_java",17),("task",":app:test"),("identity",{**I,"attempt":"2"})):
            self.profile_file.write_text(json.dumps({**self.profile,k:v}))
            with self.assertRaisesRegex(ValueError,"unverified Stage5"):
                G["verify_stage2_modern"](self.root,I)

    def test_missing_same_run_stage5_and_old_jdk_rejected(self):
        with self.assertRaises(FileNotFoundError):
            G["verify_stage2_modern"](self.root,I)
        (self.old/"test-java.txt").write_text('openjdk version "17.0.1"')
        with self.assertRaisesRegex(ValueError,"wrong Stage2 Java"):
            G["verify_stage2_modern"](self.root,I)

    def test_actual_stage5_class_reports_require_both_and_no_skip(self):
        worker=self.new/CLS;xml=worker/"xml";xml.mkdir(parents=True);(worker/"previews").mkdir()
        f=xml/f"TEST-{CLS}.xml"
        def doc(extra=""):
            return f'<testsuite tests="2" failures="0" errors="0" skipped="0"><testcase classname="{CLS}" name="{CASE}" time="1"/><testcase classname="{CLS}" name="{OTHER}" time="1">{extra}</testcase></testsuite>'
        f.write_text(doc())
        self.assertEqual(S["verify_class"](worker,CLS,[CASE,OTHER]),2)
        f.write_text(doc("<skipped/>"))
        with self.assertRaises(ValueError):S["verify_class"](worker,CLS,[CASE,OTHER])
        f.write_text(doc())
        with self.assertRaises(ValueError):S["verify_class"](worker,CLS,[CASE])

    def test_exact_logical_66_preserved_without_fake_worker(self):
        gl=G["verify_stage2_modern"].__globals__
        called=[]
        def verify_group(path,g,methods,identity):
            self.assertEqual(g,"stage2");self.assertEqual(identity,I)
            self.assertEqual(len(methods),17);self.assertNotIn(M,methods)
            return {m if m.startswith("io.legado.app.") else G["OLD_PREFIX"]+m for m in methods}
        def verify(shard,path,identity):
            self.assertEqual((shard,path,identity),("two",self.new,I));called.append(True)
        def stage_module(path):
            self.assertEqual(Path(path).name,"compose-stage5-gate.py")
            return {"verify":verify,"workers":lambda _: {CLS:(CLS,[CASE,OTHER])}}
        with patch.dict(gl,{"verify_group":verify_group}),patch.object(runpy,"run_path",stage_module):
            result=G["verify_stage2_modern"](self.root,I)
        self.assertEqual(len(result),18);self.assertIn(M,result);self.assertEqual(called,[True])
        self.assertEqual(sum(map(len,G["GROUPS"].values())),66)
        self.assertEqual(sum(len(v["methods"]) for g in S["MANIFEST"].values() for v in g.values()),242)
        self.assertFalse((self.old/M).exists())

if __name__=="__main__":unittest.main(verbosity=2)
