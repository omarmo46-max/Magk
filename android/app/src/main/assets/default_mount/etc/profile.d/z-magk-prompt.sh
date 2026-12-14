# magk.sh sets a busybox-ash style prompt (\u, \w). Debian/Ubuntu run dash as
# /bin/sh, which does not understand those escapes, so give dash a POSIX
# prompt instead. bash and busybox ash keep the prompt from magk.sh.
if [ -z "${BASH_VERSION:-}" ] && ! readlink /bin/sh 2>/dev/null | grep -q busybox; then
    PS1='${USER:-root}@magk:${PWD}# '
    export PS1
fi
