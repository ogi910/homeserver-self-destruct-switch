package kittoku.osc.remote

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.URL
import java.security.KeyStore
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager


/** The certificate of VPN Azure is issued under Root YR, which phones do not know yet. */
@RunWith(AndroidJUnit4::class)
class CertificateTest {
    private fun connect(host: String): Int {
        val connection = URL("https://$host/").openConnection() as HttpsURLConnection
        connection.connectTimeout = 20_000
        connection.readTimeout = 20_000
        connection.connect()
        Log.w("RemoteStop", "$host sent " + connection.serverCertificates.joinToString { it.toString().length.toString() })
        return connection.responseCode
    }

    @Test
    fun trustsNewRootsOfLetsEncrypt() {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(null as KeyStore?)
        val names = factory.trustManagers.filterIsInstance<X509TrustManager>().flatMap { manager ->
            manager.acceptedIssuers.map { it.subjectX500Principal.name }
        }

        assertTrue(names.any { it.startsWith("CN=Root YR,") })
        assertTrue(names.any { it.startsWith("CN=Root YE,") })
        assertTrue(names.size > 50) // the ones of the phone remain
    }

    @Test
    fun connectsToSiteUnderRootYR() {
        assertEquals(200, connect("valid.yr.test-certs.letsencrypt.org"))
    }

    @Test
    fun stillRefusesExpiredCertificate() {
        assertThrows(SSLHandshakeException::class.java) { connect("expired.yr.test-certs.letsencrypt.org") }
    }
}
