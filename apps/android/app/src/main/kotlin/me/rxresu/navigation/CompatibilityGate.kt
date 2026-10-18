package me.rxresu.navigation

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.UpdateAvailability
import kotlinx.coroutines.launch
import me.rxresu.MainViewModel
import me.rxresu.R
import me.rxresu.core.AppCompatibility

@Composable
fun AppRoot(model: MainViewModel) {
    val ui by model.ui.collectAsStateWithLifecycle()
    val session by model.auth.session.collectAsStateWithLifecycle()
    val answers by AppCompatibility.answers.collectAsStateWithLifecycle()
    val origin = session?.origin ?: ui.origin
    val answer = answers[origin]
    var picking by remember { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(origin, ui.server) {
        if (ui.server != null) picking = false
        AppCompatibility.refresh(origin)
    }
    DisposableEffect(lifecycle, origin) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) scope.launch { AppCompatibility.refresh(origin) }
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }
    if (AppCompatibility.blocked(AppCompatibility.build, answer?.minimum) && !picking) {
        BackHandler {} // Gate cannot be dismissed into authenticated content.
        UpdateGate {
            picking = true
            model.gateChangeServer()
        }
    } else {
        Column {
            if (answer?.serverTooOld == true) {
                Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                    Text(stringResource(R.string.compatibility_old_server), Modifier.fillMaxWidth().padding(16.dp))
                }
            }
            Box(Modifier.weight(1f)) { AppContent(model) }
        }
    }
}

@Composable
private fun UpdateGate(changeServer: () -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val manager = remember { AppUpdateManagerFactory.create(context) }
    fun listing() {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, "market://details?id=me.rxresu".toUri()))
        } catch (_: ActivityNotFoundException) {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, "https://play.google.com/store/apps/details?id=me.rxresu".toUri()))
            } catch (_: ActivityNotFoundException) { /* Keep gate and Change server usable. */ }
        }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == com.google.android.play.core.install.model.ActivityResult.RESULT_IN_APP_UPDATE_FAILED) listing()
    }
    fun update() {
        val installer = runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 30) context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
            else {
                @Suppress("DEPRECATION")
                context.packageManager.getInstallerPackageName(context.packageName)
            }
        }.getOrNull()
        if (installer != "com.android.vending") { listing(); return }
        manager.appUpdateInfo.addOnSuccessListener { info ->
            if ((info.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE ||
                    info.updateAvailability() == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS) &&
                info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE)) {
                try {
                    if (!manager.startUpdateFlowForResult(info, launcher, AppUpdateOptions.newBuilder(AppUpdateType.IMMEDIATE).build())) listing()
                } catch (_: Exception) { listing() }
            } else listing()
        }.addOnFailureListener { listing() }
    }
    // Play requires resuming an interrupted immediate update on return to foreground.
    val lifecycle = LocalLifecycleOwner.current
    DisposableEffect(lifecycle, activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                manager.appUpdateInfo.addOnSuccessListener { info ->
                    if (info.updateAvailability() == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS) {
                        runCatching { manager.startUpdateFlowForResult(info, launcher, AppUpdateOptions.newBuilder(AppUpdateType.IMMEDIATE).build()) }
                    }
                }
            }
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(32.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            Text(stringResource(R.string.compatibility_title), style = MaterialTheme.typography.headlineLarge, modifier = Modifier.semantics { heading() })
            Text(stringResource(R.string.compatibility_explanation))
            Button(onClick = { update() }) { Text(stringResource(R.string.compatibility_update)) }
            OutlinedButton(onClick = changeServer) { Text(stringResource(R.string.compatibility_change_server)) }
        }
    }
}
