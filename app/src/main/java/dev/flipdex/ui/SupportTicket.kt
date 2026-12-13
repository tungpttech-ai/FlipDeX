package dev.flipdex.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.flipdex.BuildConfig
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

enum class SupportCategory(val label: String) {
    DISPLAY("Màn hình"),
    INPUT("Bàn phím / Chuột"),
    COVER("Màn hình phụ"),
    SETUP("Cài đặt / Kết nối"),
    OTHER("Khác"),
}

data class SupportTicket(
    val schema: Int = SCHEMA_VERSION,
    val id: String,
    val category: SupportCategory,
    val message: String,
    val version: Int,
    val sdk: Int,
) {
    init {
        require(schema == SCHEMA_VERSION) { "schema must be $SCHEMA_VERSION" }
        require(isCanonicalUuid(id)) { "id must be a canonical lowercase UUID" }
        require(message.isNotBlank()) { "message must be non-empty" }
        require(message.length <= MAX_MESSAGE_LENGTH) { "message must be at most $MAX_MESSAGE_LENGTH characters" }
        require(version > 0) { "version must be a positive integer" }
        require(sdk >= MIN_SDK) { "sdk must be >= $MIN_SDK" }
    }

    fun toJsonObject(): JSONObject = JSONObject().apply {
        put("schema", schema)
        put("id", id)
        put("category", category.name)
        put("message", message)
        put("version", version)
        put("sdk", sdk)
    }

    fun toJson(indentSpaces: Int = 2): String = toJsonObject().toString(indentSpaces)

    companion object {
        const val SCHEMA_VERSION = 1
        const val MAX_MESSAGE_LENGTH = 500
        const val MIN_SDK = 34

        val EXPECTED_KEYS: Set<String> = setOf("schema", "id", "category", "message", "version", "sdk")

        private val CANONICAL_UUID_REGEX =
            Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

        fun newId(): String = UUID.randomUUID().toString().lowercase(Locale.US)

        fun isCanonicalUuid(value: String): Boolean {
            if (!CANONICAL_UUID_REGEX.matches(value)) return false
            return try {
                UUID.fromString(value).toString() == value
            } catch (_: IllegalArgumentException) {
                false
            }
        }

        fun normalizeMessage(description: String, category: SupportCategory): String {
            val trimmed = description.trim()
            return if (trimmed.isEmpty()) "Yêu cầu hỗ trợ: ${category.label}" else trimmed
        }

        fun create(
            category: SupportCategory,
            description: String = "",
            version: Int = BuildConfig.VERSION_CODE,
            sdk: Int = Build.VERSION.SDK_INT,
            id: String = newId(),
        ): SupportTicket = SupportTicket(
            schema = SCHEMA_VERSION,
            id = id,
            category = category,
            message = normalizeMessage(description, category),
            version = version,
            sdk = sdk,
        )

        fun parseAndValidate(json: String): SupportTicket {
            val obj = JSONObject(json)
            val actualKeys = mutableSetOf<String>()
            val iterator = obj.keys()
            while (iterator.hasNext()) {
                actualKeys.add(iterator.next())
            }
            require(actualKeys == EXPECTED_KEYS) {
                "Expected exact keys $EXPECTED_KEYS, got $actualKeys"
            }

            val schemaVal = obj.opt("schema")
            require(schemaVal is Int && schemaVal == SCHEMA_VERSION) {
                "schema must be integer $SCHEMA_VERSION"
            }

            val idVal = obj.opt("id")
            require(idVal is String && isCanonicalUuid(idVal)) {
                "id must be a canonical lowercase UUID"
            }

            val categoryVal = obj.opt("category")
            require(categoryVal is String) { "category must be a string" }
            val category = SupportCategory.entries.firstOrNull { it.name == categoryVal }
                ?: throw IllegalArgumentException("Unsupported category: $categoryVal")

            val messageVal = obj.opt("message")
            require(messageVal is String) { "message must be a string" }

            val versionVal = obj.opt("version")
            require(versionVal is Int && versionVal > 0) { "version must be a positive integer" }

            val sdkVal = obj.opt("sdk")
            require(sdkVal is Int && sdkVal >= MIN_SDK) { "sdk must be an integer >= $MIN_SDK" }

            return SupportTicket(
                schema = schemaVal,
                id = idVal,
                category = category,
                message = messageVal,
                version = versionVal,
                sdk = sdkVal,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SupportTicketCard() {
    val ctx = LocalContext.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    var ticketId by rememberSaveable { mutableStateOf(SupportTicket.newId()) }
    var category by rememberSaveable { mutableStateOf(SupportCategory.DISPLAY) }
    var description by rememberSaveable { mutableStateOf("") }
    var confirmed by rememberSaveable { mutableStateOf(false) }
    var copiedId by rememberSaveable { mutableStateOf<String?>(null) }

    val ticket = remember(ticketId, category, description) {
        SupportTicket.create(
            category = category,
            description = description,
            version = BuildConfig.VERSION_CODE,
            sdk = Build.VERSION.SDK_INT,
            id = ticketId,
        )
    }
    val ticketJson = remember(ticket) { ticket.toJson() }

    Card(
        colors = CardDefaults.cardColors(containerColor = Panel),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("Hỗ trợ kỹ thuật", fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = Color.White)
                    Text(
                        "Tạo phiếu hỗ trợ ngoại tuyến để sao chép và gửi thủ công. Không kết nối mạng.",
                        fontSize = 12.sp,
                        color = Muted
                    )
                }
                OutlinedButton(
                    onClick = { expanded = !expanded },
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(if (expanded) "Thu gọn" else "Tạo phiếu", fontSize = 12.sp)
                }
            }

            if (expanded) {
                Text("Danh mục", fontWeight = FontWeight.Medium, fontSize = 13.sp, color = Color.White)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SupportCategory.entries.forEach { item ->
                        FilterChip(
                            selected = category == item,
                            onClick = {
                                if (category != item) {
                                    category = item
                                    confirmed = false
                                    copiedId = null
                                }
                            },
                            label = { Text(item.label, fontSize = 12.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = Ink,
                                selectedLabelColor = Color.White
                            )
                        )
                    }
                }

                OutlinedTextField(
                    value = description,
                    onValueChange = { input ->
                        val next = input.take(SupportTicket.MAX_MESSAGE_LENGTH)
                        if (next != description) {
                            description = next
                            confirmed = false
                            copiedId = null
                        }
                    },
                    label = { Text("Mô tả vấn đề (không bắt buộc)", fontSize = 12.sp) },
                    supportingText = {
                        Text(
                            "${description.length}/${SupportTicket.MAX_MESSAGE_LENGTH} ký tự · Để trống sẽ dùng mô tả mặc định theo danh mục",
                            fontSize = 11.sp,
                            color = Muted
                        )
                    },
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = Lavender,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                        focusedLabelColor = Lavender,
                        unfocusedLabelColor = Muted,
                    )
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0x26F59E0B))
                        .padding(10.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.WarningAmber,
                        contentDescription = null,
                        tint = Color(0xFFFBBF24),
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        "Cảnh báo: Không bao giờ nhập mật khẩu, mã OTP, token, khóa API hoặc thông tin bí mật.",
                        fontSize = 12.sp,
                        color = Color(0xFFFDE68A),
                        lineHeight = 16.sp
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(KeySurface)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("Xem trước nội dung sẽ sao chép", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = Color.White)
                    Text(
                        "versionCode: ${ticket.version} · Android SDK: ${ticket.sdk}",
                        fontSize = 12.sp,
                        color = Lavender
                    )
                    Text(
                        text = ticketJson,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = Color.White
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { confirmed = !confirmed }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = confirmed,
                        onCheckedChange = { confirmed = it }
                    )
                    Text(
                        "Tôi đã xem trước nội dung và xác nhận không chứa thông tin bí mật",
                        fontSize = 12.sp,
                        color = Color.White,
                        lineHeight = 16.sp
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        enabled = confirmed,
                        onClick = {
                            val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText("FlipDeX Support Ticket", ticketJson))
                            copiedId = ticket.id
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Sao chép vào bộ nhớ tạm", fontSize = 13.sp)
                    }
                    OutlinedButton(
                        onClick = {
                            ticketId = SupportTicket.newId()
                            confirmed = false
                            copiedId = null
                        },
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("Mã mới", fontSize = 12.sp)
                    }
                }

                copiedId?.let { id ->
                    Text(
                        "Đã sao chép phiếu hỗ trợ (${id.take(8)}…). Chưa có dữ liệu nào được gửi qua mạng.",
                        fontSize = 12.sp,
                        color = Color(0xFF86EFAC)
                    )
                }
            }
        }
    }
}
