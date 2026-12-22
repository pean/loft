package io.github.pean.loft

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Attach = strokeIcon("M21 11l-9 9a5 5 0 0 1-7-7l9-9a3.5 3.5 0 0 1 5 5l-9 9a2 2 0 0 1-3-3l8-8")
private val Send = strokeIcon("M21 3L3 10l7 3 3 7zM10 13l11-10")

/** The mail being written, over everything else. Back closes it and saves the draft. */
@Composable
fun ComposerScreen(writing: Writing, accounts: List<AccountRow>, snackbar: SnackbarHostState, composer: Composer, onAttach: (List<Uri>) -> Unit) {
    val draft = writing.draft
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    BackHandler(onBack = composer::close)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), onAttach)
    var preview by rememberSaveable { mutableStateOf(false) }
    // The cursor starts above the quoted mail.
    var body by remember { mutableStateOf(TextFieldValue(draft.text, TextRange.Zero)) }
    val bodyFocus = remember { FocusRequester() }
    var started by rememberSaveable { mutableStateOf(false) }
    val reply = draft.inReplyTo.isNotEmpty() || draft.threadId != null
    LaunchedEffect(Unit) {
        if (!started && reply && draft.draftId == null) bodyFocus.requestFocus()
        started = true
    }

    if (writing.askAccount) KeepDraftDialog(accounts, composer)

    ProvideTextStyle(LocalTextStyle.current.copy(letterSpacing = 0.sp)) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                ComposerBar(
                    canSend = draft.account != null && addressProblem(draft) == null && !writing.sending,
                    onClose = composer::close,
                    onAttach = { picker.launch(arrayOf("*/*")) },
                    onSend = {
                        focus.clearFocus()
                        composer.send()
                    },
                )
            },
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    val title = if (draft.inReplyTo.isNotEmpty()) "Reply" else if (draft.threadId != null) "Draft" else "New mail"
                    Text(title, Modifier.weight(1f), fontSize = 20.sp)
                    Text(writing.status, fontSize = 12.sp, color = if (writing.status.startsWith("Not")) colors.error else colors.onSurfaceVariant)
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    FromField(draft, accounts, composer::choose)
                    var ccShown by rememberSaveable { mutableStateOf(draft.cc.isNotEmpty()) }
                    AddressField("To", draft.to, !writing.sending, start = !started && !reply && draft.to.isEmpty(), onChange = { v -> composer.edit { it.copy(to = v) } }) {
                        if (!ccShown) TextButton(onClick = { ccShown = true }) { Text("Cc") }
                    }
                    if (ccShown) {
                        AddressField("Cc", draft.cc, !writing.sending, start = started && draft.cc.isEmpty(), onChange = { v -> composer.edit { it.copy(cc = v) } })
                    }
                    FieldRow("Subject") {
                        LineField("Subject", draft.subject, !writing.sending, KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Next)) { v ->
                            composer.edit { it.copy(subject = v) }
                        }
                    }
                    if (draft.files.isNotEmpty()) Files(draft.files, !writing.sending) { f -> composer.edit { it.copy(files = it.files - f) } }
                    WritePreview(preview) {
                        preview = it
                        if (it) focus.clearFocus()
                    }
                    if (preview) {
                        // Images from the internet stay off: the text may quote someone else's.
                        Box(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp).clip(RoundedCornerShape(16.dp))) {
                            HtmlBody(remember(draft.text) { renderMarkdown(draft.text) }, imagesOn = false, onLink = {})
                        }
                    } else {
                        BasicTextField(
                            body,
                            { v ->
                                body = v
                                composer.edit { it.copy(text = v.text) }
                            },
                            Modifier.fillMaxWidth().heightIn(min = 320.dp).focusRequester(bodyFocus).semantics { contentDescription = "Message" },
                            readOnly = writing.sending,
                            textStyle = TextStyle(color = colors.onSurface, fontFamily = FontFamily.Monospace, fontSize = 14.sp, lineHeight = 22.sp),
                            keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
                            cursorBrush = SolidColor(colors.primary),
                            visualTransformation = remember(colors.surfaceVariant) { CodeBlocks(colors.surfaceVariant) },
                            decorationBox = { field -> Box(Modifier.padding(16.dp)) { field() } },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ComposerBar(canSend: Boolean, onClose: () -> Unit, onAttach: () -> Unit, onSend: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.surfaceContainer, shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)) {
        Row(
            Modifier.navigationBarsPadding().imePadding().fillMaxWidth().height(72.dp).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            IconButton(onClick = onClose) { Icon(Icons.Default.Close, contentDescription = "Close and save draft") }
            Box(Modifier.weight(1f))
            IconButton(onClick = onAttach) { Icon(Attach, contentDescription = "Attach files") }
            // Grey until the mail can go, but a tap still says what is missing.
            Surface(
                onClick = onSend,
                modifier = Modifier.size(48.dp),
                shape = CircleShape,
                color = if (canSend) colors.primary else colors.surfaceContainerHighest,
                contentColor = if (canSend) colors.onPrimary else colors.onSurfaceVariant,
            ) {
                Box(contentAlignment = Alignment.Center) { Icon(Send, contentDescription = "Send") }
            }
        }
    }
}

