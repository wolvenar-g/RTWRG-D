#!/usr/bin/env python3
"""
Rogers Two Way - Door Control web server.

Serves an installable web app (works on iPhone and Android) and relays commands to the
ControlByWeb relay board, using the same HTTP commands as the old CBW Mobile app:

    read : GET /state.xml
    pulse: GET /state.xml?relay{N}State=2&pulseTime{N}={seconds}

Run:  python3 server.py              (listens on port 8080)
      python3 server.py --port 80    (port 80 needs root/admin)

Only Python 3.8+ standard library is used - nothing to install.
"""
import argparse
import base64
import concurrent.futures
import hashlib
import ipaddress
import json
import os
import re
import secrets
import socket
import threading
import time
import urllib.error
import urllib.request
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

HERE = Path(__file__).resolve().parent
STATIC = HERE / "static"
CONFIG_PATH = Path(os.environ.get("DOOR_CONFIG", HERE / "config.json"))
LOG_PATH = Path(os.environ.get("DOOR_LOG", HERE / "activity.log"))
DEVICES_PATH = Path(os.environ.get("DOOR_DEVICES", HERE / "devices.json"))

DEFAULT_CONFIG = {
    "host": "",                 # controller IP, e.g. 192.168.1.50 (optional :port)
    "useHttps": False,
    "authEnabled": False,       # controller password off by default
    "username": "admin",
    "password": "",
    "pulseSeconds": 1.0,
    "holdToActivate": True,
    "debug": False,
    "pin": "",                  # shop passcode, asked once per phone ("" = no passcode)
    "doors": [
        {"relay": 1, "name": "Door 1", "enabled": True, "sensorInput": 0, "sensorOnMeansClosed": True},
        {"relay": 2, "name": "Door 2", "enabled": True, "sensorInput": 0, "sensorOnMeansClosed": True},
        {"relay": 3, "name": "Door 3", "enabled": True, "sensorInput": 0, "sensorOnMeansClosed": True},
        {"relay": 4, "name": "Outback Door", "enabled": True, "sensorInput": 0, "sensorOnMeansClosed": True},
    ],
}

TAG = re.compile(r"<(relay|input)(\d+)(?:state)?>\s*([0-9.]+)\s*</", re.IGNORECASE)
POLL_SECONDS = 2.0
SESSION_COOKIE = "rtw_device"
COOKIE_MAX_AGE = 400 * 24 * 3600     # browsers cap cookies at ~400 days, so it's renewed on use
RENEW_EVERY = 24 * 3600              # re-send the cookie at most once a day per phone
MAX_FAILS, FAIL_WINDOW = 5, 15 * 60  # 5 wrong passcodes -> 15 minute lockout for that address

lock = threading.RLock()


# ---------------------------------------------------------------------------- config

def load_config():
    cfg = json.loads(json.dumps(DEFAULT_CONFIG))
    if CONFIG_PATH.exists():
        try:
            saved = json.loads(CONFIG_PATH.read_text())
            cfg.update({k: v for k, v in saved.items() if k in cfg and k != "doors"})
            by_relay = {d.get("relay"): d for d in saved.get("doors", []) if isinstance(d, dict)}
            for d in cfg["doors"]:
                d.update({k: v for k, v in by_relay.get(d["relay"], {}).items() if k in d and k != "relay"})
        except Exception as e:  # corrupt file: keep defaults, don't crash
            print(f"warning: could not read {CONFIG_PATH}: {e}")
    return cfg


def save_config(cfg):
    tmp = CONFIG_PATH.with_suffix(".tmp")
    tmp.write_text(json.dumps(cfg, indent=2))
    os.replace(tmp, CONFIG_PATH)
    try:
        os.chmod(CONFIG_PATH, 0o600)
    except OSError:
        pass


CONFIG = load_config()


def base_url(cfg):
    h = cfg["host"].strip().rstrip("/")
    if not h:
        return None
    if h.lower().startswith(("http://", "https://")):
        return h
    return ("https://" if cfg["useHttps"] else "http://") + h


# ---------------------------------------------------------------------------- trusted phones

