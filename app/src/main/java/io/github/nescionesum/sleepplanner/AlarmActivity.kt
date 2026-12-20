package io.github.nescionesum.sleepplanner

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import java.time.Instant

class AlarmActivity : ComponentActivity() {
    private val closer = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ContextCompat.registerReceiver(this, closer, IntentFilter(CLOSE), ContextCompat.RECEIVER_NOT_EXPORTED)
        val reason = intent.getStringExtra("reason") ?: ""
        setContent {
            SleepTheme {
                Column(
                    Modifier.fillMaxSize().background(Color(0xFF101418)).padding(32.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(Fmt.time(Instant.now()), fontSize = 64.sp, color = Color.White)
                    Spacer(Modifier.height(8.dp))
                    Text(reason, fontSize = 18.sp, color = Color(0xFFB8C4D6))
                    Spacer(Modifier.height(48.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        OutlinedButton(onClick = { WakeReceiver.snooze(this@AlarmActivity); finish() }) {
                            Text("Snooze ${Prefs(this@AlarmActivity).snoozeMin} min")
                        }
                        Button(onClick = { WakeReceiver.stop(this@AlarmActivity); finish() }) {
                            Text("Dismiss")
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        unregisterReceiver(closer)
        super.onDestroy()
    }

    companion object {
        const val CLOSE = "io.github.nescionesum.sleepplanner.CLOSE_ALARM"
    }
}
