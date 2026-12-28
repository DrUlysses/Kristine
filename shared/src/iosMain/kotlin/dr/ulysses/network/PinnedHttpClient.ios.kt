@file:OptIn(ExperimentalForeignApi::class)

package dr.ulysses.network

import dr.ulysses.entities.toBytes
import io.ktor.client.*
import io.ktor.client.engine.darwin.*
import io.ktor.client.plugins.websocket.*
import kotlinx.cinterop.*
import platform.CoreCrypto.CC_SHA256
import platform.CoreCrypto.CC_SHA256_DIGEST_LENGTH
import platform.CoreFoundation.CFArrayGetValueAtIndex
import platform.CoreFoundation.CFRelease
import platform.Foundation.*
import platform.Security.SecCertificateCopyData
import platform.Security.SecTrustCopyCertificateChain
import platform.Security.SecTrustRef

// The certificate names no LAN address and no authority signed it: the pinned fingerprint is the whole trust decision
internal actual fun pinnedHttpClient(
    pinnedFingerprint: String?,
    onCertificate: (String) -> Unit,
    block: HttpClientConfig<*>.() -> Unit,
): HttpClient = HttpClient(Darwin) {
    engine {
        handleChallenge { _, _, challenge, completionHandler ->
            val trust = challenge.protectionSpace.serverTrust
            if (trust == null) {
                completionHandler(NSURLSessionAuthChallengePerformDefaultHandling.convert(), null)
                return@handleChallenge
            }
            val fingerprint = fingerprintOf(trust)
            fingerprint?.let(onCertificate)
            if (fingerprint == null || pinnedFingerprint != null && fingerprint != pinnedFingerprint) {
                completionHandler(NSURLSessionAuthChallengeCancelAuthenticationChallenge.convert(), null)
            } else {
                completionHandler(
                    NSURLSessionAuthChallengeUseCredential.convert(),
                    NSURLCredential.credentialForTrust(trust)
                )
            }
        }
    }
    block()
    // iOS ends a connection over a message of more than 1 MB, which a long queue is
    install(WebSockets) {
        maxFrameSize = MAX_MESSAGE_SIZE
    }
}

/**
 * SHA-256 of the server's certificate, as colon-separated hex like on the other devices; null without one.
 */
private fun fingerprintOf(trust: SecTrustRef): String? {
    val chain = SecTrustCopyCertificateChain(trust) ?: return null
    val certificate = CFArrayGetValueAtIndex(
        theArray = chain,
        idx = 0
    )
    val encoded = (CFBridgingRelease(SecCertificateCopyData(certificate?.reinterpret())) as? NSData)?.toBytes()
    CFRelease(chain)
    if (encoded == null || encoded.isEmpty()) {
        return null
    }
    val digest = UByteArray(CC_SHA256_DIGEST_LENGTH)
    encoded.usePinned { input ->
        digest.usePinned { output ->
            CC_SHA256(
                data = input.addressOf(0),
                len = encoded.size.convert(),
                md = output.addressOf(0)
            )
        }
    }
    return digest.toHexString(
        HexFormat {
            upperCase = true
            bytes.byteSeparator = ":"
        }
    )
}

private const val MAX_MESSAGE_SIZE = 64L * 1024 * 1024
