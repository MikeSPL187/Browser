/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.sk2andy.materialbrowser.browser.actions

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** Structural contracts for [ExternalDownloadManager] non-Activity launch safety. */
class ExternalDownloadManagerContractTest {
    @Test
    fun `launch adds FLAG_ACTIVITY_NEW_TASK whenever context is not an Activity`() {
        val managerSource = source(
            "app/src/main/java/dev/sk2andy/materialbrowser/browser/actions/ExternalDownloadManager.kt",
        )
        val launchBody = managerSource.substringAfter("fun launch(")
            .substringBefore("fun createIntent(")

        assertTrue(launchBody.contains("if (context !is Activity)"))
        assertTrue(launchBody.contains("intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)"))

        val newTaskIndex = launchBody.indexOf("Intent.FLAG_ACTIVITY_NEW_TASK")
        val startActivityIndex = launchBody.indexOf("context.startActivity(intent)")
        assertTrue(newTaskIndex in 0 until startActivityIndex)
    }

    @Test
    fun `BrowserController passes applicationContext to DownloadsPermissionsCoordinator and it constructs ExternalDownloadManager`() {
        val controllerSource = source(
            "app/src/main/java/dev/sk2andy/materialbrowser/browser/BrowserController.kt",
        )
        val coordinatorSource = source(
            "app/src/main/java/dev/sk2andy/materialbrowser/browser/coordinators/DownloadsPermissionsCoordinator.kt",
        )
        val downloadsInit = controllerSource
            .substringAfter("downloadsCoordinator = DownloadsPermissionsCoordinator(")
            .substringBefore("host = object : DownloadsPermissionsCoordinator.Host")

        assertTrue(downloadsInit.contains("appContext = activity.applicationContext"))
        assertTrue(coordinatorSource.contains("externalDownloadManager: ExternalDownloadManager = ExternalDownloadManager(appContext)"))
    }

    private fun source(relativePath: String): String {
        val file = repositoryRoot.resolve(relativePath)
        assertTrue("Missing source file: $relativePath", file.isFile)
        return file.readText()
    }

    private val repositoryRoot: File by lazy {
        val workingDirectory = requireNotNull(System.getProperty("user.dir"))
        generateSequence(File(workingDirectory).absoluteFile, File::getParentFile)
            .firstOrNull { candidate -> candidate.resolve("app/build.gradle.kts").isFile }
            ?: error("Could not locate repository root")
    }
}
