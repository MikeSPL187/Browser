package dev.sk2andy.materialbrowser.browser.credentials.vault

import dev.sk2andy.materialbrowser.shared.credentials.VaultLogin
import dev.sk2andy.materialbrowser.shared.credentials.VaultLoginDraft
import dev.sk2andy.materialbrowser.shared.credentials.VaultSaveResult
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalCredentialVaultTest {
    private val random = SecureRandom()
    private val phrase = "acid acorn acre acts afar affix aged agent agile aging agony ahead"

    @Test
    fun `a created vault keeps its logins sealed and opens again with either way in`() {
        val storage = MemoryStorage()
        val device = FakeDeviceWrapper()
        val vault = LocalCredentialVault(storage, random) { "id-${storage.writes}" }

        assertEquals(VaultOpenResult.Opened, vault.create(listOf(device, recovery())))
        val saved = vault.save(draft("hunter2"), nowMillis = 10)
        assertTrue(saved is VaultSaveResult.Added)
        assertFalse("the password is in the file in the clear", storage.bytes!!.containsText("hunter2"))
        assertFalse(storage.bytes!!.containsText("alice"))

        vault.lock()
        assertFalse(vault.isUnlocked)
        assertEquals(emptyList<VaultLogin>(), vault.loginsFor(ORIGIN))
        assertEquals(VaultSaveResult.Locked, vault.save(draft("other"), 11))

        val reopened = LocalCredentialVault(storage, random)
        assertEquals(VaultOpenResult.Opened, reopened.unlock(recovery()))
        assertEquals(listOf("hunter2"), reopened.loginsFor(ORIGIN).map(VaultLogin::password))
        reopened.lock()
        assertEquals(VaultOpenResult.Opened, reopened.unlock(device))
        assertEquals(1, reopened.allLogins().size)
    }

    @Test
    fun `wrong ways in, missing slots and changed files are refused`() {
        val storage = MemoryStorage()
        val vault = LocalCredentialVault(storage, random)
        assertEquals(VaultOpenResult.Missing, vault.unlock(recovery()))
        assertEquals(VaultOpenResult.Opened, vault.create(listOf(recovery())))
        assertEquals(VaultOpenResult.AlreadyExists, vault.create(listOf(recovery())))
        vault.save(draft("hunter2"), 1)
        vault.lock()

        assertEquals(VaultOpenResult.NoSlot, vault.unlock(FakeDeviceWrapper()))
        assertEquals(
            VaultOpenResult.Refused,
            vault.unlock(RecoveryPhraseKeyWrapper(phrase.replace("ahead", "aim"), random, iterations = 1_000)),
        )
        assertEquals(VaultOpenResult.NeedsAuthentication, vault.unlock(FakeDeviceWrapper(authenticated = false).asRecovery()))

        val original = storage.bytes!!.copyOf()
        storage.bytes = original.copyOf().also { it[it.size - 3] = (it[it.size - 3].toInt() xor 0x10).toByte() }
        assertEquals(VaultOpenResult.Refused, vault.unlock(recovery()))
        storage.bytes = byteArrayOf(1, 2, 3)
        assertEquals(VaultOpenResult.Unreadable, vault.unlock(recovery()))
        storage.bytes = original
        assertEquals(VaultOpenResult.Opened, vault.unlock(recovery()))
    }

    @Test
    fun `a write that fails leaves the logins as they were`() {
        val storage = MemoryStorage()
        val vault = LocalCredentialVault(storage, random)
        vault.create(listOf(recovery()))
        val first = (vault.save(draft("hunter2"), 1) as VaultSaveResult.Added).login

        storage.failWrites = true
        assertEquals(VaultSaveResult.Failed, vault.save(draft("changed"), 2))
        assertFalse(vault.markUsed(first.id, 3))
        assertFalse(vault.delete(first.id))
        assertEquals(listOf("hunter2"), vault.loginsFor(ORIGIN).map(VaultLogin::password))

        storage.failWrites = false
        assertTrue(vault.markUsed(first.id, 4))
        assertTrue(vault.delete(first.id))
        assertEquals(emptyList<VaultLogin>(), vault.allLogins())
        assertTrue(vault.destroy())
        assertFalse(storage.exists())
    }

    @Test
    fun `creating needs every way in to agree`() {
        val storage = MemoryStorage()
        val vault = LocalCredentialVault(storage, random)

        assertEquals(VaultOpenResult.NeedsAuthentication, vault.create(listOf(FakeDeviceWrapper(authenticated = false), recovery())))
        assertFalse(storage.exists())
        assertFalse(vault.isUnlocked)
    }

    @Test
    fun `edits keep the login and a recovered vault gets a new device key`() {
        val storage = MemoryStorage()
        val vault = LocalCredentialVault(storage, random)
        vault.create(listOf(FakeDeviceWrapper(), recovery()))
        val login = (vault.save(draft("hunter2"), 1) as VaultSaveResult.Added).login
        vault.save(VaultLoginDraft(ORIGIN, null, null, "bob", "pw"), 2)

        val edited = vault.update(login.id, VaultLoginDraft(ORIGIN, null, null, "alice", "changed"), 3)
        assertEquals("changed", (edited as VaultSaveResult.Updated).login.password)
        assertEquals(VaultSaveResult.Rejected, vault.update(login.id, VaultLoginDraft(ORIGIN, null, null, "bob", "x"), 4))
        assertEquals(VaultSaveResult.Rejected, vault.update("missing", draft("x"), 5))

        // The device key is lost: open with the phrase, then wrap a fresh device key.
        vault.lock()
        val newDevice = FakeDeviceWrapper(seed = 9)
        assertEquals(VaultOpenResult.Refused, vault.unlock(newDevice))
        assertEquals(VaultOpenResult.Opened, vault.unlock(recovery()))
        assertEquals(VaultOpenResult.Opened, vault.replaceSlot(newDevice))
        assertEquals(setOf(VaultSlotType.DEVICE, VaultSlotType.RECOVERY_PHRASE), vault.slotTypes())
        vault.lock()
        assertEquals(VaultOpenResult.Opened, vault.unlock(newDevice))
        assertEquals(VaultOpenResult.Refused, vault.unlock(FakeDeviceWrapper()))
        assertEquals(VaultOpenResult.Opened, vault.unlock(recovery()))
    }

    @Test
    fun `a note is kept, trimmed by the screen, and removed with null`() {
        val storage = MemoryStorage()
        val vault = LocalCredentialVault(storage, random)
        vault.create(listOf(recovery()))
        val login = (vault.save(draft("hunter2"), 1) as VaultSaveResult.Added).login

        assertTrue(vault.setNote(login.id, "Security question: Lyceum 2", 2))
        assertFalse("the note is in the file in the clear", storage.bytes!!.containsText("Lyceum"))
        vault.lock()
        vault.unlock(recovery())
        assertEquals("Security question: Lyceum 2", vault.allLogins().single().note)

        assertFalse(vault.setNote(login.id, "x".repeat(dev.sk2andy.materialbrowser.shared.credentials.CredentialVaultRules.MAX_NOTE_LENGTH + 1), 3))
        assertFalse(vault.setNote("missing", "note", 3))
        assertTrue(vault.setNote(login.id, null, 4))
        assertNull(vault.allLogins().single().note)
    }

    @Test
    fun `reads never wait for a slow unlock or a queued index write`() {
        val storage = MemoryStorage()
        val device = FakeDeviceWrapper()
        LocalCredentialVault(storage, random).apply {
            create(listOf(device))
            save(draft("hunter2"), 1)
        }
        val queued = ArrayList<Runnable>()
        val index = LoginIndex(MemoryStorage(), PlainIndexKey())
        val vault = LocalCredentialVault(storage, random, index = index, indexWriter = { queued += it })
        // The Keystore unwrap hangs, as StrongBox does for seconds on some phones.
        val unwrapping = CountDownLatch(1)
        val release = CountDownLatch(1)
        val openingError = AtomicReference<Throwable?>()
        val slow = object : VaultKeyWrapper by device {
            override fun unwrap(payload: ByteArray): VaultKeyOutcome<ByteArray> {
                unwrapping.countDown()
                release.await(5, TimeUnit.SECONDS)
                return device.unwrap(payload)
            }
        }
        val opening = thread {
            try {
                vault.unlock(slow)
            } catch (error: Throwable) {
                openingError.set(error)
            }
        }
        try {
            assertTrue(unwrapping.await(5, TimeUnit.SECONDS))

            // The main thread's questions answer at once while the unwrap holds on.
            val askedError = AtomicReference<Throwable?>()
            val asked = thread {
                try {
                    vault.isUnlocked
                    vault.allLogins()
                    vault.loginHints()
                } catch (error: Throwable) {
                    askedError.set(error)
                }
            }
            asked.join(2_000)
            assertFalse("a read waited for the unlock", asked.isAlive)
            assertNull("unexpected read thread failure: ${askedError.get()}", askedError.get())
            assertFalse(vault.isUnlocked)
        } finally {
            release.countDown()
            opening.join(5_000)
        }
        assertFalse("unlock thread did not terminate", opening.isAlive)
        assertNull("unexpected unlock thread failure: ${openingError.get()}", openingError.get())
        assertTrue(vault.isUnlocked)
        assertEquals(listOf("hunter2"), vault.allLogins().map(VaultLogin::password))
        // The index is written later, on its own executor, never inside the unlock.
        assertEquals(1, queued.size)
        queued.single().run()
        assertEquals(listOf("alice"), index.hints().map { it.username })
    }

    @Test
    fun `a slow unlock never shows an older read than what happened meanwhile`() {
        val storage = MemoryStorage()
        val device = FakeDeviceWrapper()
        val vault = LocalCredentialVault(storage, random)
        vault.create(listOf(device))
        vault.save(draft("first"), 1)
        vault.lock()

        // An opening elsewhere and a save land while this unlock waits on the Keystore.
        val stale = vault.slowUnlock(device) {
            assertEquals(VaultOpenResult.Opened, vault.unlock(device))
            vault.save(VaultLoginDraft(ORIGIN, null, null, "bob", "second"), 2)
        }
        assertEquals(VaultOpenResult.Opened, stale)
        assertEquals(listOf("alice", "bob"), vault.allLogins().map(VaultLogin::username).sorted())

        // A lock while it waits wins: the vault stays locked.
        assertEquals(VaultOpenResult.Superseded, vault.slowUnlock(device) { vault.lock() })
        assertFalse(vault.isUnlocked)

        // An erase while it waits wins too.
        assertEquals(VaultOpenResult.Missing, vault.slowUnlock(device) { vault.destroy() })
        assertFalse(vault.isUnlocked)
    }

    @Test
    fun `the file is never read while it is being written`() {
        val storage = MemoryStorage()
        val device = FakeDeviceWrapper()
        val vault = LocalCredentialVault(storage, random)
        vault.create(listOf(device))
        storage.checkOverlap = true
        val writerError = AtomicReference<Throwable?>()
        val readerError = AtomicReference<Throwable?>()
        val writesCompleted = AtomicInteger(0)
        val readsCompleted = AtomicInteger(0)
        val writer = thread {
            try {
                repeat(200) { index ->
                    vault.save(draft("pw-$index"), index.toLong())
                    writesCompleted.incrementAndGet()
                }
            } catch (error: Throwable) {
                writerError.set(error)
            }
        }
        val reader = thread {
            try {
                repeat(200) {
                    assertEquals(VaultOpenResult.Opened, vault.unlock(device))
                    readsCompleted.incrementAndGet()
                }
            } catch (error: Throwable) {
                readerError.set(error)
            }
        }
        writer.join(10_000)
        reader.join(10_000)
        assertFalse("writer thread deadlocked or timed out", writer.isAlive)
        assertFalse("reader thread deadlocked or timed out", reader.isAlive)
        assertNull("writer failed: ${writerError.get()}", writerError.get())
        assertNull("reader failed: ${readerError.get()}", readerError.get())
        assertEquals(200, writesCompleted.get())
        assertEquals(200, readsCompleted.get())
        assertFalse("a read overlapped a write", storage.overlapped)
    }

    @Test
    fun `biometric slot creates, exposes payload copy, unlocks, and replaces stale device slot`() {
        val storage = MemoryStorage()
        val bio = FakeBiometricWrapper(seed = 11)
        val vault = LocalCredentialVault(storage, random)

        assertEquals(VaultOpenResult.Opened, vault.create(listOf(bio, recovery())))
        assertEquals(setOf(VaultSlotType.BIOMETRIC, VaultSlotType.RECOVERY_PHRASE), vault.slotTypes())
        val bioPayload = vault.slotPayload(VaultSlotType.BIOMETRIC)
        assertNotNull(bioPayload)
        assertNull(vault.slotPayload(VaultSlotType.DEVICE))

        // Mutating the returned copy must not affect stored slot payload.
        val copyBefore = bioPayload!!.copyOf()
        bioPayload[0] = (bioPayload[0].toInt() xor 0xFF).toByte()
        assertArrayEquals(copyBefore, vault.slotPayload(VaultSlotType.BIOMETRIC))

        vault.save(draft("bio-secret"), 10)
        vault.lock()
        assertEquals(VaultOpenResult.NoSlot, vault.unlock(FakeDeviceWrapper()))
        assertEquals(VaultOpenResult.Opened, vault.unlock(bio))
        assertEquals(listOf("bio-secret"), vault.loginsFor(ORIGIN).map(VaultLogin::password))

        // Rebinding from BIOMETRIC -> DEVICE atomically removes BIOMETRIC slot.
        val device = FakeDeviceWrapper(seed = 13)
        assertEquals(
            VaultOpenResult.Opened,
            vault.replaceSlot(device, removeSlotTypes = setOf(VaultSlotType.BIOMETRIC)),
        )
        assertEquals(setOf(VaultSlotType.DEVICE, VaultSlotType.RECOVERY_PHRASE), vault.slotTypes())
        assertNull(vault.slotPayload(VaultSlotType.BIOMETRIC))
        assertNotNull(vault.slotPayload(VaultSlotType.DEVICE))
        vault.lock()
        assertEquals(VaultOpenResult.NoSlot, vault.unlock(bio))
        assertEquals(VaultOpenResult.Opened, vault.unlock(device))

        // Rebinding from DEVICE -> BIOMETRIC atomically removes stale DEVICE slot.
        val nextBio = FakeBiometricWrapper(seed = 17)
        assertEquals(
            VaultOpenResult.Opened,
            vault.replaceSlot(nextBio, removeSlotTypes = setOf(VaultSlotType.DEVICE)),
        )
        assertEquals(setOf(VaultSlotType.BIOMETRIC, VaultSlotType.RECOVERY_PHRASE), vault.slotTypes())
        assertNull(vault.slotPayload(VaultSlotType.DEVICE))
        vault.lock()
        assertEquals(VaultOpenResult.NoSlot, vault.unlock(device))
        assertEquals(VaultOpenResult.Opened, vault.unlock(nextBio))
    }

    /** Unlocks with [device] while [meanwhile] runs during its Keystore unwrap. */
    private fun LocalCredentialVault.slowUnlock(device: VaultKeyWrapper, meanwhile: () -> Unit): VaultOpenResult {
        val unwrapping = CountDownLatch(1)
        val release = CountDownLatch(1)
        val openingError = AtomicReference<Throwable?>()
        val slow = object : VaultKeyWrapper by device {
            override fun unwrap(payload: ByteArray): VaultKeyOutcome<ByteArray> {
                unwrapping.countDown()
                release.await(5, TimeUnit.SECONDS)
                return device.unwrap(payload)
            }
        }
        val result = AtomicReference<VaultOpenResult?>()
        val opening = thread {
            try {
                result.set(unlock(slow))
            } catch (error: Throwable) {
                openingError.set(error)
            }
        }
        try {
            assertTrue(unwrapping.await(5, TimeUnit.SECONDS))
            meanwhile()
        } finally {
            release.countDown()
            opening.join(5_000)
        }
        assertFalse("slowUnlock thread did not terminate", opening.isAlive)
        assertNull("slowUnlock failed: ${openingError.get()}", openingError.get())
        return requireNotNull(result.get())
    }

    private fun recovery() = RecoveryPhraseKeyWrapper(phrase, random, iterations = 1_000)

    /** An index key that seals nothing: enough to see what the index holds. */
    private class PlainIndexKey : LoginIndexKey {
        override fun seal(plaintext: ByteArray) = plaintext.copyOf()

        override fun open(sealed: ByteArray) = sealed.copyOf()

        override fun delete() = Unit
    }

    private fun draft(password: String) = VaultLoginDraft(ORIGIN, null, null, "alice", password)

    private fun ByteArray.containsText(text: String): Boolean =
        toString(Charsets.ISO_8859_1).contains(text) || toString(Charsets.UTF_8).contains(text)

    private class MemoryStorage : VaultStorage {
        @Volatile var bytes: ByteArray? = null
        var writes = 0
        var failWrites = false

        /** Records a read that comes while a write is under way, as an atomic file would lose it. */
        var checkOverlap = false
        @Volatile var overlapped = false
        @Volatile private var writing = false

        override fun exists() = bytes != null

        override fun read(): ByteArray? {
            if (checkOverlap && writing) overlapped = true
            return bytes?.copyOf()
        }

        override fun write(bytes: ByteArray): Boolean {
            if (failWrites) return false
            writing = true
            try {
                if (checkOverlap) Thread.sleep(1)
                writes++
                this.bytes = bytes.copyOf()
            } finally {
                writing = false
            }
            return true
        }

        override fun delete(): Boolean {
            bytes = null
            return true
        }
    }

    /** Stands in for the Keystore key: a fixed key that may demand the user first. */
    private class FakeDeviceWrapper(
        private val authenticated: Boolean = true,
        seed: Byte = 7,
    ) : VaultKeyWrapper {
        private val deviceKey = ByteArray(VaultCrypto.KEY_BYTES) { seed }
        private val random = SecureRandom()

        override val slotType = VaultSlotType.DEVICE

        override fun wrap(vaultKey: ByteArray): VaultKeyOutcome<ByteArray> =
            if (!authenticated) VaultKeyOutcome.NeedsAuthentication
            else VaultKeyOutcome.Done(VaultCrypto.seal(deviceKey, vaultKey, AAD, random))

        override fun unwrap(payload: ByteArray): VaultKeyOutcome<ByteArray> =
            if (!authenticated) VaultKeyOutcome.NeedsAuthentication
            else VaultCrypto.open(deviceKey, payload, AAD)?.let { VaultKeyOutcome.Done(it) } ?: VaultKeyOutcome.Refused

        /** The same refusal, presented on the recovery slot. */
        fun asRecovery(): VaultKeyWrapper = object : VaultKeyWrapper by this {
            override val slotType = VaultSlotType.RECOVERY_PHRASE
        }
    }

    private class FakeBiometricWrapper(
        seed: Byte = 11,
    ) : VaultKeyWrapper {
        private val bioKey = ByteArray(VaultCrypto.KEY_BYTES) { seed }
        private val random = SecureRandom()

        override val slotType = VaultSlotType.BIOMETRIC

        override fun wrap(vaultKey: ByteArray): VaultKeyOutcome<ByteArray> =
            VaultKeyOutcome.Done(VaultCrypto.seal(bioKey, vaultKey, BIO_AAD, random))

        override fun unwrap(payload: ByteArray): VaultKeyOutcome<ByteArray> =
            VaultCrypto.open(bioKey, payload, BIO_AAD)?.let { VaultKeyOutcome.Done(it) } ?: VaultKeyOutcome.Refused
    }

    private companion object {
        const val ORIGIN = "https://example.com"
        val AAD = "test-device".toByteArray()
        val BIO_AAD = "test-biometric".toByteArray()
    }
}
