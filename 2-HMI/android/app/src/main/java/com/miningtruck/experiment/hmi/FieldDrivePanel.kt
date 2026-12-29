package com.miningtruck.experiment.hmi

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun FieldDrivePanel(client: TwinClient, stopOnExit: (TwinClient, String) -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var token by remember(client) { mutableStateOf(client.fieldLoginCode) }
    var panelId by remember(client) { mutableStateOf(UUID.randomUUID().toString()) }
    var state by remember(client) { mutableStateOf<DriveReadback?>(null) }
    var connected by remember(client) { mutableStateOf(token.isNotEmpty()) }
    var active by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var busy by remember(client) { mutableStateOf(false) }
    var takingLease by remember(client) { mutableStateOf(false) }
    var message by remember(client) { mutableStateOf("") }
    var epoch by remember(client) { mutableStateOf(0) }

    fun leave() {
        epoch++
        panelId = UUID.randomUUID().toString()
        if (state?.leaseId != null || takingLease) stopOnExit(client, token)
        state = null
        takingLease = false
        connected = false
    }

    suspend fun send(action: String? = null, fields: Map<String, Any> = emptyMap()) {
        if ((busy && action != "stop") || !active) return
        val stopping = action == "stop"
        if (stopping) {
            epoch++
            state = null
        }
        val generation = epoch
        busy = true
        if (action == "claim_local") takingLease = true
        try {
            when (val result = client.driveControl(token, action, fields, panelId)) {
                is TwinResult.Success -> if (generation == epoch) {
                    state = result.value
                    if (result.value.role == "dispatcher") {
                        client.fieldLoginCode = ""
                        token = ""
                        leave()
                        busy = false
                        message = "请使用现场驾驶员或安全员的台架访问码"
                    } else {
                        client.fieldLoginCode = token
                        connected = true
                        message = ""
                    }
                }
                is TwinResult.Failure -> if (generation == epoch) {
                    if (result.httpStatus == 409 && result.message == "该车的控制操作正在处理") {
                        if (action != null && action != "renew") message = result.message
                        return
                    }
                    val needsStop = state?.leaseId != null || takingLease
                    if (needsStop) stopOnExit(client, token)
                    panelId = UUID.randomUUID().toString()
                    state = null
                    connected = false
                    if (result.httpStatus == 401 && result.message == "缺少有效的驾控登录凭据") {
                        client.fieldLoginCode = ""
                        token = ""
                    }
                    message = if (needsStop || stopping) "停车待确认 · ${result.message}" else result.message
                }
            }
        } finally {
            if (generation == epoch) {
                takingLease = false
                busy = false
            }
        }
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
        while (connected && active) {
            val before = state
            val lease = before?.leaseId
            if (lease == null) send() else send("renew", mapOf("lease_id" to lease))
            delay(if (lease == null) 650 else before.renewAfterMs)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("实车台架 · 自动驾驶不可用", style = MaterialTheme.typography.titleMedium)
        val current = state
        if (current == null && connected) {
            Text("正在同步车端状态…")
        } else if (current == null && client.fieldLoginCode.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { connected = true }, enabled = active && !busy) {
                    Text("重新读取车况")
                }
                OutlinedButton(onClick = { scope.launch { send("stop") } }, enabled = active && !busy) {
                    Text("停车并锁定")
                }
                OutlinedButton(onClick = {
                    client.fieldLoginCode = ""
                    token = ""
                    message = ""
                }, enabled = !busy) { Text("退出登录") }
            }
        } else if (current == null) {
            OutlinedTextField(
                value = token,
                onValueChange = { token = it.trim() },
                label = { Text("现场驾驶员或安全员的台架访问码") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                enabled = !connected,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedButton(
                onClick = { connected = true },
                enabled = token.isNotBlank() && !connected && active,
            ) { Text("登录实车台架") }
        } else {
            val owner = when (current.owner) {
                "local" -> "现场驾驶员"
                "dispatcher" -> "大屏调度员"
                else -> "无人持有"
            }
            val pendingStop = current.status == "parking_unconfirmed"
            val power = when {
                pendingStop -> "停车待确认"
                current.safetyHold -> "安全联锁 · 动力已锁定"
                current.motorArmed -> "动力已解锁"
                else -> "动力已锁定"
            }
            Text("${current.operator} · 驾驶权 $owner · $power")
            Text("左轮 ${current.left}% / 右轮 ${current.right}%")
            if (current.leaseId == null && !current.canConfirm) {
                OutlinedButton(onClick = {
                    client.fieldLoginCode = ""
                    token = ""
                    leave()
                    message = ""
                }, enabled = !busy) { Text("退出登录") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { scope.launch { send("stop") } }) { Text("停车并锁定") }
                if (current.role == "safety" && current.safetyHold && !pendingStop) {
                    OutlinedButton(onClick = { scope.launch { send("clear_hold") } }, enabled = !busy) {
                        Text("解除安全联锁")
                    }
                }
            }
            if (current.role == "local" && !pendingStop) {
                val lease = current.leaseId
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (current.owner == "none") {
                        OutlinedButton(onClick = { scope.launch { send("claim_local") } },
                            enabled = !busy && !current.safetyHold) { Text("开始现场驾驶") }
                    }
                    if (current.owner == "dispatcher") {
                        OutlinedButton(onClick = { scope.launch { send("reclaim_local") } }, enabled = !busy) {
                            Text("收回并停车")
                        }
                    }
                    if (lease != null && !current.motorArmed) {
                        OutlinedButton(onClick = { scope.launch { send("arm", mapOf("lease_id" to lease)) } },
                            enabled = !busy && !current.safetyHold) { Text("解锁动力") }
                    }
                }
                val request = current.requestId
                if (current.canConfirm && request != null && current.requester != null) {
                    Text("调度员 ${current.requester} 请求接管")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { scope.launch { send("approve", mapOf("request_id" to request)) } },
                            enabled = !busy) { Text("停车并同意接管") }
                        OutlinedButton(onClick = { scope.launch { send("reject", mapOf("request_id" to request)) } },
                            enabled = !busy) { Text("拒绝") }
                    }
                }
                if (lease != null && current.motorArmed && !current.safetyHold) {
                    val directions = listOf(
                        Triple("前进", 30, 0), Triple("后退", -30, 0),
                        Triple("左转", 0, -30), Triple("右转", 0, 30),
                    )
                    for (row in directions.chunked(2)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for ((label, throttle, steer) in row) {
                                OutlinedButton(onClick = { scope.launch {
                                    send("motion", mapOf("lease_id" to lease, "throttle" to throttle,
                                        "steer" to steer, "duration_ms" to 300))
                                } }, enabled = !busy) { Text("$label 300 ms") }
                            }
                        }
                    }
                }
            }
        }
        if (message.isNotBlank()) Text(message)
    }
}
