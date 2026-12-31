package com.miningtruck.experiment.hmi

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Composable
internal fun FieldDrivePanel(
    client: TwinClient,
    pairingEnabled: Boolean,
    stopOnExit: (TwinClient, String, String) -> Unit,
    driveHeight: Dp,
    sideBySide: Boolean,
    spacing: Dp,
    alarmTestActive: Boolean,
    refreshTelemetry: () -> Unit,
    secondary: @Composable (Modifier) -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var input by remember(client, pairingEnabled) { mutableStateOf("") }
    var token by remember(client) { mutableStateOf(client.fieldLoginCode) }
    var panelId by remember(client) { mutableStateOf(UUID.randomUUID().toString()) }
    var state by remember(client) { mutableStateOf<DriveReadback?>(null) }
    var connected by remember(client) { mutableStateOf(token.isNotEmpty()) }
    var active by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var busy by remember(client) { mutableStateOf(false) }
    var moving by remember(client) { mutableStateOf<DriveDirection?>(null) }
    var motionJob by remember(client) { mutableStateOf<Job?>(null) }
    val sync = remember(client) { Mutex() }
    var takingLease by remember(client) { mutableStateOf(false) }
    var message by remember(client) { mutableStateOf("") }
    var epoch by remember(client) { mutableStateOf(0) }

    fun leave() {
        input = ""
        motionJob?.cancel()
        motionJob = null
        moving = null
        epoch++
        if (state?.leaseId != null || takingLease) stopOnExit(client, token, panelId)
        panelId = UUID.randomUUID().toString()
        state = null
        takingLease = false
        connected = false
        token = client.fieldLoginCode
    }

    suspend fun exchange(action: String?, fields: Map<String, Any>) {
        val generation = epoch
        when (val result = client.driveControl(token, action, fields, panelId)) {
            is TwinResult.Success -> if (generation == epoch) {
                if (state?.requestId != result.value.requestId || state?.owner != result.value.owner ||
                    (action != null && action != "renew")
                ) message = ""
                state = result.value
                if (result.value.role == "dispatcher") {
                    client.fieldLoginCode = ""
                    token = ""
                    leave()
                    busy = false
                    message = "请使用大屏显示的四位驾驶码"
                } else {
                    client.fieldLoginCode = token
                    connected = true
                }
            }
            is TwinResult.Failure -> if (generation == epoch) {
                if (result.httpStatus == 409 && result.message == "该车的控制操作正在处理") {
                    if (action == "motion") {
                        message = "另一项驾驶操作尚未完成，本次速度更新稍后重试"
                    } else if (action != "renew") {
                        message = result.message
                    }
                    // A renewal can briefly overlap the twin server's read or
                    // another serialized command. Keep the current lease and
                    // latched velocity alive, then let the next renewal retry.
                    // Parking here turns a transient conflict into point-shoot
                    // motion on the tablet.
                    return
                }
                val needsStop = state?.leaseId != null || takingLease
                if (needsStop) stopOnExit(client, token, panelId)
                panelId = UUID.randomUUID().toString()
                state = null
                connected = false
                if (result.httpStatus == 401 && (result.message == "缺少有效的驾控登录凭据" || result.message == "缺少有效的驾控凭据")) {
                    client.fieldLoginCode = ""
                }
                token = client.fieldLoginCode
                message = if (needsStop || action == "stop" || action == "reclaim_local") "停车待确认 · ${result.message}" else result.message
            }
        }
    }

    suspend fun send(action: String, fields: Map<String, Any> = emptyMap(), direction: DriveDirection? = null) {
        val stopping = action == "stop" || action == "reclaim_local"
        if (!active || (busy && !stopping)) return
        if (action == "motion") {
            val latest = state ?: return
            if (!connected || latest.leaseId == null || latest.leaseId != fields["lease_id"] ||
                latest.role != "local" || !latest.motorArmed || latest.safetyHold ||
                latest.status == "parking_unconfirmed"
            ) return
        }
        if (stopping || action == "motion") {
            // Invalidate an in-flight background reply before sending the tap.
            epoch++
            moving = direction
            message = ""
            if (stopping) state = null
        }
        val generation = epoch
        busy = true
        try {
            if (stopping || action == "motion") {
                exchange(action, fields)
                return
            }
            sync.withLock {
                val latest = state ?: return
                if (!active || generation != epoch || !connected) return
                if ("lease_id" in fields && latest.leaseId != fields["lease_id"]) return
                if ("request_id" in fields && latest.requestId != fields["request_id"]) return
                if (action == "claim_local" && (latest.owner != "none" || latest.safetyHold)) return
                takingLease = action == "claim_local"
                exchange(action, fields)
            }
        } finally {
            if (generation == epoch && action != "motion") {
                takingLease = false
                moving = null
                busy = false
            }
            if (generation == epoch && action == "motion") {
                takingLease = false
                busy = false
            }
        }
    }

    fun startMotion(direction: DriveDirection) {
        if (state?.leaseId == null) return
        if (moving == direction) return
        motionJob?.cancel()
        moving = direction
        motionJob = scope.launch {
            // A motion command without duration_ms is a latched velocity
            // update. Send only when the requested direction changes. The
            // separate lease renewal loop keeps control ownership alive.
            snapshotFlow { busy }.first { !it }
            if (!active || !connected || moving != direction) return@launch
            val lease = state?.leaseId ?: return@launch
            send(
                "motion",
                direction.motion(30, 30).paras + mapOf("lease_id" to lease),
                direction,
            )
        }
    }

    fun stopMotion() {
        motionJob?.cancel()
        motionJob = null
        moving = null
        scope.launch { send("stop") }
    }

    DisposableEffect(lifecycle, client) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    active = true
                    if (client.fieldLoginCode.isNotEmpty()) connected = true
                }
                Lifecycle.Event.ON_PAUSE -> {
                    active = false
                    leave()
                    busy = false
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            leave()
        }
    }
    LaunchedEffect(connected, active, client) {
        if (connected && active && token.isEmpty()) {
            val generation = epoch
            val code = input
            input = ""
            val result = client.pairDrive(code)
            if (generation != epoch) return@LaunchedEffect
            when (result) {
                is TwinResult.Success -> token = result.value
                is TwinResult.Failure -> {
                    message = result.message
                    connected = false
                    return@LaunchedEffect
                }
            }
        }
        var initialRead = state == null
        while (connected && active) {
            snapshotFlow { busy }.first { !it }
            val before = state
            // Arm and motion also renew the lease on the board.
            if (!initialRead) delay(if (before?.leaseId == null) 650 else before.renewAfterMs)
            initialRead = false
            sync.withLock {
                if (busy || !active || !connected || state !== before) return@withLock
                val lease = before?.leaseId
                if (lease == null) exchange(null, emptyMap()) else exchange("renew", mapOf("lease_id" to lease))
            }
        }
    }

    // 联锁由车端或安全员改变时，等下一次属性上报再更新声光卡片。
    LaunchedEffect(active, state?.safetyHold) {
        if (active) {
            delay(1100)
            refreshTelemetry()
        }
    }

    val current = state
    val signedIn = client.fieldLoginCode.isNotEmpty()
    val parking = busy && current == null
    val pendingStop = current?.status == "parking_unconfirmed"
    val lease = current?.leaseId
    val canAct = active && pairingEnabled && !busy
    val canDrive = pairingEnabled && current?.role == "local" && lease != null && !pendingStop && !current.safetyHold
    val request = handoffRequest(current, pendingStop)
    val handoffPlaceholder = handoffPlaceholder(current, pendingStop)
    val motionHint = when {
        moving != null -> "${stringResource(moving!!.label)} · 速度已锁存"
        !pairingEnabled -> "连接孪生服务后可操作"
        !signedIn -> "输入四位驾驶码后启用控制"
        pendingStop -> "等待车端确认停车"
        current?.safetyHold == true -> "安全联锁已触发"
        current?.motorArmed != true -> "先解锁动力，再按方向持续驾驶"
        else -> "点击方向锁存速度，点击停车停止"
    }

    ControlSurface(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 72.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }) {
                Text(
                    if (parking) "正在停车并锁定" else driveOwner(current, connected, signedIn),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    if (parking) "等待车端确认" else message.ifBlank {
                        if (!signedIn && !connected && pairingEnabled) "在大屏点选本车，点眼睛查看四位驾驶码"
                        else driveHint(current, connected, signedIn, alarmTestActive)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (message.isNotBlank() || pendingStop) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!pairingEnabled) {
                Text(
                    "未连接孪生服务，驾驶已锁定",
                    color = MaterialTheme.colorScheme.error,
                )
            } else if (!signedIn && current == null) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { value ->
                        val trimmed = value.trim()
                        if (trimmed.length <= 4 && trimmed.all { it in '0'..'9' }) {
                            input = trimmed
                            message = ""
                        }
                    },
                    label = { Text("4 位驾驶码") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.NumberPassword,
                    ),
                    visualTransformation = PasswordVisualTransformation(),
                    enabled = !connected,
                    modifier = Modifier.widthIn(max = 136.dp),
                )
                Button(
                    onClick = { message = ""; connected = true },
                    enabled = active && !connected && input.length == 4,
                ) { Text("确认驾驶码") }
            } else {
                if (lease == null && request == null && !parking && (current != null || !connected)) {
                    OutlinedButton(onClick = {
                        client.fieldLoginCode = ""
                        token = ""
                        leave()
                        message = ""
                    }, enabled = canAct) { Text("退出驾控") }
                }
                when {
                    current == null && !connected && !parking -> Button(
                        onClick = { message = ""; connected = true },
                        enabled = canAct,
                    ) { Text("重新读取车况") }
                    request != null -> {
                        OutlinedButton(
                            onClick = { scope.launch { send("reject", mapOf("request_id" to request.requestId)) } },
                            enabled = canAct && request.enabled,
                        ) { Text("拒绝") }
                        Button(
                            onClick = { scope.launch { send("approve", mapOf("request_id" to request.requestId)) } },
                            enabled = canAct && request.enabled && current?.safetyHold != true,
                        ) { Text(request.label) }
                        if (!request.enabled) {
                            Text(
                                "接管入口已显示，等待车端确认停车后才能完成交接",
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    handoffPlaceholder != null -> OutlinedButton(
                        onClick = {},
                        enabled = false,
                    ) { Text(handoffPlaceholder) }
                    current == null || pendingStop -> Unit
                    current.role == "safety" && current.safetyHold -> Button(
                        onClick = { scope.launch { send("clear_hold") } },
                        enabled = canAct,
                    ) { Text("解除安全联锁") }
                    current.role == "local" && current.owner == "dispatcher" -> Button(
                        onClick = { scope.launch { send("reclaim_local") } },
                        enabled = active,
                    ) { Text("收回并停车") }
                    current.role == "local" && current.owner == "none" -> Button(
                        onClick = { scope.launch { send("claim_local") } },
                        enabled = canAct && !current.safetyHold,
                    ) { Text("开始现场驾驶") }
                    canDrive && !current.motorArmed -> Button(
                        onClick = { scope.launch { send("arm", mapOf("lease_id" to lease)) } },
                        enabled = canAct && !alarmTestActive,
                    ) { Text("解锁动力") }
                }
            }
        }
    }
    ControlColumns(sideBySide, spacing, drive = { modifier ->
        ControlSurface(modifier) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("连续驾驶", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Text(
                    when {
                        pendingStop -> "停车待确认"
                        current == null -> "动力状态未知"
                        current.safetyHold -> "安全联锁 · 动力已锁定"
                        current.motorArmed -> "动力已解锁"
                        else -> "动力已锁定"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    color = if (pendingStop || current?.safetyHold == true) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurface,
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    current?.let { "左轮 ${it.left}% / 右轮 ${it.right}%" } ?: "左轮 — / 右轮 —",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    current?.operator.orEmpty(),
                    Modifier.weight(1f),
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            HorizontalDivider()
            DirectionPad(driveHeight, active && canDrive && current.motorArmed, onDirection = { direction ->
                startMotion(direction)
            }) {
                Text(
                    motionHint,
                    Modifier.weight(1f),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            HorizontalDivider()
            ControlButton(
                R.string.power_estop, R.drawable.control_lock, driveHeight, Modifier.fillMaxWidth(),
                enabled = signedIn && active, tone = CommandTone.Lock,
            ) { stopMotion() }
        }
    }, secondary = secondary)
}

internal data class HandoffRequestAction(
    val requestId: String,
    val enabled: Boolean,
    val label: String,
)

internal fun handoffRequest(state: DriveReadback?, pendingStop: Boolean): HandoffRequestAction? {
    val requestId = state?.requestId?.takeIf { state.canConfirm } ?: return null
    return HandoffRequestAction(
        requestId = requestId,
        enabled = !pendingStop,
        label = if (pendingStop) "停车并同意接管（等待停车确认）" else "停车并同意接管",
    )
}

internal fun handoffPlaceholder(state: DriveReadback?, pendingStop: Boolean): String? = when {
    state?.role != "local" -> null
    pendingStop -> "交接入口：等待车端确认停车"
    state.owner == "local" && state.leaseId == null -> "等待大屏发起接管"
    else -> null
}

private fun driveOwner(state: DriveReadback?, connected: Boolean, signedIn: Boolean): String = when {
    state == null && connected -> "正在同步车况"
    state == null && signedIn -> "驾控连接中断"
    state == null -> "输入驾驶码"
    state.status == "parking_unconfirmed" -> "停车待确认"
    state.owner == "dispatcher" -> "大屏正在控制"
    state.leaseId != null -> "本平板正在控制"
    state.owner == "local" -> "现场驾驶员正在控制"
    else -> "车辆待命 · 无人控制"
}

private fun driveHint(state: DriveReadback?, connected: Boolean, signedIn: Boolean, alarmTestActive: Boolean): String = when {
    state == null && connected -> "正在核对驾驶权和动力状态"
    state == null && signedIn -> "重新读取车况，确认车辆已停稳"
    state == null -> "请输入大屏显示的四位驾驶码"
    state.status == "parking_unconfirmed" -> "请核对车辆是否停稳，再点停车并锁定"
    state.safetyHold -> "安全联锁已触发，需由安全员解除"
    alarmTestActive -> "声光测试中，点「解除告警」停止鸣响后再解锁"
    state.canConfirm -> "${state.requester ?: "大屏调度员"} 请求接管，同意后车辆将停车锁定并交给大屏"
    state.role == "safety" -> "安全员可停车并锁定车辆"
    state.owner == "dispatcher" -> "点「收回并停车」结束远程驾驶，再由本平板接手"
    state.owner == "none" -> "点「开始现场驾驶」取得控制权，再解锁动力"
    state.leaseId == null -> "请等待对方交还，紧急时可停车并锁定"
    !state.motorArmed -> "点「解锁动力」启用方向键。结束时点「停车并锁定」交还控制权"
    else -> "点方向键更新锁存速度，车辆持续运行，点击停车并锁定后停止"
}