def _load_devices():
    try:
        d = json.loads(DEVICES_PATH.read_text())
        return d if isinstance(d, dict) else {}
    except (OSError, ValueError):
        return {}


DEVICES = _load_devices()   # sha256(token) -> {name, created, lastSeen, renewed, ip}
FAILS = {}                  # ip -> [count, first_failure_time]


def save_devices():
    tmp = DEVICES_PATH.with_suffix(".tmp")
    tmp.write_text(json.dumps(DEVICES, indent=2))
    os.replace(tmp, DEVICES_PATH)
    try:
        os.chmod(DEVICES_PATH, 0o600)
    except OSError:
        pass


def token_hash(tok):
    return hashlib.sha256(tok.encode()).hexdigest()


def guess_device_name(ua):
    ua = ua or ""
    kind = ("iPhone" if "iPhone" in ua else "iPad" if "iPad" in ua else "Android phone" if "Android" in ua
            else "Mac" if "Macintosh" in ua else "Windows PC" if "Windows" in ua else "Linux PC" if "Linux" in ua
            else "Device")
    return kind


def new_device(name, ip):
    tok = secrets.token_urlsafe(32)
    now = time.time()
    with lock:
        DEVICES[token_hash(tok)] = {"name": name[:40], "created": now, "lastSeen": now, "renewed": now, "ip": ip}
        save_devices()
    return tok


def cookie_header(tok):
    return f"{SESSION_COOKIE}={tok}; Path=/; Max-Age={COOKIE_MAX_AGE}; HttpOnly; SameSite=Lax"


# ---------------------------------------------------------------------------- activity log

def add_log(ok, text):
    line = json.dumps({"t": time.time(), "ok": ok, "text": text})
    with lock:
        with LOG_PATH.open("a") as f:
            f.write(line + "\n")
        # keep the file small
        lines = LOG_PATH.read_text().splitlines()
        if len(lines) > 500:
            LOG_PATH.write_text("\n".join(lines[-300:]) + "\n")


def read_log(limit=50):
    if not LOG_PATH.exists():
        return []
    out = []
    for line in reversed(LOG_PATH.read_text().splitlines()):
        try:
            out.append(json.loads(line))
        except ValueError:
            continue
        if len(out) >= limit:
            break
    return out


# ---------------------------------------------------------------------------- controller I/O

class ControllerError(Exception):
    pass


def parse_state(xml):
    relays, inputs = {}, {}
    for kind, n, val in TAG.findall(xml):
        on = float(val) != 0
        (relays if kind.lower() == "relay" else inputs)[int(n)] = on
    if not relays and not inputs:
        raise ControllerError("Unexpected reply - is this a ControlByWeb controller?")
    return relays, inputs


def controller_get(url, cfg, timeout=5.0):
    req = urllib.request.Request(url, headers={"Cache-Control": "no-cache"})
    if cfg["authEnabled"] and cfg["password"]:
        token = base64.b64encode(f'{cfg["username"]}:{cfg["password"]}'.encode()).decode()
        req.add_header("Authorization", "Basic " + token)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return parse_state(r.read(32_000).decode("utf-8", "replace"))
    except urllib.error.HTTPError as e:
        if e.code in (401, 403):
            raise ControllerError("Controller rejected the password")
        raise ControllerError(f"Controller returned HTTP {e.code}")
    except (urllib.error.URLError, socket.timeout, OSError) as e:
        reason = getattr(e, "reason", e)
        if isinstance(reason, socket.timeout) or "timed out" in str(reason):
            raise ControllerError("Timed out")
        raise ControllerError("Unreachable")


# Live state, updated by the poller thread and by door commands.
STATE = {"online": False, "reason": "Starting", "relays": {}, "inputs": {}, "updated": 0.0}
BUSY = set()           # relays currently pulsing (locked out)
SCAN = {"running": False, "progress": 0.0, "found": [], "message": "", "range": ""}


