package com.fcyber.chat.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fcyber.chat.core.net.RelayState
import com.fcyber.chat.core.wire.MoveWire
import com.fcyber.chat.feature.qr.qrBitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.fcyber.chat.feature.qr.ScanQrScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Transferir a teléfono nuevo" screens (owner 2026-12-28). Spanish first; English for an English
 * profile. The irreversible step on the old phone always goes through one last confirmation that
 * says, in plain words, that this phone will stop working with the account.
 */

/** "1 contacto" / "3 contactos" (and English), for the counts on these screens. */
private fun countText(es: Boolean, n: Int, oneEs: String, manyEs: String, oneEn: String, manyEn: String): String =
    "$n " + if (es) (if (n == 1) oneEs else manyEs) else (if (n == 1) oneEn else manyEn)

private fun transferError(es: Boolean, reason: String): String = when (reason) {
    "bad_qr" -> if (es) "Ese no es un código de transferencia de FCyber Chat." else "That is not an FCyber Chat transfer code."
    "same_phone" -> if (es) "Ese código es de este mismo teléfono." else "That code is from this same phone."
    "not_found", "qr_mismatch", "bad_bundle" -> if (es) "No se pudo comprobar el teléfono nuevo. Asegúrate de que tenga la app abierta y conectada, y vuelve a escanear." else "The new phone could not be checked. Make sure its app is open and connected, then scan again."
    "network_error" -> if (es) "Sin conexión. Conéctate y vuelve a intentarlo." else "No connection. Connect and try again."
    "not_empty" -> if (es) "Este teléfono ya tiene contactos: la transferencia solo se puede recibir en una app recién instalada." else "This phone already has contacts: a transfer can only be received on a freshly installed app."
    "no_answer" -> if (es) "El teléfono nuevo no confirmó. En este teléfono no se borró nada. Revisa que el nuevo tenga la app abierta y conectada; si confirma ahora, la transferencia termina sola." else "The new phone did not confirm. Nothing was erased on this phone. Check the new phone has the app open and connected; if it confirms now, the transfer finishes on its own."
    "wrong_sender", "bad_chain", "bad_package", "import_failed" -> if (es) "Lo recibido no es una transferencia válida de tu teléfono anterior. No se guardó nada. Cancela y vuelve a empezar en los dos teléfonos." else "What arrived is not a valid transfer from your previous phone. Nothing was saved. Cancel and start again on both phones."
    "send_failed" -> if (es) "No se pudo enviar. En este teléfono no se borró nada. Revisa la conexión y vuelve a empezar." else "Could not send. Nothing was erased on this phone. Check the connection and start again."
    "too_big" -> if (es) "Hay demasiados datos para transferir." else "There is too much data to transfer."
    else -> (if (es) "No se pudo completar la transferencia" else "The transfer could not be completed") + " ($reason)."
}

