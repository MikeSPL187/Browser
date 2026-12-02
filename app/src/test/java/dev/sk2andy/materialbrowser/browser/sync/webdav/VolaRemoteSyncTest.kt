/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.sk2andy.materialbrowser.browser.sync.webdav

import android.content.Context
import android.content.ContextWrapper
import dev.sk2andy.materialbrowser.browser.BrowserController
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavBookmarkChanges
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavSyncLibrary
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class VolaRemoteSyncTest {
    @After
    fun tearDown() {
        setStaticField(VolaRemoteSync::class.java, "attachedLibrary", null)
        setStaticField(VolaRemoteSync::class.java, "instance", null)
    }

    @Test
    fun `detach only clears matching controller without clobbering a newer one`() {
        val controller1 = allocateStub(BrowserController::class.java)
        val controller2 = allocateStub(BrowserController::class.java)
        val stubContext = allocateStub(StubContext::class.java)

        val library1 = newControllerLibrary(controller1, stubContext)
        setStaticField(VolaRemoteSync::class.java, "attachedLibrary", library1)

        // Detaching a different controller leaves the newer/active library intact.
        VolaRemoteSync.detach(controller2)
        assertSame(library1, getStaticField(VolaRemoteSync::class.java, "attachedLibrary"))

        // Detaching the matching controller clears attachedLibrary.
        VolaRemoteSync.detach(controller1)
        assertNull(getStaticField(VolaRemoteSync::class.java, "attachedLibrary"))
    }

    @Test
    fun `destroyed controller guards reloadFavorites and ControllerLibrary methods`() {
        val controller = allocateStub(BrowserController::class.java)
        setField(controller, "destroyed", true)

        // reloadFavorites() must return immediately when destroyed = true (never touches profileFavorites).
        controller.reloadFavorites()

        val stubContext = allocateStub(StubContext::class.java)
        val library = newControllerLibrary(controller, stubContext)

        assertEquals("", library.currentScope())
        assertNull(library.local("default"))
        assertEquals(
            emptyList<Any>(),
            library.apply(
                "default",
                WebDavBookmarkChanges(add = emptyList(), remove = emptyList(), update = emptyList()),
            ),
        )
        assertNotNull(library)
    }

    private open class StubContext : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
    }

    private companion object {
        fun <T> allocateStub(clazz: Class<T>): T {
            val unsafeClass = Class.forName("sun.misc.Unsafe")
            val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
            val unsafe = field.get(null)
            val allocate = unsafeClass.getMethod("allocateInstance", Class::class.java)
            @Suppress("UNCHECKED_CAST")
            return allocate.invoke(unsafe, clazz) as T
        }

        fun setField(target: Any, name: String, value: Any?) {
            val field = target.javaClass.getDeclaredField(name)
            field.isAccessible = true
            field.set(target, value)
        }

        fun setStaticField(clazz: Class<*>, name: String, value: Any?) {
            val field = clazz.getDeclaredField(name)
            field.isAccessible = true
            field.set(null, value)
        }

        fun getStaticField(clazz: Class<*>, name: String): Any? {
            val field = clazz.getDeclaredField(name)
            field.isAccessible = true
            return field.get(null)
        }

        fun newControllerLibrary(controller: BrowserController, context: Context): WebDavSyncLibrary {
            val innerClass = VolaRemoteSync::class.java.declaredClasses.first {
                it.simpleName == "ControllerLibrary"
            }
            val ctor = innerClass.getDeclaredConstructor(BrowserController::class.java, Context::class.java)
            ctor.isAccessible = true
            return ctor.newInstance(controller, context) as WebDavSyncLibrary
        }
    }
}
