package com.arengineering.aegis

import android.Manifest
import android.content.Context
import android.content.Intent
import android.graphics.Point
import android.provider.Settings
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.arengineering.aegis.android.AegisService
import com.arengineering.aegis.android.AppSettings
import com.arengineering.aegis.android.MainActivity
import com.arengineering.aegis.android.MemoryStore
import com.arengineering.aegis.core.FakeSpeechInput
import com.arengineering.aegis.core.FakeSpeechOutput
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Virtualised voice environment: the dedicated testing-agent lane.
 *
 * Runs the real app + real foreground service + real overlay window on
 * an emulator, but with speech fully mocked: [FakeSpeechInput] replays
 * synthetic Spanish corpus transcripts and STT errors (no microphone,
 * no real voice, nobody has to talk to the phone), [FakeSpeechOutput]
 * records confirmations instead of speaking. Screenshots land in the
 * app-external `aegis-screenshots/` folder; CI pulls and uploads them
 * as artifacts so a human/agent can eyeball the face states afterwards.
 *
 * Scenario: ambient speech must NOT activate or be stored; a wake-prefix
 * command must be stored, confirmed and show the overlay face; the face
 * must be draggable and persist its snapped corner position.
 */
@RunWith(AndroidJUnit4::class)
class VirtualizedVoiceEnvTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val device: UiDevice =
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val fakeInput = FakeSpeechInput()
    private val fakeOutput = FakeSpeechOutput()

    @Before fun installFakesAndGrants() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
            .forEach {
                instrumentation.uiAutomation.grantRuntimePermission(context.packageName, it)
            }
        // Overlay grant via appops (the settings UI cannot be driven
        // reliably); this is the emulator-only equivalent of the user
        // toggling "display over other apps".
        shell("appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow")
        shell("cmd appops set --uid ${context.packageName} SYSTEM_ALERT_WINDOW allow")
        AegisService.speechInputOverride = fakeInput
        AegisService.speechOutputOverride = fakeOutput
    }

    @After fun clearFakesAndStop() {
        runCatching {
            context.stopService(Intent(context, AegisService::class.java))
        }
        AegisService.speechInputOverride = null
        AegisService.speechOutputOverride = null
    }

    @Test fun ambientIgnoredWakeCommandStoredOverlayDraggable() {
        assertTrue(
            "overlay permission not granted on emulator",
            waitUntil(5_000) { Settings.canDrawOverlays(context) },
        )
        val marker = "virtual${System.currentTimeMillis() % 100_000}"
        val ambientMarker = "ambiente$marker"
        fakeInput.enqueueTranscript("apunta que falta $ambientMarker en la cocina")
        fakeInput.enqueueTranscript("aegis, recuerda que el coche $marker está en el nivel 2")
        fakeInput.enqueueError(11) // server disconnected: retry, never crash
        fakeInput.enqueueError(7) // no match: silent room

        ActivityScenario.launch<MainActivity>(Intent(ApplicationProvider.getApplicationContext(), MainActivity::class.java).putExtra(MainActivity.EXTRA_SETTINGS, true)).use {
            onView(withId(R.id.aegis_avatar)).perform(scrollTo())
            screenshot("01-in-app-avatar-idle")

            onView(withId(R.id.aegis_burst_loop)).perform(scrollTo(), click())

            // Wake command stored + confirmed; ambient never stored.
            val stored = waitUntil(20_000) {
                MemoryStore(context).recentMemory()
                    .any { it.text.contains(marker) && !it.text.contains(ambientMarker) }
            }
            assertTrue("wake-prefix command was not stored", stored)
            assertTrue(
                "ambient speech must never be stored as a note",
                MemoryStore(context).recentMemory().none { it.text.contains(ambientMarker) },
            )
            assertTrue(
                "spoken confirmation not recorded by fake TTS: ${fakeOutput.spoken}",
                fakeOutput.spoken.any { it.contains("Guardado") },
            )

            // Overlay face visible over the app, mode in its description.
            val overlay = device.wait(
                Until.findObject(By.descContains("AEGIS avatar overlay")),
                10_000,
            )
            assertNotNull("overlay avatar not visible after wake command", overlay)
            screenshot("02-overlay-after-wake-command")

            // Drag the face to the left-middle; it must snap to an edge
            // and persist the corner for the next invocation.
            val bounds = overlay!!.visibleBounds
            val from = Point(bounds.centerX(), bounds.centerY())
            val to = Point(bounds.width() / 2 + 8, device.displayHeight / 2)
            overlay.drag(to, 800)
            assertTrue(
                "avatar position was not persisted after drag",
                waitUntil(5_000) { AppSettings(context).loadAvatarPosition() != null },
            )
            val persisted = AppSettings(context).loadAvatarPosition()!!
            val marginPx = (16 * context.resources.displayMetrics.density).toInt()
            assertTrue(
                "dragged avatar did not snap to an edge: $persisted (from $from)",
                persisted.x <= marginPx + 4 ||
                    persisted.x >= device.displayWidth - bounds.width() - marginPx - 4,
            )
            screenshot("03-overlay-dragged-to-corner")

            onView(withId(R.id.aegis_stop)).perform(scrollTo(), click())
        }
    }

    /**
     * Regression for "voice jumps constantly / weird things": a
     * partial storm, a search read-back whose echo is a clear command
     * ("recuerda comprar pilas..."), then errors 11/7. The echo must
     * not re-store itself, the loop must survive the errors exactly
     * once (no multiplied loops), and a later real command must land.
     */
    @Test fun ttsEchoPartialStormAndErrorsDoNotRetrigger() {
        val marker = "eco${System.currentTimeMillis() % 100_000}"
        val pilas = "pilas$marker"
        // Stored text deliberately starts with a clear command verb,
        // so the search read-back echo would re-trigger without
        // session echo suppression + mic muting while speaking.
        repeat(5) { fakeInput.enqueuePartial("aegis, recuerda recuerda comprar $pilas") }
        fakeInput.enqueueTranscript("aegis, recuerda recuerda comprar $pilas")
        fakeInput.enqueueTranscript("aegis, busca $pilas")
        fakeInput.enqueueTranscript("recuerda comprar $pilas") // TTS echo
        fakeInput.enqueueError(11) // server disconnected: quick retry
        fakeInput.enqueueError(7) // no match: backoff, loop survives
        fakeInput.enqueueTranscript("aegis, recuerda segundo$marker")

        ActivityScenario.launch<MainActivity>(Intent(ApplicationProvider.getApplicationContext(), MainActivity::class.java).putExtra(MainActivity.EXTRA_SETTINGS, true)).use {
            onView(withId(R.id.aegis_burst_loop)).perform(scrollTo(), click())

            val landed = waitUntil(30_000) {
                MemoryStore(context).allMemory()
                    .any { it.text.contains("segundo$marker") }
            }
            assertTrue("command after echo/errors was not stored", landed)
            assertEquals(
                "TTS echo re-stored itself",
                1,
                MemoryStore(context).allMemory().count { it.text.contains(pilas) },
            )
            assertEquals(
                "search read-back spoken more than once: ${fakeOutput.spoken}",
                1,
                fakeOutput.spoken.count { it.contains(pilas) },
            )
            screenshot("04-after-echo-partials-errors")
            onView(withId(R.id.aegis_stop)).perform(scrollTo(), click())
        }
    }

    private fun screenshot(name: String) {
        runCatching {
            val dir = File(context.getExternalFilesDir(null), "aegis-screenshots")
            dir.mkdirs()
            device.takeScreenshot(File(dir, "$name.png"))
        }
    }

    private fun shell(command: String) {
        runCatching {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .executeShellCommand(command).close()
        }
    }

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (runCatching { condition() }.getOrDefault(false)) return true
            Thread.sleep(250)
        }
        return runCatching { condition() }.getOrDefault(false)
    }
}
