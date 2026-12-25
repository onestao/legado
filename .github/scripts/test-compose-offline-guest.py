"""Parser/driver tests with a fake adb only; not emulator evidence."""
import os
import pathlib
import subprocess
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).with_name("prepare-offline-guest.sh")
FAKE = r'''#!/usr/bin/env python3
import os, sys, pathlib
p=pathlib.Path(os.environ['FAKE_DIR']);mode=os.environ['FAKE_MODE'];args=' '.join(sys.argv[1:]);
with (p/'calls').open('a') as f:f.write(args+'\n')
def step(key):
 f=p/key;n=int(f.read_text())+1 if f.exists() else 1;f.write_text(str(n));return n
if args=='shell getprop sys.boot_completed': print('1')
elif args.startswith('shell service check '):
 key=args.split()[-1];print('Service '+key+': '+('not found' if key=='phone' and step('phone')==1 else 'found'))
elif args=='shell svc data disable':
 if mode=='fatal':print('unexpected permission error',file=sys.stderr);sys.exit(7)
 if step('data')==1:print("cmd: Can't find service: phone",file=sys.stderr);sys.exit(20)
elif args in ('shell svc wifi disable','shell cmd connectivity airplane-mode enable'):pass
elif args=='shell settings get global airplane_mode_on': print('1')
elif args=='shell ip -4 route show default':
 if step('route')==1:print('default via 10.0.2.2')
elif args=='shell ip -6 route show default':pass
else:sys.exit(3)
'''

class OfflineGuestContract(unittest.TestCase):
    def run_fixture(self, mode, allowed=True):
        with tempfile.TemporaryDirectory() as d:
            p=pathlib.Path(d); adb=p/'adb'; adb.write_text(FAKE);adb.chmod(0o700)
            sleep=p/'sleep'; sleep.write_text('#!/bin/sh\nexit 0\n');sleep.chmod(0o700)
            (p/'emulator.log').write_text('synthetic only\n')
            env=dict(os.environ,PATH=str(p)+os.pathsep+os.environ['PATH'],GITHUB_ACTIONS='true' if allowed else 'false',PKG='io.legado.app.tts.test',FAKE_DIR=d,FAKE_MODE=mode)
            result=subprocess.run(['bash',str(SCRIPT),str(os.getpid()),str(p/'emulator.log')],env=env,text=True,capture_output=True,timeout=5)
            return result,(p/'calls').read_text().splitlines() if (p/'calls').exists() else []
    def test_wait_service_race_and_actual_offline_state(self):
        r,c=self.run_fixture('success');self.assertEqual(r.returncode,0,r.stderr);self.assertEqual(c.count('shell svc data disable'),2)
        self.assertGreaterEqual(c.count('shell service check phone'),3);self.assertEqual(c.count('shell ip -4 route show default'),2)
        self.assertLess(c.index('shell svc data disable'),c.index('shell cmd connectivity airplane-mode enable'))
        self.assertIn('IPv4/IPv6 default routes absent',r.stdout)
    def test_other_failure_not_retried_or_ignored(self):
        r,c=self.run_fixture('fatal');self.assertNotEqual(r.returncode,0);self.assertEqual(c.count('shell svc data disable'),1);self.assertNotIn('shell cmd connectivity airplane-mode enable',c)
    def test_non_ci_refused_before_any_adb(self):
        r,c=self.run_fixture('success',allowed=False);self.assertNotEqual(r.returncode,0);self.assertEqual(c,[])

if __name__=='__main__':unittest.main(verbosity=2)