/** NEW phone: shows the transfer QR + code and waits for the old phone. */
@Composable
fun TransferInScreen(session: ChatSession?, relayState: RelayState, lang: String, onCancel: () -> Unit, onFinished: () -> Unit) {
    val es = lang != "en"
    val state by (session?.transfer ?: remember { kotlinx.coroutines.flow.MutableStateFlow<ChatSession.Transfer>(ChatSession.Transfer.Idle) }).collectAsState()
    var error by remember { mutableStateOf<String?>(null) }
    // Audit 2026-12-29: the phone's Back button closed the app in the middle of receiving. While
    // receiving it does nothing; otherwise it does what "Cancelar" does.
    androidx.activity.compose.BackHandler {
        if (state !is ChatSession.Transfer.InReceiving && state !is ChatSession.Transfer.InDone) onCancel()
    }
    LaunchedEffect(session, relayState) {
        val s = session ?: return@LaunchedEffect
        if (relayState != RelayState.Ready || s.transfer.value !is ChatSession.Transfer.Idle) return@LaunchedEffect
        try {
            withContext(Dispatchers.IO) { s.startTransferIn() }
            error = null
        } catch (e: Exception) {
            error = transferError(es, (e as? com.fcyber.chat.core.crypto.ChatError)?.message ?: "start_failed")
        }
    }
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(if (es) "Transferir desde mi teléfono anterior" else "Transfer from my previous phone", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        when (val st = state) {
            is ChatSession.Transfer.InWaiting -> {
                Text(
                    if (es) "En tu teléfono anterior abre FCyber Chat → Ajustes → «Transferir a teléfono nuevo» y escanea este código."
                    else "On your previous phone open FCyber Chat → Settings → \"Transfer to new phone\" and scan this code.",
                    textAlign = TextAlign.Center,
                )
                val bmp = remember(st.qrText) { qrBitmap(st.qrText).asImageBitmap() }
                Image(bitmap = bmp, contentDescription = if (es) "Código de transferencia" else "Transfer code", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth(0.8f).aspectRatio(1f))
                Text(if (es) "Código de verificación" else "Verification code", style = MaterialTheme.typography.labelLarge)
                Text(st.code.chunked(3).joinToString(" "), fontSize = 34.sp, fontWeight = FontWeight.Bold)
                Text(
                    if (es) "El teléfono anterior debe mostrar este mismo número. No le muestres este código a nadie más."
                    else "Your previous phone must show this same number. Do not show this code to anyone else.",
                    textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall,
                )
            }
            is ChatSession.Transfer.InReceiving -> {
                CircularProgressIndicator()
                Text((if (es) "Recibiendo tu cuenta… " else "Receiving your account… ") + "${st.got}/${st.total}")
            }
            is ChatSession.Transfer.InDone -> {
                Text("✅", fontSize = 48.sp)
                Text(
                    if (es) "Listo: ${countText(true, st.contacts, "contacto", "contactos", "", "")} y ${countText(true, st.groups, "grupo", "grupos", "", "")}. Tus contactos verán que te cambiaste de teléfono; tu teléfono anterior deja de funcionar con esta cuenta en unos segundos."
                    else "Done: ${countText(false, st.contacts, "", "", "contact", "contacts")} and ${countText(false, st.groups, "", "", "group", "groups")}. Your contacts will see you changed phones; your previous phone stops working with this account in a few seconds.",
                    textAlign = TextAlign.Center,
                )
                Button(onClick = onFinished) { Text(if (es) "Empezar" else "Start") }
            }
            is ChatSession.Transfer.Failed -> Text(transferError(es, st.reason), color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
            else -> {
                if (error == null) {
                    CircularProgressIndicator()
                    Text(if (es) "Conectando…" else "Connecting…")
                }
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center) }
        // Always offered until done: if the old phone stops half-way, this screen must not be a dead end.
        if (state !is ChatSession.Transfer.InDone) {
            TextButton(onClick = onCancel) { Text(if (es) "Cancelar" else "Cancel") }
        }
    }
}

/** OLD phone: explanation → device unlock → scan → compare code → final confirmation → send → done. */
@Composable
fun TransferOutScreen(
    session: ChatSession?,
    lang: String,
    requireUnlock: (onOk: () -> Unit) -> Unit,
    onExit: () -> Unit,
    onAccountGone: () -> Unit,
) {
    val es = lang != "en"
    val scope = rememberCoroutineScope()
    val state by (session?.transfer ?: remember { kotlinx.coroutines.flow.MutableStateFlow<ChatSession.Transfer>(ChatSession.Transfer.Idle) }).collectAsState()
    var step by remember { mutableStateOf("intro") }
    var understood by remember { mutableStateOf(false) }
    // Audit 2026-12-29: while the account is going out (or is gone), the phone's Back button does nothing,
    // so the person keeps seeing the progress and the final "Listo".
    androidx.activity.compose.BackHandler(
        enabled = state is ChatSession.Transfer.OutSending || state is ChatSession.Transfer.OutNotifying || state is ChatSession.Transfer.OutDone,
    ) {}
    var scanError by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    var finalConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(state) {
        if (state is ChatSession.Transfer.OutDone) {
            kotlinx.coroutines.delay(8_000L)
            onAccountGone()
        }
    }

    // The scanner scrolls on its own: never nest it inside another vertical scroll (that crashes Compose).
    val scanning = step == "scan" && state !is ChatSession.Transfer.Failed
    Column(
        modifier = (if (scanning) Modifier.fillMaxSize() else Modifier.fillMaxSize().verticalScroll(rememberScrollState())).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        when (val st = state) {
            is ChatSession.Transfer.OutSending, is ChatSession.Transfer.OutNotifying -> {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp))
                    Text(
                        if (st is ChatSession.Transfer.OutSending) (if (es) "Enviando tu cuenta al teléfono nuevo…" else "Sending your account to the new phone…")
                        else (if (es) "Avisando a tus contactos…" else "Telling your contacts…"),
                    )
                }
                Text(
                    if (es) "Deja los dos teléfonos con la app abierta y conectados hasta que termine."
                    else "Keep both phones with the app open and connected until it finishes.",
                    style = MaterialTheme.typography.bodySmall,
                )
                return@Column
            }
            is ChatSession.Transfer.OutDone -> {
                Text("✅", fontSize = 48.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
                Text(
                    if (es) "Listo. Tu cuenta ya está en el teléfono nuevo. Este teléfono dejó de funcionar con esa cuenta y sus datos se borraron."
                    else "Done. Your account is now on the new phone. This phone no longer works with that account and its data was erased.",
                    textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
                )
                return@Column
            }
            is ChatSession.Transfer.Failed -> {
                Text(transferError(es, st.reason), color = MaterialTheme.colorScheme.error)
                Button(onClick = { session?.cancelTransfer(); step = "intro"; understood = false }) { Text(if (es) "Volver a empezar" else "Start over") }
                return@Column
            }
            else -> Unit
        }

        when (step) {
            "intro" -> {
                Text(if (es) "Transferir a teléfono nuevo" else "Transfer to new phone", style = MaterialTheme.typography.titleLarge)
                Text(
                    if (es) "Pasa tus contactos, grupos, contactos bloqueados y ajustes a tu teléfono nuevo. Tus contactos no tienen que volver a agregarte: verán que te cambiaste de teléfono."
                    else "Moves your contacts, groups, blocked contacts and settings to your new phone. Your contacts do not have to add you again: they will see you changed phones.",
                )
                Text(
                    if (es) "No se pasan los mensajes sin abrir ni los que aún no se enviaron. En el teléfono nuevo se crean llaves de seguridad nuevas; las de este teléfono nunca salen de aquí."
                    else "Unopened messages and messages not sent yet are not moved. New security keys are created on the new phone; this phone's keys never leave it.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    if (es) "⚠️ Al terminar, este teléfono dejará de funcionar con esta cuenta y se borrará."
                    else "⚠️ When it finishes, this phone will stop working with this account and will be erased.",
                    color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold,
                )
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { understood = !understood }) {
                    Checkbox(checked = understood, onCheckedChange = { understood = it })
                    Text(if (es) "Entiendo que este teléfono dejará de funcionar con esta cuenta" else "I understand this phone will stop working with this account")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = onExit) { Text(if (es) "Cancelar" else "Cancel") }
                    Button(enabled = understood && session != null, onClick = { requireUnlock { step = "scan" } }) { Text(if (es) "Continuar" else "Continue") }
                }
            }
            "scan" -> {
                Text(
                    if (es) "En el teléfono nuevo: instala FCyber Chat, acepta los términos y toca «Transferir desde mi teléfono anterior». Después escanea aquí el código que aparece."
                    else "On the new phone: install FCyber Chat, accept the terms and tap \"Transfer from my previous phone\". Then scan the code it shows.",
                )
                if (checking) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp)); Text(if (es) "Comprobando el teléfono nuevo…" else "Checking the new phone…")
                    }
                } else {
                    androidx.compose.foundation.layout.Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    ScanQrScreen(lang = lang, errorText = scanError) { text ->
                        if (checking) return@ScanQrScreen
                        if (MoveWire.parseQr(text) == null) { scanError = transferError(es, "bad_qr"); return@ScanQrScreen }
                        val s = session ?: return@ScanQrScreen
                        checking = true
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { s.prepareTransferOut(text) }
                                scanError = null
                                step = "code"
                            } catch (e: Exception) {
                                scanError = transferError(es, (e as? com.fcyber.chat.core.crypto.ChatError)?.message ?: "check_failed")
                            } finally {
                                checking = false
                            }
                        }
                    }
                    }
                }
                TextButton(onClick = { session?.cancelTransfer(); onExit() }) { Text(if (es) "Cancelar" else "Cancel") }
            }
            "code" -> {
                val c = state as? ChatSession.Transfer.OutConfirm
                if (c == null) { step = "intro"; return@Column }
                Text(if (es) "¿El teléfono nuevo muestra este mismo número?" else "Does the new phone show this same number?", style = MaterialTheme.typography.titleMedium)
                Text(c.code.chunked(3).joinToString(" "), fontSize = 40.sp, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.CenterHorizontally))
                Text(
                    if (es) "Si no es igual, no sigas: ese código no es de tu teléfono." else "If it is not the same, stop: that code is not from your phone.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = { session?.cancelTransfer(); onExit() }) { Text(if (es) "No coinciden" else "They don't match") }
                    Button(onClick = { finalConfirm = true }) { Text(if (es) "Sí, coinciden" else "Yes, they match") }
                }
                if (finalConfirm) {
                    AlertDialog(
                        onDismissRequest = { finalConfirm = false },
                        title = { Text(if (es) "¿Transferir la cuenta?" else "Transfer the account?") },
                        text = {
                            Text(
                                if (es) "El teléfono viejo dejará de funcionar con esta cuenta. Tus contactos (${c.contacts}) y grupos (${c.groups}) pasan al teléfono nuevo y todo se borra de este teléfono. Esto no se puede deshacer."
                                else "The old phone will stop working with this account. Your contacts (${c.contacts}) and groups (${c.groups}) move to the new phone and everything is erased from this phone. This cannot be undone.",
                            )
                        },
                        confirmButton = {
                            Button(onClick = {
                                finalConfirm = false
                                val s = session ?: return@Button
                                // Survives this screen closing: the service's scope carries it to the end.
                                ChatForegroundService.launchDurable { runCatching { s.confirmTransferOut() } }
                            }) { Text(if (es) "Sí, transferir" else "Yes, transfer") }
                        },
                        dismissButton = { TextButton(onClick = { finalConfirm = false }) { Text(if (es) "Cancelar" else "Cancel") } },
                    )
                }
            }
        }
    }
}