def poller():
    while True:
        with lock:
            cfg = json.loads(json.dumps(CONFIG))
        url = base_url(cfg)
        if url and not SCAN["running"]:
            try:
                relays, inputs = controller_get(url + "/state.xml", cfg, timeout=4)
                with lock:
                    STATE.update(online=True, reason="", relays=relays, inputs=inputs, updated=time.time())
            except ControllerError as e:
                with lock:
                    STATE.update(online=False, reason=str(e))
        elif not url:
            with lock:
                STATE.update(online=False, reason="Not set up")
        time.sleep(POLL_SECONDS)


def operate(relay, who):
    with lock:
        cfg = json.loads(json.dumps(CONFIG))
        door = next((d for d in cfg["doors"] if d["relay"] == relay), None)
        if door is None:
            return HTTPStatus.NOT_FOUND, {"error": "No such door"}
        if relay in BUSY:
            return HTTPStatus.CONFLICT, {"error": f'{door["name"]} is already operating'}
        url = base_url(cfg)
        if not url:
            return HTTPStatus.SERVICE_UNAVAILABLE, {"error": "Controller not set up"}
        BUSY.add(relay)

    secs = float(cfg["pulseSeconds"])
    t = str(int(secs)) if secs == int(secs) else f"{secs:.1f}"
    try:
        relays, inputs = controller_get(f"{url}/state.xml?relay{relay}State=2&pulseTime{relay}={t}", cfg)
        with lock:
            STATE.update(online=True, reason="", relays=relays, inputs=inputs, updated=time.time())
        add_log(True, f'{door["name"]} operated by {who}')
    except ControllerError as e:
        with lock:
            BUSY.discard(relay)
        add_log(False, f'{door["name"]} FAILED ({who}): {e}')
        return HTTPStatus.BAD_GATEWAY, {"error": f'{door["name"]}: {e}'}

    # Keep the door locked out while the relay pulses so a second press can't reverse it.
    def release():
        time.sleep(secs + 0.75)
        with lock:
            BUSY.discard(relay)
    threading.Thread(target=release, daemon=True).start()
    return HTTPStatus.OK, {"ok": True}


# ---------------------------------------------------------------------------- auto-find

def local_network():
    """This PC's IPv4 /24 on the LAN (never larger than 254 hosts)."""
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("10.255.255.255", 1))  # no packet is sent; just picks the LAN interface
        ip = s.getsockname()[0]
    except OSError:
        return None, None
    finally:
        s.close()
    if ip.startswith("127."):
        return None, None
    return ip, ipaddress.ip_network(ip + "/24", strict=False)


def probe(ip, cfg):
    req = urllib.request.Request(f"http://{ip}/state.xml")
    if cfg["authEnabled"] and cfg["password"]:
        token = base64.b64encode(f'{cfg["username"]}:{cfg["password"]}'.encode()).decode()
        req.add_header("Authorization", "Basic " + token)
    try:
        with urllib.request.urlopen(req, timeout=1.2) as r:
            relays, inputs = parse_state(r.read(16_000).decode("utf-8", "replace"))
            if relays:
                return {"address": ip, "relays": len(relays), "inputs": len(inputs), "needsPassword": False}
    except urllib.error.HTTPError as e:
        if e.code == 401 and "basic" in (e.headers.get("WWW-Authenticate") or "").lower():
            return {"address": ip, "relays": 0, "inputs": 0, "needsPassword": True}
    except Exception:
        pass
    return None


def run_scan(auto_apply):
    with lock:
        if SCAN["running"]:
            return
        SCAN.update(running=True, progress=0.0, found=[], message="Searching…")
        cfg = json.loads(json.dumps(CONFIG))
    my_ip, net = local_network()
    if net is None:
        with lock:
            SCAN.update(running=False, message="This PC isn't on a network.")
        return
    hosts = [str(h) for h in net.hosts()]
    found, done = [], 0
    with concurrent.futures.ThreadPoolExecutor(max_workers=64) as ex:
        for res in ex.map(lambda h: probe(h, cfg), hosts):
            done += 1
            if res:
                found.append(res)
            SCAN["progress"] = done / len(hosts)
    found.sort(key=lambda f: (f["needsPassword"], int(f["address"].rsplit(".", 1)[1])))
    msg = ("No controller found on %s." % net) if not found else (
        "Found 1 controller." if len(found) == 1 else f"Found {len(found)} controllers.")
    with lock:
        SCAN.update(running=False, progress=1.0, found=found, message=msg, range=str(net))
        pick = next((f for f in found if not f["needsPassword"]), None)
        if auto_apply and pick and not CONFIG["host"]:
            CONFIG["host"] = pick["address"]
            save_config(CONFIG)
            STATE.update(reason="Connecting")
    if auto_apply and pick:
        add_log(True, f'Controller found at {pick["address"]}')


