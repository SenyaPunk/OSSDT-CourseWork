// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.ui.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay
import ru.senyapunk.devsyncmessenger.presentation.*
import ru.senyapunk.devsyncmessenger.ui.components.*
import ru.senyapunk.devsyncmessenger.ui.theme.Palette

@Composable
internal fun AuthScreen(
    screen: WorkspaceScreen,
    state: WorkspaceState,
    model: WorkspaceViewModel,
    modifier: Modifier,
) {
    when (screen) {
        WorkspaceScreen.WELCOME -> WelcomeScreen(state, model, modifier)
        WorkspaceScreen.SIGN_IN -> SignInScreen(model, modifier)
        WorkspaceScreen.CREATE_ACCOUNT -> CreateAccountScreen(model, modifier)
        WorkspaceScreen.VERIFY_EMAIL -> VerifyEmailScreen(state, model, modifier)
        WorkspaceScreen.RESET_PASSWORD -> ResetPasswordScreen(model, modifier)
        else -> Unit
    }
}

@Composable
private fun WelcomeScreen(state: WorkspaceState, model: WorkspaceViewModel, modifier: Modifier) {
    PageBody(modifier) {
        Spacer(Modifier.height(30.dp))
        Text("DevSync", fontSize = 24.sp, color = Palette.Text, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(52.dp))
        Text(
            "Build together\nwithout the noise",
            fontSize = 29.sp,
            lineHeight = 35.sp,
            fontWeight = FontWeight.Bold,
            color = Palette.Text,
        )
        Spacer(Modifier.height(24.dp))
        BodyText("A focused messenger for engineering teams,\nprojects and release conversations.")
        Spacer(Modifier.height(24.dp))
        InfoCard(
            "Your engineering workspace",
            "Sign in to your team. Email delivery depends on server configuration.",
            color = Palette.Green,
        )
        Spacer(Modifier.weight(1f))
        PrimaryButton("Create account", { model.open(WorkspaceScreen.CREATE_ACCOUNT) })
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = { model.open(WorkspaceScreen.SIGN_IN) },
            modifier = Modifier.fillMaxWidth().height(52.dp),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Palette.Card),
        ) {
            Text("Sign in", color = Palette.Text)
        }
        if (state.accountMode) {
            Spacer(Modifier.height(12.dp))
            GitHubButton(model::startGitHub)
        }

        Spacer(Modifier.weight(1f))
        BodyText("MIREA / Kubinskiy A.I.", horizontalArr = Arrangement.Center)
    }
}

@Composable
private fun SignInScreen(model: WorkspaceViewModel, modifier: Modifier) {
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    PageBody(modifier) {
        Spacer(Modifier.height(35.dp))
        BodyText("Use your workspace account to continue.")
        Spacer(Modifier.height(28.dp))
        DesignField(
            "Work email",
            email,
            { email = it },
            "arseniy@example.com",
            email = true,
            maxLength = 254,
        )
        DesignField("Password", password, { password = it }, password = true, maxLength = 128)
        TextButton(onClick = { model.open(WorkspaceScreen.RESET_PASSWORD) }) {
            Text("Forgot password?", color = Palette.Cyan)
        }
        Spacer(Modifier.height(24.dp))
        PrimaryButton(
            "Sign in",
            {
                model.signIn(email, password)
                password = ""
            },
            cyan = true,
        )
        Spacer(Modifier.height(30.dp))
        HorizontalDivider(color = Palette.Card)
        GitHubButton(model::startGitHub)
        Spacer(Modifier.weight(1f))
        LinkButton("New here? Create an account") { model.open(WorkspaceScreen.CREATE_ACCOUNT) }
    }
}

@Composable
private fun GitHubButton(onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, Palette.Muted),
    ) {
        Text("Continue with GitHub", color = Palette.Text)
    }
}

@Composable
private fun CreateAccountScreen(model: WorkspaceViewModel, modifier: Modifier) {
    var name by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    // passwords never enter SavedStateHandle/rememberSaveable, logs or preferences.
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    PageBody(modifier) {
        Spacer(Modifier.height(28.dp))
        BodyText("Set up your workspace identity.")
        Spacer(Modifier.height(20.dp))
        DesignField("Full name", name, { name = it }, "Arseniy Kubinskiy", maxLength = 80)
        DesignField(
            "Work email",
            email,
            { email = it },
            "arseniy@mirea.ru",
            email = true,
            maxLength = 254,
        )
        DesignField("Password", password, { password = it }, password = true, maxLength = 128)
        DesignField(
            "Confirm password",
            confirmation,
            { confirmation = it },
            password = true,
            maxLength = 128,
        )
        Spacer(Modifier.height(20.dp))
        BodyText(
            "Your password must contain 8-128 characters. Your account will get its own workspace."
        )
        Spacer(Modifier.height(28.dp))
        PrimaryButton("Continue", { model.registerPreview(name, email, password, confirmation) })
        Spacer(Modifier.weight(1f))
        LinkButton("Already have an account? Sign in") { model.open(WorkspaceScreen.SIGN_IN) }
    }
}

