package app.printjet.lock

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * PINs as they are kept: a slow hash with a random salt, "rounds:salt:hash", never the PIN
 * itself. Two kept forms of the same PIN differ. A copied document has the same kept form.
 */
object Pins {

    const val LENGTH = 4

    private const val ROUNDS = 100_000

    suspend fun keep(pin: String): String = withContext(Dispatchers.Default) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val to = Base64.getEncoder()
        "$ROUNDS:${to.encodeToString(salt)}:${to.encodeToString(hash(pin, salt, ROUNDS))}"
    }

    /** False too if there is no PIN, or [kept] isn't one of ours. */
    suspend fun matches(pin: String, kept: String?): Boolean = withContext(Dispatchers.Default) {
        runCatching {
            val (rounds, salt, hash) = checkNotNull(kept).split(':')
            val from = Base64.getDecoder()
            MessageDigest.isEqual(from.decode(hash), hash(pin, from.decode(salt), rounds.toInt()))
        }.getOrDefault(false)
    }

    private fun hash(pin: String, salt: ByteArray, rounds: Int): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, rounds, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}
