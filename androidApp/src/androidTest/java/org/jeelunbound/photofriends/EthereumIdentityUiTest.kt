package org.jeelunbound.photofriends

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import androidx.test.uiautomator.UiScrollable
import androidx.test.uiautomator.UiSelector
import org.jeelunbound.photofriends.ethereum.EthereumIdentityStore
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EthereumIdentityUiTest {
    @Test fun walletRequestAndCancellationNeverInventAVerifiedWallet() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val store = EthereumIdentityStore(context)
        val device = UiDevice.getInstance(instrumentation)
        store.clear()
        try {
            ActivityScenario.launch(EthereumIdentityActivity::class.java).use { scenario ->
                fun reveal(id: String) {
                    UiScrollable(UiSelector().className("android.widget.ScrollView"))
                        .scrollIntoView(UiSelector().resourceId(context.packageName + ":id/" + id))
                }
                reveal("eth_address")
                val input = requireNotNull(device.wait(Until.findObject(By.res(context.packageName, "eth_address").enabled(true)), 5000))
                input.text = "0x1111111111111111111111111111111111111111"
                scenario.onActivity { it.findViewById<android.widget.Button>(R.id.eth_prepare).performClick() }
                reveal("eth_export")
                assertTrue(device.wait(Until.hasObject(By.text("Export signing request")), 10000))
                assertFalse(device.hasObject(By.text("Wallet linked on this phone")))
                scenario.recreate()
                reveal("eth_export")
                assertTrue(device.wait(Until.hasObject(By.text("Export signing request")), 10000))
                assertNotNull(store.pending())
                assertTrue(device.takeScreenshot(File(context.cacheDir, "ethereum-signature-request.png")))
                scenario.onActivity { it.findViewById<android.widget.Button>(R.id.eth_cancel).performClick() }
                reveal("eth_address")
                assertTrue(device.wait(Until.hasObject(By.res(context.packageName, "eth_address").enabled(true)), 5000))
                assertNull(store.pending())
                assertFalse(store.read().has("verified"))
            }
        } finally { store.clear() }
    }
}
