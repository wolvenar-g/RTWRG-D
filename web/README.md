# Rogers Two Way – Door Control (web app)

The same door-control app as the Android version, running as a web page from a PC at the
shop. **Any phone, iPhone or Android, can use it, and there's nothing to install from an app store.**
On an iPhone, *Add to Home Screen* gives you an app icon that opens full-screen.

```
 phones (Wi-Fi) ──►  door-control PC (server.py, port 8080)  ──►  ControlByWeb controller
```

The PC is the only device that talks to the controller. It finds the controller by itself,
stores the settings (door names, PIN and so on) for every phone, and keeps each door locked
out while its relay is pulsing, so two people pressing at once can't reverse a door.

## Requirements
- Any always-on PC on the shop network: Linux, Windows, a Raspberry Pi, or a Proxmox VM/LXC.
- Python 3.8 or newer. Nothing else is needed; it uses only the standard library.
- **Give the PC a fixed IP address** with a DHCP reservation in the router, because phones bookmark that address.

## Install on Linux (Mint, Ubuntu, Debian, Raspberry Pi OS)
```bash
cd web
sudo ./install-linux.sh
```
This copies the app to `/opt/rogers-doors`, sets it up as a service that starts on boot, opens port
8080 in the firewall if `ufw` is on, and prints the address to open on the phones.

Useful commands:
```bash
sudo systemctl status rogers-doors      # is it running?
sudo systemctl restart rogers-doors     # restart after an update
journalctl -u rogers-doors -f           # live log
```
To update it later, pull the new files and run `sudo ./install-linux.sh` again. Your settings
(`/opt/rogers-doors/config.json`) are kept.

## Try it without installing (any OS)
```bash
python3 server.py            # then open http://<this-pc-ip>:8080
```
On Windows, install Python from python.org, then run `py server.py` in this folder.

## First run
On first start, the server scans the PC's network (`x.x.x.1–254`) for the controller, saves it,
and connects. When it's done, the page shows only the four doors. If the scan finds nothing,
the page shows **Search again** and **Settings** buttons.

## Putting it on phones
**iPhone / iPad (Safari):** open `http://<pc-ip>:8080`, tap the Share button, then
**Add to Home Screen**. It opens full-screen with the Rogers icon.

**Android (Chrome):** open the address, tap ⋮, then **Add to Home screen**. Over plain HTTP, Android
opens it in a Chrome window rather than full-screen. The native Android app is still the best
option on Android phones.

## Security: the passcode is asked once per phone
Turn it on in **Settings → Security → Shop passcode** (4–8 digits). The phone you set it from
is trusted automatically.

- **Each new phone asks for the passcode once,** and you can give the phone a name ("Mike's iPhone").
  After that it opens straight to the doors.
- **Phones stay trusted through PC reboots and server restarts.** The trust cookie renews
  itself whenever the phone uses the app, so it only expires if a phone goes unused for 400 days.
- **Settings → Trusted phones** lists every phone with when it was added and last used. **Remove** a
  lost phone or a departed employee's phone, or use **Remove all other phones** to make everyone re-enter it.
- Changing the passcode does **not** sign out phones that are already trusted. It only affects new phones.
  To turn the passcode off, type `0` in the box and save.
- After 5 wrong tries, that phone is blocked for 15 minutes. Wrong tries are recorded in the activity log.
- With a passcode on, the activity log shows which phone operated each door.
- Trusted phones are stored in `devices.json` only as one-way hashes, so copying that file doesn't unlock anything.

**iPhone note:** an icon added with *Add to Home Screen* keeps its own storage, separate from Safari.
Enter the passcode inside the Home Screen app, not just in Safari. It's still only once.

Without a passcode, anyone on the shop Wi-Fi who knows the address can operate the doors.
Don't forward port 8080 to the internet.

## Files
| File | Purpose |
|---|---|
| `server.py` | The whole server: controller I/O, auto-find, settings and API |
| `static/` | The web app (page, icons, manifest) |
| `config.json` | Created on first run. Stores settings, including the password if you set one |
| `activity.log` | Door activity, shown in Settings → Debug mode |
| `devices.json` | Trusted phones (hashed). Delete it to make every phone re-enter the passcode |
| `install-linux.sh`, `rogers-doors.service` | Auto-start on boot (systemd) |
