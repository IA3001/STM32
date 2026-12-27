package com.miningtruck.experiment.hmi

import java.net.URI
import java.util.Properties

internal interface KeyValueStore {
    fun getString(key: String): String?

    fun putStrings(values: Map<String, String>)

    fun remove(keys: Collection<String>)
}

internal data class VehicleConfig(
    val appEndpoint: String,
    val region: String,
    val projectId: String,
    val instanceId: String,
    val deviceId: String,
    val tempAk: String,
    val tempSk: String,
    val securityToken: String,
    val twinServerUrl: String = "",
    val truckId: String = DEFAULT_TRUCK_ID,
) {
    companion object {
        const val DEFAULT_TRUCK_ID = "DEMO-01"

        fun fromProperties(properties: Properties): VehicleConfig {
            fun required(key: String): String =
                requireNotNull(properties.getProperty(key)?.trim()?.takeIf { it.isNotEmpty() }) {
                    "缺少配置项 $key"
                }
            fun optional(key: String): String = properties.getProperty(key)?.trim().orEmpty()

            val truckId = optional("TRUCK_ID").ifEmpty { DEFAULT_TRUCK_ID }
            require(TRUCK_ID_PATTERN.matches(truckId)) { "TRUCK_ID 应为大写字母加两位数字，如 DEMO-01" }
            return VehicleConfig(
                appEndpoint = required("IOTDA_APP_ENDPOINT"),
                region = required("IOTDA_REGION"),
                projectId = required("IOTDA_PROJECT_ID"),
                instanceId = optional("IOTDA_INSTANCE_ID"),
                deviceId = required("IOTDA_DEVICE_ID"),
                tempAk = required("IOTDA_TEMP_AK"),
                tempSk = required("IOTDA_TEMP_SK"),
                securityToken = required("IOTDA_SECURITY_TOKEN"),
                twinServerUrl = normalizeTwinServerUrl(optional("TWIN_SERVER_URL")),
                truckId = truckId,
            )
        }

        private val TRUCK_ID_PATTERN = Regex("[A-Z]+-\\d{2}")

        private fun normalizeTwinServerUrl(value: String): String {
            if (value.isEmpty()) return ""
            val uri = runCatching { URI.create(value) }.getOrNull()
                ?: throw IllegalArgumentException("TWIN_SERVER_URL 不是合法地址")
            require(uri.scheme in setOf("http", "https") && !uri.host.isNullOrBlank()) {
                "TWIN_SERVER_URL 应填写 http://主机:端口 根地址"
            }
            require(uri.userInfo == null && uri.query == null && uri.fragment == null) {
                "TWIN_SERVER_URL 只能包含根地址"
            }
            require(uri.path in setOf("", "/")) { "TWIN_SERVER_URL 不带 /api/v1 路径" }
            val port = if (uri.port == -1) "" else ":${uri.port}"
            return "${uri.scheme}://${uri.host.lowercase()}$port"
        }
    }
}

internal class VehicleConfigStore(private val storage: KeyValueStore) {
    fun load(): VehicleConfig? {
        val values = ALL_KEYS.associateWith { storage.getString(it)?.trim().orEmpty() }
        val required = listOf(
            "IOTDA_APP_ENDPOINT",
            "IOTDA_REGION",
            "IOTDA_PROJECT_ID",
            "IOTDA_DEVICE_ID",
            "IOTDA_TEMP_AK",
            "IOTDA_TEMP_SK",
            "IOTDA_SECURITY_TOKEN",
        )
        if (required.any { values[it].isNullOrEmpty() }) return null
        return VehicleConfig(
            appEndpoint = values.getValue("IOTDA_APP_ENDPOINT"),
            region = values.getValue("IOTDA_REGION"),
            projectId = values.getValue("IOTDA_PROJECT_ID"),
            instanceId = values.getValue("IOTDA_INSTANCE_ID"),
            deviceId = values.getValue("IOTDA_DEVICE_ID"),
            tempAk = values.getValue("IOTDA_TEMP_AK"),
            tempSk = values.getValue("IOTDA_TEMP_SK"),
            securityToken = values.getValue("IOTDA_SECURITY_TOKEN"),
            twinServerUrl = values.getValue("TWIN_SERVER_URL"),
            truckId = values.getValue("TRUCK_ID").ifEmpty { VehicleConfig.DEFAULT_TRUCK_ID },
        )
    }

    fun save(config: VehicleConfig) {
        storage.putStrings(
            mapOf(
                "IOTDA_APP_ENDPOINT" to config.appEndpoint.trim(),
                "IOTDA_REGION" to config.region.trim(),
                "IOTDA_PROJECT_ID" to config.projectId.trim(),
                "IOTDA_INSTANCE_ID" to config.instanceId.trim(),
                "IOTDA_DEVICE_ID" to config.deviceId.trim(),
                "IOTDA_TEMP_AK" to config.tempAk.trim(),
                "IOTDA_TEMP_SK" to config.tempSk.trim(),
                "IOTDA_SECURITY_TOKEN" to config.securityToken.trim(),
                "TWIN_SERVER_URL" to config.twinServerUrl.trim(),
                "TRUCK_ID" to config.truckId.trim(),
            ),
        )
    }

    fun clear() = storage.remove(ALL_KEYS)

    private companion object {
        val ALL_KEYS = listOf(
            "IOTDA_APP_ENDPOINT",
            "IOTDA_REGION",
            "IOTDA_PROJECT_ID",
            "IOTDA_INSTANCE_ID",
            "IOTDA_DEVICE_ID",
            "IOTDA_TEMP_AK",
            "IOTDA_TEMP_SK",
            "IOTDA_SECURITY_TOKEN",
            "TWIN_SERVER_URL",
            "TRUCK_ID",
        )
    }
}