@Composable
private fun VerifyEmailScreen(
    state: WorkspaceState,
    model: WorkspaceViewModel,
    modifier: Modifier,
) {
    val context = LocalContext.current
    var code by remember { mutableStateOf("") }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.verificationResendAt) {
        now = System.currentTimeMillis()
        while (now < state.verificationResendAt) {
            delay(1000)
            now = System.currentTimeMillis()
        }
    }
    val remaining = ((state.verificationResendAt - now + 999) / 1000).coerceAtLeast(0)
    PageBody(modifier) {
        Spacer(Modifier.height(24.dp))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            DesignIcon("✉", Palette.Cyan, Modifier.size(42.dp))
        }
        Spacer(Modifier.height(20.dp))
        Text(
            "Confirm your email",
            color = Palette.Text,
            fontSize = 25.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            if (state.verificationSent) "We sent a 6-digit code to"
            else "Send a verification code to",
            color = Palette.Muted,
            fontSize = 14.sp,
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center,
        )
        Text(
            state.pendingEmail,
            color = Palette.Text,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(22.dp))
        BodyText(
            "Verify your email to join your workspace. The code is valid for 10 minutes. Check Spam if the email hasn't arrived."
        )
        Spacer(Modifier.height(12.dp))
        DesignField(
            "6-digit code",
            code,
            { code = it.filter { char -> char in '0'..'9' }.take(6) },
            placeholder = "000000",
            numeric = true,
            maxLength = 16,
            enabled = !state.mutating,
        )
        state.verificationError?.let { error ->
            Text(
                error,
                color = Palette.Muted,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            )
        }
        Spacer(Modifier.height(20.dp))
        PrimaryButton(
            if (state.mutating) "Please wait…" else "Verify email",
            { model.verifyEmail(code) },
            cyan = true,
            enabled = code.length == 6 && !state.mutating,
        )
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            TextButton(
                onClick = model::requestVerification,
                enabled = !state.mutating && remaining == 0L,
            ) {
                Text(
                    if (remaining > 0) "Resend code in " + remaining + "s"
                    else if (state.verificationSent) "Resend code" else "Send code",
                    color = if (remaining > 0) Palette.Muted else Palette.Cyan,
                )
            }
        }
        LinkButton("Open mail app") {
            try {
                context.startActivity(
                    Intent(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_APP_EMAIL)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: ActivityNotFoundException) {
                model.notify("No email app is installed. You can open your email in a browser.")
            }
        }
        LinkButton("Sign out") { model.signOut() }
        Spacer(Modifier.height(24.dp))
        Text(
            "1  -  2  -  3",
            color = Palette.Muted,
            fontSize = 13.sp,
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center,
        )
        Text(
            "Account  /  Workspace  /  Ready",
            color = Palette.Muted,
            fontSize = 13.sp,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun ResetPasswordScreen(model: WorkspaceViewModel, modifier: Modifier) {
    var code by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    PageBody(modifier) {
        Spacer(Modifier.height(42.dp))
        Text(
            "Forgot your password?",
            fontSize = 24.sp,
            color = Palette.Text,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(60.dp))
        BodyText("Enter your work email to request a reset link.")
        Spacer(Modifier.height(24.dp))
        DesignField(
            "Work email",
            email,
            { email = it },
            "arseniy@example.com",
            email = true,
            maxLength = 254,
        )
        Spacer(Modifier.height(26.dp))
        PrimaryButton("Send reset link", { model.resetPassword(email) })
        Spacer(Modifier.height(20.dp))
        DesignField("Reset code", code, { code = it }, maxLength = 43)
        DesignField("New password", password, { password = it }, password = true, maxLength = 128)
        LinkButton("Apply new password") { model.confirmReset(code, password) }
        LinkButton("Back to sign in") { model.back() }
        Spacer(Modifier.height(45.dp))
        InfoCard(
            "Account recovery",
            "Recovery codes expire after 30 minutes and can be used once. Email delivery must be configured on the server.",
            color = Palette.Green,
        )
    }
}
