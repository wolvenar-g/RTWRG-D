#!/usr/bin/env bash
# Installs (or updates) the door control web app as a service that starts automatically on boot.
# Safe to re-run: config.json, devices.json and activity.log in /opt/rogers-doors are kept.
# Usage:  sudo ./install-linux.sh
set -euo pipefail
if [ "$(id -u)" -ne 0 ]; then echo "Run with sudo: sudo ./install-linux.sh"; exit 1; fi
command -v python3 >/dev/null || { echo "python3 is required (sudo apt install python3)"; exit 1; }

SRC="$(cd "$(dirname "$0")" && pwd)"
DEST=/opt/rogers-doors

id rogersdoors >/dev/null 2>&1 || useradd --system --no-create-home --shell /usr/sbin/nologin rogersdoors
mkdir -p "$DEST"
cp -r "$SRC/server.py" "$SRC/static" "$DEST/"
chown -R rogersdoors:rogersdoors "$DEST"
cp "$SRC/rogers-doors.service" /etc/systemd/system/rogers-doors.service
systemctl daemon-reload
systemctl enable rogers-doors >/dev/null 2>&1
systemctl restart rogers-doors   # restart so an update takes effect immediately
sleep 1
systemctl --no-pager --lines=3 status rogers-doors || true

# Open the firewall port if ufw is active (Linux Mint / Ubuntu).
if command -v ufw >/dev/null && ufw status | grep -q "Status: active"; then
  ufw allow 8080/tcp comment "Rogers door control" >/dev/null && echo "Firewall: opened port 8080"
fi

IP=$(hostname -I | awk '{print $1}')
echo
echo "Installed. On a phone connected to the shop Wi-Fi, open:  http://$IP:8080"
