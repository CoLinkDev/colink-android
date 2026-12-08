package com.colink.android.ui.auth

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.colink.android.R
import com.colink.android.ui.components.CoLinkTextField
import com.colink.android.ui.components.StateMessage
import com.colink.android.util.normalizeServerUrl

@Composable
fun AuthDialogContent(
    onAuthenticated: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: AuthViewModel = hiltViewModel(),
) {
    AuthContent(
        modifier = modifier
            .fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        onAuthenticated = onAuthenticated,
        viewModel = viewModel,
        onDismiss = onDismiss,
    )
}

@Composable
private fun AuthContent(
    modifier: Modifier,
    verticalArrangement: Arrangement.Vertical,
    onAuthenticated: () -> Unit,
    viewModel: AuthViewModel,
    onDismiss: (() -> Unit)?,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    var serverUrl by rememberSaveable { mutableStateOf("") }
    var identifier by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var rememberPassword by rememberSaveable { mutableStateOf(true) }
    var passwordAutofilled by remember { mutableStateOf(false) }
    var identifierAutofilled by remember { mutableStateOf(false) }
    var credentialRevision by remember { mutableStateOf(0) }
    var credentialsLoading by remember { mutableStateOf(false) }
    val normalizedUrl = normalizeServerUrl(serverUrl)
    var passwordVisible by rememberSaveable { mutableStateOf(false) }
    var localErrorResId by rememberSaveable { mutableStateOf<Int?>(null) }

    LaunchedEffect(settings.serverUrl) {
        if (serverUrl.isBlank()) {
            serverUrl = settings.serverUrl
        }
    }

    LaunchedEffect(normalizedUrl) {
        val target = normalizedUrl ?: return@LaunchedEffect
        val revision = credentialRevision
        credentialsLoading = true
        try {
            val saved = viewModel.savedCredential(target)
            // Do not overwrite manual edits made while DataStore/Keystore was loading.
            if (normalizeServerUrl(serverUrl) == target && credentialRevision == revision) {
                if (saved != null) {
                    identifier = saved.identifier
                    password = saved.password.orEmpty()
                    identifierAutofilled = true
                    passwordAutofilled = saved.password != null
                }
                rememberPassword = saved?.rememberPassword ?: true
            }
        } finally {
            credentialsLoading = false
        }
    }

    LaunchedEffect(uiState.authenticated) {
        if (uiState.authenticated) {
            onAuthenticated()
            viewModel.consumeAuthenticated()
        }
    }

    Column(
        modifier = modifier,
        verticalArrangement = verticalArrangement,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            CoLinkTextField(
                value = serverUrl,
                onValueChange = {
                    if (normalizeServerUrl(it) != normalizeServerUrl(serverUrl)) {
                        // Clear autofilled credentials synchronously, including invalid intermediate URLs.
                        // Preserve new manual input while the user continues editing an unknown server URL.
                        if (passwordAutofilled) password = ""
                        if (identifierAutofilled) identifier = ""
                        passwordAutofilled = false
                        identifierAutofilled = false
                        rememberPassword = true
                        passwordVisible = false
                        credentialRevision++
                    }
                    serverUrl = it
                },
                enabled = !uiState.loading,
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.server_url_label)) },
                leadingIcon = { Icon(Icons.Default.Dns, contentDescription = null) },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Next
                ),
                singleLine = true,
            )

            CoLinkTextField(
                value = identifier,
                onValueChange = { identifier = it; identifierAutofilled = false; credentialRevision++ },
                enabled = !uiState.loading,
                modifier = Modifier.fillMaxWidth().semantics { contentType = ContentType.Username },
                label = { Text(stringResource(R.string.email_or_username_label)) },
                leadingIcon = { Icon(Icons.Default.Person, contentDescription = null) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                singleLine = true,
            )

            CoLinkTextField(
                value = password,
                onValueChange = { password = it; passwordAutofilled = false; credentialRevision++ },
                enabled = !uiState.loading,
                modifier = Modifier.fillMaxWidth().semantics { contentType = ContentType.Password },
                label = { Text(stringResource(R.string.password_label)) },
                leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null) },
                visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done
                ),
                trailingIcon = {
                    IconButton(onClick = { passwordVisible = !passwordVisible }) {
                        Icon(
                            imageVector = if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = if (passwordVisible) stringResource(R.string.hide_password_desc) else stringResource(R.string.show_password_desc),
                        )
                    }
                },
                singleLine = true,
            )

            Row(
                modifier = Modifier.fillMaxWidth().toggleable(
                    value = rememberPassword,
                    enabled = !uiState.loading,
                    role = Role.Checkbox,
                    onValueChange = { rememberPassword = it; credentialRevision++ },
                ).padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = rememberPassword, onCheckedChange = null, enabled = !uiState.loading)
                Text(stringResource(R.string.remember_password), modifier = Modifier.padding(start = 8.dp))
            }

            val errorMsg = when {
                localErrorResId != null -> stringResource(localErrorResId!!)
                uiState.error != null -> uiState.error
                else -> null
            }
            StateMessage(errorMsg)

            if (onDismiss != null) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = {
                            localErrorResId = validate(
                                serverUrl = serverUrl,
                                identifier = identifier,
                                password = password,
                            )
                            if (localErrorResId != null) {
                                return@Button
                            }
                            val normalizedServerUrl = normalizeServerUrl(serverUrl) ?: return@Button
                            viewModel.login(normalizedServerUrl, identifier, password, rememberPassword)
                        },
                        enabled = !uiState.loading && !credentialsLoading,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(24.dp),
                    ) {
                        if (uiState.loading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                color = MaterialTheme.colorScheme.onPrimary,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Text(stringResource(R.string.login_btn))
                        }
                    }
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.cancel_btn))
                    }
                }
            } else {
                Button(
                    onClick = {
                        localErrorResId = validate(
                            serverUrl = serverUrl,
                            identifier = identifier,
                            password = password,
                        )
                        if (localErrorResId != null) {
                            return@Button
                        }
                        val normalizedServerUrl = normalizeServerUrl(serverUrl) ?: return@Button
                        viewModel.login(normalizedServerUrl, identifier, password, rememberPassword)
                    },
                    enabled = !uiState.loading && !credentialsLoading,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(24.dp),
                ) {
                    if (uiState.loading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            color = MaterialTheme.colorScheme.onPrimary,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text(stringResource(R.string.login_btn))
                    }
                }
            }
        }
    }
}

private fun validate(
    serverUrl: String,
    identifier: String,
    password: String,
): Int? {
    if (serverUrl.isBlank()) {
        return R.string.err_server_url_required
    }
    if (normalizeServerUrl(serverUrl) == null) {
        return R.string.err_server_url_invalid
    }
    if (identifier.isBlank()) {
        return R.string.err_email_or_username_required
    }
    if (password.isBlank()) {
        return R.string.err_password_required
    }
    return null
}
