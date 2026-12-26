package com.miningtruck.experiment.hmi

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme {
                VehicleStatusScreen()
            }
        }
    }
}

@Composable
private fun VehicleStatusScreen() {
    var sampleIndex by rememberSaveable { mutableIntStateOf(0) }
    val reading = sampleReadings[sampleIndex]

    Scaffold { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(R.string.status_title), style = MaterialTheme.typography.headlineLarge)
                Text(stringResource(R.string.sample_source), style = MaterialTheme.typography.bodyMedium)
                ReadingCard(stringResource(R.string.device_id), reading.deviceId)
                ReadingCard(stringResource(R.string.sampled_at), reading.sampledAt)
                ReadingCard(
                    stringResource(R.string.temperature),
                    stringResource(R.string.temperature_value, reading.temperatureC),
                )
                ReadingCard(
                    stringResource(R.string.humidity),
                    stringResource(R.string.humidity_value, reading.relativeHumidityPct),
                )
                Button(onClick = { sampleIndex = (sampleIndex + 1) % sampleReadings.size }) {
                    Text(stringResource(R.string.next_sample))
                }
            }
        }
    }
}

@Composable
private fun ReadingCard(label: String, value: String) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(label, style = MaterialTheme.typography.labelLarge)
            Text(value, style = MaterialTheme.typography.titleLarge)
        }
    }
}
