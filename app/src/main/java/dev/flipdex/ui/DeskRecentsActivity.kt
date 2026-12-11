package dev.flipdex.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import dev.flipdex.desk.DeskController

class DeskRecentsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val windows = mutableStateOf(DeskController.windows().filter { it.pkg != packageName })
        setContent {
            val none = remember { MutableInteractionSource() }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xCC000000))
                    .clickable(none, null) { finish() },
                contentAlignment = Alignment.Center
            ) {
                if (windows.value.isEmpty()) {
                    Text("Không có cửa sổ nào đang mở trên DeX", color = Color.White, fontSize = 18.sp)
                } else {
                    Row(
                        modifier = Modifier
                            .horizontalScroll(rememberScrollState())
                            .padding(32.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        windows.value.forEach { w ->
                            val label = remember(w.pkg) {
                                runCatching {
                                    packageManager.getApplicationLabel(packageManager.getApplicationInfo(w.pkg, 0)).toString()
                                }.getOrDefault(w.pkg)
                            }
                            val icon = remember(w.pkg) {
                                runCatching {
                                    packageManager.getApplicationIcon(w.pkg).toBitmap(96, 96).asImageBitmap()
                                }.getOrNull()
                            }
                            Box(
                                modifier = Modifier
                                    .size(170.dp)
                                    .background(Color(0xFF232730), RoundedCornerShape(18.dp))
                                    .clickable {
                                        DeskController.showTask(w.task)
                                        finish()
                                    }
                                    .padding(12.dp)
                            ) {
                                Column(
                                    modifier = Modifier.align(Alignment.Center),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    if (icon != null) {
                                        Image(bitmap = icon, contentDescription = label, modifier = Modifier.size(56.dp))
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    Text(
                                        text = label,
                                        color = Color.White,
                                        fontSize = 14.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        textAlign = TextAlign.Center
                                    )
                                    if (!w.visible) {
                                        Spacer(Modifier.height(4.dp))
                                        Text("Đang thu nhỏ", color = Color(0xFF9EA7B8), fontSize = 11.sp)
                                    }
                                }
                                Text(
                                    text = "×",
                                    color = Color.White,
                                    fontSize = 18.sp,
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .background(Color(0x33FFFFFF), CircleShape)
                                        .clickable {
                                            DeskController.closeTask(w.task)
                                            windows.value = windows.value - w
                                        }
                                        .padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        finish()
    }
}
