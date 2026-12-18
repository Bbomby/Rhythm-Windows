// SPDX-License-Identifier: GPL-3.0-or-later
// Desktop version: trusts the Windows certificate store (incl. roots the user installed), like the
// Android version trusts Android's user store, plus the JDK's own CAs.
package chromahub.rhythm.app.features.streaming.data.provider

import okhttp3.OkHttpClient
import java.security.KeyStore
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

internal object UserTrustManager {
    fun buildUserTrustingHttpClientBuilder(): OkHttpClient.Builder = try {
        val tm = combined()
        val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }
        OkHttpClient.Builder().sslSocketFactory(ctx.socketFactory, tm)
    } catch (e: Exception) {
        OkHttpClient.Builder()
    }

    private fun managerFor(ks: KeyStore?): X509TrustManager =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(ks) }
            .trustManagers.filterIsInstance<X509TrustManager>().first()

    private fun combined(): X509TrustManager {
        val jdk = managerFor(null)
        val win = runCatching { managerFor(KeyStore.getInstance("Windows-ROOT").apply { load(null, null) }) }.getOrNull()
        val all = listOfNotNull(win, jdk)
        return object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = jdk.checkClientTrusted(chain, authType)
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                var last: Exception? = null
                for (m in all) { try { m.checkServerTrusted(chain, authType); return } catch (e: Exception) { last = e } }
                throw last ?: java.security.cert.CertificateException("untrusted")
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = all.flatMap { it.acceptedIssuers.toList() }.toTypedArray()
        }
    }

    fun isPrivateOrLocalHost(host: String): Boolean =
        host == "localhost" || host.startsWith("10.") || host.startsWith("192.168.") || host.endsWith(".local") ||
            Regex("^172\\.(1[6-9]|2\\d|3[01])\\.").containsMatchIn(host)
}
