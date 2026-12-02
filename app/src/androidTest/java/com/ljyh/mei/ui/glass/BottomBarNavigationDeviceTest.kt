package com.ljyh.mei.ui.glass

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.ljyh.mei.ui.navigation.MeiNavigator
import com.ljyh.mei.ui.navigation.MeiRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exercises the real bar; external route state must never be fed back as a user selection. */
class BottomBarNavigationDeviceTest {
    @Test fun savedLibrarySelectionCannotReplaceTheFirstOpenedDetail() = exercise(true)
    @Test fun externalTabAndCompactStateChangesDoNotNavigate() = exercise(false)

    private fun exercise(hideOverDetail: Boolean) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.uiAutomation.executeShellCommand(
            "am start -W -n ${instrumentation.targetContext.packageName}/androidx.activity.ComponentActivity",
        ).use { descriptor -> ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() } }
        lateinit var activity: ComponentActivity
        instrumentation.runOnMainSync {
            activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<ComponentActivity>().single()
        }
        val selected = mutableStateOf("home")
        val visible = mutableStateOf(true)
        val compact = mutableStateOf(0f)
        val selections = mutableListOf<String>()
        lateinit var navigator: MeiNavigator
        var ready = false
        try {
            instrumentation.runOnMainSync {
                activity.setContent {
                    val stack = rememberNavBackStack(MeiRoute("home"))
                    navigator = remember { MeiNavigator(activity, stack) }
                    MaterialTheme {
                        Box(Modifier.fillMaxSize()) {
                            AnimatedVisibility(
                                visible.value,
                                modifier = Modifier.align(Alignment.BottomCenter),
                                exit = fadeOut(tween(500)),
                            ) {
                                GlassBottomBar(
                                    items = listOf(
                                        GlassTabItem("home", "Home", SfSymbol.MusicNoteList),
                                        GlassTabItem("library", "Library", SfSymbol.MusicNoteList),
                                        GlassTabItem("settings", "Settings", SfSymbol.MusicNoteList),
                                    ),
                                    selectedKey = selected.value,
                                    onSelected = { key ->
                                        selections += key
                                        navigator.navigateTopLevel(key)
                                    },
                                    onExpand = { compact.value = 0f },
                                    compactProgress = compact,
                                    compactSize = 48.dp,
                                    backdrop = rememberLayerBackdrop(),
                                    modifier = Modifier.width(300.dp),
                                )
                            }
                        }
                    }
                    SideEffect { ready = true }
                }
            }
            val deadline = SystemClock.uptimeMillis() + 10_000
            while (SystemClock.uptimeMillis() < deadline) {
                var composed = false
                instrumentation.runOnMainSync { composed = ready }
                if (composed) break
                Thread.sleep(20)
            }
            instrumentation.runOnMainSync { assertTrue("Bar must be composed", ready) }
            // Allow the initial selection observer/effects to start before changing routes.
            Thread.sleep(300)
            instrumentation.runOnMainSync {
                navigator.navigate("playlist/123")
                // MainActivity falls back to the persisted last tab on detail routes.
                selected.value = "library"
                if (hideOverDetail) visible.value = false
            }
            Thread.sleep(800)
            if (!hideOverDetail) {
                instrumentation.runOnMainSync { compact.value = 1f }
                Thread.sleep(300)
                instrumentation.runOnMainSync { selected.value = "settings" }
                Thread.sleep(300)
            }
            instrumentation.runOnMainSync {
                assertEquals(emptyList<String>(), selections)
                assertEquals("playlist/123", navigator.currentRoute)
                assertEquals(2, navigator.backStack.size)
            }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
