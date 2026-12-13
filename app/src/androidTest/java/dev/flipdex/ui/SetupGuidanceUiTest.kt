package dev.flipdex.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.flipdex.desk.DeskState
import dev.flipdex.desk.RecoveryFailureReason
import dev.flipdex.desk.RecoveryStatus
import dev.flipdex.desk.SessionRecoveryState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SetupGuidanceUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class FakeLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle
            get() = registry
    }

    @Test
    fun shizukuNotRunning_showsGuidanceAndInvokesRefresh() {
        var refreshCalls = 0
        composeRule.setContent {
            MaterialTheme {
                ReadinessCard(
                    state = DeskState(shizukuRunning = false, shizukuAllowed = false),
                    onRequestShizuku = {},
                    onOpenOverlay = {},
                    onOpenAccessibility = {},
                    onRefresh = { refreshCalls++ },
                )
            }
        }

        composeRule.onNodeWithText("Bước 1/3 · Khởi chạy Shizuku").assertIsDisplayed()
        composeRule.onNodeWithTag("setup_primary_action").performClick()
        assertEquals(1, refreshCalls)
    }

    @Test
    fun shizukuRunningWithoutPermission_invokesRequestShizuku() {
        var requestCalls = 0
        composeRule.setContent {
            MaterialTheme {
                ReadinessCard(
                    state = DeskState(shizukuRunning = true, shizukuAllowed = false),
                    onRequestShizuku = { requestCalls++ },
                    onOpenOverlay = {},
                    onOpenAccessibility = {},
                    onRefresh = {},
                )
            }
        }

        composeRule.onNodeWithText("Bước 1/3 · Cấp quyền Shizuku").assertIsDisplayed()
        composeRule.onNodeWithTag("setup_primary_action").performClick()
        assertEquals(1, requestCalls)
    }

    @Test
    fun missingDisplayPermission_invokesOverlayAndAccessibilityCallbacks() {
        var overlayCalls = 0
        var accessibilityCalls = 0
        composeRule.setContent {
            MaterialTheme {
                ReadinessCard(
                    state = DeskState(
                        shizukuRunning = true,
                        shizukuAllowed = true,
                        overlayAllowed = false,
                        accessibilityReady = false,
                    ),
                    onRequestShizuku = {},
                    onOpenOverlay = { overlayCalls++ },
                    onOpenAccessibility = { accessibilityCalls++ },
                    onRefresh = {},
                )
            }
        }

        composeRule.onNodeWithText("Bước 2/3 · Cấp quyền hiển thị").assertIsDisplayed()
        composeRule.onNodeWithTag("setup_primary_action").performClick()
        composeRule.onNodeWithTag("setup_secondary_action").performClick()
        assertEquals(1, overlayCalls)
        assertEquals(1, accessibilityCalls)
    }

    @Test
    fun overlayOnlyWithoutHdmi_movesDirectlyToHdmiStep() {
        var refreshCalls = 0
        composeRule.setContent {
            MaterialTheme {
                ReadinessCard(
                    state = DeskState(
                        shizukuRunning = true,
                        shizukuAllowed = true,
                        overlayAllowed = true,
                        accessibilityReady = false,
                        monitorId = -1,
                    ),
                    onRequestShizuku = {},
                    onOpenOverlay = {},
                    onOpenAccessibility = {},
                    onRefresh = { refreshCalls++ },
                )
            }
        }

        composeRule.onNodeWithText("Bước 3/3 · Kết nối màn hình ngoài").assertIsDisplayed()
        composeRule.onNodeWithTag("setup_primary_action").performClick()
        assertEquals(1, refreshCalls)
    }

    @Test
    fun accessibilityOnlyWithHdmi_showsReadyState() {
        composeRule.setContent {
            MaterialTheme {
                ReadinessCard(
                    state = DeskState(
                        shizukuRunning = true,
                        shizukuAllowed = true,
                        overlayAllowed = false,
                        accessibilityReady = true,
                        monitorId = 2,
                        monitorName = "HDMI-1",
                        monitorWidth = 1920,
                        monitorHeight = 1080,
                    ),
                    onRequestShizuku = {},
                    onOpenOverlay = {},
                    onOpenAccessibility = {},
                    onRefresh = {},
                )
            }
        }

        composeRule.onNodeWithText("Đã sẵn sàng bật DeX").assertIsDisplayed()
        composeRule.onNodeWithTag("setup_primary_action").assertDoesNotExist()
        composeRule.onNodeWithTag("recovery_guidance_box").assertDoesNotExist()
    }

    @Test
    fun pendingRecoveryWhenIdleCanRetry_showsRetryButtonAndInvokesCallback() {
        var retryCalls = 0
        composeRule.setContent {
            MaterialTheme {
                ReadinessCard(
                    state = DeskState(
                        running = false,
                        shizukuRunning = true,
                        shizukuAllowed = true,
                        overlayAllowed = true,
                        monitorId = 2,
                        recovery = SessionRecoveryState(
                            status = RecoveryStatus.PENDING_RETRY,
                            hasPendingRecovery = true,
                            pendingItemsCount = 2,
                            failureReason = RecoveryFailureReason.HELPER_UNAVAILABLE,
                            lastErrorMessage = "Dịch vụ Shizuku bị ngắt; giữ lại nhật ký để thử khôi phục lại.",
                            canRetry = true,
                        ),
                    ),
                    onRequestShizuku = {},
                    onOpenOverlay = {},
                    onOpenAccessibility = {},
                    onRefresh = {},
                    onRetryRecovery = { retryCalls++ },
                )
            }
        }

        composeRule.onNodeWithTag("recovery_guidance_box").assertIsDisplayed()
        composeRule.onNodeWithTag("recovery_retry_button").assertIsDisplayed().performClick()
        assertEquals(1, retryCalls)
    }

    @Test
    fun pendingRecoveryWhenRunning_hidesRetryButton() {
        composeRule.setContent {
            MaterialTheme {
                ReadinessCard(
                    state = DeskState(
                        running = true,
                        shizukuRunning = true,
                        shizukuAllowed = true,
                        overlayAllowed = true,
                        monitorId = 2,
                        recovery = SessionRecoveryState(
                            status = RecoveryStatus.PENDING_RETRY,
                            hasPendingRecovery = true,
                            pendingItemsCount = 1,
                            failureReason = RecoveryFailureReason.TIMEOUT,
                            canRetry = true,
                        ),
                    ),
                    onRequestShizuku = {},
                    onOpenOverlay = {},
                    onOpenAccessibility = {},
                    onRefresh = {},
                )
            }
        }

        composeRule.onNodeWithTag("recovery_guidance_box").assertIsDisplayed()
        composeRule.onNodeWithTag("recovery_retry_button").assertDoesNotExist()
    }

    @Test
    fun returningFromSettingsOnResume_triggersRefreshAndUpdatesState() {
        var currentState by mutableStateOf(
            DeskState(
                shizukuRunning = true,
                shizukuAllowed = true,
                overlayAllowed = false,
                accessibilityReady = false,
                monitorId = 2,
                monitorName = "HDMI-1",
                monitorWidth = 1920,
                monitorHeight = 1080,
            )
        )
        var refreshCount = 0
        lateinit var owner: FakeLifecycleOwner
        composeRule.runOnUiThread {
            owner = FakeLifecycleOwner()
            owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }

        composeRule.setContent {
            MaterialTheme {
                ReadinessCard(
                    state = currentState,
                    onRequestShizuku = {},
                    onOpenOverlay = {},
                    onOpenAccessibility = {},
                    onRefresh = {
                        refreshCount++
                        currentState = currentState.copy(overlayAllowed = true)
                    },
                    lifecycleOwner = owner,
                )
            }
        }

        composeRule.onNodeWithText("Bước 2/3 · Cấp quyền hiển thị").assertIsDisplayed()
        assertEquals(0, refreshCount)

        composeRule.runOnUiThread {
            owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }

        composeRule.waitForIdle()
        assertEquals(1, refreshCount)
        composeRule.onNodeWithText("Đã sẵn sàng bật DeX").assertIsDisplayed()
    }
}
