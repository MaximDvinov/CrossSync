package com.cross.sync

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.media.projection.MediaProjectionConfig
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.cross.sync.syncing.network.ClipboardClient
import com.cross.sync.theme.AppTheme
import org.koin.android.ext.android.inject

class ScreenCaptureActivity : ComponentActivity() {
    private val client: ClipboardClient by inject()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val token = intent.getStringExtra(ScreenCaptureService.REQUEST_TOKEN)
        setCrossSyncContent {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(AppTheme.colors.background)
                    .safeDrawingPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                contentAlignment = Alignment.Center,
            ) {
                ScreenCaptureApproval(client, token, ::finish, Modifier.widthIn(max = 480.dp))
            }
        }
    }
}

@Composable
internal fun ScreenCaptureApproval(
    client: ClipboardClient,
    token: String?,
    onFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val pendingToken by client.observeScreenRequests().collectAsState()
    val targetName = client.screenTargetName().takeIf { pendingToken != null && pendingToken == token }
    val controlAvailable by ScreenControlService.isAvailable.collectAsState()
    var allowControl by rememberSaveable(token) { mutableStateOf(false) }
    var requestedControl by rememberSaveable(token) { mutableStateOf(false) }
    var confirming by rememberSaveable(token) { mutableStateOf(false) }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    var requestedNotifications by rememberSaveable(token) { mutableStateOf(false) }
    LaunchedEffect(targetName) {
        if (targetName != null && !requestedNotifications && Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestedNotifications = true
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    val confirm = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        confirming = false
        val data = result.data
        if (token != null && client.consumeScreenRequest(token) &&
            result.resultCode == Activity.RESULT_OK && data != null
        ) {
            val service = Intent(context, ScreenCaptureService::class.java)
                .putExtra(ScreenCaptureService.RESULT_CODE, result.resultCode)
                .putExtra(ScreenCaptureService.RESULT_DATA, data)
                .putExtra(ScreenCaptureService.REQUEST_TOKEN, token)
                .putExtra(ScreenCaptureService.ALLOW_CONTROL, requestedControl)
            ContextCompat.startForegroundService(context, service)
        }
        onFinished()
    }
    val decline = {
        token?.let(client::consumeScreenRequest)
        onFinished()
    }
    BackHandler(onBack = decline)
    ScreenSharingContent(
        macName = targetName,
        onContinue = {
            if (!confirming && client.observeScreenRequests().value == token) {
                val manager = context.getSystemService(MediaProjectionManager::class.java)
                requestedControl = allowControl && ScreenControlService.isAvailable.value
                val intent = if (requestedControl && Build.VERSION.SDK_INT >= 34) {
                    manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                } else {
                    manager.createScreenCaptureIntent()
                }
                confirming = true
                confirm.launch(intent)
            }
        },
        onClose = decline,
        modifier = modifier,
        controlOptions = {
            ScreenControlOptions(
                available = controlAvailable,
                allowed = allowControl,
                enabled = !confirming,
                onAllow = { allowControl = it },
                onOpenSettings = { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
            )
        },
    )
}
