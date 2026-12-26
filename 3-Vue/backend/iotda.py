"""IoTDA application API for the configured vehicle."""
import os
from pathlib import Path
from urllib.parse import urlencode, urlsplit

FIELDS = ('Temp', 'Humi', 'Lumi', 'carSpd', 'btrNum', 'egnSt', 'lampSt')
REQUIRED = ('IOTDA_APP_ENDPOINT', 'IOTDA_PROJECT_ID', 'IOTDA_DEVICE_ID', 'IOTDA_IAM_TOKEN')


def load_vehicle():
    env_file = Path(__file__).resolve().parents[1] / '.env'
    if env_file.is_file():
        from dotenv import load_dotenv

        load_dotenv(env_file, interpolate=False)
    values = {key: os.getenv(key, '').strip() for key in (*REQUIRED, 'IOTDA_INSTANCE_ID')}
    if not any(values.values()):
        return None
    missing = [key for key in REQUIRED if not values[key]]
    if missing:
        raise ValueError('IoTDA 缺少配置 · ' + ', '.join(missing))
    endpoint = urlsplit(values['IOTDA_APP_ENDPOINT'])
    if (endpoint.scheme != 'https' or not endpoint.hostname or endpoint.username is not None
            or endpoint.path not in ('', '/') or endpoint.query or endpoint.fragment):
        raise ValueError('IOTDA_APP_ENDPOINT 需填写 IoTDA 应用侧 HTTPS 地址')
    for key in ('IOTDA_PROJECT_ID', 'IOTDA_DEVICE_ID'):
        if any(char in values[key] for char in '/?#\\%') or values[key] in ('.', '..'):
            raise ValueError(f'{key} 格式无效')
    for key in ('IOTDA_INSTANCE_ID', 'IOTDA_IAM_TOKEN'):
        if any(not 33 <= ord(char) <= 126 for char in values[key]):
            raise ValueError(f'{key} 格式无效')
    return Vehicle(
        values['IOTDA_APP_ENDPOINT'].rstrip('/'), values['IOTDA_PROJECT_ID'],
        values['IOTDA_DEVICE_ID'], values['IOTDA_INSTANCE_ID'] or None, values['IOTDA_IAM_TOKEN'],
    )


class Vehicle:
    def __init__(self, endpoint, project_id, device_id, instance_id, token):
        from huaweicloudsdkcore.auth.credentials import BasicCredentials
        from huaweicloudsdkcore.http.http_config import HttpConfig
        from huaweicloudsdkiotda.v5 import IoTDAClient

        class TokenCredentials(BasicCredentials):
            def process_auth_request(self, request, http_client):
                request.header_params['X-Auth-Token'] = token
                query = urlencode(request.query_params or [])
                request.uri = request.resource_path + ('?' + query if query else '')
                return http_client.executor.submit(lambda: request)

        credentials = TokenCredentials(project_id=project_id)
        # The builder accepts only its built-in AK/SK credential classes.
        # Configure the SDK client with the same public extension methods it uses.
        def build(read_timeout):
            client = (IoTDAClient().with_credentials(credentials).with_endpoints([endpoint])
                      .with_config(HttpConfig(timeout=(5, read_timeout))).with_http_handler(None))
            client.init_http_client()
            return client

        self.read_client = build(8)
        self.command_client = build(65)
        self.device_id = device_id
        self.instance_id = instance_id

    def read(self):
        from huaweicloudsdkiotda.v5 import ShowDeviceShadowRequest

        result = self.read_client.show_device_shadow(ShowDeviceShadowRequest(
            device_id=self.device_id, instance_id=self.instance_id,
        ))
        if result.device_id != self.device_id:
            raise ValueError('IoTDA 返回的设备 ID 与部署配置不匹配')
        for service in result.shadow or []:
            if service.service_id == 'SmartCockpit' and service.reported:
                props = service.reported.properties or {}
                return dict(deviceId=self.device_id, sampleTime=service.reported.event_time,
                            properties={key: props.get(key) for key in FIELDS})
        return dict(deviceId=self.device_id, sampleTime=None, properties={})

    def set_light(self, value):
        from huaweicloudsdkiotda.v5 import CreateCommandRequest, DeviceCommandRequest

        result = self.command_client.create_command(CreateCommandRequest(
            device_id=self.device_id, instance_id=self.instance_id,
            body=DeviceCommandRequest(service_id='SmartCockpit', command_name='Light',
                                      paras={'Light': value}),
        ))
        response = result.response or {}
        code = response.get('result_code')
        if result.error_code or code not in (None, 0, '0'):
            return 'rejected'
        return 'acknowledged' if code in (0, '0') else 'pending'
