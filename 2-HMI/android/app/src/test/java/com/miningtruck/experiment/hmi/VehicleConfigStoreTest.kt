package com.miningtruck.experiment.hmi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VehicleConfigStoreTest {
    @Test
    fun `保存的配置在新实例中仍可读取，清空后回到离线样例`() {
        val storage = MapKeyValueStore()
        val config = VehicleConfig(
            appEndpoint = "https://example.myhuaweicloud.com",
            region = "cn-north-4",
            projectId = "project-01",
            instanceId = "instance-01",
            deviceId = "device-01",
            tempAk = "ak-01",
            tempSk = "sk-01",
            securityToken = "token-01",
            twinServerUrl = "http://192.168.1.20:8000",
            truckId = "DEMO-01",
        )
        VehicleConfigStore(storage).save(config)

        assertEquals(config, VehicleConfigStore(storage).load())

        VehicleConfigStore(storage).clear()
        assertNull(VehicleConfigStore(storage).load())
    }
}

private class MapKeyValueStore : KeyValueStore {
    private val values = mutableMapOf<String, String>()

    override fun getString(key: String): String? = values[key]

    override fun putStrings(values: Map<String, String>) {
        this.values.putAll(values)
    }

    override fun remove(keys: Collection<String>) {
        keys.forEach(values::remove)
    }
}