def start_scan(auto_apply=False):
    threading.Thread(target=run_scan, args=(auto_apply,), daemon=True).start()


# ---------------------------------------------------------------------------- web server

MIME = {".html": "text/html; charset=utf-8", ".js": "text/javascript; charset=utf-8",
        ".css": "text/css; charset=utf-8", ".svg": "image/svg+xml", ".png": "image/png",
        ".webmanifest": "application/manifest+json", ".json": "application/json"}


def door_status(d, st):
    if not st["online"]:
        return "offline"
    if d["sensorInput"] in (1, 2, 3, 4) and d["sensorInput"] in st["inputs"]:
        on = st["inputs"][d["sensorInput"]]
        closed = on if d["sensorOnMeansClosed"] else not on
        return "closed" if closed else "open"
    return "active" if st["relays"].get(d["relay"]) else "ready"


def public_state():
    with lock:
        cfg, st = CONFIG, STATE
        return {
            "configured": bool(cfg["host"]),
            "online": st["online"],
            "reason": st["reason"],
            "updated": st["updated"],
            "holdToActivate": cfg["holdToActivate"],
            "pulseSeconds": cfg["pulseSeconds"],
            "debug": cfg["debug"],
            "host": cfg["host"] if cfg["debug"] else None,
            "doors": [
                {"relay": d["relay"], "name": d["name"], "status": door_status(d, st), "busy": d["relay"] in BUSY}
                for d in cfg["doors"] if d["enabled"]
            ],
            "scan": dict(SCAN),
        }


def settings_view():
    with lock:
        c = json.loads(json.dumps(CONFIG))
    c["passwordSet"] = bool(c.pop("password"))
    c["pinSet"] = bool(c.pop("pin"))
    return c


def apply_settings(data):
    with lock:
        c = CONFIG
        for k in ("host", "username"):
            if isinstance(data.get(k), str):
                c[k] = data[k].strip()[:200]
        for k in ("useHttps", "authEnabled", "holdToActivate", "debug"):
            if isinstance(data.get(k), bool):
                c[k] = data[k]
        if isinstance(data.get("pulseSeconds"), (int, float)):
            c["pulseSeconds"] = min(3.0, max(0.5, round(float(data["pulseSeconds"]) * 2) / 2))
        if isinstance(data.get("password"), str) and data["password"] != "":
            c["password"] = data["password"]
        if data.get("clearPassword") is True:
            c["password"] = ""
        if isinstance(data.get("pin"), str):
            pin = data["pin"].strip()
            if pin == "" or (pin.isdigit() and 4 <= len(pin) <= 8):
                c["pin"] = pin
            else:
                return "Passcode must be 4-8 digits"
        for nd in data.get("doors", []) if isinstance(data.get("doors"), list) else []:
            d = next((x for x in c["doors"] if x["relay"] == nd.get("relay")), None)
            if not d:
                continue
            if isinstance(nd.get("name"), str):
                d["name"] = nd["name"].strip()[:24] or f'Door {d["relay"]}'
            if isinstance(nd.get("enabled"), bool):
                d["enabled"] = nd["enabled"]
            if nd.get("sensorInput") in (0, 1, 2, 3, 4):
                d["sensorInput"] = nd["sensorInput"]
            if isinstance(nd.get("sensorOnMeansClosed"), bool):
                d["sensorOnMeansClosed"] = nd["sensorOnMeansClosed"]
        save_config(c)
        STATE.update(online=False, reason="Connecting")
    return None


