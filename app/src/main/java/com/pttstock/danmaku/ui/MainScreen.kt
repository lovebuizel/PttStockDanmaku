package com.pttstock.danmaku.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pttstock.danmaku.data.AppPreferences
import com.pttstock.danmaku.overlay.DanmakuConfig
import com.pttstock.danmaku.overlay.DanmakuRepository
import com.pttstock.danmaku.ptt.ArticleTarget
import com.pttstock.danmaku.ptt.ConnectionState
import com.pttstock.danmaku.ptt.PttAidConverter
import com.pttstock.danmaku.ptt.PushTag

@Composable
fun MainScreen(
    prefs: AppPreferences,
    hasOverlayPermission: Boolean,
    hasNotificationPermission: Boolean,
    onRequestOverlayPermission: () -> Unit,
    onOpenAppInfoSettings: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onStartService: (username: String, password: String, target: ArticleTarget) -> Unit,
    onStopService: () -> Unit,
    onTogglePause: () -> Unit,
    onSendTestDanmaku: () -> Unit
) {
    val status by DanmakuRepository.status.collectAsState()
    val recentPushes by DanmakuRepository.recentPushes.collectAsState()
    val isServiceRunning by DanmakuRepository.isServiceRunning.collectAsState()
    val config by DanmakuRepository.config.collectAsState()

    var username by remember { mutableStateOf(prefs.loadUsername()) }
    var password by remember { mutableStateOf(prefs.loadPassword()) }
    var passwordVisible by remember { mutableStateOf(false) }
    var rememberCreds by remember { mutableStateOf(prefs.rememberCredentials) }

    var useKeywordMode by remember { mutableStateOf(prefs.useKeywordMode) }
    var articleInput by remember { mutableStateOf(prefs.lastArticleInput) }
    var boardName by remember { mutableStateOf(prefs.lastBoard) }
    var keyword by remember { mutableStateOf(prefs.lastKeyword) }

    var validationError by remember { mutableStateOf<String?>(null) }
    var showTerminalPreview by remember { mutableStateOf(false) }

    val parsedTarget = remember(articleInput, boardName) {
        PttAidConverter.parseTarget(articleInput, defaultBoard = boardName.ifBlank { "Stock" })
    }

    fun applyConfig(updated: DanmakuConfig) {
        DanmakuRepository.updateConfig(updated)
        prefs.saveDanmakuConfig(updated)
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // === Header ===
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text(
                        text = "PTT 股板即時彈幕",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "直連 wss://ws.ptt.cc/bbs · 全系統透明穿透",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                StatusBadge(state = status.state)
            }

            // === Permissions Banner ===
            if (!hasOverlayPermission || !hasNotificationPermission) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF3B1D1D)),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = null,
                                tint = StockAmber
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "需要先開啟系統權限才能顯示懸浮彈幕",
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White
                            )
                        }
                        if (!hasOverlayPermission) {
                            Button(
                                onClick = onRequestOverlayPermission,
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.buttonColors(containerColor = StockAmber, contentColor = Color.Black)
                            ) {
                                Text("開啟「重疊顯示於其他應用程式上方」權限", fontWeight = FontWeight.Bold)
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFF2A1414))
                                    .padding(10.dp)
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = "如果跳出「應用程式存取權已遭拒絕」（受限制權限），請依以下步驟解除：",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = StockAmber
                                    )
                                    Text(
                                        text = "1. 先點上方按鈕嘗試開啟一次（看到「應用程式存取權已遭拒絕」按關閉即可）\n" +
                                            "2. 點下方按鈕進入「應用程式資訊」\n" +
                                            "3. 點右上角「⋮」→ 選「解除受限制的設定」（需驗證指紋或密碼）\n" +
                                            "4. 回到本頁再點一次上方按鈕，即可開啟開關！",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color(0xFFFDE68A),
                                        lineHeight = 18.sp
                                    )
                                }
                            }
                            OutlinedButton(
                                onClick = onOpenAppInfoSettings,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("前往「應用程式資訊」解除受限制的設定", color = Color.White)
                            }
                        }
                        if (!hasNotificationPermission) {
                            OutlinedButton(
                                onClick = onRequestNotificationPermission,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("開啟通知權限（用於背景常駐與快捷控制）")
                            }
                        }
                    }
                }
            }

            // === Live Status Card ===
            Card(
                colors = CardDefaults.cardColors(containerColor = SlateSurface),
                shape = RoundedCornerShape(14.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = status.message,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = if (status.state == ConnectionState.ERROR) StockRed else Color.White,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "已收 ${status.totalPushesSeen} 推",
                            style = MaterialTheme.typography.labelMedium,
                            color = StockGreen
                        )
                    }
                    if (status.articleLabel.isNotBlank()) {
                        Text(
                            text = "看板：${status.board} · ${status.articleLabel}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // === Target Article Card ===
            Card(
                colors = CardDefaults.cardColors(containerColor = SlateSurface),
                shape = RoundedCornerShape(14.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "1. 目標文章",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = !useKeywordMode,
                            onClick = {
                                useKeywordMode = false
                                prefs.useKeywordMode = false
                                validationError = null
                            },
                            label = { Text("指定網址 / 文章代碼") }
                        )
                        FilterChip(
                            selected = useKeywordMode,
                            onClick = {
                                useKeywordMode = true
                                prefs.useKeywordMode = true
                                validationError = null
                            },
                            label = { Text("自動找最新文（閒聊）") }
                        )
                    }

                    if (!useKeywordMode) {
                        OutlinedTextField(
                            value = articleInput,
                            onValueChange = {
                                articleInput = it
                                prefs.lastArticleInput = it
                                validationError = null
                            },
                            label = { Text("PTT 文章網址或代碼（AID）") },
                            placeholder = { Text("https://www.ptt.cc/bbs/Stock/M.xxx.html 或 #1dXXXXXX") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (articleInput.isNotBlank()) {
                            if (parsedTarget != null) {
                                Text(
                                    text = "已解析：看板 ${parsedTarget.board} · 文章代碼 #${parsedTarget.aid}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = StockGreen
                                )
                            } else {
                                Text(
                                    text = "格式無法辨識，請貼完整 ptt.cc 網址或 8 碼文章代碼（如 #1dKabcDe）",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = StockAmber
                                )
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = boardName,
                                onValueChange = {
                                    boardName = it
                                    prefs.lastBoard = it
                                },
                                label = { Text("看板") },
                                singleLine = true,
                                modifier = Modifier.weight(0.38f)
                            )
                            OutlinedTextField(
                                value = keyword,
                                onValueChange = {
                                    keyword = it
                                    prefs.lastKeyword = it
                                },
                                label = { Text("標題關鍵字") },
                                singleLine = true,
                                modifier = Modifier.weight(0.62f)
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AssistChip(
                                onClick = {
                                    boardName = "Stock"
                                    keyword = "盤中閒聊"
                                    prefs.lastBoard = boardName
                                    prefs.lastKeyword = keyword
                                },
                                label = { Text("Stock 盤中閒聊") }
                            )
                            AssistChip(
                                onClick = {
                                    boardName = "Stock"
                                    keyword = "盤後閒聊"
                                    prefs.lastBoard = boardName
                                    prefs.lastKeyword = keyword
                                },
                                label = { Text("Stock 盤後閒聊") }
                            )
                        }
                    }
                }
            }

            // === PTT Credentials Card ===
            Card(
                colors = CardDefaults.cardColors(containerColor = SlateSurface),
                shape = RoundedCornerShape(14.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "2. PTT 帳號登入（直連官方站台）",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )

                    OutlinedTextField(
                        value = username,
                        onValueChange = {
                            username = it
                            validationError = null
                        },
                        label = { Text("PTT 帳號") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = password,
                        onValueChange = {
                            password = it
                            validationError = null
                        },
                        label = { Text("PTT 密碼") },
                        singleLine = true,
                        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        trailingIcon = {
                            IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                Icon(
                                    imageVector = if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = "顯示或隱藏密碼"
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "本機加密記住帳密（不傳送第三方）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Switch(
                            checked = rememberCreds,
                            onCheckedChange = {
                                rememberCreds = it
                                prefs.rememberCredentials = it
                                if (!it) prefs.clearCredentials()
                            }
                        )
                    }
                }
            }

            // === Validation Error ===
            if (validationError != null) {
                Text(
                    text = validationError!!,
                    color = StockRed,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }

            // === Main Controls ===
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (!isServiceRunning) {
                    Button(
                        onClick = {
                            if (!hasOverlayPermission) {
                                onRequestOverlayPermission()
                                return@Button
                            }
                            if (username.isBlank() || password.isBlank()) {
                                validationError = "請先輸入 PTT 帳號與密碼"
                                return@Button
                            }
                            val target: ArticleTarget = if (!useKeywordMode) {
                                val parsed = PttAidConverter.parseTarget(
                                    articleInput,
                                    defaultBoard = boardName.ifBlank { "Stock" }
                                )
                                if (parsed == null) {
                                    validationError = "請輸入正確的 PTT 文章網址或 8 碼文章代碼"
                                    return@Button
                                }
                                parsed
                            } else {
                                if (keyword.isBlank()) {
                                    validationError = "請輸入要搜尋的文章標題關鍵字"
                                    return@Button
                                }
                                ArticleTarget.ByKeyword(
                                    board = boardName.ifBlank { "Stock" },
                                    keyword = keyword.trim()
                                )
                            }

                            prefs.rememberCredentials = rememberCreds
                            prefs.saveCredentials(username.trim(), password)
                            validationError = null
                            onStartService(username.trim(), password, target)
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = StockGreen,
                            contentColor = Color(0xFF052E16)
                        )
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("啟動即時彈幕", fontWeight = FontWeight.Bold)
                    }
                } else {
                    Button(
                        onClick = onStopService,
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = StockRed,
                            contentColor = Color.White
                        )
                    ) {
                        Icon(Icons.Default.Stop, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("停止彈幕", fontWeight = FontWeight.Bold)
                    }

                    OutlinedButton(
                        onClick = onTogglePause,
                        modifier = Modifier.height(50.dp)
                    ) {
                        val paused = status.state == ConnectionState.PAUSED
                        Icon(
                            imageVector = if (paused) Icons.Default.PlayArrow else Icons.Default.Pause,
                            contentDescription = null
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(if (paused) "繼續" else "暫停")
                    }
                }
            }

            OutlinedButton(
                onClick = {
                    if (!hasOverlayPermission) {
                        onRequestOverlayPermission()
                    } else {
                        onSendTestDanmaku()
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("發送測試彈幕（免登入立即預覽透明覆蓋效果）")
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = SlateSurfaceAlt),
                shape = RoundedCornerShape(12.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = null,
                        tint = StockAmber,
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "提示：因 Android 防觸控劫持安全機制，開啟懸浮彈幕時部分 App（如銀行、券商下單、系統設定等）可能會暫時無法操作；遇到時請先點「停止彈幕」、從通知列按「停止」，或直接滑掉本 App 關閉彈幕。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // === Danmaku Appearance & Speed Settings ===
            Card(
                colors = CardDefaults.cardColors(containerColor = SlateSurface),
                shape = RoundedCornerShape(14.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "3. 彈幕外觀與即時更新設定",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )

                    SliderSetting(
                        label = "字體大小",
                        valueText = "${config.textSizeSp.toInt()} sp",
                        value = config.textSizeSp,
                        valueRange = 12f..32f,
                        onValueChange = { applyConfig(config.copy(textSizeSp = it)) }
                    )

                    SliderSetting(
                        label = "滾動時間（越小越快）",
                        valueText = "${"%.1f".format(config.scrollDurationSec)} 秒",
                        value = config.scrollDurationSec,
                        valueRange = 3.5f..14f,
                        onValueChange = { applyConfig(config.copy(scrollDurationSec = it)) }
                    )

                    SliderSetting(
                        label = "彈幕透明度",
                        valueText = "${(config.opacity * 100).toInt()}%",
                        value = config.opacity,
                        valueRange = 0.25f..1.0f,
                        onValueChange = { applyConfig(config.copy(opacity = it)) }
                    )

                    SliderSetting(
                        label = "顯示區域高度（從頂部往下）",
                        valueText = "${(config.areaFraction * 100).toInt()}%",
                        value = config.areaFraction,
                        valueRange = 0.15f..1.0f,
                        onValueChange = { applyConfig(config.copy(areaFraction = it)) }
                    )

                    SliderSetting(
                        label = "推文刷新間隔（qr$）",
                        valueText = "${"%.1f".format(config.refreshIntervalSec)} 秒",
                        value = config.refreshIntervalSec,
                        valueRange = 1.0f..10.0f,
                        onValueChange = { applyConfig(config.copy(refreshIntervalSec = it)) }
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("彈幕顯示推文者 ID", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = config.showAuthor,
                            onCheckedChange = { applyConfig(config.copy(showAuthor = it)) }
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("連線成功時先播放最新 3 則推文", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = config.showLatestOnStart,
                            onCheckedChange = { applyConfig(config.copy(showLatestOnStart = it)) }
                        )
                    }
                }
            }

            // === Recent Pushes Feed ===
            if (recentPushes.isNotEmpty()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = SlateSurface),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "最新收到推文（最近 ${recentPushes.size} 則）",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                        recentPushes.take(12).forEach { push ->
                            val tagColor = when (push.tag) {
                                PushTag.PUSH -> StockGreen
                                PushTag.BOO -> StockRed
                                PushTag.ARROW -> StockAmber
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Top
                            ) {
                                Text(
                                    text = push.tag.symbol,
                                    color = tagColor,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.width(24.dp)
                                )
                                Text(
                                    text = "${push.author}: ${push.content}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color.White,
                                    modifier = Modifier.weight(1f)
                                )
                                if (push.timestamp.isNotBlank()) {
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = push.timestamp.takeLast(5),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // === Collapsible BBS Terminal Debug Preview ===
            if (status.screenPreview.isNotBlank()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = SlateSurface),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "BBS 終端機畫面預覽（除錯用）",
                                style = MaterialTheme.typography.titleSmall
                            )
                            IconButton(onClick = { showTerminalPreview = !showTerminalPreview }) {
                                Icon(
                                    imageVector = if (showTerminalPreview) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = "展開或收合終端機預覽"
                                )
                            }
                        }
                        AnimatedVisibility(visible = showTerminalPreview) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color.Black)
                                    .horizontalScroll(rememberScrollState())
                                    .padding(10.dp)
                            ) {
                                Text(
                                    text = status.screenPreview,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    lineHeight = 13.sp,
                                    color = Color(0xFFD1FAE5)
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun StatusBadge(state: ConnectionState) {
    val (label, color) = when (state) {
        ConnectionState.MONITORING -> "即時監控中" to StockGreen
        ConnectionState.CONNECTING,
        ConnectionState.LOGGING_IN,
        ConnectionState.ENTERING_BOARD,
        ConnectionState.OPENING_ARTICLE,
        ConnectionState.RECONNECTING -> "連線中" to StockAmber
        ConnectionState.PAUSED -> "已暫停" to AccentCyan
        ConnectionState.ERROR -> "錯誤" to StockRed
        ConnectionState.IDLE -> "待命中" to Color(0xFF94A3B8)
    }
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(color.copy(alpha = 0.16f))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            color = color,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun SliderSetting(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(text = label, style = MaterialTheme.typography.bodySmall)
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelMedium,
                color = AccentCyan,
                fontWeight = FontWeight.Bold
            )
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange
        )
    }
}
