#!/system/bin/sh
MODDIR=${0%/*}
STATE_DIR=/data/adb/droidbridge/muse-phone-agent
SIDECAR_LOG="$STATE_DIR/tailscale-sidecar.log"

# Keep the sidecar log bounded: at every boot, rotate a log over 256 KiB (one
# .old generation kept) so a chatty sidecar cannot grow the file without limit.
mkdir -p "$STATE_DIR" "$MODDIR/logs" 2>/dev/null
# v4.5 audit: an old daemon holding 8766 with a stale in-memory token caused
# persistent 401s after upgrade. Kill any previous module processes first and
# confirm the port is free before starting fresh ones.
for name in droidbridged droidbridge-supervisor tailscale-sidecar; do
    for pid in $(pidof "$name" 2>/dev/null); do
        echo "[$(date)] killing stale $name pid=$pid" >>"$MODDIR/logs/service.log" 2>/dev/null
        kill "$pid" 2>/dev/null
    done
done
sleep 2
for name in droidbridged droidbridge-supervisor tailscale-sidecar; do
    for pid in $(pidof "$name" 2>/dev/null); do kill -9 "$pid" 2>/dev/null; done
done
if command -v ss >/dev/null 2>&1 && ss -tln 2>/dev/null | grep -q ':8766 '; then
    echo "[$(date)] WARNING port 8766 still occupied after cleanup" >>"$MODDIR/logs/service.log" 2>/dev/null
else
    echo "[$(date)] port 8766 free, starting fresh daemon" >>"$MODDIR/logs/service.log" 2>/dev/null
fi
if [ -f "$MODDIR/logs/service.log" ] && [ "$(wc -c < "$MODDIR/logs/service.log" 2>/dev/null)" -gt 262144 ]; then
    mv "$MODDIR/logs/service.log" "$MODDIR/logs/service.log.old" 2>/dev/null
fi
if [ -f "$SIDECAR_LOG" ] && [ "$(wc -c < "$SIDECAR_LOG" 2>/dev/null)" -gt 262144 ]; then
    mv "$SIDECAR_LOG" "$SIDECAR_LOG.old" 2>/dev/null
fi

# A module installed where Android could not install packages leaves its frontend to the first
# boot that can.
(
    until [ "$(getprop sys.boot_completed)" = "1" ]; do sleep 2; done
    sh "$MODDIR/frontend.sh"
) >/dev/null 2>&1 &

# v7.1.5 1b/3a: workspace perms + inbound audio rescue + app permission self-grant.
# Everything here is idempotent and best-effort; a failure must never block boot.
(
    _vlog() { echo "[$(date)] [v715] $*" >>"$MODDIR/logs/service.log" 2>/dev/null; }
    # 1b: chat bridge needs to traverse and write the workspace dirs.
    until [ "$(getprop sys.boot_completed)" = "1" ]; do sleep 2; done
    _ws=/sdcard/Muse工作区
    mkdir -p "$_ws/收件" "$_ws/发件" "$_ws/归档" 2>/dev/null
    chmod 771 "$_ws" "$_ws/收件" "$_ws/发件" "$_ws/归档" 2>/dev/null || \
        _vlog "chmod 771 workspace failed"
    # 1b: rescue audio already sitting in 收件 into app chat/files (idempotent:
    # skipped when the chat/files copy already has the same size).
    _app_dir=/data/user/0/com.droidbridge.root
    _chat_dir="$_app_dir/files/chat"
    _dest_dir="$_chat_dir/files"
    _uid=$(stat -c '%u' "$_app_dir" 2>/dev/null)
    _gid=$(stat -c '%g' "$_app_dir" 2>/dev/null)
    if [ -n "$_uid" ] && [ -n "$_gid" ]; then
        mkdir -p "$_dest_dir" 2>/dev/null
        for _f in "$_ws/收件"/*.mp3 "$_ws/收件"/*.m4a "$_ws/收件"/*.aac \
                  "$_ws/收件"/*.wav "$_ws/收件"/*.ogg "$_ws/收件"/*.amr \
                  "$_ws/收件"/*.MP3 "$_ws/收件"/*.M4A "$_ws/收件"/*.AAC \
                  "$_ws/收件"/*.WAV "$_ws/收件"/*.OGG "$_ws/收件"/*.AMR; do
            [ -f "$_f" ] || continue
            _name=$(basename "$_f")
            _dest="$_dest_dir/$_name"
            if [ -f "$_dest" ] && [ "$(stat -c '%s' "$_f")" = "$(stat -c '%s' "$_dest")" ]; then
                continue
            fi
            if cp -f "$_f" "$_dest" 2>/dev/null; then
                chown "$_uid:$_gid" "$_dest" 2>/dev/null
                chmod 600 "$_dest" 2>/dev/null
                restorecon "$_dest" 2>/dev/null
                _vlog "rescued $_name into chat/files"
            else
                _vlog "rescue failed for $_name"
            fi
        done
    else
        _vlog "app data dir not ready; skip audio rescue"
    fi
    # 3a: self-grant runtime/appops/dnd/battery whitelist (idempotent, never abort).
    {
        pm grant com.droidbridge.root android.permission.POST_NOTIFICATIONS
        pm grant com.droidbridge.root android.permission.READ_MEDIA_IMAGES
        pm grant com.droidbridge.root android.permission.READ_MEDIA_VIDEO
        appops set com.droidbridge.root SCHEDULE_EXACT_ALARM allow
        appops set com.droidbridge.root USE_FULL_SCREEN_INTENT allow
        cmd notification allow_dnd com.droidbridge.root
        dumpsys deviceidle whitelist +com.droidbridge.root
    } >/dev/null 2>&1 || _vlog "some self-grants failed (non-fatal)"
    _vlog "v715 boot grant/perms pass done"
) >/dev/null 2>&1 &

# Tailscale sidecar (tsnet): must be started in the background BEFORE the exec
# below, because exec replaces this shell with the supervisor and no later line
# would ever run. Restart loop with capped backoff (5/15/30/60s; a run that
# lasted over a minute resets the escalation). Exit code 0 means the sidecar
# found no configured auth key, so instead of a fast restart loop we retry
# every 300 seconds. v4.7: waits poll the auth key file every 5s and return
# early when it appears/changes, so a key pasted in the app applies within
# ~10 seconds in every state (running, backoff, or not-yet-configured),
# never requiring a reboot.
(
    # Per-device tailnet node name, seeded once from the device model and
    # kept in the state dir so it survives module upgrades. Every phone
    # used to ask for "muse-phone"; the tailnet silently suffixed later
    # registrations (-2), so names drifted with registration order and
    # routing could point at the wrong phone. An existing file is never
    # overwritten — edit it to rename, the sidecar restarts on change.
    if [ ! -s "$STATE_DIR/tailscale-hostname" ]; then
        _model=$(getprop ro.product.model 2>/dev/null)
        _device=$(getprop ro.product.device 2>/dev/null)
        case "$_model/$_device" in
            *"Mi 10 Pro"*|*/cmi) _hostname=muse-mi10pro ;;
            *"MIX 4"*|*/odin)    _hostname=muse-mix4 ;;
            *)
                _slug=$(printf '%s' "$_device" | tr 'A-Z' 'a-z' | tr -cd 'a-z0-9-')
                if [ -n "$_slug" ]; then _hostname="muse-$_slug"; else _hostname=muse-phone; fi
                ;;
        esac
        printf '%s\n' "$_hostname" >"$STATE_DIR/tailscale-hostname" 2>/dev/null
        chmod 600 "$STATE_DIR/tailscale-hostname" 2>/dev/null
        echo "[$(date)] seeded tailnet hostname $_hostname (model=$_model device=$_device)" >>"$SIDECAR_LOG" 2>/dev/null
    fi
    key_stamp() { stat -c '%Y-%s' "$STATE_DIR/tailscale-authkey" "$STATE_DIR/tailscale-hostname" 2>/dev/null || echo none; }
    wait_or_key_change() {
        _end=$(( $(date +%s) + $1 ))
        _stamp=$(key_stamp)
        while [ "$(date +%s)" -lt "$_end" ]; do
            sleep 5
            [ "$(key_stamp)" != "$_stamp" ] && return 0
        done
    }
    backoff=5
    while :; do
        started=$(date +%s)
        "$MODDIR/bin/tailscale-sidecar" >>"$SIDECAR_LOG" 2>&1
        status=$?
        if [ "$status" -eq 3 ]; then
            # Auth key changed in app: restart immediately with new key.
            backoff=5
            sleep 2
            continue
        fi
        if [ "$status" -eq 0 ]; then
            # Not configured (no authkey file / empty): retry slowly, but
            # wake within ~5s when a key is pasted in the app.
            wait_or_key_change 300
            continue
        fi
        if [ $(( $(date +%s) - started )) -gt 60 ]; then
            backoff=5   # it ran fine for a while; treat this as a fresh crash
        fi
        wait_or_key_change "$backoff"
        case "$backoff" in
            5)  backoff=15 ;;
            15) backoff=30 ;;
            *)  backoff=60 ;;
        esac
    done
) >/dev/null 2>&1 &

