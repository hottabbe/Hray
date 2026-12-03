package dev.xrayvpn

import android.content.Intent
import android.view.View
import androidx.compose.ui.platform.ComposeView
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposeLaunchInstrumentedTest {
    @Test
    fun launcherCreatesNativeComposeContent() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val launcher = runner.startActivitySync(
            Intent(runner.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        try {
            runner.waitForIdleSync()
            runner.runOnMainSync {
                val root = launcher.findViewById<View>(android.R.id.content)
                assertTrue(root is android.view.ViewGroup && root.getChildAt(0) is ComposeView)
                val view = (root as android.view.ViewGroup).getChildAt(0) as ComposeView
                assertTrue(view.isAttachedToWindow && view.hasComposition)
            }
        } finally {
            runner.runOnMainSync { launcher.finish() }
        }
    }
}
