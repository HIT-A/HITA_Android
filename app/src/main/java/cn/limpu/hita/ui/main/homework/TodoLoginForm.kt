package cn.limpu.hita.ui.main.homework

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import cn.limpu.hita.R
import cn.limpu.hita.data.source.preference.TodoLoginCredential
import cn.limpu.hita.data.source.preference.TodoLoginProvider
import cn.limpu.hita.ui.design.HitaPasswordField

internal val TodoLoginProvider.titleRes: Int
    get() = when (this) {
        TodoLoginProvider.GRADER -> R.string.grader_title
        TodoLoginProvider.GENIUSTA -> R.string.geniusta_title
    }

@Composable
internal fun TodoLoginPage(
    provider: TodoLoginProvider,
    loading: Boolean,
    error: Int?,
    content: @Composable ColumnScope.() -> Unit,
) {
    CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                Text(
                    stringResource(R.string.homework_platform_login, stringResource(provider.titleRes)),
                    Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    style = MaterialTheme.typography.titleLarge,
                )
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                val message = error?.let { stringResource(it) }
                    ?: if (loading) stringResource(R.string.todo_platform_loading, stringResource(provider.titleRes)) else null
                if (message != null) {
                    Text(
                        message,
                        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    )
                }
                content()
            }
        }
    }
}

/**
 * One instance per login attempt, held by the Activity. Neither the secret nor the automatic
 * submission is restored when Compose rebuilds the fields to display a progress or error message.
 */
internal class TodoLoginFormState(saved: TodoLoginCredential?, autoSubmit: Boolean) {
    var username by mutableStateOf(saved?.username.orEmpty())
        private set
    var password by mutableStateOf(saved?.password.orEmpty())
        private set
    var remembered by mutableStateOf(saved != null)
    var hasSaved by mutableStateOf(saved != null)
        private set
    private var expectedId = saved?.accountId
    private var pendingAuto = autoSubmit && saved != null

    val canSubmit get() = username.isNotBlank() && password.isNotEmpty()

    fun editUsername(value: String) {
        if (value.length > 255 || value == username) return
        if (expectedId != null) password = ""
        markEdited()
        username = value
    }

    fun editPassword(value: String) {
        if (value.length > 1024 || value == password) return
        markEdited()
        password = value
    }

    private fun markEdited() {
        pendingAuto = false
        if (expectedId != null) remembered = false
        expectedId = null
    }

    fun forgotten() {
        hasSaved = false
        if (expectedId != null) {
            username = ""
            password = ""
        }
        markEdited()
    }

    fun submit(automatic: Boolean = false, onLogin: (String, String, Boolean, String?) -> Unit) {
        if (automatic && !pendingAuto) return
        pendingAuto = false
        if (!canSubmit) return
        val secret = password
        password = ""
        onLogin(username.trim(), secret, remembered, expectedId)
    }
}

/** Visible only for a verified Grader form or the independent GeniusTA sign-in endpoint. */
@Composable
internal fun TodoLoginForm(
    provider: TodoLoginProvider,
    form: TodoLoginFormState,
    busy: Boolean,
    onForget: () -> Unit,
    onLogin: (String, String, Boolean, String?) -> Unit,
    onDismiss: () -> Unit,
    onUseWeb: (() -> Unit)? = null,
) {
    val enabled = !busy
    val genius = provider == TodoLoginProvider.GENIUSTA
    val canSubmit = enabled && form.canSubmit
    LaunchedEffect(form) {
        if (!busy) form.submit(automatic = true, onLogin = onLogin)
    }
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = form.username,
                onValueChange = form::editUsername,
                label = { Text(stringResource(if (genius) R.string.geniusta_username else R.string.todo_platform_username)) },
                modifier = Modifier.fillMaxWidth(),
                enabled = enabled,
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            )
            HitaPasswordField(
                value = form.password,
                onValueChange = form::editPassword,
                label = { Text(stringResource(if (genius) R.string.geniusta_password else R.string.password)) },
                modifier = Modifier.fillMaxWidth(),
                enabled = enabled,
                imeAction = ImeAction.Done,
                keyboardActions = KeyboardActions(onDone = { if (canSubmit) form.submit(onLogin = onLogin) }),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = form.remembered, enabled = enabled, onCheckedChange = { form.remembered = it })
                Text(stringResource(R.string.todo_platform_remember_password))
            }
            if (form.hasSaved) {
                TextButton(onClick = onForget, enabled = enabled) {
                    Text(stringResource(R.string.todo_platform_forget_password))
                }
            }
            if (onUseWeb != null) {
                TextButton(onClick = onUseWeb, enabled = enabled) { Text(stringResource(R.string.grader_open_web)) }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.homework_cancel)) }
            Button(onClick = { form.submit(onLogin = onLogin) }, enabled = canSubmit) {
                Text(stringResource(R.string.homework_platform_sign_in))
            }
        }
    }
}
