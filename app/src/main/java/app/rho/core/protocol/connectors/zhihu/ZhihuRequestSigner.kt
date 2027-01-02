package app.rho.core.protocol.connectors.zhihu

import java.security.MessageDigest
import java.security.SecureRandom
import okhttp3.HttpUrl
import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.cli.ConnectorWebSession
import app.rho.core.protocol.cli.ReadApiException

/*
 * Zhihu request-signing interoperability, adapted from Hydrogen (116b3d4).
 * https://github.com/zhihulite/Hydrogen
 *
 * MIT License
 *
 * Copyright (c) 2023 zhihulite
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

internal object ZhihuRequestSigner {
    private const val VERSION = "101_3_3.0"
    private const val ALPHABET = "6fpLRqJO8M/c3jnYxFkUVC4ZIG12SiH=5v0mXDazWBTsuw7QetbKdoPyAl+hN9rgE"
    private val pad = "059053f7d15e01d7".encodeToByteArray()
    private val random = SecureRandom()
    private val keys = intArrayOf(1170614578, 1024848638, 1413669199, -343334464, -766094290, -1373058082, -143119608, -297228157, 1933479194, -971186181, -406453910, 460404854, -547427574, -1891326262, -1679095901, 2119585428, -2029270069, 2035090028, -1521520070, -5587175, -77751101, -2094365853, -1243052806, 1579901135, 1321810770, 456816404, -1391643889, -229302305, 330002838, -788960546, 363569021, -1947871109)
    private val substitutions = intArrayOf(20, 223, 245, 7, 248, 2, 194, 209, 87, 6, 227, 253, 240, 128, 222, 91, 237, 9, 125, 157, 230, 93, 252, 205, 90, 79, 144, 199, 159, 197, 186, 167, 39, 37, 156, 198, 38, 42, 43, 168, 217, 153, 15, 103, 80, 189, 71, 191, 97, 84, 247, 95, 36, 69, 14, 35, 12, 171, 28, 114, 178, 148, 86, 182, 32, 83, 158, 109, 22, 255, 94, 238, 151, 85, 77, 124, 254, 18, 4, 26, 123, 176, 232, 193, 131, 172, 143, 142, 150, 30, 10, 146, 162, 62, 224, 218, 196, 229, 1, 192, 213, 27, 110, 56, 231, 180, 138, 107, 242, 187, 54, 120, 19, 44, 117, 228, 215, 203, 53, 239, 251, 127, 81, 11, 133, 96, 204, 132, 41, 115, 73, 55, 249, 147, 102, 48, 122, 145, 106, 118, 74, 190, 29, 16, 174, 5, 177, 129, 63, 113, 99, 31, 161, 76, 246, 34, 211, 13, 60, 68, 207, 160, 65, 111, 82, 165, 67, 169, 225, 57, 112, 244, 155, 51, 236, 200, 233, 58, 61, 47, 100, 137, 185, 64, 17, 70, 234, 163, 219, 108, 170, 166, 59, 149, 52, 105, 24, 212, 78, 173, 45, 0, 116, 226, 119, 136, 206, 135, 175, 195, 25, 92, 121, 208, 126, 139, 3, 75, 141, 21, 130, 98, 241, 40, 154, 66, 184, 49, 181, 46, 243, 88, 101, 183, 8, 23, 72, 188, 104, 179, 210, 134, 250, 201, 164, 89, 216, 202, 220, 50, 221, 152, 140, 33, 235, 214)

    fun headers(url: HttpUrl, cookie: String): Map<String, String> {
        val dc0 = ConnectorWebSession.parseCookies(cookie)["d_c0"]?.trim('"')
            ?: throw ReadApiException(CliErrorCode.AUTH_REQUIRED, "Open Zhihu sign-in to initialize the browser session first.")
        val path = url.encodedPath + (url.encodedQuery?.let { "?$it" } ?: "")
        val digest = MessageDigest.getInstance("MD5").digest("$VERSION+$path+$dc0".encodeToByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        return mapOf("x-zse-93" to VERSION, "x-zse-96" to "2.0_${encode(digest, random.nextInt(127))}",
            "x-api-version" to "3.0.91", "x-app-za" to "OS=Web")
    }

    /** Deterministic seed is exposed internally for interoperability vectors only. */
    internal fun encode(digest: String, seed: Int): String {
        val input = byteArrayOf(seed.toByte(), 0) + digest.encodeToByteArray()
        val padding = 16 - input.size % 16
        val bytes = input + ByteArray(padding) { padding.toByte() }
        var chain = transform(ByteArray(16) { (bytes[it].toInt() xor pad[it].toInt() xor 42).toByte() })
        var result = chain
        for (offset in 16 until bytes.size step 16) {
            chain = transform(ByteArray(16) { (bytes[offset + it].toInt() xor chain[it].toInt()).toByte() })
            result += chain
        }
        result += ByteArray((3 - result.size % 3) % 3)
        var shift = 0
        return buildString {
            for (i in result.lastIndex downTo 2 step 3) {
                var word = 0
                for (j in 0..2) {
                    val b = (result[i - j].toInt() and 255) xor (58 ushr (8 * (shift++ % 4)))
                    word = word or (b shl (j * 8))
                }
                repeat(4) { append(ALPHABET[(word ushr (6 * it)) and 63]) }
            }
        }
    }

    private fun transform(input: ByteArray): ByteArray {
        val words = IntArray(36)
        repeat(4) { i -> repeat(4) { j -> words[i] = (words[i] shl 8) or (input[i * 4 + j].toInt() and 255) } }
        repeat(32) { i ->
            val v = words[i + 1] xor words[i + 2] xor words[i + 3] xor keys[i]
            var r = 0
            repeat(4) { j -> r = (r shl 8) or substitutions[(v ushr (24 - j * 8)) and 255] }
            words[i + 4] = words[i] xor r xor Integer.rotateLeft(r, 2) xor Integer.rotateLeft(r, 10) xor Integer.rotateLeft(r, 18) xor Integer.rotateLeft(r, 24)
        }
        return ByteArray(16) { i -> (words[35 - i / 4] ushr (24 - (i % 4) * 8)).toByte() }
    }
}
