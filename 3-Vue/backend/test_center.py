import unittest
from server import Center

class Tests(unittest.TestCase):
    def setUp(self):
        self.c=Center()
        self.c.apply('tasks',{})
        self.t=self.c.tasks['H-001']
    def step(self,seconds):
        for _ in range(round(20*seconds)):self.c.tick(.05)
    def event(self,op,**kw):
        self.c.apply(op,dict(taskId=self.t.task_id,vehicleId=self.t.vehicle_id,checkId=self.t.check_id)|kw)
    def ready(self):
        self.step(16.1)
        self.event('lane',value=True)
        self.event('approve')
    def test_select(self):
        self.assertEqual(self.t.vehicle_id,'TRUCK-01')
        self.assertEqual([self.c.route(n,'LOAD')[0] for n in ('PARK','STAGING')],[12,20])
    def test_queue(self):
        self.c.apply('tasks',{})
        self.assertEqual(list(self.c.waiting),['H-002'])
        self.ready()
        self.assertEqual(self.c.tasks['H-002'].vehicle_id,'SIM-02')
    def test_driver(self):
        self.step(16.1)
        with self.assertRaises(ValueError):self.event('approve')
        self.event('vision-events',sampleSeq=1,result='WORN')
        self.event('lane',value=False)
        with self.assertRaises(ValueError):self.event('approve')
        self.event('lane',value=True)
        self.assertEqual(self.t.phase,'WAIT_DRIVER')
        self.event('approve')
        self.assertEqual(self.t.phase,'HAULING')
    def test_replay(self):
        self.step(17)
        self.event('vision-events',sampleSeq=2,result='WORN')
        for d in [dict(sampleSeq=1),dict(sampleSeq=2),dict(sampleSeq=3,vehicleId='SIM-02'),dict(sampleSeq=3,checkId='stale')]:
            with self.assertRaises(ValueError):self.event('vision-events',result='UNKNOWN',**d)
        self.assertEqual(self.t.ppe_result,'WORN')
    def test_routes(self):
        self.assertEqual(self.c.state()['path'][0],14)
        self.c.apply('road',dict(value='MAIN'))
        self.assertEqual(self.c.state()['path'][0],22)
        self.c.apply('road',dict(value='BYPASS'))
        self.ready();self.step(5)
        self.assertEqual(self.t.phase,'WAIT_ROUTE')
        self.c.apply('road',dict(value='BYPASS'))
        self.step(1)
        self.assertEqual(self.c.moves['H-001']['to'],'BYPASS')
    def test_unload_mutex(self):
        self.ready()
        self.c.unloading_owner='other'
        self.step(11)
        self.assertEqual(self.t.phase,'WAIT_UNLOAD')
        self.c.unloading_owner=None
        self.step(13)
        self.assertEqual(self.t.phase,'DONE')
    def test_two(self):
        self.c.apply('tasks',{})
        self.c.apply('road',dict(value='MAIN'))
        self.ready();self.step(25)
        self.t=self.c.tasks['H-002']
        self.c.apply('road',dict(value='MAIN'))
        self.event('lane',value=True);self.event('approve')
        self.step(32)
        self.assertEqual([t.phase for t in self.c.tasks.values()],['DONE','DONE'])
        self.assertEqual([v.node for v in self.c.vehicles.values()],['PARK','STAGING'])
        self.assertFalse(self.c.returns or self.c.waiting or self.c.unloading_owner or self.c.loading_owner)
    def test_batch(self):
        for _ in range(19):self.c.apply('tasks',{})
        for _ in range(15000):
            self.c.tick(.05)
            for t in self.c.tasks.values():
                if t.phase=='WAIT_DRIVER':
                    self.t=t
                    self.event('lane',value=True);self.event('approve')
            self.assertLessEqual(sum(t.phase=='UNLOADING' for t in self.c.tasks.values()),1)
        self.assertEqual(sum(t.phase=='DONE' for t in self.c.tasks.values()),20)
if __name__=='__main__':unittest.main(verbosity=2)
