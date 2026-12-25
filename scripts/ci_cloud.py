"""Pro test v emulátoru: simulovaný pCloud a počítač doma s Kinosálem v roli Server (kód z repozitáře PC verze).
  ci_cloud.py <složka s repozitářem kinosal> <složka sdílení „video“>
Port zapíše do /tmp/cloud_port. Soubor /tmp/cloud_down = výpadek signálu (po něm neplatí staré adresy videí)."""
import json
import os
import sys
import tempfile
import threading
import time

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
c, last = cloud.make(acc), None
while True:
    if not F.down:
        try:
            srv.poll_once()
            db = sorted(n for n, d, *_ in c.list_dir("kinosal-sync") if not d)
            if db != last:
                last = db
                print("databáze:", db, flush=True)
        except cloud.Missing:
            pass
        except Exception as e:
            print("chyba:", e, flush=True)
    time.sleep(2)
