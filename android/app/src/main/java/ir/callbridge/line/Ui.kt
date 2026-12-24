package ir.callbridge.line

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.util.Locale

private val Bg = Color(0xFF0B1220)
private val CardColor = Color(0xFF121C2E)
private val Primary = Color(0xFF4FD1C5)
private val Soft = Color(0xFFB8C4D9)
private val Ink = Color(0xFFE8EEF9)
private val Good = Color(0xFF6EE7B7)
private val Bad = Color(0xFFFF8A80)
private val Amber = Color(0xFFFBBF24)

@Composable
fun CallBridgeTheme(content: @Composable () -> Unit) {
    val colors = darkColorScheme(
        primary = Primary,
        onPrimary = Color(0xFF04211E),
        primaryContainer = Color(0xFF114B47),
        onPrimaryContainer = Color(0xFFC9F7F1),
        secondary = Color(0xFF7FB3FF),
        onSecondary = Color(0xFF0A1F3D),
        background = Bg,
        onBackground = Ink,
        surface = CardColor,
        onSurface = Ink,
        surfaceVariant = Color(0xFF1A2438),
        onSurfaceVariant = Soft,
        outline = Color(0xFF3A4A66),
        error = Bad,
        onError = Color(0xFF3A0A08),
    )
    MaterialTheme(colorScheme = colors) {
        Surface(modifier = Modifier.fillMaxSize(), color = colors.background) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                content()
            }
        }
    }
}

@Composable
fun CallBridgeScreen(
    state: UiState,
    onServerUrlChange: (String) -> Unit,
    onConnect: () -> Unit,
    onResetPairing: () -> Unit,
    onStartDemoCall: (String) -> Unit,
    onEndCall: () -> Unit,
    onToggleMute: () -> Unit,
    onAutoRejectChange: (Boolean) -> Unit,
    onForwardingNumberChange: (String) -> Unit,
    onOpenDialerForForwarding: (String) -> Unit,
    onRequestCallScreeningRole: () -> Unit,
    onDismissMessage: () -> Unit,
) {
    val scroll = rememberScrollState()
    var callerInput by rememberSaveable { mutableStateOf("09120000000") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(horizontal = 16.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("CallBridge", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Primary)
            Text(
                "گوشی خط‌دار (اندروید) → گوشی گیرنده (آیفون)",
                style = MaterialTheme.typography.bodyMedium,
                color = Soft,
            )
        }

        ServerCard(state, onServerUrlChange, onConnect)

        when (state.phase) {
            PairPhase.IDLE -> IdleCard()
            PairPhase.WAITING_FOR_PEER -> WaitingCard(state, onResetPairing)
            PairPhase.PAIRED -> PairedCard(state, onResetPairing)
        }

        state.call?.let { call -> ActiveCallCard(call, onEndCall, onToggleMute) }

        DemoCallCard(state, callerInput, onCallerChange = { callerInput = it }, onStartDemoCall = onStartDemoCall)

        RealModeCard(state, onAutoRejectChange, onForwardingNumberChange, onOpenDialerForForwarding, onRequestCallScreeningRole)

        MessageArea(state, onDismissMessage)
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun SectionCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = CardColor),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content,
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = Ink)
}

@Composable
private fun StatusRow(label: String, value: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(modifier = Modifier.size(10.dp).background(color, CircleShape))
        Text("$label: $value", style = MaterialTheme.typography.bodyMedium, color = Soft)
    }
}

