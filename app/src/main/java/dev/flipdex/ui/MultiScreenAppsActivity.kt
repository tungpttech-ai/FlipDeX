package dev.flipdex.ui

import android.content.Intent
import android.os.Bundle
import android.view.Display
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import dev.flipdex.COVER_DISPLAY_ID
import dev.flipdex.desk.DeskController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class AppItem(
    val packageName: String,
    val label: String,
    val icon: ImageBitmap?,
)

class MultiScreenAppsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF4DA3FF),
                    background = Color(0xFF0E1117),
                    surface = Color(0xFF171C26),
                )
            ) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    val state by DeskController.state.collectAsState()
                    var query by remember { mutableStateOf("") }
                    var apps by remember { mutableStateOf<List<AppItem>>(emptyList()) }
                    var toastMsg by remember { mutableStateOf<String?>(null) }

                    LaunchedEffect(Unit) {
                        apps = withContext(Dispatchers.IO) {
                            val pm = packageManager
                            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                            pm.queryIntentActivities(intent, 0)
                                .distinctBy { it.activityInfo.packageName }
                                .filter { it.activityInfo.packageName != packageName }
                                .map { ri ->
                                    val pkg = ri.activityInfo.packageName
                                    val lbl = ri.loadLabel(pm).toString()
                                    val bmp = runCatching { ri.loadIcon(pm).toBitmap(84, 84).asImageBitmap() }.getOrNull()
                                    AppItem(pkg, lbl, bmp)
                                }
                                .sortedBy { it.label.lowercase() }
                        }
                    }

                    val filtered = remember(apps, query) {
                        if (query.isBlank()) apps
                        else apps.filter {
                            it.label.contains(query, ignoreCase = true) ||
                                it.packageName.contains(query, ignoreCase = true)
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                            .navigationBarsPadding()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column {
                                Text("Mở toàn bộ App (3 Màn hình)", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                Text(
                                    toastMsg ?: "Chọn màn hình đích cho từng ứng dụng (${apps.size} app)",
                                    fontSize = 12.sp,
                                    color = Color(0xFF9EA7B8)
                                )
                            }
                            Text(
                                "Đóng",
                                color = Color(0xFF4DA3FF),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { finish() }
                                    .padding(8.dp)
                            )
                        }

                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            placeholder = { Text("Tìm ứng dụng...", color = Color(0xFF8B95A8)) },
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White,
                                focusedBorderColor = Color(0xFF4DA3FF),
                                unfocusedBorderColor = Color(0xFF2B3548),
                            ),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        )

                        LazyColumn(
                            contentPadding = PaddingValues(bottom = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            items(filtered, key = { it.packageName }) { app ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(Color(0xFF171C26))
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (app.icon != null) {
                                        Image(bitmap = app.icon, contentDescription = app.label, modifier = Modifier.size(40.dp))
                                    } else {
                                        Box(Modifier.size(40.dp).background(Color(0x33FFFFFF), RoundedCornerShape(10.dp)))
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            app.label,
                                            color = Color.White,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            app.packageName,
                                            color = Color(0xFF7B8598),
                                            fontSize = 10.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Spacer(Modifier.width(6.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                        if (state.virtualDisplayId >= 0) {
                                            TargetPill("DeX", Color(0xFF28559A)) {
                                                DeskController.launchAppOnDisplay(
                                                    this@MultiScreenAppsActivity,
                                                    app.packageName,
                                                    state.virtualDisplayId,
                                                    freeform = true
                                                )
                                                toastMsg = "Đã mở ${app.label} trên DeX"
                                            }
                                        }
                                        TargetPill("Phụ", Color(0xFF245746)) {
                                            DeskController.launchAppOnDisplay(
                                                this@MultiScreenAppsActivity,
                                                app.packageName,
                                                COVER_DISPLAY_ID,
                                                freeform = false
                                            )
                                            toastMsg = "Đã mở ${app.label} trên Màn phụ"
                                        }
                                        TargetPill("Chính", Color(0xFF333B4D)) {
                                            DeskController.launchAppOnDisplay(
                                                this@MultiScreenAppsActivity,
                                                app.packageName,
                                                Display.DEFAULT_DISPLAY,
                                                freeform = false
                                            )
                                            toastMsg = "Đã mở ${app.label} trên Màn chính"
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@androidx.compose.runtime.Composable
private fun TargetPill(label: String, color: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(color)
            .clickable { onClick() }
            .padding(horizontal = 9.dp, vertical = 6.dp)
    ) {
        Text(label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}
