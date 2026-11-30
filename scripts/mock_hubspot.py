"""Synthetic local HubSpot-shaped fixture. Never use as an OAuth provider in production."""
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlencode, urlparse
from threading import Lock

LOCK = Lock()
CONTACTS = {
    '101': {'id': '101', 'properties': {'firstname': 'Ada', 'lastname': 'Example',
            'email': 'ada@example.test', 'phone': '+46 70 123 45 67', 'mobilephone': ''}},
    '102': {'id': '102', 'properties': {'firstname': 'Lin', 'lastname': 'Example',
            'email': 'lin@example.test', 'phone': '+46 70 123 45 68', 'mobilephone': ''}},
}


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass  # Do not log OAuth codes, Authorization headers or contact data.

    def output(self, status, data):
        raw = json.dumps(data).encode()
        self.send_response(status)
        self.send_header('Content-Type', 'application/json')
        self.send_header('Content-Length', str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def body(self):
        if self.headers.get('Transfer-Encoding', '').lower() != 'chunked':
            return self.rfile.read(int(self.headers.get('Content-Length', 0)))
        chunks = []
        while True:
            size = int(self.rfile.readline().strip().split(b';', 1)[0], 16)
            if size == 0:
                while self.rfile.readline().strip():
                    pass
                return b''.join(chunks)
            chunks.append(self.rfile.read(size))
            self.rfile.read(2)

    def do_GET(self):
        path = urlparse(self.path)
        if path.path == '/authorize':
            query = parse_qs(path.query)
            redirect = query.get('redirect_uri', [''])[0]
            if redirect != 'http://localhost:8080/oauth/callback':
                return self.output(400, {'error': 'Local fixture redirect only'})
            self.send_response(302)
            self.send_header('Location', redirect + '?' + urlencode({
                'code': 'synthetic-authorization-code', 'state': query.get('state', [''])[0]}))
            self.end_headers()
            return
        if not self.authorized():
            return
        if path.path == '/crm/v3/objects/contacts':
            with LOCK:
                return self.output(200, {'results': list(CONTACTS.values())})
        identifier = path.path.rsplit('/', 1)[-1]
        with LOCK:
            self.output(200, CONTACTS[identifier]) if identifier in CONTACTS else self.output(404, {})

    def do_POST(self):
        if self.path != '/oauth/v3/token':
            return self.output(404, {})
        form = parse_qs(self.body().decode())
        if form.get('client_secret') != ['synthetic-client-secret']:
            return self.output(401, {})
        if form.get('grant_type') not in [['authorization_code'], ['refresh_token']]:
            return self.output(400, {})
        self.output(200, {'access_token': 'synthetic-access-token',
                         'refresh_token': 'synthetic-refresh-token', 'hub_id': 777,
                         'expires_in': 1800, 'token_type': 'bearer',
                         'scopes': ['oauth', 'crm.objects.contacts.read', 'crm.objects.contacts.write']})

    def do_PATCH(self):
        if not self.authorized():
            return
        identifier = urlparse(self.path).path.rsplit('/', 1)[-1]
        data = json.loads(self.body())
        with LOCK:
            if identifier not in CONTACTS:
                return self.output(404, {})
            CONTACTS[identifier]['properties'].update(data['properties'])
            self.output(200, CONTACTS[identifier])

    def authorized(self):
        if self.headers.get('Authorization') != 'Bearer synthetic-access-token':
            self.output(401, {})
            return False
        return True


def create_server(port=9091):
    return ThreadingHTTPServer(('127.0.0.1', port), Handler)


if __name__ == '__main__':
    print('Synthetic CRM fixture on http://127.0.0.1:9091', flush=True)
    create_server().serve_forever()
