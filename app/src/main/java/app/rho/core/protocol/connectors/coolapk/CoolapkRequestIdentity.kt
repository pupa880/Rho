package app.rho.core.protocol.connectors.coolapk

import at.favre.lib.crypto.bcrypt.BCrypt
import at.favre.lib.crypto.bcrypt.Radix64Encoder
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.cli.ReadApiException

/*
 * Token V3 interoperability adapted from coolapk-desktop
 * (3ef2ad4da6d171e118d2b29b0f18d7ffa6da9086), referenced by c001apk.
 * https://github.com/daimiaopeng/coolapk-desktop
 *
 * MIT License
 *
 * Copyright (c) 2026 daimiaopeng
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */

internal object CoolapkRequestIdentity {
    const val APP_CODE = "2604201"
    const val APP_VERSION = "16.2.0"
    // The API rejects generic browser UAs. Keep this non-unique compatibility profile aligned with the device header.
    const val USER_AGENT = "Dalvik/2.1.0 (Linux; U; Android 13; Pixel 7 TQ3A.230805.001) (#Build; google; Pixel 7; TQ3A.230805.001; 13) +CoolMarket/16.2.0-2604201-universal"
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private val validSalt = Regex("[./A-Za-z0-9]{22}")
    private val blob = Base64.getDecoder().decode("VFRCVU9GUXNRMEVsTFVNa1dERWpRU0VzVXlFbUxETkFVeTFEUEZZdUl5MGlNVU01SXpCVUpGY3RNeWtoTVVRMUpTMURPU1V4TXpoUUxWTXdWMDBzSXloU01UUXNXVEZEUkZFd1EwUlZNU1FrVVMwaktTTXRKRGhZTFZRa1VqRXpLU1FzTTBCVkxUUXdVaTAwTlNNc00yQlhMVk1sSkMxRE5GbE5MQ1EwV1RFekxTUXhRMEVoTEVNbElqRXpLRmN3TXowbExpTkVWekVqUFNZdU5Ea2tMRk13Vml4VEtGa3RRemhYTEZNc1dDNGpMU1l0VTJCVFRUQTBMRkV1TXpoVExqTWhJakZETUZNc0kwQlZMQ1FrVUN3ekpTSXNJekJTTUVNOFVDeEVMU0l0STJCUUxVUW9VeTBqTEZNc0l5VWtNRlF3VmswdFJDeFlNVE1sSkM0ME5TRXdVMFJRTEZNaElpMGtOU013VTJCUUxqTmdVeXdqT0ZFc05DeFRMRU13V0N4VUxTRXRJeVJUTEROQkl5MDBKRlpOTVVNc1VEQkVKRmd0TkMwa0xEUWtXQzFETUZNeFJDa2pMVk0wVml4VE1GZ3hJeTBtTFZNeEpTMHpKRlF4TTJCUUxTUTRXVEJETUZNdUkwVWhUU3d6UEZndFJEQlJNRE5FVVMwak9GWXVKRGtsTVNRMFV6QXpOU013UkRra01UTWtWU3hVTUZRdFJDeFlNVE5GSXl4RUxGWXNJelVoTGlRMFYwMHhOQ3hWTENNMFZ5NHpKRlV4TkN4VExGUTRWeTRqWUZZeEpEVWpMVU13VXpGRFBGSXNNMEVsTERNc1ZEQTBPU011TkNrbUxFUWtWaXhFTVNKTkxUTW9VaXd6TEZjdFUwUlFMaVF3VlRGREpTVXdVeWtqTVVNaEl5MHpJU1VzSTBFak1UTXdVUzFVTkZjeFJERWxMVVF0SlM0a05GSXNJemhaVFRCVFlGRXdReVJZTFNNbElTNDBMRmdzVkRSWkxVUW9XVEJEUUZZdFJDeFdMak5FVkRCRE1Ga3RORFVsTEZRNFZTMVVKRmd3TXpSV0xEUTRVVTB3UXkwbUxVUTRXUzFUTVNNc1V5VWlNVU5BVVN4VUxGWXVJMFJVTGlNc1dERkVMRk14STJCUUxWTTBXUzRrT0Zjd00wUlhMVk1vV0MwaktGRXhMQ00wVml4VE5GQXRSRFJXTFVRbEpDMVRKRkF3TkN4Z1lB")

    fun newDevice(): String {
        val plain = "ca_${UUID.randomUUID().toString().replace("-", "")}; ; ; ; Google; google; Pixel 7; TQ3A.230805.001; null"
        return Base64.getEncoder().encodeToString(plain.encodeToByteArray()).reversed().replace("=", "")
    }

    fun token(device: String, timestamp: Long = System.currentTimeMillis() / 1000): String {
        for (offset in 0..15) {
            val time = timestamp + offset
            val index = (((time + APP_CODE.toLong()) % 100) * 4 + 128).toInt()
            val segment = Base64.getDecoder().decode(blob.copyOfRange(index, index + 128)).decodeToString()
            val plain = "com.coolapk.market&$segment&${md5(device)}&$time&$APP_CODE"
            val password = md5(Base64.getEncoder().encodeToString(plain.encodeToByteArray()))
            val source = base64("${time.toString(16)}/${md5(plain)}").take(22)
            val salt = source.take(21) + ALPHABET[Math.floorMod(ALPHABET.indexOf(source[21]) - 5, 64)]
            if (!validSalt.matches(salt)) continue
            val saltBytes = Radix64Encoder.Default().decode(salt.encodeToByteArray())
            val hash = BCrypt.with(BCrypt.Version.VERSION_2Y).hash(4, saltBytes, password.encodeToByteArray()).decodeToString()
            return "v3${base64(hash)}"
        }
        throw ReadApiException(CliErrorCode.UPSTREAM_ERROR, "Could not create Coolapk request identity. Check the system clock.")
    }
    private fun base64(value: String): String = Base64.getEncoder().withoutPadding().encodeToString(value.encodeToByteArray())
    private fun md5(value: String): String = MessageDigest.getInstance("MD5").digest(value.encodeToByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
}
