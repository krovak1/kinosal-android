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
import fakegraph  # noqa: E402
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


D, ms_port = fakegraph.start()              # přihlášení Microsoftu a OneDrive
D.mkdirs("Databáze/audioforge")
D.fail_once = False
open("/tmp/ms_port", "w").write(str(ms_port))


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
c, last, folder, last_one = cloud.make(acc), None, None, None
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
    if D.log:
        D.log.clear()
        print("microsoft: výměna kódu True", flush=True)
    one = sorted(x for x in [*D.dirs, *D.files] if "inos" in x and "/settings" not in x)
    if one != last_one:
        last_one = one
        print("onedrive:", one, flush=True)
    time.sleep(2)
