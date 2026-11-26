package krazy.books.reader.ui.components

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import krazy.books.reader.model.SecuritySettings
import krazy.books.reader.services.security.SecurityManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SecurityLockOverlay(
    securitySettings: SecuritySettings,
    canUseBiometric: Boolean,
    onRequestBiometric: () -> Unit,
    onUnlocked: () -> Unit,
    modifier: Modifier = Modifier
) {
    var password by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var verifying by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier
                .padding(24.dp)
                .widthIn(max = 420.dp)
                .fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = "Locked",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(44.dp)
                )
                Text("Unlock Krazy Reader", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "Protected with Argon2id (80 MiB) & Android Keystore",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it; errorMsg = null },
                    label = { Text("Passcode") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("lock_password_input")
                )

                errorMsg?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (securitySettings.biometricEnabled && canUseBiometric) {
                        OutlinedButton(
                            onClick = onRequestBiometric,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("biometric_unlock_button")
                        ) {
                            Icon(Icons.Default.Fingerprint, contentDescription = "Biometric")
                            Spacer(Modifier.size(6.dp))
                            Text("Biometric")
                        }
                    }
                    Button(
                        enabled = !verifying && password.isNotEmpty(),
                        onClick = {
                            verifying = true
                            val chars = password.toCharArray()
                            scope.launch {
                                val ok = withContext(Dispatchers.Default) {
                                    SecurityManager.verifyPasswordArgon2id(
                                        password = chars,
                                        expectedHashBase64 = securitySettings.passwordHashBase64,
                                        saltBase64 = securitySettings.saltBase64,
                                        memoryKiB = securitySettings.argon2MemoryKiB
                                    )
                                }
                                chars.fill('\u0000')
                                verifying = false
                                if (ok) onUnlocked() else errorMsg = "Incorrect passcode"
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("password_unlock_button")
                    ) {
                        Text(if (verifying) "Checking..." else "Unlock")
                    }
                }
                Spacer(Modifier.height(4.dp))
            }
        }
    }
}