/** OLD phone after a transfer: the account lives on the new phone now. Nothing works here until a new account is started. */
@Composable
fun MovedAwayScreen(lang: String, onStartFresh: () -> Unit) {
    val es = lang != "en"
    var confirm by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("📱➡️📱", fontSize = 40.sp)
        Text(
            if (es) "Esta cuenta se transfirió a tu teléfono nuevo" else "This account was transferred to your new phone",
            style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 16.dp),
        )
        Text(
            if (es) "Este teléfono ya no funciona con esa cuenta y sus datos se borraron. Usa FCyber Chat en tu teléfono nuevo."
            else "This phone no longer works with that account and its data was erased. Use FCyber Chat on your new phone.",
            textAlign = TextAlign.Center, modifier = Modifier.padding(top = 12.dp),
        )
        TextButton(onClick = { confirm = true }, modifier = Modifier.padding(top = 32.dp)) {
            Text(if (es) "Crear una cuenta nueva en este teléfono" else "Create a new account on this phone")
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(if (es) "¿Cuenta nueva?" else "New account?") },
            text = {
                Text(
                    if (es) "Será una cuenta distinta, sin contactos. Tu cuenta de siempre sigue en el teléfono nuevo. La app se cerrará; vuelve a abrirla."
                    else "It will be a different account, with no contacts. Your usual account stays on the new phone. The app will close; open it again.",
                )
            },
            confirmButton = { Button(onClick = { confirm = false; onStartFresh() }) { Text(if (es) "Crear cuenta nueva" else "Create new account") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(if (es) "Cancelar" else "Cancel") } },
        )
    }
}
