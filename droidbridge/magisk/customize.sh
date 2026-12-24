SKIPUNZIP=0

# APatch and KernelSU both report a Magisk version for compatibility, so each is asked for itself
# first and Magisk answers only for an installer that claims to be neither.
if [ "${APATCH:-false}" = "true" ]; then
    ROOT_PROVIDER=apatch
elif [ "${KSU:-false}" = "true" ]; then
    ROOT_PROVIDER=kernelsu
else
    ROOT_PROVIDER=magisk
fi
printf '%s\n' "$ROOT_PROVIDER" > "$MODPATH/root-provider" || abort "! Cannot record the root provider"

set_perm "$MODPATH/service.sh" 0 0 0755
set_perm "$MODPATH/frontend.sh" 0 0 0755
set_perm "$MODPATH/uninstall.sh" 0 0 0755
set_perm "$MODPATH/root-provider" 0 0 0644
set_perm "$MODPATH/bin/droidbridge-supervisor" 0 0 0755
set_perm "$MODPATH/bin/droidbridged" 0 0 0755
set_perm "$MODPATH/bin/droidbridge-exec-guard" 0 0 0755
# Built into the module's bin/ at packaging time; guarded so a packaging
# variant without the sidecar binary still installs cleanly.
if [ -f "$MODPATH/bin/tailscale-sidecar" ]; then
    set_perm "$MODPATH/bin/tailscale-sidecar" 0 0 0755
fi
# On-device OCR engine + PP-OCR models (visual observe include_ocr).
if [ -f "$MODPATH/bin/ocr-ppocr" ]; then
    set_perm "$MODPATH/bin/ocr-ppocr" 0 0 0755
fi
if [ -d "$MODPATH/ocr-models" ]; then
    set_perm_recursive "$MODPATH/ocr-models" 0 0 0755 0644
fi
set_perm_recursive "$MODPATH/framework" 0 0 0755 0644

# The module and its frontend are one product: the frontend is installed with the module, or at the
# first boot that can install packages when this installer cannot. manifest.json pins the APK, so a
# mismatch aborts the flash before anything is installed.
if [ -f "$MODPATH/frontend.apk" ]; then
    MANIFEST="$MODPATH/manifest.json"
    [ -f "$MANIFEST" ] || abort "! Missing manifest.json; refusing to install the frontend"
    EXPECTED_SHA=$(sed -n 's/.*"apkSha256"[[:space:]]*:[[:space:]]*"\([0-9a-fA-F]\{64\}\)".*/\1/p' "$MANIFEST" | head -n 1)
    [ -n "$EXPECTED_SHA" ] || abort "! manifest.json has no apkSha256; refusing to install the frontend"
    if command -v sha256sum >/dev/null 2>&1; then
        ACTUAL_SHA=$(sha256sum "$MODPATH/frontend.apk" 2>/dev/null | sed -n 's/^\([0-9a-fA-F]\{64\}\)[[:space:]].*/\1/p')
    else
        ACTUAL_SHA=$(toybox sha256sum "$MODPATH/frontend.apk" 2>/dev/null | sed -n 's/^\([0-9a-fA-F]\{64\}\)[[:space:]].*/\1/p')
    fi
    [ -n "$ACTUAL_SHA" ] || abort "! Cannot hash frontend.apk"
    EXPECTED_SHA=$(printf '%s' "$EXPECTED_SHA" | tr 'A-F' 'a-f')
    ACTUAL_SHA=$(printf '%s' "$ACTUAL_SHA" | tr 'A-F' 'a-f')
    if [ "$EXPECTED_SHA" != "$ACTUAL_SHA" ]; then
        abort "! frontend.apk sha256 mismatch: manifest=$EXPECTED_SHA actual=$ACTUAL_SHA; refusing to install"
    fi
    ui_print "- Installing the DroidBridge Root app"
    if [ "$BOOTMODE" = "true" ] && sh "$MODPATH/frontend.sh"; then
        ui_print "- The app is installed"
    else
        ui_print "- The app will be installed after the next boot"
    fi
fi

ui_print "- Tailscale 隧道侧车已就绪 / Tailscale tunnel sidecar ready"
ui_print "- 刷入完成后，请在 Muse Phone Agent App 中填入 Tailscale auth key 以启用远程 MCP"
ui_print "- After flashing, fill in a Tailscale auth key in the app to enable remote MCP"