# v7.0.5: system wallpaper fixture producer for the frontend privileged path.
# ThemeEngine.readWallpaperRedirectedFixtureBytes reads
#   <filesDir.parent>/fixture/service-redirected/wallpaper.jpg.b64
# which for com.droidbridge.root is /data/user/0/com.droidbridge.root/fixture/
# service-redirected/wallpaper.jpg.b64 (single-line base64 of a JPEG).
# Runs as root (service.sh), waits for boot_completed, polls every 60s, and
# rewrites atomically only when the source mtime/size changed or the fixture
# is missing. AOSP stores the system wallpaper without a file extension and
# the raw file is normally a JPEG; if it is not a bare JPEG the frontend's
# FFD8FF magic check rejects it and falls back to gradient (unverified on
# real device). On some ROMs the current wallpaper lives in wallpaper_orig.
(
    until [ "$(getprop sys.boot_completed)" = "1" ]; do sleep 2; done
    _wp_log() { echo "[$(date)] [wallpaper] $*" >>"$MODDIR/logs/service.log" 2>/dev/null; }
    _wp_app_dir=/data/user/0/com.droidbridge.root
    _wp_fixture_dir="$_wp_app_dir/fixture/service-redirected"
    _wp_target="$_wp_fixture_dir/wallpaper.jpg.b64"
    _wp_last_stamp=""
    _wp_warned_uid=0
    while :; do
        _wp_src=""
        for _cand in \
            /data/system/users/0/wallpaper \
            /data/system/users/0/wallpaper_orig \
            /data/system/users/0/wallpaper_lock
        do
            if [ -s "$_cand" ]; then _wp_src="$_cand"; break; fi
        done
        if [ -z "$_wp_src" ]; then
            _wp_log "source wallpaper not found (tried /data/system/users/0/wallpaper wallpaper_orig wallpaper_lock)"
            sleep 60
            continue
        fi
        _wp_stamp=$(stat -c '%Y:%s' "$_wp_src" 2>/dev/null)
        if [ -n "$_wp_stamp" ] && { [ "$_wp_stamp" != "$_wp_last_stamp" ] || [ ! -s "$_wp_target" ]; }; then
            # App uid is taken from the app data dir; if the app is not
            # installed yet, retry next round without creating root-owned files.
            _wp_uid=$(stat -c '%u' "$_wp_app_dir" 2>/dev/null)
            _wp_gid=$(stat -c '%g' "$_wp_app_dir" 2>/dev/null)
            if [ -z "$_wp_uid" ] || [ -z "$_wp_gid" ]; then
                if [ "$_wp_warned_uid" != "1" ]; then
                    _wp_log "app data dir $_wp_app_dir not ready; waiting for app install"
                    _wp_warned_uid=1
                fi
                sleep 60
                continue
            fi
            _wp_warned_uid=0
            mkdir -p "$_wp_fixture_dir" 2>/dev/null
            _wp_tmp="$_wp_fixture_dir/.wallpaper.jpg.b64.tmp.$$"
            if base64 "$_wp_src" 2>/dev/null | tr -d '\r\n' >"$_wp_tmp" 2>/dev/null && [ -s "$_wp_tmp" ]; then
                # Directory needs execute bit for the app to traverse; file 644.
                chown "$_wp_uid:$_wp_gid" "$_wp_fixture_dir" "$_wp_tmp" 2>/dev/null
                chmod 755 "$_wp_fixture_dir" 2>/dev/null
                chmod 644 "$_wp_tmp" 2>/dev/null
                # v7.0.6: root-created files in app data get wrong SELinux
                # context; app cannot read despite 644. Relabel to app_data_file.
                restorecon -R "$_wp_app_dir/fixture" 2>/dev/null || \
                    chcon -R u:object_r:app_data_file:s0 "$_wp_app_dir/fixture" 2>/dev/null
                if mv -f "$_wp_tmp" "$_wp_target" 2>/dev/null; then
                    _wp_log "wrote $_wp_target from $_wp_src stamp=$_wp_stamp uid=$_wp_uid"
                    _wp_last_stamp="$_wp_stamp"
                else
                    rm -f "$_wp_tmp" 2>/dev/null
                    _wp_log "atomic mv failed for $_wp_target"
                fi
            else
                rm -f "$_wp_tmp" 2>/dev/null
                _wp_log "base64 encode failed for $_wp_src"
            fi
        fi
        sleep 60
    done
) >/dev/null 2>&1 &

# v4.2: module logs + supervisor self-healing restart loop (never /dev/null again).
mkdir -p "$MODDIR/logs" "$STATE_DIR/logs" 2>/dev/null
{
    echo "[$(date)] service.sh start moddir=$MODDIR"
    grep -E '^(id|version|versionCode)=' "$MODDIR/module.prop" 2>/dev/null
    ls -la "$MODDIR/bin" 2>/dev/null
    ls -la "$STATE_DIR" 2>/dev/null | head -30
    echo "[$(date)] state listing above; supervisor starting"
    while :; do
        "$MODDIR/bin/droidbridge-supervisor"
        echo "[$(date)] supervisor exited status=$?; restarting in 5s"
        sleep 5
    done
} >>"$MODDIR/logs/service.log" 2>&1
