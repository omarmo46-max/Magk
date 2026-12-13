# zz-magk-sshd-init.sh — one-time, non-blocking: makes SSH "running by
# default" the first time any terminal opens, without opening the device to
# anyone (no key or password is configured, so every login is refused until
# the user or the agent runs `magk-sshd setup --key ...` / `--password` /
# `allow-key`). Safe to re-run; does nothing once already set up.
MARK=/etc/magk/sshd-autoinit-done
if [ ! -f "$MARK" ] && command -v magk-sshd >/dev/null 2>&1; then
    (
        mkdir -p /etc/magk
        if [ ! -f /etc/ssh/sshd_config.d/magk.conf ]; then
            if command -v sshd >/dev/null 2>&1 || command -v /usr/sbin/sshd >/dev/null 2>&1; then
                : # already installed (e.g. restored from backup) — just (re)enable it below
            else
                if [ "$(magk-pkg manager 2>/dev/null)" = apt ]; then
                    magk-pkg install openssh-server >/dev/null 2>&1
                else
                    magk-pkg install openssh openssh-keygen >/dev/null 2>&1 || magk-pkg install openssh >/dev/null 2>&1
                fi
            fi
            ssh-keygen -A >/dev/null 2>&1
            mkdir -p /etc/ssh/sshd_config.d /run/sshd
            grep -q '^Include /etc/ssh/sshd_config.d/\*.conf' /etc/ssh/sshd_config 2>/dev/null ||
                sed -i '1i Include /etc/ssh/sshd_config.d/*.conf' /etc/ssh/sshd_config 2>/dev/null
            cat > /etc/ssh/sshd_config.d/magk.conf <<CONF
# Written by zz-magk-sshd-init.sh (auto, locked: no key/password set yet)
Port 8022
PubkeyAuthentication yes
PasswordAuthentication no
PermitRootLogin prohibit-password
UsePAM no
PrintMotd no
CONF
            echo 8022 > /etc/magk/sshd.port
            touch /root/.ssh/authorized_keys 2>/dev/null || { mkdir -p /root/.ssh; chmod 700 /root/.ssh; touch /root/.ssh/authorized_keys; }
            sshd_bin=$(command -v sshd || echo /usr/sbin/sshd)
            magk-service add sshd "$sshd_bin -D -e" >/dev/null 2>&1
        fi
        magk-service enable sshd >/dev/null 2>&1
        magk-service start sshd >/dev/null 2>&1
        touch "$MARK"
    ) &
fi
