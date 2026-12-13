package dev.flipdex.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import dev.flipdex.desk.DeskState
import dev.flipdex.desk.RecoveryFailureReason
import dev.flipdex.desk.RecoveryStatus
import dev.flipdex.desk.SessionRecoveryEngine

enum class SetupStep {
    SHIZUKU_NOT_RUNNING,
    SHIZUKU_PERMISSION,
    DISPLAY_PERMISSION,
    CONNECT_HDMI,
    READY,
}

enum class SetupAction {
    REFRESH,
    REQUEST_SHIZUKU,
    OPEN_OVERLAY,
    OPEN_ACCESSIBILITY,
}

data class SetupGuidanceAction(
    val action: SetupAction,
    val label: String,
)

data class SetupGuidance(
    val step: SetupStep,
    val stepIndex: Int,
    val totalSteps: Int,
    val title: String,
    val description: String,
    val primaryAction: SetupGuidanceAction? = null,
    val secondaryAction: SetupGuidanceAction? = null,
) {
    val isReady: Boolean
        get() = step == SetupStep.READY
}

data class RecoveryGuidance(
    val title: String,
    val description: String,
    val isError: Boolean,
    val showRetry: Boolean,
    val retryLabel: String = "Thử khôi phục lại",
)

fun isReadinessSatisfied(state: DeskState): Boolean =
    state.shizukuAllowed && (state.overlayAllowed || state.accessibilityReady) && state.monitorId >= 0

fun resolveSetupGuidance(state: DeskState): SetupGuidance = when {
    !state.shizukuAllowed && !state.shizukuRunning -> SetupGuidance(
        step = SetupStep.SHIZUKU_NOT_RUNNING,
        stepIndex = 1,
        totalSteps = 3,
        title = "Bước 1/3 · Khởi chạy Shizuku",
        description = "Mở ứng dụng Shizuku và khởi chạy dịch vụ, sau đó quay lại FlipDeX và bấm Kiểm tra lại.",
        primaryAction = SetupGuidanceAction(SetupAction.REFRESH, "Kiểm tra lại"),
    )

    !state.shizukuAllowed -> SetupGuidance(
        step = SetupStep.SHIZUKU_PERMISSION,
        stepIndex = 1,
        totalSteps = 3,
        title = "Bước 1/3 · Cấp quyền Shizuku",
        description = "Shizuku đang chạy. Chạm Cấp quyền Shizuku và chọn Cho phép cho FlipDeX.",
        primaryAction = SetupGuidanceAction(SetupAction.REQUEST_SHIZUKU, "Cấp quyền Shizuku"),
    )

    !state.overlayAllowed && !state.accessibilityReady -> SetupGuidance(
        step = SetupStep.DISPLAY_PERMISSION,
        stepIndex = 2,
        totalSteps = 3,
        title = "Bước 2/3 · Cấp quyền hiển thị",
        description = "Chỉ cần bật một trong hai: Hiển thị trên ứng dụng khác (khuyên dùng) hoặc Trợ năng FlipDeX.",
        primaryAction = SetupGuidanceAction(SetupAction.OPEN_OVERLAY, "Hiển thị trên ứng dụng khác"),
        secondaryAction = SetupGuidanceAction(SetupAction.OPEN_ACCESSIBILITY, "Trợ năng FlipDeX"),
    )

    state.monitorId < 0 -> SetupGuidance(
        step = SetupStep.CONNECT_HDMI,
        stepIndex = 3,
        totalSteps = 3,
        title = "Bước 3/3 · Kết nối màn hình ngoài",
        description = "Cắm cáp HDMI hoặc USB-C tới màn hình ngoài. Nếu chưa tự nhận, bấm Quét lại.",
        primaryAction = SetupGuidanceAction(SetupAction.REFRESH, "Quét lại"),
    )

    else -> SetupGuidance(
        step = SetupStep.READY,
        stepIndex = 3,
        totalSteps = 3,
        title = if (state.running) "FlipDeX đang chạy" else "Đã sẵn sàng bật DeX",
        description = if (state.running) {
            "Đủ điều kiện và phiên DeX đang hoạt động trên màn hình ngoài."
        } else {
            "Tất cả điều kiện đã đạt. Bạn có thể bấm nút nguồn ở thẻ trên để bật DeX."
        },
    )
}

