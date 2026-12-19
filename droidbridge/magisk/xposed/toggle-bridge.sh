#!/system/bin/sh
# LSPosed bridge master switch (Module 3) — run as root.
#   su -c sh /data/adb/modules/muse-phone-agent/toggle-bridge.sh on|off|status
# Writes /data/local/tmp/muse-xposed-bridge.flag (mode 644: readable by the
# app and by system_server). Absent file == everything OFF.
# Per-target lines (default 0) are preserved across on/off toggles.
# NOTE: the bridge only reads the flag; the app never writes it.

FLAG=/data/local/tmp/muse-xposed-bridge.flag

usage() {
  echo "usage: $0 on|off|status"
  echo "  on     : enabled=1 (system_server alarm trigger active)"
  echo "  off    : enabled=0 (all hooks silent, VirtualDisplay fallback)"
  echo "  status : print current flag file"
  exit 1
}

ensure_file() {
  if [ ! -f "$FLAG" ]; then
    printf 'enabled=0\nsystem_server=1\ncom.android.deskclock=0\ncom.tencent.mobileqq=0\ncom.tencent.mm=0\n' > "$FLAG"
  fi
  # Keep per-target lines present even if the file was hand-edited.
  for key in system_server com.android.deskclock com.tencent.mobileqq com.tencent.mm; do
    grep -q "^${key}=" "$FLAG" || printf '%s=0\n' "$key" >> "$FLAG"
  done
  chmod 644 "$FLAG"
}

set_enabled() {
  ensure_file
  # Replace the enabled= line (or append it), keep everything else.
  if grep -q '^enabled=' "$FLAG"; then
    sed -i "s/^enabled=.*/enabled=$1/" "$FLAG"
  else
    printf 'enabled=%s\n' "$1" >> "$FLAG"
  fi
  chmod 644 "$FLAG"
}

case "$1" in
  on)
    set_enabled 1
    echo "bridge ON (flag: $FLAG)"
    cat "$FLAG"
    ;;
  off)
    set_enabled 0
    echo "bridge OFF — all hooks silent, tasks fall back to VirtualDisplay (flag: $FLAG)"
    cat "$FLAG"
    ;;
  status)
    if [ -f "$FLAG" ]; then cat "$FLAG"; else echo "flag absent == bridge OFF ($FLAG)"; fi
    ;;
  *)
    usage
    ;;
esac
