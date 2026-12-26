"""Pro test v emulátoru: simulovaný pCloud a počítač doma s Kinosálem v roli Server (kód z repozitáře PC verze).
  ci_cloud.py <složka s repozitářem kinosal> <složka sdílení „video“>
Port zapíše do /tmp/cloud_port. Soubor /tmp/cloud_down = výpadek signálu (po něm neplatí staré adresy videí)."""
import http.server
import json
import os
import sys
import tempfile
import threading
import time
import urllib.parse

repo, folder = sys.argv[1:3]
sys.path[:0] = [repo, os.path.join(repo, "tests")]
os.environ["XDG_CONFIG_HOME"] = tempfile.mkdtemp()
import fakepcloud  # noqa: E402
from kinosal import cloud  # noqa: E402
from kinosal.server import core  # noqa: E402

F, hosts = fakepcloud.start()
F.oauth = {"T"}
F.tokens["T"] = "test@example.com"
F.throttle = 3                          # ~85 kB/s: film se načítá průběžně a výpadek ho opravdu zastaví
acc = {"id": "p1", "type": "pcloud", "host": hosts["eu"], "scheme": "http", "token": "T", "user": "test@example.com"}
F.mkdirs("/Kinosal/na-cestu")                 # složka ze starší verze
F.mkdirs("/Databáze/audioforge")
open("/tmp/cloud_port", "w").write(hosts["eu"].rsplit(":", 1)[1])


class Cfg:
    d = {"clouds": [acc], "claim": [], "shares_manual": {"video": folder}, "keep_days": 14, "max_gb": 20,
         "transcode": False, "poll_s": 5}

    def __getitem__(self, k):
        return self.d.get(k, core.DEFAULTS.get(k))

    def __setitem__(self, k, v):
        self.d[k] = v

    def save(self):
        pass


class Microsoft(http.server.BaseHTTPRequestHandler):
    """Přihlášení a Graph jen v rozsahu potřebném pro přihlášení k OneDrivu."""
    def log_message(self, *a):
        pass

    def answer(self, obj, code=200):
        b = json.dumps(obj).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(b)))
        self.end_headers()
        self.wfile.write(b)

    def do_POST(self):
        q = urllib.parse.parse_qs(self.rfile.read(int(self.headers.get("Content-Length", 0))).decode())
        ok = self.path == "/token" and q.get("code") == ["M.C5_BAY!*$$"] and len(q["code_verifier"][0]) >= 43 \
            and "AppFolder" in q["scope"][0]
        print("microsoft: výměna kódu", ok, flush=True)
        self.answer({"access_token": "A", "refresh_token": "R", "expires_in": 3600} if ok else
                    {"error": "invalid_request", "error_description": "AADSTS0: zkouška"}, 200 if ok else 400)

    def do_GET(self):
        if self.path.startswith("/me/drive?") and self.headers.get("Authorization") == "Bearer A":
            return self.answer({"owner": {"user": {"displayName": "Zkušební Uživatel"}}})
        self.answer({"error": {}}, 404)


ms = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Microsoft)
threading.Thread(target=ms.serve_forever, daemon=True).start()
open("/tmp/ms_port", "w").write(str(ms.server_port))


def net():
    while True:
        down = os.path.exists("/tmp/cloud_down")
        if down and not F.down:
            print("signál: výpadek", flush=True)
        if F.down and not down:
            F.net += 1
            print("signál: zpět, nová síť", flush=True)
        F.down = down
        time.sleep(0.3)


threading.Thread(target=net, daemon=True).start()
srv = core.Server(Cfg(), lambda kind, d: kind in ("status", "ready", "error") and print(kind, json.dumps(d, ensure_ascii=False), flush=True))
c, last, folder = cloud.make(acc), None, None
while True:
    if not F.down and not os.path.exists("/tmp/cloud_wait"):
        try:
            if os.path.exists("/tmp/cloud_move"):       # na PC někdo přesunul složku Kinosálu jinam
                os.remove("/tmp/cloud_move")
                print("složka:", c.move_root("Filmy/Kino"), flush=True)
            srv.poll_once()
            if acc.get("folder") != folder:
                folder = acc.get("folder")
                print("složka teď:", folder, flush=True)
            if acc.get("folder") and F.folder_by_path("/Kinosal") is not None:
                print("složka: stará /Kinosal vznikla znovu", flush=True)
            db = sorted(n for n, d, *_ in c.list_dir("kinosal-sync") if not d)
            if db != last:
                last = db
                print("databáze:", db, flush=True)
        except cloud.Missing:
            pass
        except Exception as e:
            print("chyba:", e, flush=True)
    time.sleep(2)