fun resolveRecoveryGuidance(state: DeskState): RecoveryGuidance? {
    val recovery = state.recovery
    val hasError = recovery.failureReason != RecoveryFailureReason.NONE ||
        !recovery.lastErrorMessage.isNullOrBlank()
    if (recovery.status == RecoveryStatus.IDLE && !recovery.hasPendingRecovery && !hasError) {
        return null
    }

    val showRetry = !state.running && recovery.canRetry && recovery.hasPendingRecovery
    val reasonDetail = recovery.lastErrorMessage?.takeIf { it.isNotBlank() }
        ?: SessionRecoveryEngine.messageFor(recovery.failureReason).takeIf { it.isNotBlank() }
    val countSuffix = if (recovery.pendingItemsCount > 0) " (${recovery.pendingItemsCount} mục chờ)" else ""
    val runningNote = if (state.running && recovery.hasPendingRecovery) " Tắt DeX để thử khôi phục lại." else ""

    return when (recovery.status) {
        RecoveryStatus.RECOVERING -> RecoveryGuidance(
            title = "Đang khôi phục thiết lập hệ thống",
            description = if (recovery.pendingItemsCount > 0) {
                "Đang hoàn tác ${recovery.pendingItemsCount} mục về trạng thái trước phiên DeX…"
            } else {
                "Đang hoàn tác thiết lập hệ thống về trạng thái trước phiên DeX…"
            },
            isError = false,
            showRetry = false,
        )

        RecoveryStatus.APPLYING -> RecoveryGuidance(
            title = "Đang áp dụng thiết lập phiên DeX",
            description = "Đang lưu nhật ký khôi phục an toàn trước khi thay đổi thiết lập hệ thống.",
            isError = false,
            showRetry = false,
        )

        RecoveryStatus.PENDING_RETRY -> RecoveryGuidance(
            title = "Cần khôi phục thiết lập phiên trước",
            description = "${reasonDetail ?: "Còn thiết lập hệ thống chưa hoàn tác từ phiên trước."}$countSuffix$runningNote",
            isError = true,
            showRetry = showRetry,
        )

        RecoveryStatus.FAILED -> RecoveryGuidance(
            title = "Khôi phục thiết lập gặp lỗi",
            description = "${reasonDetail ?: "Không thể hoàn tác thiết lập hệ thống."}$countSuffix$runningNote",
            isError = true,
            showRetry = showRetry,
        )

        RecoveryStatus.IDLE -> RecoveryGuidance(
            title = if (recovery.hasPendingRecovery) {
                "Cần khôi phục thiết lập phiên trước"
            } else {
                "Lưu ý khôi phục thiết lập"
            },
            description = "${reasonDetail ?: "Còn thiết lập hệ thống chưa hoàn tác từ phiên trước."}$countSuffix$runningNote",
            isError = true,
            showRetry = showRetry,
        )
    }
}