class Handler(BaseHTTPRequestHandler):
    server_version = "RogersDoorControl/1.0"

    def log_message(self, fmt, *args):  # quiet: only log errors
        pass

    # -- helpers
    def send_json(self, code, obj, extra_headers=None):
        body = json.dumps(obj).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(body)))
        for k, v in (extra_headers or {}).items():
            self.send_header(k, v)
        if getattr(self, "_renew_cookie", None) and "Set-Cookie" not in (extra_headers or {}):
            self.send_header("Set-Cookie", cookie_header(self._renew_cookie))
        self.end_headers()
        self.wfile.write(body)

    def read_json(self):
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > 65_536:
            return {}
        try:
            return json.loads(self.rfile.read(n))
        except ValueError:
            return {}

    # -- trusted-phone checks
    def client_ip(self):
        return self.client_address[0]

    def current_device(self):
        """Returns (hash, record) for this phone's cookie, or (None, None)."""
        for part in self.headers.get("Cookie", "").split(";"):
            k, _, v = part.strip().partition("=")
            if k == SESSION_COOKIE and v:
                h = token_hash(v)
                with lock:
                    rec = DEVICES.get(h)
                if rec:
                    return h, rec, v
        return None, None, None

    def who(self):
        _, rec, _ = self.current_device()
        return rec["name"] if rec else self.client_ip()

    def guard(self):
        if not CONFIG["pin"]:
            return True
        h, rec, tok = self.current_device()
        if not rec:
            self.send_json(HTTPStatus.UNAUTHORIZED, {"error": "locked", "locked": True})
            return False
        now = time.time()
        with lock:
            dirty = now - rec.get("lastSeen", 0) > 600
            rec["lastSeen"], rec["ip"] = now, self.client_ip()
            if now - rec.get("renewed", 0) > RENEW_EVERY:
                rec["renewed"] = now
                self._renew_cookie = tok      # sliding expiry: phone stays trusted while it's used
                dirty = True
            if dirty:
                save_devices()
        return True

    def too_many_fails(self):
        with lock:
            n, first = FAILS.get(self.client_ip(), (0, 0))
            if time.time() - first > FAIL_WINDOW:
                FAILS.pop(self.client_ip(), None)
                return False
            return n >= MAX_FAILS

    def note_fail(self):
        with lock:
            n, first = FAILS.get(self.client_ip(), (0, 0))
            if time.time() - first > FAIL_WINDOW:
                n, first = 0, time.time()
            FAILS[self.client_ip()] = (n + 1, first)

    def devices_view(self):
        cur, _, _ = self.current_device()
        with lock:
            items = [{"id": h[:16], "name": r["name"], "created": r["created"], "lastSeen": r["lastSeen"],
                      "current": h == cur} for h, r in DEVICES.items()]
        return sorted(items, key=lambda d: -d["lastSeen"])

    def find_device(self, short_id):
        with lock:
            return next((h for h in DEVICES if h[:16] == str(short_id)), None)

    # -- routes
    def do_GET(self):
        self._renew_cookie = None
        path = self.path.split("?", 1)[0]
        if path == "/api/state":
            if self.guard():
                self.send_json(200, public_state())
        elif path == "/api/settings":
            if self.guard():
                self.send_json(200, settings_view())
        elif path == "/api/log":
            if self.guard():
                self.send_json(200, read_log())
        elif path == "/api/devices":
            if self.guard():
                self.send_json(200, self.devices_view())
        elif path == "/api/lock":
            _, rec, _ = self.current_device()
            self.send_json(200, {"pinRequired": bool(CONFIG["pin"]), "pinLength": len(CONFIG["pin"]),
                                 "unlocked": not CONFIG["pin"] or bool(rec),
                                 "suggestedName": guess_device_name(self.headers.get("User-Agent"))})
        else:
            self.serve_static(path)

    def do_POST(self):
        self._renew_cookie = None
        path = self.path.split("?", 1)[0]
        m = re.fullmatch(r"/api/doors/(\d)/operate", path)
        if path == "/api/unlock":
            data = self.read_json()
            if self.too_many_fails():
                self.send_json(HTTPStatus.TOO_MANY_REQUESTS, {"error": "Too many wrong tries. Wait 15 minutes."})
                return
            pin = str(data.get("pin", ""))
            if CONFIG["pin"] and secrets.compare_digest(pin, CONFIG["pin"]):
                with lock:
                    FAILS.pop(self.client_ip(), None)
                name = str(data.get("name") or "").strip() or guess_device_name(self.headers.get("User-Agent"))
                tok = new_device(name, self.client_ip())
                add_log(True, f"New phone trusted: {name}")
                self.send_json(200, {"ok": True}, {"Set-Cookie": cookie_header(tok)})
            else:
                self.note_fail()
                add_log(False, f"Wrong passcode from {self.client_ip()}")
                time.sleep(1.0)  # slow down guessing
                self.send_json(HTTPStatus.FORBIDDEN, {"error": "Wrong passcode"})
        elif not self.guard():
            return
        elif m:
            code, body = operate(int(m.group(1)), self.who())
            self.send_json(code, body)
        elif path == "/api/settings":
            had_pin = bool(CONFIG["pin"])
            err = apply_settings(self.read_json())
            extra = {}
            if not err and CONFIG["pin"] and not had_pin and not self.current_device()[1]:
                # Turning the passcode on: trust the phone that set it, so it isn't locked out.
                tok = new_device(guess_device_name(self.headers.get("User-Agent")) + " (set passcode)", self.client_ip())
                extra["Set-Cookie"] = cookie_header(tok)
            self.send_json(400 if err else 200, {"error": err} if err else settings_view(), extra)
            if not err and not CONFIG["host"]:
                start_scan(auto_apply=True)
        elif path == "/api/devices/remove":
            h = self.find_device(self.read_json().get("id"))
            with lock:
                rec = DEVICES.pop(h, None) if h else None
                save_devices()
            if rec:
                add_log(True, f'Phone removed: {rec["name"]}')
            self.send_json(200, self.devices_view())
        elif path == "/api/devices/rename":
            data = self.read_json()
            h = self.find_device(data.get("id"))
            name = str(data.get("name") or "").strip()[:40]
            if h and name:
                with lock:
                    DEVICES[h]["name"] = name
                    save_devices()
            self.send_json(200, self.devices_view())
        elif path == "/api/devices/remove-others":
            cur, _, _ = self.current_device()
            with lock:
                for h in [h for h in DEVICES if h != cur]:
                    DEVICES.pop(h)
                save_devices()
            add_log(True, "All other phones removed")
            self.send_json(200, self.devices_view())
        elif path == "/api/scan":
            start_scan(auto_apply=bool(self.read_json().get("apply")))
            self.send_json(202, {"ok": True})
        elif path == "/api/log/clear":
            with lock:
                LOG_PATH.write_text("")
            self.send_json(200, {"ok": True})
        else:
            self.send_json(404, {"error": "Not found"})

    def serve_static(self, path):
        if path in ("", "/"):
            path = "/index.html"
        target = (STATIC / path.lstrip("/")).resolve()
        if STATIC not in target.parents or not target.is_file():
            self.send_error(404)
            return
        data = target.read_bytes()
        self.send_response(200)
        self.send_header("Content-Type", MIME.get(target.suffix, "application/octet-stream"))
        self.send_header("Cache-Control", "no-cache")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)


def main():
    ap = argparse.ArgumentParser(description="Rogers Two Way door control web app")
    ap.add_argument("--port", type=int, default=int(os.environ.get("PORT", 8080)))
    ap.add_argument("--bind", default="0.0.0.0")
    args = ap.parse_args()

    threading.Thread(target=poller, daemon=True).start()
    if not CONFIG["host"]:
        start_scan(auto_apply=True)

    ip, _ = local_network()
    print(f"Rogers Door Control running - open http://{ip or 'this-pc'}:{args.port} on a phone")
    ThreadingHTTPServer((args.bind, args.port), Handler).serve_forever()


if __name__ == "__main__":
    main()