@Composable
private fun ServerCard(state: UiState, onServerUrlChange: (String) -> Unit, onConnect: () -> Unit) {
    SectionCard {
        SectionTitle("سرور")
        val (statusText, statusColor) = when (state.connection) {
            ConnectionState.CONNECTED -> "متصل" to Good
            ConnectionState.CONNECTING -> "در حال اتصال…" to Amber
            ConnectionState.DISCONNECTED -> "قطع" to Bad
        }
        StatusRow("وضعیت اتصال", statusText, statusColor)
        OutlinedTextField(
            value = state.serverUrl,
            onValueChange = onServerUrlChange,
            label = { Text("آدرس سرور (WebSocket)") },
            supportingText = { Text("مثال: ws://192.168.1.10:8787/ws — شبیه‌ساز اندروید: ws://10.0.2.2:8787/ws") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            onClick = onConnect,
            enabled = state.connection != ConnectionState.CONNECTING,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("ذخیره و اتصال")
        }
    }
}

@Composable
private fun IdleCard() {
    SectionCard {
        SectionTitle("شروع کنید")
        Text(
            "آدرس سرور را بررسی کنید و «ذخیره و اتصال» را بزنید. یک کد ۶ رقمی ساخته می‌شود که آن را در اپ آیفون وارد می‌کنید.",
            color = Soft,
        )
    }
}

@Composable
private fun WaitingCard(state: UiState, onResetPairing: () -> Unit) {
    SectionCard {
        SectionTitle("کد جفت‌سازی")
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(Bg, RoundedCornerShape(14.dp))
                .padding(vertical = 18.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = state.code ?: "------",
                fontSize = 42.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 10.sp,
                color = Primary,
                textAlign = TextAlign.Center,
            )
        }
        Text("این کد را در اپ «CallBridge گیرنده» روی آیفون وارد کنید تا دو گوشی به هم وصل شوند.", color = Soft)
        if (!state.peerName.isNullOrBlank()) {
            Text("آیفون «${state.peerName}» فعلاً آفلاین است؛ وقتی اپ را باز کند دوباره وصل می‌شود.", color = Amber)
        }
        TextButton(onClick = onResetPairing, modifier = Modifier.fillMaxWidth()) { Text("ساخت کد جدید") }
    }
}

@Composable
private fun PairedCard(state: UiState, onResetPairing: () -> Unit) {
    SectionCard {
        SectionTitle("جفت‌سازی فعال")
        StatusRow(
            label = "آیفون",
            value = (state.peerName ?: "—") + if (state.peerOnline) " (آنلاین)" else " (آفلاین)",
            color = if (state.peerOnline) Good else Amber,
        )
        Text(
            "کد اتاق: ${state.code ?: "—"}  •  هر دو گوشی به یک سرور وصل‌اند.",
            color = Soft,
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedButton(onClick = onResetPairing, modifier = Modifier.fillMaxWidth()) { Text("جفت‌سازی مجدد (کد جدید)") }
    }
}

@Composable
private fun ActiveCallCard(call: ActiveCall, onEndCall: () -> Unit, onToggleMute: () -> Unit) {
    val accent = if (call.phase == CallPhase.CONNECTED) Good else Amber
    SectionCard {
        Text(
            text = if (call.phase == CallPhase.RINGING) "در حال زنگ زدن به آیفون…" else "در حال مکالمه",
            color = accent,
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.titleMedium,
        )
        Text("شماره تماس‌گیرنده: ${call.caller}", color = Ink, fontSize = 18.sp)
        if (call.phase == CallPhase.CONNECTED) {
            CallTimer(call.connectedAtMs)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = onEndCall,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB3261E), contentColor = Color.White),
                modifier = Modifier.weight(1f),
            ) {
                Text("قطع تماس")
            }
            if (call.phase == CallPhase.CONNECTED) {
                OutlinedButton(onClick = onToggleMute, modifier = Modifier.weight(1f)) {
                    Text(if (call.muted) "لغو بی‌صدا" else "بی‌صدا")
                }
            }
        }
    }
}

@Composable
private fun CallTimer(startedAtMs: Long?) {
    if (startedAtMs == null) return
    var elapsed by remember(startedAtMs) {
        mutableStateOf(((System.currentTimeMillis() - startedAtMs) / 1000L).coerceAtLeast(0L))
    }
    LaunchedEffect(startedAtMs) {
        while (true) {
            delay(1000)
            elapsed = ((System.currentTimeMillis() - startedAtMs) / 1000L).coerceAtLeast(0L)
        }
    }
    Text(
        text = String.format(Locale.US, "%02d:%02d", elapsed / 60, elapsed % 60),
        color = Good,
        fontSize = 24.sp,
        fontWeight = FontWeight.Bold,
    )
}

