package app.phonesync

import android.content.Context
import android.security.KeyChain
import java.io.ByteArrayInputStream
import java.net.Socket
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.KeyManager
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

object HaTls {
    private const val P12 = "ha_p12"
    private const val P12_PASSWORD = "ha_p12_password"
    private const val CA = "ha_ca"
    private const val ALIAS = "ha_alias"

    private fun prefs(context: Context) = context.getSharedPreferences("phonesync", Context.MODE_PRIVATE)

    fun hasClient(context: Context): Boolean = prefs(context).contains(P12) || prefs(context).contains(ALIAS)

    fun hasAuthority(context: Context): Boolean = prefs(context).contains(CA)

    fun factory(context: Context): SSLSocketFactory {
        val saved = prefs(context)
        val keys = keys(context)
        val authority = saved.getString(CA, null)
        if (keys == null && authority == null) return SSLSocketFactory.getDefault() as SSLSocketFactory
        return SSLContext.getInstance("TLS").apply { init(keys, authority?.let { trust(it) }, null) }.socketFactory
    }

    fun importClient(context: Context, bytes: ByteArray, password: String): String? = try {
        KeyStore.getInstance("PKCS12").load(ByteArrayInputStream(bytes), password.toCharArray())
        prefs(context).edit().putString(P12, Base64.getEncoder().encodeToString(bytes))
            .putString(P12_PASSWORD, password).remove(ALIAS).apply()
        null
    } catch (e: Exception) {
        e.message ?: e.javaClass.simpleName
    }

    fun chooseClient(context: Context, alias: String) {
        prefs(context).edit().putString(ALIAS, alias).remove(P12).remove(P12_PASSWORD).apply()
    }

    fun importAuthority(context: Context, bytes: ByteArray): String? = try {
        val certificates = CertificateFactory.getInstance("X.509").generateCertificates(ByteArrayInputStream(bytes))
        require(certificates.isNotEmpty())
        prefs(context).edit().putString(CA, Base64.getEncoder().encodeToString(bytes)).apply()
        null
    } catch (e: Exception) {
        e.message ?: e.javaClass.simpleName
    }

    fun forget(context: Context) {
        prefs(context).edit().remove(P12).remove(P12_PASSWORD).remove(CA).remove(ALIAS).apply()
    }

    private fun keys(context: Context): Array<KeyManager>? {
        val saved = prefs(context)
        saved.getString(ALIAS, null)?.let { return arrayOf(SystemKey(context.applicationContext, it)) }
        val bytes = Base64.getDecoder().decode(saved.getString(P12, null) ?: return null)
        val password = (saved.getString(P12_PASSWORD, "") ?: "").toCharArray()
        val store = KeyStore.getInstance("PKCS12").apply { load(ByteArrayInputStream(bytes), password) }
        return KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, password) }.keyManagers
    }

    private fun trust(encoded: String): Array<TrustManager> {
        val system = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(null as KeyStore?) }
        val roots = system.trustManagers.filterIsInstance<X509TrustManager>().flatMap { it.acceptedIssuers.toList() }
        val added = CertificateFactory.getInstance("X.509")
            .generateCertificates(ByteArrayInputStream(Base64.getDecoder().decode(encoded)))
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
        (roots + added).forEachIndexed { index, certificate -> store.setCertificateEntry("ca$index", certificate) }
        return TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }.trustManagers
    }

    private class SystemKey(private val context: Context, private val alias: String) : X509ExtendedKeyManager() {
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = alias

        override fun chooseEngineClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) = alias

        override fun getCertificateChain(alias: String?): Array<X509Certificate>? = KeyChain.getCertificateChain(context, this.alias)

        override fun getPrivateKey(alias: String?): PrivateKey? = KeyChain.getPrivateKey(context, this.alias)

        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf(alias)

        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null

        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null
    }
}
