package kittoku.osc.remote


/** The server's authorized_keys decides what is really executed for each [request]. */
internal enum class RemoteCommand(val request: String, val path: String, val label: String) {
    TEST("wall test", "/usr/bin/wall test", "テスト（wall test）"),
    STOP("shutdown -h +1", "/sbin/shutdown -h +1", "サーバを停止"),
}

/** Builds an authorized_keys line which permits only [permitted]. */
internal fun buildAuthorizedKeysLine(publicKey: String, permitted: List<RemoteCommand>): String {
    val branches = permitted.joinToString(" ") { "'${it.request}') exec ${it.path};;" }
    val script = "case \\\"\$SSH_ORIGINAL_COMMAND\\\" in $branches *) echo denied >&2; exit 1;; esac"

    return "restrict,command=\"$script\" $publicKey"
}
