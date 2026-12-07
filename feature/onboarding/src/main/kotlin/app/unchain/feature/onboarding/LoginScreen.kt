package app.unchain.feature.onboarding

import android.graphics.Bitmap
import android.graphics.Color
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.PhonelinkLock
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.unchain.core.common.asUnchain
import app.unchain.core.model.LoginProgress
import app.unchain.core.ui.ConfirmDialog
import app.unchain.core.ui.HeroCard
import app.unchain.core.ui.Hint
import app.unchain.core.ui.LocalServices
import app.unchain.core.ui.Notice
import app.unchain.core.ui.PillBadge
import app.unchain.core.ui.R
import app.unchain.core.ui.Screen
import app.unchain.core.ui.ScrollColumn
import app.unchain.core.ui.SectionHeader
import app.unchain.core.ui.SurfaceCard
import app.unchain.core.ui.copyToClipboard
import app.unchain.core.ui.errorLabel
import app.unchain.core.ui.openWeb
import app.unchain.core.ui.rememberActions
import app.unchain.protocol.nostr.Nip19
import app.unchain.protocol.nostr.Nip19Entity
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private fun qrCode(text: String, size: Int = 640): Bitmap {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 2))
    val pixels = IntArray(size * size) { index -> if (matrix[index % size, index / size]) Color.BLACK else Color.WHITE }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.RGB_565)
}

