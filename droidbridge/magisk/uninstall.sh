#!/system/bin/sh
MODDIR=${0%/*}
for pid in $(pidof droidbridge-supervisor droidbridged tailscale-sidecar 2>/dev/null); do
    exe=$(readlink "/proc/$pid/exe" 2>/dev/null)
    case "$exe" in
        "$MODDIR/bin/droidbridge-supervisor"|"$MODDIR/bin/droidbridged"|"$MODDIR/bin/tailscale-sidecar") kill "$pid" 2>/dev/null ;;
    esac
done

# Removing the module removes the product: its root-only state now, and its frontend App once the
# boot that runs this script can uninstall packages. The module directory is gone by then.
#
# The daemon's root-only state lives in /data/adb/droidbridge/<module id>. The module id is exactly
# this module directory's own name, so it is always cleaned without a hard-coded id (the id can be
# changed between builds without this cleanup drifting out of sync with the real state directory).
MODULE_ID=${MODDIR##*/}
case "$MODULE_ID" in
    ''|*/*) ;;  # an unexpected path is never expanded into rm -rf
    *) rm -rf "/data/adb/droidbridge/$MODULE_ID" ;;
esac
# State left behind by the previous product ids, so a renamed install does not strand it.
for legacy in droidbridge droidbridge_debug; do
    [ "$MODULE_ID" = "$legacy" ] || rm -rf "/data/adb/droidbridge/$legacy"
done
# The rm -rf above already covers the v2 sidecar state: tsnet-state/ and the
# tailscale-authkey file both live under /data/adb/droidbridge/<module id>, so
# no extra cleanup is needed for them here.

PACKAGE=$(cat "$MODDIR/frontend.package" 2>/dev/null)
if [ -n "$PACKAGE" ]; then
    (
        until [ "$(getprop sys.boot_completed)" = "1" ]; do sleep 2; done
        pm uninstall "$PACKAGE"
    ) >/dev/null 2>&1 &
fi
