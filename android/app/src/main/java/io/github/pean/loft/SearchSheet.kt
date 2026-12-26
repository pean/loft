package io.github.pean.loft

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The search field with its chips, above the keyboard. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchSheet(
    text: TextFieldValue,
    onText: (TextFieldValue) -> Unit,
    /** The account the search was opened from, which it can be kept to. Null from All inboxes and All starred. */
    account: AccountRow?,
    everywhere: Boolean,
    onEverywhere: (Boolean) -> Unit,
    onSearch: () -> Unit,
    onClear: () -> Unit,
    onClose: () -> Unit,
    /** Whether the field takes focus, and so the keyboard, as it appears. Only when it was just opened, never when coming back to it. */
    autofocus: Boolean = false,
    onFocused: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(Unit) {
        if (autofocus && text.text.isEmpty()) focus.requestFocus()
        onFocused()
    }
    Surface(modifier.fillMaxWidth(), color = colors.surfaceContainer, shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)) {
        Column(
            Modifier.windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars)).padding(start = 4.dp, end = 4.dp, top = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (account != null) {
                Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("All accounts", picked = everywhere) { onEverywhere(true) }
                    Chip("Only ${account.name}", picked = !everywhere) { onEverywhere(false) }
                }
            }
            FlowRow(
                Modifier.padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SearchOperators.forEach { operator ->
                    Chip(operator, mono = true) {
                        val (now, cursor) = insertOperator(text.text, text.selection.end, operator)
                        onText(TextFieldValue(now, TextRange(cursor)))
                        focus.requestFocus()
                    }
                }
            }
            Row(Modifier.height(64.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close search") }
                BasicTextField(
                    text,
                    onText,
                    Modifier.weight(1f).padding(horizontal = 4.dp).focusRequester(focus).semantics { contentDescription = "Search mail" },
                    textStyle = TextStyle(color = colors.onSurface, fontSize = 16.sp),
                    cursorBrush = SolidColor(colors.primary),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus(); onSearch() }),
                    decorationBox = { field ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (text.text.isEmpty()) Text("Search mail", fontSize = 16.sp, color = colors.onSurfaceVariant)
                            field()
                        }
                    },
                )
                if (text.text.isNotEmpty()) {
                    IconButton(onClick = { onClear(); focus.requestFocus() }) { Icon(Icons.Default.Close, contentDescription = "Clear search") }
                }
            }
        }
    }
}

/** A small outlined button, filled when [picked]. */
@Composable
internal fun Chip(label: String, picked: Boolean? = null, mono: Boolean = false, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val on = picked == true
    Surface(
        onClick = onClick,
        modifier = Modifier.height(32.dp).semantics { if (picked != null) selected = picked },
        shape = RoundedCornerShape(8.dp),
        color = if (on) colors.secondaryContainer else Color.Transparent,
        contentColor = if (on) colors.onSecondaryContainer else colors.onSurfaceVariant,
        border = if (on) null else BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Box(Modifier.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
            Text(
                label,
                fontSize = 13.sp,
                maxLines = 1,
                fontFamily = if (mono) FontFamily.Monospace else null,
                fontWeight = if (on) FontWeight.SemiBold else null,
            )
        }
    }
}
