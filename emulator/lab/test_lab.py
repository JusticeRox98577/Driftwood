import unittest
from lab import *
class LabTest(unittest.TestCase):
    def test_audit(self):
        result=audit([(1,5,1,'Speed'),(10,100010,1,'Speed'),(10,100010,1,'Speed'),(90000,150000,2,'Speed')],10)
        self.assertEqual(result['total'],4)
        self.assertIn('Duplicate',result['rows'][1]['flags'])
        self.assertIn('Overlap',result['rows'][0]['flags'])
        self.assertFalse(result['rows'][-1]['included'])
    def test_numeric(self):
        self.assertEqual(checked([dict(t=5,values={'speed':10,'extra':'private'})]),[dict(t=0,values={'speed':10})])
        for bad in ('NaN','1\nSIM RESET',float('inf')):
            with self.assertRaises(ValueError):checked([dict(t=0,values={'speed':bad})])
    def test_time(self):
        with self.assertRaises(ValueError):checked([dict(t=t,values={'gear':1}) for t in [5,4]])
    def test_recorder(self):
        self.assertTrue(all(getcmd(k).startswith(('GETI ','GETF ')) for k in FIELDS))
    def test_replay(self):
        l=Lab()
        sent=[]
        l.send=lambda *args,**kw: {} if kw else sent.extend(args)
        l.action('load',[dict(t=0,values={'speed':10}),dict(t=1,values={'speed':40})])
        l.action('play',2)
        l.tick(l.last+.1)
        self.assertIn(':10.0',sent[-1])
        l.tick(l.last+.5)
        self.assertTrue(l.paused)
        self.assertIn(':40.0',sent[-1])
        l.action('stop',0)
        self.assertIn('SIM FRAME',sent)
        self.assertIsNone(l.replay)
    def test_controls(self):
        l=Lab()
        with self.assertRaises(ValueError):l.controls('gear','D\nRESET')
        with self.assertRaises(ValueError):l.controls('soc',101)
        l.values={'gear':4}
        with self.assertRaises(ValueError):l.controls('charge',1)
    def test_cockpit(self):
        from unittest.mock import patch
        with patch('lab.verify'), patch('lab.adb') as call:
            l=Lab()
            for value in [1,0]:
                l.action('displays',value)
                call.assert_called_with('shell','settings','put','global','ocean_lab_stack',str(value))
                self.assertEqual(l.displays,bool(value))
            with self.assertRaises(ValueError):l.action('displays',2)
    def test_driver_display(self):
        from unittest.mock import patch
        with patch('lab.verify'),patch('lab.adb') as call:
            l=Lab()
            for key,v in [('mode',2),('lamp',16),('blink',1),('lamp',8),('lamp',16)]:
                l.action(key,v)
            self.assertEqual(l.indicators,73)
            call.assert_called_with('shell','settings','put','global','ocean_lab_indicators','73')
            with self.assertRaises(ValueError): l.action('lamp',42)
            l.action('clearLamps',0)
            self.assertEqual(l.indicators,0)
            l.action('face',1)
            self.assertEqual(l.face,1)
    def test_profile(self):
        for name,steps in PROFILES.items():
            self.assertEqual(steps[-1][1],'P')
            self.assertEqual(steps[-1][2],0)
if __name__=='__main__':unittest.main()
