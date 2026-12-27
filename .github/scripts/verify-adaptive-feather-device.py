#!/usr/bin/env python3
"""Targeted actual high-DPI whole-display and renderer receipt proof.
Not a substitute for the original strict PixelCopy optical acceptance.
"""
import json
import re
import runpy
import sys
from pathlib import Path

validate_png = runpy.run_path(str(Path(__file__).with_name("compose-qa-verify.py")))["validate_png"]
# Shared exact V1 validator. The historical default still consumes only its
# original schema. Source-pinned V1 wrappers must lock this helper blob too.
_primary=runpy.run_path(str(Path(__file__).with_name("verify-dock-acquisition-device.py")))
PRIMARY_BLOCK_V1=_primary["PRIMARY_BLOCK_V1"]
validate_primary_block=_primary["validate_primary_block"]
primary_probe=_primary["primary_probe"]
primary_stable=_primary["primary_stable"]
primary_pixels=_primary["primary_pixels"]
primary_owner_geometry=_primary["primary_owner_geometry"]
FEATHER_METHOD="io.legado.app.ui.book.read.PlayerRawOpticsDeviceTest#ttsMiuixLightActualHighDpiAdaptiveLeadingBand"
STAGES=(("single",1,"DOCK"),("dual",2,"SHEET"),("triple",3,"MODAL"),
        ("triple-changed",3,"MODAL"),("dual-restored",2,"SHEET"),("single-restored",1,"DOCK"))

def verify_instrumentation(path):
    cls,method=FEATHER_METHOD.split("#")
    current={};events=[]
    for line in Path(path).read_text(errors="strict").splitlines():
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key,sep,value=line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
            assert key and sep and key not in current,"malformed/duplicate instrumentation status key"
            current[key]=value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code=int(line.rsplit(" ",1)[1])
            assert code in (0,1),"failed/ignored instrumentation status"
            assert current.get("class")==cls and current.get("test")==method,"unexpected instrumentation method"
            assert current.get("numtests")=="1" and current.get("current")=="1" and current.get("id")=="AndroidJUnitRunner","wrong exact runner receipt"
            events.append(code);current={}
        elif re.fullmatch(r"OK \(\d+ tests?\)",line):
            assert line=="OK (1 test)" and not current,"wrong runner completion"
            events.append("OK")
        elif line.startswith("INSTRUMENTATION_CODE: "):
            assert line=="INSTRUMENTATION_CODE: -1" and not current,"unexpected runner exit"
            events.append("END")
        elif line.startswith(("INSTRUMENTATION_FAILED", "INSTRUMENTATION_ABORTED","FAILURES!!!","INSTRUMENTATION_RESULT: shortMsg=","INSTRUMENTATION_RESULT: longMsg=")):
            raise AssertionError("instrumentation error receipt")
    assert not current and events==[1,0,"OK","END"],"missing/duplicate/out-of-order runner receipts"


def verify(path,primary_v1=False):
    p=Path(path)
    expected={name+".png" for name,_,_ in STAGES}|{"receipts.json","cleanup.txt"}
    assert {r.name for r in p.iterdir()}==expected,"missing or extra adaptive feather evidence"
    assert (p/"cleanup.txt").read_text()=="ADAPTIVE_FEATHER_OFFLINE_SCOPED_CLEANUP=PASS\n"
    def unique_dict(pairs):
        result={}
        for key,value in pairs:
            assert key not in result,"duplicate receipt key"
            result[key]=value
        return result
    receipts=json.loads((p/"receipts.json").read_text(),object_pairs_hook=unique_dict)
    assert isinstance(receipts,list) and len(receipts)==len(STAGES)
    geometry=None; previous_triple=None;reference=None;primary_receipts=[]
    for receipt,(name,count,owner) in zip(receipts,STAGES):
        assert set(receipt)==({"stage","owner","density","left","top","width","height","wantedBand","actualBand","wholeDisplayStable","regions"} | ({"primaryBlock","primaryBlockOccluders"} if primary_v1 else set()))
        assert receipt["stage"]==name and receipt["owner"]==owner and receipt["density"]==3.5
        assert receipt["wholeDisplayStable"] is True
        validate_png(p/(name+".png"),True,(1440,3168))
        fields=("left","top","width","height","wantedBand","actualBand")
        assert all(type(receipt[k]) is int for k in fields),"invalid receipt number"
        left,top,width,height,wanted,actual=(receipt[k] for k in fields)
        assert width>0 and height>0 and 0<=left<=1440-width and 0<=top<=3168-height
        assert wanted==min(63,height)
        if primary_v1:
            block=validate_primary_block(receipt["primaryBlock"],receipt["primaryBlockOccluders"],[left,top,left+width,top+height])
            if reference is None:reference=block
            assert block==reference,"native primary block rect/theme/fill/ink changed"
            primary_owner_geometry(owner,receipt["primaryBlockOccluders"],count)
            bands=primary_pixels(p/(name+".png"),reference,receipt["primaryBlockOccluders"])
            if owner=="DOCK":assert all(x["status"]=="MATCH" for x in bands)
            primary_receipts.append({"stage":name,"bands":bands})
        geo=(left,top,width,height)
        if geometry is None:geometry=geo
        assert geo==geometry,"actual dock geometry changed across stages"
        budget=800000//count
        admitted=min(wanted,min(100000,budget//4)//width)
        assert admitted==actual and 0<actual<=wanted
        if count==3:assert actual<wanted,"did not exercise the bounded adaptive branch"
        else:assert actual==wanted,"full band not retained/restored"
        regions=receipt["regions"]
        assert isinstance(regions,list) and len(regions)==count
        for index,r in enumerate(regions):
            assert set(r)=={"budget","recorded","reserved","drawn","captures","static"}
            assert all(type(r[k]) is int for k in ("budget","recorded","reserved","drawn","captures"))
            assert r["budget"]==budget and r["static"] is True and r["captures"]>0 and r["recorded"]>0
            assert 0<r["recorded"]+r["reserved"]<=budget
            if index==0:assert r["drawn"]==r["reserved"]==width*admitted
            else:assert r["reserved"]==r["drawn"]==0
        assert sum(r["budget"] for r in regions)<=800000
        if name=="triple":previous_triple=regions
        if name=="triple-changed":
            assert previous_triple and all(a["captures"]>b["captures"] for a,b in zip(regions,previous_triple))
    verdict={"actual_high_dpi_adaptive_feather_receipt":"PASS",
                      "whole_display_visual_review":"REQUIRED",
                      "full_pixelcopy_optical_acceptance":"NOT_EVALUATED",
                      "fixture_cleanup":"PASS","geometry":geometry,"stages":receipts}
    if primary_v1:verdict.update(primary_block_schema="V1",primary_block=reference,primary_block_pixels=primary_receipts)
    print(json.dumps(verdict,indent=2))

if __name__=="__main__":
    if len(sys.argv) not in (3,4) or len(sys.argv)==4 and sys.argv[3]!=PRIMARY_BLOCK_V1:
        sys.exit("usage: verify-adaptive-feather-device.py EVIDENCE_DIR INSTRUMENTATION_LOG [--primary-block-v1]")
    try:
        verify_instrumentation(sys.argv[2])
        verify(sys.argv[1],len(sys.argv)==4)
    except (AssertionError,OSError,ValueError,TypeError,KeyError) as exc:
        print("HIGH_DPI_ADAPTIVE_FEATHER_NOT_PROVED:",exc,file=sys.stderr)
        sys.exit(2)
