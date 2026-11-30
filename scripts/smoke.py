"""Run the packaged application against a synthetic CRM over loopback HTTP."""
import base64
import hashlib
import hmac
import http.cookiejar
import json
import os
from pathlib import Path
import subprocess
import tempfile
from threading import Thread
import time
import urllib.request
import urllib.error

from mock_hubspot import create_server

ROOT = Path(__file__).resolve().parents[1]


def main():
    fixture = create_server(0)
    Thread(target=fixture.serve_forever, daemon=True).start()
    base = f'http://127.0.0.1:{fixture.server_port}'
    env = dict(os.environ, TENANT_A_PASSWORD='smoke-only-password-a',
               TENANT_B_PASSWORD='smoke-only-password-b',
               TOKEN_ENCRYPTION_KEY=base64.b64encode(bytes(32)).decode(),
               HUBSPOT_CLIENT_ID='synthetic-client',
               HUBSPOT_CLIENT_SECRET='synthetic-client-secret',
               HUBSPOT_API_BASE=base, HUBSPOT_AUTHORIZE_URL=base+'/authorize',
               HUBSPOT_TOKEN_URL=base+'/oauth/v3/token',
               HUBSPOT_REDIRECT_URI='http://localhost:8080/oauth/callback',
               HUBSPOT_WEBHOOK_URL='http://localhost:8080/webhooks/hubspot')
    auth = 'Basic '+base64.b64encode(b'tenant-a:smoke-only-password-a').decode()
    cookies = http.cookiejar.CookieJar()
    opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cookies))

    def req(path, method='GET', data=None, headers=None):
        hdr = {'Authorization': auth, **(headers or {})}
        raw = None if data is None else json.dumps(data).encode()
        if method != 'GET' and not path.startswith('/webhooks'):
            csrf = req('/api/csrf')
            hdr[csrf['header']] = csrf['token']
        if raw is not None:
            hdr['Content-Type'] = 'application/json'
        with opener.open(urllib.request.Request('http://localhost:8080'+path,
                                                data=raw, headers=hdr, method=method), timeout=15) as response:
            body = response.read()
            return json.loads(body) if body else {}

    with tempfile.TemporaryDirectory() as work, open(ROOT/'target/smoke.log', 'wb') as log:
        env['DB_URL'] = 'jdbc:h2:file:'+Path(work).as_posix()+'/smoke;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE'
        app = subprocess.Popen(['java', '-jar', str(ROOT/'target/hubspot-crm-integration-service-1.0.0.jar')],
                               cwd=ROOT, env=env, stdout=log, stderr=subprocess.STDOUT)
        try:
            for _ in range(80):
                try:
                    if req('/health')['status'] == 'UP':
                        break
                except (OSError, urllib.error.URLError):
                    time.sleep(.25)
            else:
                raise RuntimeError('Application did not start. See target/smoke.log')
            url = req('/oauth/start')['authorizationUrl']
            # The fixture redirects to our callback with state and a synthetic code.
            with opener.open(urllib.request.Request(url, headers={'Authorization': auth}), timeout=15) as response:
                assert json.load(response)['status'] == 'connected'
            assert req('/api/sync', 'POST')['synchronized'] == 2
            assert req('/api/calls/simulate', 'POST', {'phone': '+46701234567'})['outcome'] == 'MATCH'
            req('/api/contacts/101', 'PATCH', {'properties': {'firstname': 'Updated example'}})
            assert req('/api/contacts')[0]['first_name'] == 'Updated example'
            events = [{'portalId':777, 'eventId':1, 'subscriptionId':2,
                       'occurredAt':int(time.time()*1000), 'objectId':101,
                       'subscriptionType':'contact.propertyChange',
                       'propertyName':'firstname', 'propertyValue':'Updated example'}]
            stamp = str(int(time.time()*1000))
            body = json.dumps(events)
            signature = base64.b64encode(hmac.new(b'synthetic-client-secret',
                ('POSThttp://localhost:8080/webhooks/hubspot'+body+stamp).encode(), hashlib.sha256).digest()).decode()
            headers = {'X-HubSpot-Signature-v3':signature, 'X-HubSpot-Request-Timestamp':stamp}
            assert req('/webhooks/hubspot','POST',events,headers)['accepted'] == 1
            assert req('/webhooks/hubspot','POST',events,headers)['accepted'] == 0
            for _ in range(30):
                if any(row['status']=='DONE' for row in req('/api/events')):
                    break
                time.sleep(.3)
            else:
                raise AssertionError('Worker did not process webhook')
            auth = 'Basic '+base64.b64encode(b'tenant-b:smoke-only-password-b').decode()
            assert req('/api/contacts') == []
            print('PASS: packaged app, OAuth state/callback, contact sync/update, caller match, signed duplicate webhooks, background worker, tenant isolation')
        finally:
            app.terminate()
            app.wait(timeout=15)
            fixture.shutdown()
            fixture.server_close()


if __name__ == '__main__':
    main()
