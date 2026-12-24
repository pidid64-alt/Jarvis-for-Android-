package kz.jarvis.app

import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Криптография сети Джарвисов: ECDH (P-256) для согласования ключа, HKDF на
 * HMAC-SHA256 для вывода ключей, AES-GCM для шифрования и аутентификации
 * каждого сообщения, HMAC для подтверждения пары.
 *
 * Всё на стандартных средствах Java/Android — без сторонних библиотек.
 * Файл не зависит от Android — покрыт scripts/test-logic.sh.
 */
object NetCrypto {

    private val rnd = SecureRandom()

    /** Ключ AES — 32 байта (AES-256). */
    const val KEY_LEN = 32
    private const val IV_LEN = 12
    private const val TAG_BITS = 128

    fun random(n: Int): ByteArray = ByteArray(n).also { rnd.nextBytes(it) }

    // ------------------------------------------------------------------ коды

    fun hex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append("0123456789abcdef"[v shr 4]).append("0123456789abcdef"[v and 0x0F])
        }
        return sb.toString()
    }

    fun unhex(s: String): ByteArray? {
        val t = s.trim()
        if (t.length % 2 != 0) return null
        val out = ByteArray(t.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(t[i * 2], 16)
            val lo = Character.digit(t[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    fun unb64(text: String): ByteArray? = try {
        Base64.getDecoder().decode(text.trim())
    } catch (e: Exception) {
        null
    }

    /** Короткий код устройства для глаза: 6 групп по 2 цифры. */
    fun fingerprint(publicKey: ByteArray): String {
        val d = sha256(publicKey)
        val sb = StringBuilder()
        for (i in 0 until 6) {
            val v = (d[i].toInt() and 0xFF) % 100
            if (i > 0) sb.append('-')
            sb.append("%02d".format(v))
        }
        return sb.toString()
    }

    // ------------------------------------------------------------------ хеши

    fun sha256(data: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(data)

    fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(if (key.isEmpty()) ByteArray(1) else key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    /** HKDF (RFC 5869) на HMAC-SHA256. */
    fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int = KEY_LEN): ByteArray {
        val prk = hmac(if (salt.isEmpty()) ByteArray(32) else salt, ikm)
        val out = ByteArray(length)
        var t = ByteArray(0)
        var pos = 0
        var counter = 1
        while (pos < length) {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(t)
            mac.update(info)
            mac.update(counter.toByte())
            t = mac.doFinal()
            val take = minOf(t.size, length - pos)
            System.arraycopy(t, 0, out, pos, take)
            pos += take
            counter++
        }
        return out
    }

    /** Сравнение строк за постоянное время (коды, подписи). */
    fun sameSecret(a: String, b: String): Boolean {
        val x = a.toByteArray()
        val y = b.toByteArray()
        if (x.size != y.size) return false
        var diff = 0
        for (i in x.indices) diff = diff or (x[i].toInt() xor y[i].toInt())
        return diff == 0
    }

    // -------------------------------------------------------------------- ECDH

    fun newKeyPair(): KeyPair {
        val gen = KeyPairGenerator.getInstance("EC")
        gen.initialize(ECGenParameterSpec("secp256r1"), rnd)
        return gen.generateKeyPair()
    }

    /** Публичный ключ в base64 (X.509) — так его удобно класть в QR. */
    fun publicText(key: PublicKey): String = b64(key.encoded)

    fun publicFromText(text: String): PublicKey? {
        val raw = unb64(text) ?: return null
        return try {
            KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(raw))
        } catch (e: Exception) {
            null
        }
    }

    fun sharedSecret(privateKey: PrivateKey, peer: PublicKey): ByteArray? = try {
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(privateKey)
        ka.doPhase(peer, true)
        ka.generateSecret()
    } catch (e: Exception) {
        null
    }

    /**
     * Ключ пары: ECDH + одноразовый код + оба публичных ключа.
     * Одинаков у обоих устройств, третья сторона его вывести не может.
     */
    fun pairKey(
        secret: ByteArray,
        code: String,
        publicA: String,
        publicB: String
    ): ByteArray {
        val keys = (listOf(publicA, publicB).sorted().joinToString("|")).toByteArray()
        val salt = ("jarvis-pair|" + code.trim()).toByteArray()
        return hkdf(secret, salt, keys)
    }

    /** Ключ сессии: своё на каждое соединение и на каждую пару устройств. */
    fun sessionKey(pairKey: ByteArray, nonceA: ByteArray, nonceB: ByteArray, a: String, b: String): ByteArray {
        val salt = nonceA + nonceB
        val info = ("session|" + a + "|" + b).toByteArray()
        return hkdf(pairKey, salt, info)
    }

    /** Подтверждение владения ключом пары в рукопожатии. */
    fun proof(key: ByteArray, nonce: ByteArray, deviceId: String): String =
        b64(hmac(key, nonce + deviceId.toByteArray()))

    // ------------------------------------------------------------------- AES

    /** iv (12 байт) + шифртекст с тегом GCM. */
    fun seal(key: ByteArray, plain: ByteArray): ByteArray? = try {
        val iv = random(IV_LEN)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
        val ct = c.doFinal(plain)
        iv + ct
    } catch (e: Exception) {
        null
    }

    fun open(key: ByteArray, packed: ByteArray): ByteArray? {
        if (packed.size <= IV_LEN) return null
        return try {
            val iv = packed.copyOfRange(0, IV_LEN)
            val ct = packed.copyOfRange(IV_LEN, packed.size)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
            c.doFinal(ct)
        } catch (e: Exception) {
            null
        }
    }

    /** Одноразовый код подключения: 6 цифр. */
    fun pairingCode(): String = "%06d".format(rnd.nextInt(1_000_000))
}
