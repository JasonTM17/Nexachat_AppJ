"""Regression for the real Run 14 cleanup failure; no Android device required."""
import unittest
from tools.e2e.device import stable_journeys as sj

class FakeAdb:
    def __init__(self,mode,ignore_write=False):
        self.mode=mode; self.writes=[]; self.ignore_write=ignore_write
    def command(self,*args,**kwargs):
        if args == ('shell','cmd','uimode','night'):
            return self.mode
        if args[:4] == ('shell','cmd','uimode','night'):
            self.writes.append(args[4])
            if not self.ignore_write: self.mode='Night mode: '+args[4]
            return ''
        if args == ('shell','getprop','persist.sys.locale'): return ''
        raise AssertionError(args)

class FakePatch:
    def restore_device_settings(self,before): return {}
    def settings_snapshot(self): return {}

class RestoreNightModeTest(unittest.TestCase):
    def test_run14_unchanged_custom_bedtime(self):
        old='Night mode: custom_bedtime'
        a=FakeAdb(old)
        result=sj.restore_settings(a,FakePatch(),{'night_mode':old,'device_locale':''})
        self.assertEqual(result['night_mode'],old)
        self.assertEqual(sj._night_mode_value(result['night_mode']),sj._night_mode_value(old))
        self.assertEqual(a.writes,[])

    def test_custom_bedtime_changed_fails_closed(self):
        a=FakeAdb('Night mode: yes')
        with self.assertRaises(sj.HarnessError):
            sj.restore_settings(a,FakePatch(),{'night_mode':'Night mode: custom_bedtime'})
        self.assertEqual(a.writes,[])

    def test_known_standard_mode_restored(self):
        a=FakeAdb('Night mode: yes')
        result=sj.restore_settings(a,FakePatch(),{'night_mode':'Night mode: no'})
        self.assertEqual(a.writes,['no'])
        self.assertEqual(result['night_mode'],'Night mode: no')

    def test_standard_restore_operation_retained(self):
        a=FakeAdb('Night mode: auto')
        sj.restore_settings(a,FakePatch(),{'night_mode':'Night mode: auto'})
        self.assertEqual(a.writes,['auto'])

    def test_restore_readback_mismatch_fails_closed(self):
        a=FakeAdb('Night mode: yes',ignore_write=True)
        with self.assertRaises(sj.HarnessError):
            sj.restore_settings(a,FakePatch(),{'night_mode':'Night mode: no'})

    def test_unknown_custom_state_does_not_guess(self):
        a=FakeAdb('Night mode: vendor_unknown')
        with self.assertRaises(sj.HarnessError):
            sj.restore_settings(a,FakePatch(),{'night_mode':'Night mode: vendor_unknown'})
        self.assertEqual(a.writes,[])

if __name__ == '__main__': unittest.main()
