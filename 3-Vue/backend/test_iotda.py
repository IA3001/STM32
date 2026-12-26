import json
import os
import unittest
from unittest.mock import patch

import requests

from iotda import load_vehicle


class IoTDAContract(unittest.TestCase):
    def test_each_deployment_uses_its_own_cloud_target(self):
        for team in ('a', 'b'):
            endpoint = f'https://team-{team}.example.invalid'
            device = f'device-{team}'

            def send(_session, request, **options):
                self.assertIs(options['verify'], True)
                self.assertFalse(options['allow_redirects'])
                self.assertEqual(request.headers['Instance-Id'], f'instance-{team}')
                self.assertEqual(request.headers['X-Auth-Token'], f'token-{team}')
                base = f'{endpoint}/v5/iot/project-{team}/devices/{device}'
                if request.method == 'GET':
                    self.assertEqual(request.url, base + '/shadow')
                    body = dict(device_id=device, shadow=[
                        dict(service_id='Other', reported=dict(properties={'lampSt': 'ON'})),
                        dict(service_id='SmartCockpit', reported=dict(
                            event_time='20261225T120001Z', properties={'lampSt': 'OFF', 'Temp': '23.5'})),
                    ])
                else:
                    self.assertEqual(request.url, base + '/commands')
                    self.assertEqual(json.loads(request.body), dict(
                        service_id='SmartCockpit', command_name='Light', paras={'Light': 'OFF'}))
                    body = dict(command_id='light-1', response={'result_code': 0})
                response = requests.Response()
                response.status_code = 200
                response.headers['Content-Type'] = 'application/json'
                response._content = json.dumps(body).encode()
                response._content_consumed = True
                response.request = request
                return response

            with self.subTest(team=team), patch.dict(os.environ, {
                'IOTDA_APP_ENDPOINT': endpoint, 'IOTDA_PROJECT_ID': f'project-{team}',
                'IOTDA_INSTANCE_ID': f'instance-{team}', 'IOTDA_DEVICE_ID': device,
                'IOTDA_IAM_TOKEN': f'token-{team}',
            }), patch('requests.Session.send', send):
                vehicle = load_vehicle()
                actual = vehicle.read()
                self.assertEqual(actual['deviceId'], device)
                self.assertEqual(actual['sampleTime'], '20261225T120001Z')
                self.assertEqual(actual['properties']['Temp'], '23.5')
                self.assertEqual(actual['properties']['lampSt'], 'OFF')
                self.assertEqual(vehicle.set_light('OFF'), 'acknowledged')


if __name__ == '__main__':
    unittest.main()
