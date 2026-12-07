package com.stree.nexo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.stree.nexo.R
import com.stree.nexo.data.ContactShortcuts
import com.stree.nexo.data.SearchItem
import com.stree.nexo.search.TelegramLinks

private enum class TelegramAddTab {
    BOT_OR_USER,
    CONTACT
}

@Composable
internal fun TelegramShortcutDialog(
    contacts: List<SearchItem>,
    onDismiss: () -> Unit,
    onAdd: (label: String, target: String) -> Unit
) {
    val context = LocalContext.current
    var tab by remember { mutableStateOf(TelegramAddTab.BOT_OR_USER) }
    var rawInput by remember { mutableStateOf("") }
    var customLabel by remember { mutableStateOf("") }
    var defaultMessage by remember { mutableStateOf("") }
    var contactFilter by remember { mutableStateOf("") }

    val parsedUsername = remember(rawInput) { TelegramLinks.parseUsername(rawInput) }
    val parsedStart = remember(rawInput) { TelegramLinks.parseStartParam(rawInput) }
    val parsedText = remember(rawInput) { TelegramLinks.parseTextParam(rawInput) }
    val isBot = remember(parsedUsername) { TelegramLinks.isBotUsername(parsedUsername) }

    val filteredContacts = remember(contacts, contactFilter) {
        val q = contactFilter.trim()
        if (q.isEmpty()) contacts else contacts.filter {
            it.title.contains(q, ignoreCase = true) || it.phoneNumber.orEmpty().contains(q)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                painter = painterResource(R.drawable.ic_telegram_chat),
                contentDescription = null,
                tint = Color(0xFF26A5E4),
                modifier = Modifier.size(26.dp)
            )
        },
        title = { Text("Atajo de Telegram") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = tab == TelegramAddTab.BOT_OR_USER,
                        onClick = { tab = TelegramAddTab.BOT_OR_USER },
                        label = { Text("Bot / @usuario") },
                        modifier = Modifier.weight(1f)
                    )
                    FilterChip(
                        selected = tab == TelegramAddTab.CONTACT,
                        onClick = { tab = TelegramAddTab.CONTACT },
                        label = { Text("Contacto") },
                        modifier = Modifier.weight(1f)
                    )
                }

                when (tab) {
                    TelegramAddTab.BOT_OR_USER -> {
                        OutlinedTextField(
                            value = rawInput,
                            onValueChange = { rawInput = it },
                            label = { Text("@usuario o enlace t.me") },
                            placeholder = { Text("@mi_bot o t.me/mi_bot") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = customLabel,
                            onValueChange = { customLabel = it },
                            label = { Text("Nombre en el panel (opcional)") },
                            placeholder = { Text(parsedUsername ?: "Ej. Mi Bot") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = defaultMessage,
                            onValueChange = { defaultMessage = it },
                            label = { Text("Mensaje predeterminado (opcional)") },
                            placeholder = { Text(parsedText ?: "Ej. /resumen o Hola") },
                            maxLines = 3,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (parsedUsername != null) {
                            val kindText = if (isBot) "Bot de Telegram" else "Usuario / canal de Telegram"
                            val effectiveMsg = defaultMessage.trim().ifBlank { parsedText.orEmpty() }
                            Text(
                                text = if (effectiveMsg.isNotEmpty()) {
                                    "@$parsedUsername · $kindText · Abre con el mensaje listo para enviar"
                                } else {
                                    "@$parsedUsername · $kindText"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = Color(0xFF26A5E4)
                            )
                        } else if (rawInput.isNotBlank()) {
                            Text(
                                text = "Ingresa un @usuario válido (mínimo 4 caracteres) o un enlace t.me/...",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        } else {
                            Text(
                                text = "Pega el @usuario o enlace del bot y, si quieres, un mensaje predeterminado para abrir el chat listo para enviar.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    TelegramAddTab.CONTACT -> {
                        OutlinedTextField(
                            value = contactFilter,
                            onValueChange = { contactFilter = it },
                            label = { Text("Buscar contacto") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (filteredContacts.isEmpty()) {
                            Text(
                                text = "No hay contactos disponibles.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            LazyColumn(Modifier.height(260.dp)) {
                                items(filteredContacts, key = { it.id }) { contact ->
                                    TextButton(
                                        onClick = {
                                            val target = ContactShortcuts.telegramTarget(context, contact)
                                                ?: return@TextButton
                                            onAdd(contact.title, target)
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            ItemIcon(contact, 36.dp)
                                            Spacer(Modifier.width(10.dp))
                                            Column(Modifier.weight(1f)) {
                                                Text(
                                                    text = contact.title,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = contact.phoneNumber.orEmpty(),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (tab == TelegramAddTab.BOT_OR_USER) {
                TextButton(
                    enabled = parsedUsername != null,
                    onClick = {
                        val username = parsedUsername ?: return@TextButton
                        val resolvedText = defaultMessage.trim().ifBlank { parsedText }
                        val target = TelegramLinks.targetForUsername(username, parsedStart, resolvedText)
                            ?: return@TextButton
                        val label = customLabel.trim().ifBlank { username }
                        onAdd(label, target)
                    }
                ) {
                    Text("Añadir")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancelar") }
        }
    )
}

@Composable
internal fun EditTelegramMessageDialog(
    item: SearchItem,
    onDismiss: () -> Unit,
    onSave: (label: String, target: String) -> Unit
) {
    val editable = remember(item.id, item.intent) { TelegramLinks.extractEditableTarget(item.intent) }
    if (editable == null) {
        onDismiss()
        return
    }
    var label by remember(item.id) { mutableStateOf(item.title) }
    var defaultMessage by remember(item.id) { mutableStateOf(editable.draftText.orEmpty()) }
    val isBot = remember(editable.username) { TelegramLinks.isBotUsername(editable.username) }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                painter = painterResource(R.drawable.ic_telegram_chat),
                contentDescription = null,
                tint = Color(0xFF26A5E4),
                modifier = Modifier.size(26.dp)
            )
        },
        title = { Text("Editar mensaje de Telegram") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "@${editable.username} · ${if (isBot) "Bot de Telegram" else "Usuario / canal de Telegram"}",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = Color(0xFF26A5E4)
                )
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("Nombre en el panel") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = defaultMessage,
                    onValueChange = { defaultMessage = it },
                    label = { Text("Mensaje predeterminado (opcional)") },
                    placeholder = { Text("Ej. /resumen o Hola") },
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "Déjalo vacío si prefieres abrir el chat sin mensaje prellenado.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val cleanLabel = label.trim().ifBlank { editable.username }
                    val target = TelegramLinks.targetForUsername(
                        rawUsername = editable.username,
                        startParam = editable.startParam,
                        draftText = defaultMessage.trim().ifBlank { null }
                    ) ?: return@TextButton
                    onSave(cleanLabel, target)
                }
            ) {
                Text("Guardar")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancelar") }
        }
    )
}
