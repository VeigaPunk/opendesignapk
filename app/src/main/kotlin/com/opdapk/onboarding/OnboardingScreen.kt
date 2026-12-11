package com.opdapk.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.weight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.Image
import com.opdapk.R
import com.opdapk.core.designsystem.theme.OpdSpacing

/** First run: what this app is, and the one thing it needs before anything works. */
@Composable
fun OnboardingScreen(onScan: () -> Unit, onManual: () -> Unit) {
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = OpdSpacing.xl, vertical = OpdSpacing.xxl),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.lg),
        ) {
            Spacer(Modifier.weight(1f).heightIn(min = OpdSpacing.xxl))
            Image(
                painter = painterResource(R.drawable.ic_splash_mark),
                contentDescription = null,
                modifier = Modifier.size(96.dp),
            )
            Text(
                text = "Your studio, on your desk",
                style = MaterialTheme.typography.displaySmall,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = "OPD Studio drives one gateway on the machine you already work on: image and video " +
                    "generation, design projects, and publishing to the platforms you use.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "Nothing leaves this phone but the request itself — provider keys stay on the gateway.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.weight(1f).heightIn(min = OpdSpacing.xl))
            Button(
                onClick = onScan,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            ) {
                Text("Scan the pairing code")
            }
            OutlinedButton(
                onClick = onManual,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            ) {
                Text("Enter the address instead")
            }
            Text(
                text = "Run opdgw pair on the host to get a code.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.heightIn(min = OpdSpacing.lg))
        }
    }
}
