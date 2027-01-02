#!/bin/sh
# Runs for every SSH login of the dedicated user. sshd (ForceCommand) starts this
# script instead of the command which the client asked for.

log() { logger -t server-kill-switch -- "$1" || true; }

# The patterns are what the Android app sends. They are only compared, never executed.
case "${SSH_ORIGINAL_COMMAND:-}" in
    'wall test')
        # Asks sudo whether the shutdown is permitted, without running it
        if sudo -n -l /sbin/shutdown -h +1 >/dev/null 2>&1; then
            log 'test'
            echo 'test ok'
            exit 0
        fi
        log 'test failed: shutdown is not permitted'
        echo 'shutdown is not permitted' >&2
        exit 1
        ;;
    'shutdown -h +1')
        sudo -n /sbin/shutdown -h +1
        code=$?
        log "shutdown (exit code $code)"
        exit "$code"
        ;;
    *)
        log 'denied'
        echo 'denied' >&2
        exit 1
        ;;
esac
