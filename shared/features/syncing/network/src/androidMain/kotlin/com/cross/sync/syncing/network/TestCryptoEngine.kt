package com.cross.sync.syncing.network

import com.cross.sync.syncing.network.crypto.CryptoEngine
import io.ktor.util.encodeBase64
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import android.util.Base64

class TestCryptoEngine : CryptoEngine {
    override fun generateKey(): String {
        val random = SecureRandom()
        val bytes = ByteArray(32)
        random.nextBytes(bytes)

        return bytes.encodeBase64()
    }

    override fun encrypt(plainText: String, secretKey: String): String {
        return plainText
    }

    override fun decrypt(
        cipherText: String,
        secretKey: String
    ): Result<String> {
        return Result.success(cipherText)
    }

    override fun hmac(message: String, secretKey: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(Base64.decode(secretKey, Base64.DEFAULT), "HmacSHA256"))
        return Base64.encodeToString(mac.doFinal(message.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }
}
