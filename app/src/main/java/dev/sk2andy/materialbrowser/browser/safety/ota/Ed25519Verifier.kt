package dev.sk2andy.materialbrowser.browser.safety.ota

import java.math.BigInteger
import java.security.MessageDigest

/**
 * Pure-Kotlin RFC 8032 Ed25519 signature verifier.
 *
 * Works identically across Android API 31..37 (where `java.security.Signature("Ed25519")` is
 * unavailable on API 31-32) and JVM 17 unit tests, with zero external dependencies.
 */
internal object Ed25519Verifier {
    const val PUBLIC_KEY_BYTES = 32
    const val SIGNATURE_BYTES = 64

    private val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val P_MINUS_5_OVER_8: BigInteger = P.subtract(BigInteger.valueOf(5)).shiftRight(3)
    private val L: BigInteger = BigInteger.ONE.shiftLeft(252)
        .add(BigInteger("27742317777372353535851937790883648493"))
    private val D: BigInteger = BigInteger.valueOf(-121665)
        .multiply(BigInteger.valueOf(121666).modInverse(P))
        .mod(P)
    private val D2: BigInteger = D.shiftLeft(1).mod(P)
    private val SQRT_M1: BigInteger = BigInteger.valueOf(2)
        .modPow(P.subtract(BigInteger.ONE).shiftRight(2), P)

    private val BASE_X = BigInteger(
        "15112221349535400772501151409588531511454012693041857206046113283949847762202",
    )
    private val BASE_Y = BigInteger(
        "46316835694926478169428394003475163141307993866256225615783033603165251855960",
    )

    private data class ExtPoint(
        val x: BigInteger,
        val y: BigInteger,
        val z: BigInteger,
        val t: BigInteger,
    )

    private val IDENTITY = ExtPoint(
        x = BigInteger.ZERO,
        y = BigInteger.ONE,
        z = BigInteger.ONE,
        t = BigInteger.ZERO,
    )

    private val BASE_POINT = ExtPoint(
        x = BASE_X,
        y = BASE_Y,
        z = BigInteger.ONE,
        t = BASE_X.multiply(BASE_Y).mod(P),
    )

    fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (publicKey.size != PUBLIC_KEY_BYTES || signature.size != SIGNATURE_BYTES) return false
        return try {
            val s = decodeLittleEndian(signature, PUBLIC_KEY_BYTES, PUBLIC_KEY_BYTES)
            if (s.signum() < 0 || s >= L) return false

            val pointA = decodePoint(publicKey, 0) ?: return false
            if (isIdentity(scalarMult(pointA, BigInteger.valueOf(8)))) return false

            val pointR = decodePoint(signature, 0) ?: return false

            val digest = MessageDigest.getInstance("SHA-512")
            digest.update(signature, 0, PUBLIC_KEY_BYTES)
            digest.update(publicKey)
            digest.update(message)
            val h = decodeLittleEndian(digest.digest(), 0, SIGNATURE_BYTES)
            val k = h.mod(L)

            val p1 = scalarMult(BASE_POINT, s)
            val p2 = addPoints(pointR, scalarMult(pointA, k))
            pointsEqual(p1, p2)
        } catch (_: Exception) {
            false
        }
    }

    private fun decodeLittleEndian(bytes: ByteArray, offset: Int, length: Int): BigInteger {
        val bigEndian = ByteArray(length)
        for (i in 0 until length) {
            bigEndian[length - 1 - i] = bytes[offset + i]
        }
        return BigInteger(1, bigEndian)
    }

    private fun decodePoint(source: ByteArray, offset: Int): ExtPoint? {
        val copy = source.copyOfRange(offset, offset + PUBLIC_KEY_BYTES)
        val signBit = (copy[PUBLIC_KEY_BYTES - 1].toInt() and 0x80) != 0
        copy[PUBLIC_KEY_BYTES - 1] = (copy[PUBLIC_KEY_BYTES - 1].toInt() and 0x7F).toByte()

        val y = decodeLittleEndian(copy, 0, PUBLIC_KEY_BYTES)
        if (y >= P) return null

        val y2 = y.multiply(y).mod(P)
        val u = y2.subtract(BigInteger.ONE).mod(P)
        val v = D.multiply(y2).add(BigInteger.ONE).mod(P)
        if (v.signum() == 0) return null

        val v2 = v.multiply(v).mod(P)
        val v3 = v2.multiply(v).mod(P)
        val v7 = v3.multiply(v3).mod(P).multiply(v).mod(P)

        val uv7 = u.multiply(v7).mod(P)
        var x = u.multiply(v3).mod(P).multiply(uv7.modPow(P_MINUS_5_OVER_8, P)).mod(P)

        val vx2 = v.multiply(x).mod(P).multiply(x).mod(P)
        if (vx2 != u) {
            if (vx2 != P.subtract(u).mod(P)) return null
            x = x.multiply(SQRT_M1).mod(P)
        }

        if (x.signum() == 0 && signBit) return null
        if (x.testBit(0) != signBit) {
            x = P.subtract(x)
        }
        return ExtPoint(
            x = x,
            y = y,
            z = BigInteger.ONE,
            t = x.multiply(y).mod(P),
        )
    }

    private fun addPoints(p1: ExtPoint, p2: ExtPoint): ExtPoint {
        val a = p1.y.subtract(p1.x).mod(P).multiply(p2.y.subtract(p2.x).mod(P)).mod(P)
        val b = p1.y.add(p1.x).mod(P).multiply(p2.y.add(p2.x).mod(P)).mod(P)
        val c = p1.t.multiply(D2).mod(P).multiply(p2.t).mod(P)
        val d = p1.z.shiftLeft(1).multiply(p2.z).mod(P)
        val e = b.subtract(a).mod(P)
        val f = d.subtract(c).mod(P)
        val g = d.add(c).mod(P)
        val h = b.add(a).mod(P)
        return ExtPoint(
            x = e.multiply(f).mod(P),
            y = g.multiply(h).mod(P),
            z = f.multiply(g).mod(P),
            t = e.multiply(h).mod(P),
        )
    }

    private fun scalarMult(point: ExtPoint, scalar: BigInteger): ExtPoint {
        var result = IDENTITY
        var temp = point
        val bitLength = scalar.bitLength()
        for (bit in 0 until bitLength) {
            if (scalar.testBit(bit)) {
                result = addPoints(result, temp)
            }
            temp = addPoints(temp, temp)
        }
        return result
    }

    private fun isIdentity(point: ExtPoint): Boolean =
        point.z.mod(P).signum() != 0 &&
            point.x.mod(P).signum() == 0 &&
            point.y.subtract(point.z).mod(P).signum() == 0

    private fun pointsEqual(p1: ExtPoint, p2: ExtPoint): Boolean {
        if (p1.z.mod(P).signum() == 0 || p2.z.mod(P).signum() == 0) return false
        val lhsX = p1.x.multiply(p2.z).subtract(p2.x.multiply(p1.z)).mod(P)
        val lhsY = p1.y.multiply(p2.z).subtract(p2.y.multiply(p1.z)).mod(P)
        return lhsX.signum() == 0 && lhsY.signum() == 0
    }
}
