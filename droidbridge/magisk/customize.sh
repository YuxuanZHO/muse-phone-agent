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
# first boot that can install packages when this installer cannot.
if [ -f "$MODPATH/frontend.apk" ]; then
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
