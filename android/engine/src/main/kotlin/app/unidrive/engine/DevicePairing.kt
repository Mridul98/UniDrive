package app.unidrive.engine

import java.util.Base64
import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters

/** Approving a new computer: X25519 + HKDF + AES-GCM carrying a pairing code. */
object DevicePairing {
    private val INFO = "unidrive device pairing v1".toByteArray()
    private val ID_RE = Regex("^[0-9a-f]{32}$")

    fun publicKey(privateKey: ByteArray): ByteArray =
        X25519PrivateKeyParameters(privateKey, 0).generatePublicKey().encoded

    /** Short code both screens show, derived from the new computer's public key. */
    fun verificationCode(pub: ByteArray): String {
        val digest = Codes.sha256("unidrive pairing code v1".toByteArray() + pub).copyOf(5)
        val text = Codes.base32Encode(digest)
        return text.substring(0, 4) + "-" + text.substring(4)
    }

    private fun shared(privateKey: ByteArray, otherPublic: ByteArray): ByteArray {
        val agreement = X25519Agreement()
        agreement.init(X25519PrivateKeyParameters(privateKey, 0))
        val out = ByteArray(agreement.agreementSize)
        agreement.calculateAgreement(X25519PublicKeyParameters(otherPublic, 0), out, 0)
        return out
    }

    private fun key(sharedSecret: ByteArray, requestId: String) =
        Crypto.hkdf(sharedSecret, null, INFO + requestId.toByteArray(Charsets.US_ASCII))

    /** Existing computer: seal [code] for the requester's public key. */
    fun seal(requestId: String, requesterPublic: ByteArray, ephemeralPrivate: ByteArray, nonce: ByteArray, code: String): ByteArray {
        require(ID_RE.matches(requestId))
        val plain = code.toByteArray(Charsets.UTF_8)
        val k = key(shared(ephemeralPrivate, requesterPublic), requestId)
        return Crypto.aesGcmEncrypt(k, nonce, plain, 0, plain.size, requestId.toByteArray(Charsets.US_ASCII))
    }

    /** New computer: open the response with our private key. Returns the pairing code. */
    fun open(requestId: String, ownPrivate: ByteArray, approverPublic: ByteArray, nonce: ByteArray, sealed: ByteArray): String {
        if (!ID_RE.matches(requestId)) throw InvalidInputException("That request is no longer available.")
        val k = key(shared(ownPrivate, approverPublic), requestId)
        return String(
            Crypto.aesGcmDecrypt(k, nonce, sealed, requestId.toByteArray(Charsets.US_ASCII), "The approval"),
            Charsets.UTF_8,
        )
    }

    fun b64(raw: ByteArray): String = Base64.getUrlEncoder().encodeToString(raw)
    fun unb64(text: String): ByteArray = Base64.getUrlDecoder().decode(text)
}
