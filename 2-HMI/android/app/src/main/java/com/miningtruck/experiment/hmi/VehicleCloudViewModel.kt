package com.miningtruck.experiment.hmi

import android.content.ContentResolver
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.huaweicloud.sdk.core.exception.SdkException
import com.huaweicloud.sdk.core.exception.ServiceResponseException
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class VehicleCloudViewModel : ViewModel() {
    private var source: IotdaVehicleSource? = null

    var reading by mutableStateOf<VehicleReading?>(null)
        private set
    var cloudMode by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    @get:StringRes
    var status by mutableStateOf(R.string.not_configured)
        private set
    var httpStatus by mutableStateOf<Int?>(null)
        private set
    @get:StringRes
    var ambientStatus by mutableStateOf(R.string.ambient_idle)
        private set
    var ambientHttpStatus by mutableStateOf<Int?>(null)
        private set
    val canRequest: Boolean get() = !busy && source != null

    fun importConfiguration(resolver: ContentResolver, uri: Uri) {
        if (busy) return
        ambientStatus = R.string.ambient_idle
        ambientHttpStatus = null
        load {
            val stream = resolver.openInputStream(uri) ?: throw IOException()
            stream.bufferedReader(Charsets.UTF_8).use(::IotdaVehicleSource)
        }
    }

    fun refresh() {
        val configured = source ?: return
        load { configured }
    }

    fun setAmbientStrip(enabled: Boolean) {
        if (busy) return
        val configured = source ?: return
        busy = true
        ambientHttpStatus = null
        ambientStatus = R.string.ambient_waiting
        viewModelScope.launch {
            try {
                val confirmed = withContext(Dispatchers.IO) { configured.setAmbientStrip(enabled) }
                ambientStatus = when {
                    !confirmed -> R.string.ambient_unconfirmed
                    enabled -> R.string.ambient_on_confirmed
                    else -> R.string.ambient_off_confirmed
                }
            } catch (error: ServiceResponseException) {
                ambientHttpStatus = error.httpStatusCode
                ambientStatus = when (error.httpStatusCode) {
                    401, 403 -> R.string.cloud_auth_error
                    else -> R.string.ambient_unconfirmed
                }
            } catch (_: SdkException) {
                ambientStatus = R.string.ambient_unconfirmed
            } finally {
                busy = false
            }
        }
    }

    fun useSamples() {
        if (busy) return
        source = null
        reading = null
        status = R.string.not_configured
        httpStatus = null
        ambientStatus = R.string.ambient_idle
        ambientHttpStatus = null
        cloudMode = false
    }

    private fun load(configuration: () -> IotdaVehicleSource) {
        if (busy) return
        source = null
        cloudMode = true
        busy = true
        reading = null
        httpStatus = null
        status = R.string.cloud_loading
        viewModelScope.launch {
            try {
                val configured = withContext(Dispatchers.IO) { configuration() }
                source = configured
                reading = withContext(Dispatchers.IO) { configured.read() }
                status = if (reading == null) R.string.cloud_no_reading else R.string.cloud_connected
            } catch (error: CancellationException) {
                throw error
            } catch (_: IllegalArgumentException) {
                source = null
                status = R.string.cloud_invalid_config
            } catch (_: IOException) {
                source = null
                status = R.string.cloud_invalid_config
            } catch (_: SecurityException) {
                source = null
                status = R.string.cloud_invalid_config
            } catch (error: ServiceResponseException) {
                httpStatus = error.httpStatusCode
                status = when (error.httpStatusCode) {
                    401, 403 -> R.string.cloud_auth_error
                    404 -> R.string.cloud_device_not_found
                    else -> R.string.cloud_request_error
                }
            } catch (_: SdkException) {
                status = R.string.cloud_request_error
            } catch (_: IllegalStateException) {
                status = R.string.cloud_request_error
            } finally {
                busy = false
            }
        }
    }
}
