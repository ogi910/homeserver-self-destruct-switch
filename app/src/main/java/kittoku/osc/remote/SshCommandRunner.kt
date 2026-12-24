package kittoku.osc.remote

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.KeyPair
import com.jcraft.jsch.SocketFactory
import com.jcraft.jsch.UserInfo
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.security.MessageDigest


// This file must not depend on Android so that it can be tested on a plain JVM.

internal sealed interface SshResult {
    /** The server returned an exit status. */
    class Completed(val exitStatus: Int, val output: String) : SshResult

    /** Nothing was sent because the server's host key is not registered or has changed. */
    class HostKeyRejected(val hostKey: String, val fingerprint: String, val isChanged: Boolean) : SshResult

    /** Nothing was sent because of a connection or authentication error. */
    class NotSent(val reason: String) : SshResult

    /** The request was sent, but no exit status was received. It must not be resent automatically. */
    class Unknown(val reason: String) : SshResult
}

internal class SshKey(val privateKey: ByteArray, val publicKey: String)

internal fun generateSshKey(comment: String): SshKey {
    // ECDSA because Ed25519 would need Bouncy Castle on Android
    val pair = KeyPair.genKeyPair(JSch(), KeyPair.ECDSA, 256)

    try {
        val privateKey = ByteArrayOutputStream().also { pair.writePrivateKey(it) }
        val publicKey = ByteArrayOutputStream().also { pair.writePublicKey(it, comment) }

        return SshKey(privateKey.toByteArray(), publicKey.toString("UTF-8").trim())
    } finally {
        pair.dispose()
    }
}

/** Accepts only the registered key ("type base64"), and records the presented one. */
private class PinnedHostKey(private val registered: String?) : HostKeyRepository {
    var presented: String? = null
    var fingerprint = ""

    private fun toHostKey(line: String): HostKey {
        val blob = JSchBase64.decode(line.substringAfter(' '))
        return HostKey("server", blob)
    }

    override fun check(host: String?, key: ByteArray): Int {
        val hostKey = HostKey("server", key)
        val current = "${hostKey.type} ${hostKey.key}"
        presented = current
        fingerprint = "SHA256:" + JSchBase64.encode(
            MessageDigest.getInstance("SHA-256").digest(key)
        ).trimEnd('=')

        return when (registered) {
            null -> HostKeyRepository.NOT_INCLUDED
            current -> HostKeyRepository.OK
            else -> HostKeyRepository.CHANGED
        }
    }

    override fun getHostKey(): Array<HostKey> {
        return if (registered == null) emptyArray() else arrayOf(toHostKey(registered))
    }

    override fun getHostKey(host: String?, type: String?): Array<HostKey> {
        return hostKey.filter { type == null || it.type == type }.toTypedArray()
    }

    override fun add(hostkey: HostKey?, ui: UserInfo?) { }
    override fun remove(host: String?, type: String?) { }
    override fun remove(host: String?, type: String?, key: ByteArray?) { }
    override fun getKnownHostsRepositoryID() = "pinned"
}

private object JSchBase64 {
    fun encode(value: ByteArray): String = java.util.Base64.getEncoder().encodeToString(value)
    fun decode(value: String): ByteArray = java.util.Base64.getDecoder().decode(value)
}

private class ConnectedSocketFactory(private val socket: Socket) : SocketFactory {
    override fun createSocket(host: String?, port: Int): Socket = socket
    override fun getInputStream(socket: Socket): InputStream = socket.getInputStream()
    override fun getOutputStream(socket: Socket): OutputStream = socket.getOutputStream()
}

private const val SSH_TIMEOUT = 15_000
private const val MAX_OUTPUT = 4_000

/** Sends [command] exactly once over the already connected [socket], and closes it. */
internal fun runSshCommand(
    socket: Socket,
    user: String,
    privateKey: ByteArray,
    registeredHostKey: String?,
    command: String,
): SshResult {
    val repository = PinnedHostKey(registeredHostKey)
    val jsch = JSch()
    jsch.hostKeyRepository = repository
    var isSent = false

    try {
        jsch.addIdentity("remote", privateKey, null, null)

        val session = jsch.getSession(user, "server", 22)
        session.setSocketFactory(ConnectedSocketFactory(socket))
        session.setConfig("StrictHostKeyChecking", "yes")
        session.setConfig("PreferredAuthentications", "publickey")

        try {
            session.connect(SSH_TIMEOUT)

            val channel = session.openChannel("exec") as ChannelExec
            val error = ByteArrayOutputStream()
            channel.setCommand(command)
            channel.setErrStream(error)
            val input = channel.inputStream

            isSent = true
            channel.connect(SSH_TIMEOUT)

            val output = ByteArrayOutputStream()
            val deadline = System.nanoTime() + SSH_TIMEOUT * 1_000_000L
            val buffer = ByteArray(1024)
            while (true) {
                while (input.available() > 0) {
                    val size = input.read(buffer)
                    if (size < 0) break
                    if (output.size() < MAX_OUTPUT) output.write(buffer, 0, size)
                }

                if (channel.isClosed && input.available() == 0) break
                if (System.nanoTime() > deadline) return SshResult.Unknown("応答がありません")

                Thread.sleep(50)
            }

            if (channel.exitStatus < 0) return SshResult.Unknown("終了コードを受け取る前に切断されました")

            return SshResult.Completed(
                channel.exitStatus,
                (output.toString("UTF-8") + error.toString("UTF-8")).trim().take(MAX_OUTPUT)
            )
        } finally {
            session.disconnect()
        }
    } catch (e: JSchException) {
        val presented = repository.presented
        if (!isSent && presented != null && presented != registeredHostKey) {
            return SshResult.HostKeyRejected(presented, repository.fingerprint, registeredHostKey != null)
        }

        val reason = e.message ?: e.toString()
        return if (isSent) SshResult.Unknown(reason) else SshResult.NotSent(reason)
    } catch (e: Exception) {
        val reason = e.message ?: e.toString()
        return if (isSent) SshResult.Unknown(reason) else SshResult.NotSent(reason)
    } finally {
        try { socket.close() } catch (_: java.io.IOException) { }
    }
}
