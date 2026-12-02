package dev.sk2andy.materialbrowser.browser.safety.ota

import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Ed25519VerifierTest {
    @Test
    fun `rfc 8032 section 7_1 official test vectors verify and fail on single-bit mutation`() {
        val vectors = listOf(
            // TEST 1 (empty message)
            Triple(
                "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a",
                "",
                "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e06522490155" +
                    "5fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b",
            ),
            // TEST 2 (1-byte message)
            Triple(
                "3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c",
                "72",
                "92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da" +
                    "085ac1e43e15996e458f3613d0f11d8c387b2eaeb4302aeeb00d291612bb0c00",
            ),
            // TEST 3 (2-byte message)
            Triple(
                "fc51cd8e6218a1a38da47ed00230f0580816ed13ba3303ac5deb911548908025",
                "af82",
                "6291d657deec24024827e69c3abe01a30ce548a284743a445e3680d7db5ac3ac" +
                    "18ff9b538d16f290ae67f760984dc6594a7c15e9716ed28dc027beceea1ec40a",
            ),
            // TEST SHA(abc)
            Triple(
                "ec172b93ad5e563bf4932c70e1245034c35467ef2efd4d64ebf819683467e2bf",
                sha512Hex("abc".toByteArray(Charsets.US_ASCII)),
                "dc2a4459e7369633a52b1bf277839a00201009a3efbf3ecb69bea2186c26b589" +
                    "09351fc9ac90b3ecfdfbc7c66431e0303dca179c138ac17ad9bef1177331a704",
            ),
        )

        vectors.forEachIndexed { index, (pkHex, msgHex, sigHex) ->
            val pk = hexToBytes(pkHex)
            val msg = hexToBytes(msgHex)
            val sig = hexToBytes(sigHex)
            assertTrue("RFC 8032 vector ${index + 1} should verify", Ed25519Verifier.verify(pk, msg, sig))

            val flippedSig = sig.copyOf().also { it[0] = (it[0].toInt() xor 0x01).toByte() }
            assertFalse("flipped R bit must fail", Ed25519Verifier.verify(pk, msg, flippedSig))
        }
    }

    @Test
    fun `cross-verifies jdk 17 ed25519 signatures and rejects tampering, wrong key, malleability, and invalid points`() {
        val generator = KeyPairGenerator.getInstance("Ed25519")
        val keyPair = generator.generateKeyPair()
        val otherPair = generator.generateKeyPair()
        val publicKey = rawPublicKey(keyPair.public.encoded)
        val otherPublicKey = rawPublicKey(otherPair.public.encoded)

        val payload = "vola-ota-v1\nthreat_hosts\n2026120101\nabcdef\n1024".toByteArray(Charsets.US_ASCII)
        val signature = Signature.getInstance("Ed25519").run {
            initSign(keyPair.private)
            update(payload)
            sign()
        }

        // Valid signature
        assertTrue(Ed25519Verifier.verify(publicKey, payload, signature))

        // 1-bit tampered payload
        val tamperedPayload = payload.copyOf().also { it[0] = (it[0].toInt() xor 0x01).toByte() }
        assertFalse(Ed25519Verifier.verify(publicKey, tamperedPayload, signature))

        // Wrong public key
        assertFalse(Ed25519Verifier.verify(otherPublicKey, payload, signature))

        // Tampered R and tampered S
        val tamperedR = signature.copyOf().also { it[10] = (it[10].toInt() xor 0x80).toByte() }
        val tamperedS = signature.copyOf().also { it[40] = (it[40].toInt() xor 0x01).toByte() }
        assertFalse(Ed25519Verifier.verify(publicKey, payload, tamperedR))
        assertFalse(Ed25519Verifier.verify(publicKey, payload, tamperedS))

        // Non-canonical S >= L (S' = S + L fits in 32 bytes and satisfies [S']B = [S]B on the curve)
        val l = BigInteger.ONE.shiftLeft(252)
            .add(BigInteger("27742317777372353535851937790883648493"))
        val sBig = decodeLittleEndian(signature, 32, 32)
        val malleableS = encodeLittleEndian32(sBig.add(l))
        val malleableSignature = signature.copyOf().also {
            System.arraycopy(malleableS, 0, it, 32, 32)
        }
        assertFalse(Ed25519Verifier.verify(publicKey, payload, malleableSignature))

        // Wrong length key or signature
        assertFalse(Ed25519Verifier.verify(publicKey.copyOf(31), payload, signature))
        assertFalse(Ed25519Verifier.verify(publicKey + byteArrayOf(0), payload, signature))
        assertFalse(Ed25519Verifier.verify(publicKey, payload, signature.copyOf(63)))
        assertFalse(Ed25519Verifier.verify(publicKey, payload, signature + byteArrayOf(0)))

        // All-zero small-order key, identity point (0, 1), and out-of-field / invalid curve points
        val allZeroKey = ByteArray(32)
        val identityPointKey = ByteArray(32).apply { this[0] = 1 }
        val outOfFieldKey = ByteArray(32) { 0xFF.toByte() }
        assertFalse(Ed25519Verifier.verify(allZeroKey, payload, signature))
        assertFalse(Ed25519Verifier.verify(identityPointKey, payload, signature))
        assertFalse(Ed25519Verifier.verify(outOfFieldKey, payload, signature))

        // Explicit canonical decoding checks:
        // 1) x == 0 with sign == 1 (y = 1, bit 255 = 1) in both publicKey and signature R
        val zeroXSignOne = ByteArray(32).apply {
            this[0] = 1
            this[31] = 0x80.toByte()
        }
        val sigWithZeroXSignOneR = signature.copyOf().also {
            System.arraycopy(zeroXSignOne, 0, it, 0, 32)
        }
        assertFalse(Ed25519Verifier.verify(zeroXSignOne, payload, signature))
        assertFalse(Ed25519Verifier.verify(publicKey, payload, sigWithZeroXSignOneR))

        // 2) y == p (2^255 - 19 = 0x7f...ffed) rejected as non-canonical
        val yEqualsP = ByteArray(32) { 0xFF.toByte() }.apply {
            this[0] = 0xED.toByte()
            this[31] = 0x7F.toByte()
        }
        val sigWithYEqualsPR = signature.copyOf().also {
            System.arraycopy(yEqualsP, 0, it, 0, 32)
        }
        assertFalse(Ed25519Verifier.verify(yEqualsP, payload, signature))
        assertFalse(Ed25519Verifier.verify(publicKey, payload, sigWithYEqualsPR))

        // 3) Non-identity small-order point: (0, p - 1) of order 2 (y = p - 1, sign = 0)
        val orderTwoKey = ByteArray(32) { 0xFF.toByte() }.apply {
            this[0] = 0xEC.toByte()
            this[31] = 0x7F.toByte()
        }
        assertFalse(Ed25519Verifier.verify(orderTwoKey, payload, signature))
    }

    private fun rawPublicKey(spkiEncoded: ByteArray): ByteArray {
        require(spkiEncoded.size >= Ed25519Verifier.PUBLIC_KEY_BYTES)
        return spkiEncoded.copyOfRange(
            spkiEncoded.size - Ed25519Verifier.PUBLIC_KEY_BYTES,
            spkiEncoded.size,
        )
    }

    private fun decodeLittleEndian(bytes: ByteArray, offset: Int, length: Int): BigInteger {
        val bigEndian = ByteArray(length)
        for (i in 0 until length) {
            bigEndian[length - 1 - i] = bytes[offset + i]
        }
        return BigInteger(1, bigEndian)
    }

    private fun encodeLittleEndian32(value: BigInteger): ByteArray {
        val be = value.toByteArray()
        val le = ByteArray(32)
        val start = if (be.size > 32 && be[0] == 0.toByte()) 1 else 0
        val count = minOf(32, be.size - start)
        for (i in 0 until count) {
            le[i] = be[be.size - 1 - i]
        }
        return le
    }

    private fun sha512Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-512").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun hexToBytes(hex: String): ByteArray {
        require(hex.length % 2 == 0)
        return ByteArray(hex.length / 2) { index ->
            hex.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
    }
}
