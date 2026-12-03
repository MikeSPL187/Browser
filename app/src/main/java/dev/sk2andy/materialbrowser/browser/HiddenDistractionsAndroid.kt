package dev.sk2andy.materialbrowser.browser

import android.content.Context
import android.os.Handler
import dev.sk2andy.materialbrowser.data.HiddenDistractionsStore
import java.util.concurrent.atomic.AtomicBoolean

/** The lists in the app's preferences, read and written on one storage lane off [handler]'s. */
internal fun androidHiddenDistractionsController(
    context: Context,
    handler: Handler,
    pageFor: (tabId: String) -> PageDistractionsPort?,
    onChanged: () -> Unit,
): HiddenDistractionsController {
    val closed = AtomicBoolean(false)
    val storeLane = BrowserDispatchers.asExecutor(BrowserDispatchers.singleLane())
    return HiddenDistractionsController(
        storage = HiddenDistractionsStore(context),
        host = object : HiddenDistractionsController.Host {
            override fun runInBackground(task: () -> Unit) {
                if (closed.get()) return
                storeLane.execute(task)
            }

            override fun post(action: () -> Unit) {
                if (closed.get()) return
                handler.post {
                    if (!closed.get()) action()
                }
            }

            override fun close() {
                closed.set(true)
            }
        },
        pageFor = pageFor,
        onChanged = onChanged,
    )
}
