package com.fcyber.chat.core.net

import okhttp3.OkHttpClient
import org.bouncycastle.jsse.BCSSLParameters
import org.bouncycastle.jsse.BCSSLSocket
import org.bouncycastle.jsse.provider.BouncyCastleJsseProvider
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.net.InetAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

/**
 * Post-quantum transport for the relay (owner 2026-12-11): standard TLS 1.3 with the standard hybrid
 * key exchange X25519MLKEM768 (X25519 + ML-KEM-768, the same group Chrome and Cloudflare use) and
 * NOTHING else, run with Bouncy Castle's JSSE so it does not depend on what the phone's system TLS
 * supports. The relay's self-signed certificate is pinned by the SHA-256 of its public key; the usual
 * CA/hostname checks do not apply to an onion address. It runs INSIDE the Tor circuit, so a future
 * quantum attacker who recorded the Tor traffic and broke Tor's own (classical) layers still cannot
 * read the relay protocol (inbox ids, requests, certificates). No protocol of ours: just TLS.
 *
 * Used as an explicit provider object: never registered with java.security, so nothing else on the
 * phone changes.
 */
object PqTls {
    const val GROUP = "X25519MLKEM768"

    /** Makes [b] speak ONLY TLS 1.3 + [groups] (default: the hybrid) to a server whose certificate public key hashes to [pinSha256]. */
    fun apply(b: OkHttpClient.Builder, pinSha256: ByteArray, groups: Array<String> = arrayOf(GROUP)) {
        val tm = PinnedTrustManager(pinSha256)
        val jsse = BouncyCastleJsseProvider(false, BouncyCastleProvider())
        val ctx = SSLContext.getInstance("TLSv1.3", jsse).apply { init(null, arrayOf(tm), SecureRandom()) }
        b.sslSocketFactory(RestrictedFactory(ctx.socketFactory, groups), tm)
        b.hostnameVerifier { _, _ -> true } // the pinned key replaces hostname checking (an onion has no CA name)
    }

    private class PinnedTrustManager(private val pin: ByteArray) : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = throw CertificateException("client certificates not supported")
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            val leaf = chain?.firstOrNull() ?: throw CertificateException("no certificate")
            val got = MessageDigest.getInstance("SHA-256").digest(leaf.publicKey.encoded)
            if (!MessageDigest.isEqual(got, pin)) throw CertificateException("relay key does not match the pinned key")
            leaf.checkValidity()
        }
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    /** Forces TLS 1.3 and the named group on every socket the delegate makes. */
    private class RestrictedFactory(private val d: SSLSocketFactory, private val groups: Array<String>) : SSLSocketFactory() {
        private fun <T : Socket> T.restricted(): T {
            if (this is BCSSLSocket) {
                val p: BCSSLParameters = parameters
                p.protocols = arrayOf("TLSv1.3")
                p.namedGroups = groups
                parameters = p
            } else if (this is SSLSocket) {
                enabledProtocols = arrayOf("TLSv1.3")
            }
            return this
        }
        override fun getDefaultCipherSuites(): Array<String> = d.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = d.supportedCipherSuites
        override fun createSocket(s: Socket?, host: String?, port: Int, autoClose: Boolean): Socket = d.createSocket(s, host, port, autoClose).restricted()
        override fun createSocket(host: String?, port: Int): Socket = d.createSocket(host, port).restricted()
        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket = d.createSocket(host, port, localHost, localPort).restricted()
        override fun createSocket(host: InetAddress?, port: Int): Socket = d.createSocket(host, port).restricted()
        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket = d.createSocket(address, port, localAddress, localPort).restricted()
    }
}