@Composable
internal fun RefreshOnResumeEffect(
    lifecycleOwner: LifecycleOwner?,
    onResume: () -> Unit,
) {
    if (lifecycleOwner == null) return
    val currentOnResume by rememberUpdatedState(onResume)
    DisposableEffect(lifecycleOwner) {
        var seenPause = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> seenPause = true
                Lifecycle.Event.ON_RESUME -> if (seenPause) {
                    seenPause = false
                    currentOnResume()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReadinessCard(
    state: DeskState,
    onRequestShizuku: () -> Unit,
    onOpenOverlay: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onRefresh: () -> Unit,
    onRetryRecovery: () -> Unit = {},
    lifecycleOwner: LifecycleOwner? = null,
    modifier: Modifier = Modifier,
) {
    RefreshOnResumeEffect(lifecycleOwner = lifecycleOwner, onResume = onRefresh)

    val guidance = resolveSetupGuidance(state)
    val recoveryGuidance = resolveRecoveryGuidance(state)
    val displayPermissionReady = state.overlayAllowed || state.accessibilityReady

    fun dispatch(action: SetupAction) {
        when (action) {
            SetupAction.REFRESH -> onRefresh()
            SetupAction.REQUEST_SHIZUKU -> onRequestShizuku()
            SetupAction.OPEN_OVERLAY -> onOpenOverlay()
            SetupAction.OPEN_ACCESSIBILITY -> onOpenAccessibility()
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = Panel),
        shape = RoundedCornerShape(18.dp),
        modifier = modifier.fillMaxWidth().testTag("readiness_card"),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Trạng thái hệ thống", fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = Color.White)

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (guidance.isReady) Color(0x1F22C55E) else KeySurface)
                    .padding(12.dp)
                    .testTag("setup_guidance_box"),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = guidance.title,
                    color = if (guidance.isReady) Color(0xFF4ADE80) else Lavender,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("setup_guidance_title"),
                )
                Text(
                    text = guidance.description,
                    color = Color.White,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.testTag("setup_guidance_description"),
                )
                if (guidance.primaryAction != null || guidance.secondaryAction != null) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        guidance.primaryAction?.let { primary ->
                            Button(
                                onClick = { dispatch(primary.action) },
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.testTag("setup_primary_action"),
                            ) {
                                Text(primary.label, fontSize = 12.sp)
                            }
                        }
                        guidance.secondaryAction?.let { secondary ->
                            OutlinedButton(
                                onClick = { dispatch(secondary.action) },
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.testTag("setup_secondary_action"),
                            ) {
                                Text(secondary.label, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }

            if (recoveryGuidance != null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (recoveryGuidance.isError) Color(0x26EF4444) else KeySurface)
                        .padding(12.dp)
                        .testTag("recovery_guidance_box"),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = recoveryGuidance.title,
                        color = if (recoveryGuidance.isError) Color(0xFFFCA5A5) else Lavender,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.testTag("recovery_guidance_title"),
                    )
                    Text(
                        text = recoveryGuidance.description,
                        color = Color.White,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        modifier = Modifier.testTag("recovery_guidance_description"),
                    )
                    if (recoveryGuidance.showRetry) {
                        OutlinedButton(
                            onClick = onRetryRecovery,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.testTag("recovery_retry_button"),
                        ) {
                            Text(recoveryGuidance.retryLabel, fontSize = 12.sp)
                        }
                    }
                }
            }

            ReadinessCheckRow(
                title = "Shizuku",
                subtitle = when {
                    state.shizukuAllowed -> "Đã kết nối & được cấp quyền"
                    state.shizukuRunning -> "Đang chạy — cần cấp quyền cho FlipDeX"
                    else -> "Chưa chạy — mở ứng dụng Shizuku để khởi chạy"
                },
                ok = state.shizukuAllowed,
                actionLabel = when {
                    state.shizukuAllowed -> null
                    state.shizukuRunning -> "Cấp quyền"
                    else -> "Kiểm tra lại"
                },
                onAction = if (state.shizukuRunning && !state.shizukuAllowed) onRequestShizuku else onRefresh,
            )

            ReadinessCheckRow(
                title = "Hiển thị trên ứng dụng khác",
                subtitle = when {
                    state.overlayAllowed -> "Đã cấp quyền · Đủ điều kiện hiển thị DeX"
                    state.accessibilityReady -> "Không bắt buộc · Đã đủ điều kiện nhờ Trợ năng FlipDeX"
                    else -> "Khuyên dùng · Cho phép hiển thị DeX không cần Trợ năng"
                },
                ok = displayPermissionReady,
                actionLabel = if (!displayPermissionReady) "Cấp quyền" else null,
                onAction = onOpenOverlay,
            )

            ReadinessCheckRow(
                title = "Trợ năng FlipDeX",
                subtitle = when {
                    state.accessibilityReady -> "Đã bật · Đủ điều kiện hiển thị DeX"
                    state.overlayAllowed -> "Không bắt buộc · Đã đủ điều kiện nhờ quyền hiển thị"
                    else -> "Tùy chọn thay thế nếu không bật quyền hiển thị"
                },
                ok = displayPermissionReady,
                actionLabel = if (state.accessibilityReady || !state.overlayAllowed) "Cài đặt" else null,
                onAction = onOpenAccessibility,
            )

            ReadinessCheckRow(
                title = "Màn hình ngoài (HDMI / USB-C)",
                subtitle = if (state.monitorId >= 0) {
                    "${state.monitorName ?: "External"} • ${state.monitorWidth}×${state.monitorHeight} (Display #${state.monitorId})"
                } else {
                    "Chưa phát hiện màn hình ngoài"
                },
                ok = state.monitorId >= 0,
                actionLabel = "Quét lại",
                onAction = onRefresh,
            )
        }
    }
}

@Composable
private fun ReadinessCheckRow(
    title: String,
    subtitle: String,
    ok: Boolean,
    actionLabel: String?,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f),
        ) {
            Box(
                Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(if (ok) Color(0xFF22C55E) else Color(0xFFF59E0B))
            )
            Spacer(Modifier.width(10.dp))
            Column {
                Text(title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text(subtitle, color = Muted, fontSize = 12.sp)
            }
        }
        if (actionLabel != null) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = actionLabel,
                color = Lavender,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onAction() }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            )
        }
    }
}
