package dev.flipdex.ui

import dev.flipdex.desk.DeskState
import dev.flipdex.desk.RecoveryFailureReason
import dev.flipdex.desk.RecoveryStatus
import dev.flipdex.desk.SessionRecoveryState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupGuidanceTest {

    @Test
    fun shizukuNotRunningSelectsFirstStepWithoutAdbGuidance() {
        val state = DeskState(
            shizukuRunning = false,
            shizukuAllowed = false,
            overlayAllowed = false,
            accessibilityReady = false,
            monitorId = -1,
        )

        val guidance = resolveSetupGuidance(state)

        assertEquals(SetupStep.SHIZUKU_NOT_RUNNING, guidance.step)
        assertEquals(1, guidance.stepIndex)
        assertEquals(3, guidance.totalSteps)
        assertFalse(guidance.isReady)
        assertEquals(SetupAction.REFRESH, guidance.primaryAction?.action)
        assertNull(guidance.secondaryAction)
        assertFalse(guidance.title.contains("ADB", ignoreCase = true))
        assertFalse(guidance.description.contains("ADB", ignoreCase = true))
        assertFalse(isReadinessSatisfied(state))
    }

    @Test
    fun shizukuRunningWithoutPermissionRequestsPermission() {
        val state = DeskState(
            shizukuRunning = true,
            shizukuAllowed = false,
            overlayAllowed = true,
            monitorId = 2,
        )

        val guidance = resolveSetupGuidance(state)

        assertEquals(SetupStep.SHIZUKU_PERMISSION, guidance.step)
        assertEquals(1, guidance.stepIndex)
        assertEquals(SetupAction.REQUEST_SHIZUKU, guidance.primaryAction?.action)
        assertNull(guidance.secondaryAction)
        assertFalse(isReadinessSatisfied(state))
    }

    @Test
    fun shizukuAllowedWithoutOverlayOrAccessibilityRequestsEitherDisplayPermission() {
        val state = DeskState(
            shizukuRunning = true,
            shizukuAllowed = true,
            overlayAllowed = false,
            accessibilityReady = false,
            monitorId = 2,
        )

        val guidance = resolveSetupGuidance(state)

        assertEquals(SetupStep.DISPLAY_PERMISSION, guidance.step)
        assertEquals(2, guidance.stepIndex)
        assertEquals(SetupAction.OPEN_OVERLAY, guidance.primaryAction?.action)
        assertEquals(SetupAction.OPEN_ACCESSIBILITY, guidance.secondaryAction?.action)
        assertFalse(isReadinessSatisfied(state))
    }

    @Test
    fun overlayAloneSatisfiesDisplayPermissionAndMovesToHdmi() {
        val state = DeskState(
            shizukuRunning = true,
            shizukuAllowed = true,
            overlayAllowed = true,
            accessibilityReady = false,
            monitorId = -1,
        )

        val guidance = resolveSetupGuidance(state)

        assertEquals(SetupStep.CONNECT_HDMI, guidance.step)
        assertEquals(3, guidance.stepIndex)
        assertEquals(SetupAction.REFRESH, guidance.primaryAction?.action)
        assertNull(guidance.secondaryAction)
        assertFalse(isReadinessSatisfied(state))
    }

    @Test
    fun accessibilityAloneSatisfiesDisplayPermissionAndMovesToHdmi() {
        val state = DeskState(
            shizukuRunning = true,
            shizukuAllowed = true,
            overlayAllowed = false,
            accessibilityReady = true,
            monitorId = -1,
        )

        val guidance = resolveSetupGuidance(state)

        assertEquals(SetupStep.CONNECT_HDMI, guidance.step)
        assertEquals(3, guidance.stepIndex)
        assertEquals(SetupAction.REFRESH, guidance.primaryAction?.action)
        assertFalse(isReadinessSatisfied(state))
    }

    @Test
    fun readyWhenOverlayAndHdmiPresentWithoutAccessibility() {
        val state = DeskState(
            shizukuRunning = true,
            shizukuAllowed = true,
            overlayAllowed = true,
            accessibilityReady = false,
            monitorId = 3,
            running = false,
        )

        val guidance = resolveSetupGuidance(state)

        assertEquals(SetupStep.READY, guidance.step)
        assertTrue(guidance.isReady)
        assertTrue(isReadinessSatisfied(state))
        assertNull(guidance.primaryAction)
        assertNull(guidance.secondaryAction)
    }

    @Test
    fun readyWhenAccessibilityAndHdmiPresentWithoutOverlay() {
        val state = DeskState(
            shizukuRunning = true,
            shizukuAllowed = true,
            overlayAllowed = false,
            accessibilityReady = true,
            monitorId = 4,
            running = false,
        )

        val guidance = resolveSetupGuidance(state)

        assertEquals(SetupStep.READY, guidance.step)
        assertTrue(guidance.isReady)
        assertTrue(isReadinessSatisfied(state))
        assertNull(guidance.primaryAction)
        assertNull(guidance.secondaryAction)
    }

    @Test
    fun runningStateReportsActiveReadyGuidance() {
        val state = DeskState(
            shizukuRunning = true,
            shizukuAllowed = true,
            overlayAllowed = true,
            monitorId = 2,
            running = true,
        )

        val guidance = resolveSetupGuidance(state)

        assertEquals(SetupStep.READY, guidance.step)
        assertTrue(guidance.isReady)
        assertTrue(guidance.title.contains("đang chạy"))
        assertNull(guidance.primaryAction)
    }

    @Test
    fun idleCleanRecoveryReturnsNull() {
        val state = DeskState(recovery = SessionRecoveryState())
        assertNull(resolveRecoveryGuidance(state))
    }

    @Test
    fun pendingRetryWhenIdleAndCanRetryShowsRetryAction() {
        val state = DeskState(
            running = false,
            recovery = SessionRecoveryState(
                status = RecoveryStatus.PENDING_RETRY,
                hasPendingRecovery = true,
                pendingItemsCount = 2,
                failureReason = RecoveryFailureReason.HELPER_UNAVAILABLE,
                lastErrorMessage = "Dịch vụ Shizuku bị ngắt; giữ lại nhật ký để thử khôi phục lại.",
                canRetry = true,
            ),
        )

        val recovery = resolveRecoveryGuidance(state)

        assertNotNull(recovery)
        assertTrue(recovery!!.isError)
        assertTrue(recovery.showRetry)
        assertTrue(recovery.description.contains("2 mục chờ"))
        assertTrue(recovery.description.contains("Shizuku"))
    }

    @Test
    fun pendingRetryWhenRunningHidesRetryAction() {
        val state = DeskState(
            running = true,
            recovery = SessionRecoveryState(
                status = RecoveryStatus.PENDING_RETRY,
                hasPendingRecovery = true,
                pendingItemsCount = 1,
                failureReason = RecoveryFailureReason.TIMEOUT,
                canRetry = true,
            ),
        )

        val recovery = resolveRecoveryGuidance(state)

        assertNotNull(recovery)
        assertTrue(recovery!!.isError)
        assertFalse(recovery.showRetry)
    }

    @Test
    fun pendingRetryWhenCanRetryFalseHidesRetryAction() {
        val state = DeskState(
            running = false,
            recovery = SessionRecoveryState(
                status = RecoveryStatus.PENDING_RETRY,
                hasPendingRecovery = true,
                pendingItemsCount = 1,
                failureReason = RecoveryFailureReason.PERMISSION_LOST,
                canRetry = false,
            ),
        )

        val recovery = resolveRecoveryGuidance(state)

        assertNotNull(recovery)
        assertTrue(recovery!!.isError)
        assertFalse(recovery.showRetry)
    }

    @Test
    fun corruptJournalFailedStateShowsErrorWithoutRetry() {
        val state = DeskState(
            running = false,
            recovery = SessionRecoveryState(
                status = RecoveryStatus.FAILED,
                hasPendingRecovery = true,
                pendingItemsCount = 0,
                failureReason = RecoveryFailureReason.JOURNAL_CORRUPT,
                lastErrorMessage = "Nhật ký khôi phục bị hỏng; không thể tự động hoàn tác.",
                canRetry = false,
            ),
        )

        val recovery = resolveRecoveryGuidance(state)

        assertNotNull(recovery)
        assertTrue(recovery!!.isError)
        assertFalse(recovery.showRetry)
        assertTrue(recovery.description.contains("bị hỏng"))
    }

    @Test
    fun recoveringAndApplyingStatesShowProgressWithoutRetry() {
        val recovering = resolveRecoveryGuidance(
            DeskState(
                recovery = SessionRecoveryState(
                    status = RecoveryStatus.RECOVERING,
                    hasPendingRecovery = true,
                    pendingItemsCount = 3,
                    canRetry = false,
                )
            )
        )
        assertNotNull(recovering)
        assertFalse(recovering!!.isError)
        assertFalse(recovering.showRetry)
        assertTrue(recovering.description.contains("3 mục"))

        val applying = resolveRecoveryGuidance(
            DeskState(
                recovery = SessionRecoveryState(
                    status = RecoveryStatus.APPLYING,
                    canRetry = false,
                )
            )
        )
        assertNotNull(applying)
        assertFalse(applying!!.isError)
        assertFalse(applying.showRetry)
    }
}