@Composable
private fun DemoCallCard(
    state: UiState,
    callerInput: String,
    onCallerChange: (String) -> Unit,
    onStartDemoCall: (String) -> Unit,
) {
    SectionCard {
        SectionTitle("تماس آزمایشی (دمو)")
        Text(
            "در حالت دمو، زنگ خوردن خط را از همین‌جا شبیه‌سازی می‌کنید: آیفون از طریق اینترنت زنگ می‌خورد و بعد از پاسخ، صدای دوطرفه با WebRTC برقرار می‌شود.",
            color = Soft,
            style = MaterialTheme.typography.bodyMedium,
        )
        OutlinedTextField(
            value = callerInput,
            onValueChange = onCallerChange,
            label = { Text("شماره تماس‌گیرنده (اختیاری)") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            modifier = Modifier.fillMaxWidth(),
        )
        val canCall = state.connection == ConnectionState.CONNECTED &&
            state.phase == PairPhase.PAIRED &&
            state.peerOnline &&
            state.call == null
        Button(onClick = { onStartDemoCall(callerInput) }, enabled = canCall, modifier = Modifier.fillMaxWidth()) {
            Text(if (state.peerOnline) "شبیه‌سازی زنگ خط" else "در انتظار اتصال آیفون…")
        }
    }
}

@Composable
private fun RealModeCard(
    state: UiState,
    onAutoRejectChange: (Boolean) -> Unit,
    onForwardingNumberChange: (String) -> Unit,
    onOpenDialerForForwarding: (String) -> Unit,
    onRequestCallScreeningRole: () -> Unit,
) {
    SectionCard {
        SectionTitle("حالت واقعی خط (نیازمند SIP)")
        Text(
            "اپ iOS نمی‌تواند تماس سیم‌کارت را مستقیم بگیرد. برای تماس واقعی، فورواردینگ اپراتور را روی یک شماره SIP تنظیم کنید؛ سرور SIP با هوک /api/v1/hooks/call به CallBridge می‌گوید آیفون را زنگ بزند (جزئیات در README).",
            color = Soft,
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedTextField(
            value = state.forwardingNumber,
            onValueChange = onForwardingNumberChange,
            label = { Text("شماره مقصد فورواردینگ (SIP)") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedButton(
            onClick = { onOpenDialerForForwarding(state.forwardingNumber) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("باز کردن کد فورواردینگ (*21*شماره#)")
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.weight(1f)) {
                Text("رد خودکار تماس ورودی", color = Ink, fontWeight = FontWeight.SemiBold)
                Text(
                    "تماس‌های خط رد می‌شوند تا فورواردینگ «هنگام مشغولی» اپراتور فعال شود.",
                    color = Soft,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Switch(checked = state.autoReject, onCheckedChange = onAutoRejectChange)
        }
        OutlinedButton(onClick = onRequestCallScreeningRole, modifier = Modifier.fillMaxWidth()) {
            Text("فعال‌سازی دسترسی «تشخیص تماس» اندروید")
        }
        state.lastScreened?.let {
            Text("آخرین تماس تشخیص‌داده‌شده: $it", color = Soft, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun MessageArea(state: UiState, onDismiss: () -> Unit) {
    val error = state.error
    if (error != null) {
        Surface(color = Color(0xFF4A1512), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            ) {
                Text(error, color = Color(0xFFFFDAD6), modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = onDismiss) { Text("بستن", color = Color(0xFFFFDAD6)) }
            }
        }
    }
    val notice = state.notice
    if (notice != null) {
        Surface(color = Color(0xFF123A37), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            ) {
                Text(notice, color = Color(0xFFC9F7F1), modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = onDismiss) { Text("بستن", color = Color(0xFFC9F7F1)) }
            }
        }
    }
}