@Composable
fun LoginScreen(onBack: () -> Unit, onDone: () -> Unit) {
    val services = LocalServices.current
    val actions = rememberActions()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val authorization by services.accounts.active.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    var signers by remember { mutableStateOf(services.login.installedSigners()) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                signers = services.login.installedSigners()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var busy by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableStateOf<LoginProgress?>(null) }
    var offer by remember { mutableStateOf<String?>(null) }
    // Never saved with the instance state: secrets must not reach disk in clear text.
    var bunker by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var confirmSecret by remember { mutableStateOf(false) }
    val invalidKey = stringResource(R.string.invalid_nsec)
    val noSignerApp = stringResource(R.string.no_signer_for_link)
    val scanPrompt = stringResource(R.string.scan_bunker)

    fun reset() {
        busy = null
        progress = null
        offer = null
    }

    // The job is the work itself, so "Cancel" really stops waiting for the signer.
    fun login(block: suspend () -> Unit) {
        busy?.cancel()
        busy = scope.launch {
            try {
                block()
                reset()
                onDone()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                reset()
                actions.message(context.getString(errorLabel(error.asUnchain().code)))
            }
        }
    }

    fun connectBunker(uri: String) = login {
        services.login.loginWithBunker(uri.trim()) { progress = it }
        bunker = ""
    }

    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        result.contents?.trim()?.takeIf { it.startsWith("bunker://") }?.let {
            bunker = it
            connectBunker(it)
        }
    }

    Screen(title = stringResource(R.string.add_account), onBack = onBack) { modifier ->
        ScrollColumn(modifier) {
            if (busy != null) {
                SurfaceCard {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                        strokeCap = StrokeCap.Round,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Hint(stringResource(R.string.waiting_for_signer), Modifier.weight(1f))
                        TextButton(onClick = {
                            busy?.cancel()
                            reset()
                        }) { Text(stringResource(R.string.cancel)) }
                    }
                }
            }
            (progress as? LoginProgress.ApprovalRequired)?.let { request ->
                SurfaceCard {
                    Notice(stringResource(R.string.approval_required))
                    FilledTonalButton(
                        onClick = { context.openWeb(request.url) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.open_approval_page)) }
                    Hint(request.url)
                }
            }

            HeroCard {
                SectionHeader(
                    stringResource(R.string.signer_app),
                    icon = Icons.Outlined.PhonelinkLock,
                    badge = "NIP-55",
                )
                if (signers.isNotEmpty()) {
                    signers.forEach { signer ->
                        Button(
                            onClick = { login { services.login.loginWithSignerApp(signer.packageName) } },
                            enabled = busy == null,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Outlined.Key, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.continue_with, signer.label))
                        }
                    }
                } else {
                    // Always allow invoking Amber / any NIP-55 handler directly via nostrsigner: even if hidden by package visibility.
                    Button(
                        onClick = { login { services.login.loginWithSignerApp("") } },
                        enabled = busy == null,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Outlined.Key, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.continue_with, "Amber"))
                    }
                    Hint(stringResource(R.string.no_signer_installed))
                    OutlinedButton(
                        onClick = { context.openWeb("https://github.com/greenart7c3/Amber/releases") },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Amber (GitHub)")
                    }
                }
            }

            SurfaceCard {
                SectionHeader(stringResource(R.string.signer_bunker), icon = Icons.Outlined.QrCode2)
                OutlinedTextField(
                    bunker, { bunker = it },
                    label = { Text("bunker://") },
                    maxLines = 3,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                    trailingIcon = {
                        IconButton(onClick = {
                            scanner.launch(
                                ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt(scanPrompt)
                                    .setBeepEnabled(false).setOrientationLocked(false),
                            )
                        }) { Icon(Icons.Outlined.QrCodeScanner, contentDescription = stringResource(R.string.scan_qr)) }
                    },
                )
                Button(
                    onClick = { connectBunker(bunker) },
                    enabled = busy == null && bunker.trim().startsWith("bunker://"),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.connect)) }
                OutlinedButton(
                    onClick = {
                        login {
                            services.login.loginWithNostrConnect(emptyList()) { update ->
                                progress = update
                                if (update is LoginProgress.WaitingForSigner) offer = update.connectionUri
                            }
                        }
                    },
                    enabled = busy == null,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.show_connection_code)) }
                offer?.let { uri ->
                    val code = remember(uri) { qrCode(uri).asImageBitmap() }
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        // Crisp white backing guarantees QR codes stay scannable on every dark theme.
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(20.dp))
                                .background(androidx.compose.ui.graphics.Color.White)
                                .padding(12.dp),
                        ) {
                            Image(
                                code,
                                contentDescription = stringResource(R.string.connection_code),
                                modifier = Modifier.widthIn(max = 260.dp).fillMaxWidth().aspectRatio(1f),
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        FilledTonalButton(
                            onClick = { context.copyToClipboard(uri, sensitive = true) },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f),
                        ) { Text(stringResource(R.string.copy)) }
                        FilledTonalButton(
                            onClick = { if (!context.openSignerLink(uri)) actions.message(noSignerApp) },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f),
                        ) { Text(stringResource(R.string.open_in_signer)) }
                    }
                }
            }

            TextButton(onClick = { advanced = !advanced }) {
                Text(stringResource(if (advanced) R.string.hide_advanced else R.string.advanced))
            }
            AnimatedVisibility(visible = advanced) {
                SurfaceCard {
                    SectionHeader(stringResource(R.string.import_nsec), icon = Icons.Outlined.Key)
                    Notice(stringResource(R.string.nsec_warning))
                    SecureWindow()
                    OutlinedTextField(
                        secret, { secret = it.trim().take(100) },
                        label = { Text("nsec1…") },
                        singleLine = true,
                        shape = MaterialTheme.shapes.medium,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedButton(
                        onClick = {
                            if (Nip19.decode(secret) is Nip19Entity.Nsec) confirmSecret = true else actions.message(invalidKey)
                        },
                        enabled = busy == null && secret.isNotEmpty(),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.import_action)) }
                }
            }
            Hint(stringResource(R.string.guest_explanation), Modifier.padding(top = 4.dp))
            // Reading the state keeps the screen current if a login finishes elsewhere.
            authorization?.name?.let { Hint(stringResource(R.string.signed_in_as, it)) }
        }
    }

    if (confirmSecret) {
        ConfirmDialog(
            title = stringResource(R.string.import_nsec),
            text = stringResource(R.string.nsec_warning),
            confirm = stringResource(R.string.import_action),
            onConfirm = {
                val key = secret
                secret = ""
                login { services.login.loginWithSecretKey(key) }
            },
            onDismiss = { confirmSecret = false },
        )
    }
}

/** Blocks screenshots and screen recording while a private key may be visible. */
@Composable
private fun SecureWindow() {
    val view = LocalView.current
    DisposableEffect(view) {
        var context = view.context
        while (context is android.content.ContextWrapper && context !is android.app.Activity) context = context.baseContext
        val window = (context as? android.app.Activity)?.window
        window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) }
    }
}
