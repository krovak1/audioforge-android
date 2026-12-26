"""Náhrada pCloudu pro zkoušku v emulátoru: API nad složkou /tmp/cloud. /expire zneplatní vydané odkazy (jako změna IP adresy)."""
import email
import json
import os
import re
import secrets
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, quote, unquote, urlsplit

ROOT, TOKEN = "/tmp/cloud", "zkusebni-token"
links = {}


class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, f, *a):
        print(re.sub(r"access_token=[^& ]*", "access_token=…", f % a), flush=True)

    def send(self, code, body, ctype="application/json", **h):
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        for k, v in h.items():
            self.send_header(k.replace("_", "-"), v)
        self.end_headers()
        self.wfile.write(body)

    def js(self, **o):
        self.send(200, json.dumps(o).encode())

    def do_POST(self):
        body, up = self.rfile.read(int(self.headers.get("Content-Length") or 0)), None
        if "multipart" in (self.headers.get("Content-Type") or ""):
            m = email.message_from_bytes(b"Content-Type: " + self.headers["Content-Type"].encode() + b"\r\n\r\n" + body)
            q = {}
            for x in m.get_payload():
                if x.get_filename():
                    up = x.get_filename(), x.get_payload(decode=True)
                else:
                    q[x.get_param("name", header="Content-Disposition")] = x.get_payload(decode=True).decode()
        else:
            q = {k: v[0] for k, v in parse_qs(body.decode()).items()}
        if q.get("access_token") != TOKEN:
            return self.js(result=2094, error="Invalid 'access_token' provided.")
        m, p = self.path.strip("/"), q.get("path", "/")
        full = ROOT + p.rstrip("/")
        print(m, p, flush=True)
        if m == "userinfo":
            return self.js(result=0, email="zkouska@example.com")
        if m == "createfolderifnotexists":
            os.makedirs(full, exist_ok=True)
            return self.js(result=0)
        if m == "uploadfile":
            with open(f"{full}/{up[0]}", "wb") as f:
                f.write(up[1])
            return self.js(result=0)
        if m in ("deletefile", "deletefolder"):
            if not os.path.exists(full):
                return self.js(result=2009, error="File not found.")
            (os.remove if m == "deletefile" else os.rmdir)(full)
            return self.js(result=0)
        if m == "listfolder":
            if not os.path.isdir(full):
                return self.js(result=2005, error="Directory does not exist.")
            c = [dict(name=n, isfolder=os.path.isdir(f"{full}/{n}"), size=os.path.getsize(f"{full}/{n}"), modified=int(os.path.getmtime(f"{full}/{n}"))) for n in os.listdir(full)]
            return self.js(result=0, metadata=dict(name="/", isfolder=True, contents=c))
        if m == "getfilelink":
            if not os.path.isfile(full):
                return self.js(result=2009, error="File not found.")
            k = secrets.token_hex(8)
            links[k] = full
            return self.js(result=0, path=f"/{k}/" + quote(os.path.basename(full)), hosts=["10.0.2.2:8089"])
        self.js(result=2321, error="?")

    def do_GET(self):
        if self.path == "/expire":
            links.clear()
            return self.js(result=0)
        f = links.get(unquote(urlsplit(self.path).path).split("/")[1])
        if not f:
            return self.send(410, b"{}")
        data = open(f, "rb").read()
        r = re.match(r"bytes=(\d+)-(\d*)", self.headers.get("Range") or "")
        if not r:
            return self.send(200, data, "audio/mpeg", Accept_Ranges="bytes")
        a, b = int(r[1]), min(int(r[2] or len(data) - 1), len(data) - 1)
        self.send(206, data[a:b + 1], "audio/mpeg", Content_Range=f"bytes {a}-{b}/{len(data)}")


ThreadingHTTPServer(("0.0.0.0", 8089), H).serve_forever()
