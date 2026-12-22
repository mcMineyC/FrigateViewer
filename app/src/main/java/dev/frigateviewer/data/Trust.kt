package dev.frigateviewer.data

import android.annotation.SuppressLint
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.internal.tls.OkHostnameVerifier
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

class UntrustedCertificateException(cause: Throwable?) :
    CertificateException("The server certificate is not trusted", cause)

/**
 * Accepts certificates the system trusts, plus the single certificate the user explicitly approved.
 * There is deliberately no way to accept arbitrary certificates.
 */
@SuppressLint("CustomX509TrustManager")
class Trust(private val prefs: SecurePrefs) {
    /** A certificate that was rejected and needs a decision from the user. */
    val pending = MutableStateFlow<X509Certificate?>(null)

    @Volatile
    var pin: String? = prefs.plain.getString(KEY, null)
        private set

    private val system: X509TrustManager = TrustManagerFactory
        .getInstance(TrustManagerFactory.getDefaultAlgorithm())
        .apply { init(null as KeyStore?) }
        .trustManagers.filterIsInstance<X509TrustManager>().first()

    val manager = object : X509TrustManager {
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            if (matches(chain[0])) return
            try {
                system.checkServerTrusted(chain, authType)
            } catch (e: CertificateException) {
                pending.value = chain[0]
                throw UntrustedCertificateException(e)
            }
        }

        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
            system.checkClientTrusted(chain, authType)

        override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers
    }

    val socketFactory: SSLSocketFactory =
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(manager), null) }.socketFactory

    /** The approved certificate needs no matching host name, because the exact certificate is pinned. */
    val hostnameVerifier = HostnameVerifier { host, session ->
        val leaf = session.peerCertificates.firstOrNull() as? X509Certificate
        (leaf != null && matches(leaf)) || OkHostnameVerifier.verify(host, session)
    }

    fun matches(cert: X509Certificate) = pin != null && fingerprint(cert) == pin

    fun approve(cert: X509Certificate) {
        pin = fingerprint(cert)
        prefs.plain.edit { putString(KEY, pin) }
        pending.value = null
    }

    fun forget() {
        pin = null
        prefs.plain.edit { remove(KEY) }
    }

    companion object {
        private const val KEY = "certificate_pin"

        fun fingerprint(cert: X509Certificate): String =
            MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString(":") { "%02X".format(it) }
    }
}
