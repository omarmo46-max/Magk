# Start services enabled with `magk-service enable <name>` when a terminal
# (login shell) opens. Quiet and non-blocking; does nothing when none are enabled.
if [ -x /usr/local/bin/magk-service ] && ls /etc/magk/services/*.enabled >/dev/null 2>&1; then
    ( /usr/local/bin/magk-service autostart >/dev/null 2>&1 & )
fi