@Composable
private fun FieldRow(label: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column {
        Row(modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.width(56.dp), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Box(Modifier.weight(1f)) { content() }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun LineField(label: String, value: String, enabled: Boolean, keyboard: KeyboardOptions, modifier: Modifier = Modifier, onChange: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    BasicTextField(
        value,
        onChange,
        modifier.fillMaxWidth().semantics { contentDescription = label },
        readOnly = !enabled,
        singleLine = true,
        textStyle = TextStyle(color = colors.onSurface, fontSize = 16.sp),
        keyboardOptions = keyboard,
        cursorBrush = SolidColor(colors.primary),
        decorationBox = { field -> Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) { field() } },
    )
}

@Composable
private fun AccountItem(a: AccountRow, onClick: () -> Unit) {
    DropdownMenuItem(
        text = {
            Column {
                Text(a.name, fontSize = 14.sp)
                Text(a.email, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
        leadingIcon = { Avatar(a.name, 32, accountPastel(a.hue), AvatarText) },
        onClick = onClick,
    )
}

@Composable
private fun FromField(draft: Draft, accounts: List<AccountRow>, onChoose: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val account = accounts.firstOrNull { it.email == draft.account }
    val fixed = draft.fixedAccount || (account != null && accounts.size == 1)
    var menu by remember { mutableStateOf(false) }
    val row = if (fixed) Modifier else Modifier.clickable(onClickLabel = "Choose account") { menu = true }
    FieldRow("From", if (draft.account == null) row.background(colors.primary.copy(alpha = 0.08f)) else row) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (account != null) Avatar(account.name, 24, accountPastel(account.hue), AvatarText)
            Text(
                account?.let { "${it.name} · ${it.email}" } ?: draft.account ?: "Choose account",
                Modifier.weight(1f),
                color = if (draft.account == null) colors.primary else colors.onSurface,
                fontSize = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!fixed) Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, tint = colors.onSurfaceVariant)
        }
        DropdownMenu(menu, { menu = false }) {
            Text("Send from", Modifier.padding(horizontal = 12.dp, vertical = 8.dp), fontSize = 12.sp, color = colors.onSurfaceVariant)
            accounts.forEach { a -> AccountItem(a) { menu = false; onChoose(a.email) } }
        }
    }
}

/** Addresses as chips; a tap turns them into text to edit. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddressField(label: String, value: String, enabled: Boolean, start: Boolean, onChange: (String) -> Unit, end: @Composable () -> Unit = {}) {
    val focus = remember { FocusRequester() }
    var editing by remember { mutableStateOf(start) }
    var text by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    FieldRow(label, Modifier.clickable(enabled, onClickLabel = "Edit $label") { editing = true }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                if (editing) {
                    var focused by remember { mutableStateOf(false) }
                    val colors = MaterialTheme.colorScheme
                    BasicTextField(
                        text,
                        {
                            text = it
                            onChange(it.text)
                        },
                        Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = label }.onFocusChanged {
                            if (it.isFocused) focused = true else if (focused) editing = false
                        },
                        readOnly = !enabled,
                        textStyle = TextStyle(color = colors.onSurface, fontSize = 16.sp),
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
                        cursorBrush = SolidColor(colors.primary),
                        decorationBox = { field -> Box(Modifier.heightIn(min = 48.dp).padding(vertical = 8.dp), contentAlignment = Alignment.CenterStart) { field() } },
                    )
                    LaunchedEffect(Unit) { focus.requestFocus() }
                } else {
                    FlowRow(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        splitAddresses(value, semicolons = true).forEach { AddressChip(it) }
                    }
                }
            }
            end()
        }
    }
}

@Composable
private fun AddressChip(a: String) {
    val colors = MaterialTheme.colorScheme
    val name = senderName(a, "")
    val wrong = addressProblem(Draft(null, to = a)) != null
    Row(
        Modifier.height(32.dp).clip(CircleShape).background(if (wrong) colors.errorContainer else colors.surfaceContainerHigh).padding(start = 4.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Avatar(name, 24, colors.surfaceContainerHighest, colors.onSurfaceVariant)
        Text(name, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (wrong) colors.onErrorContainer else colors.onSurface)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Files(files: List<DraftFile>, enabled: Boolean, onRemove: (DraftFile) -> Unit) {
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        files.forEach { f ->
            Surface(shape = RoundedCornerShape(8.dp), color = Color.Transparent, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                Row(Modifier.height(48.dp).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(painterResource(R.drawable.ic_file), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    Text(f.name, Modifier.weight(1f, fill = false), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(fileSize(f.size), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    IconButton(onClick = { onRemove(f) }, enabled = enabled) { Icon(Icons.Default.Close, contentDescription = "Remove ${f.name}", modifier = Modifier.size(18.dp)) }
                }
            }
        }
    }
}

/** Shades fenced code blocks while you write, as the Mac editor does. */
private class CodeBlocks(private val shade: Color) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val styled = buildAnnotatedString {
            append(text)
            for (r in codeBlockRanges(text.text)) addStyle(SpanStyle(background = shade), r.first, r.last + 1)
        }
        return TransformedText(styled, OffsetMapping.Identity)
    }
}

@Composable
private fun WritePreview(preview: Boolean, onChange: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(16.dp).height(40.dp).clip(CircleShape).border(1.dp, colors.outline, CircleShape)) {
        listOf(false to "Write", true to "Preview").forEach { (value, label) ->
            val on = preview == value
            Row(
                Modifier.weight(1f).fillMaxHeight().background(if (on) colors.secondaryContainer else Color.Transparent)
                    .selectable(on, role = Role.Tab) { onChange(value) },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            ) {
                if (on) Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp), tint = colors.onSecondaryContainer)
                Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = if (on) colors.onSecondaryContainer else colors.onSurface)
            }
        }
    }
}

/** Closing a mail that has no account yet: its draft needs one to live in. */
@Composable
private fun KeepDraftDialog(accounts: List<AccountRow>, composer: Composer) {
    AlertDialog(
        onDismissRequest = composer::stay,
        title = { Text("Keep the draft in") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { accounts.forEach { a -> AccountItem(a) { composer.choose(a.email) } } } },
        confirmButton = { TextButton(onClick = composer::stay) { Text("Go on writing") } },
        dismissButton = { TextButton(onClick = composer::discard) { Text("Discard") } },
    )
}
