package com.stocktracker.core.designsystem.components

import android.view.WindowManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.stocktracker.core.designsystem.ComponentRadius
import com.stocktracker.core.designsystem.Spacing

/**
 * Drop-in replacement for M3 [androidx.compose.material3.AlertDialog] with this app's card/pill
 * chrome (rounded [ComponentRadius.dialog] surface on [MaterialTheme.colorScheme.surface])
 * instead of default M3 dialog styling. Same named-parameter shape as AlertDialog's commonly
 * used subset, so callers migrate by swapping the function name only.
 */
@Composable
fun AppDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    dismissOnClickOutside: Boolean = true,
    text: (@Composable ColumnScope.() -> Unit)? = null,
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(dismissOnClickOutside = dismissOnClickOutside),
    ) {
        // Shrinks the dialog above the keyboard, which otherwise covers its buttons. Not done with
        // decorFitsSystemWindows = false + imePadding(): a text field then never idles in Robolectric.
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            @Suppress("DEPRECATION")
            window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        Surface(
            modifier = modifier.fillMaxWidth(),
            shape = RoundedCornerShape(ComponentRadius.dialog),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(Modifier.padding(Spacing.xl)) {
                ProvideTextStyle(MaterialTheme.typography.titleLarge) { title() }
                text?.let {
                    Spacer(Modifier.height(Spacing.md))
                    Column(Modifier.weight(1f, fill = false)) {
                        ProvideTextStyle(MaterialTheme.typography.bodyMedium) { it() }
                    }
                }
                Spacer(Modifier.height(Spacing.lg))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    dismissButton?.invoke()
                    confirmButton()
                }
            }
        }
    }
}
