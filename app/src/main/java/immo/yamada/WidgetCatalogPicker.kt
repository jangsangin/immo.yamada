package immo.yamada

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.Text

@Composable
internal fun WidgetCatalogPicker(onAdd: (WidgetKind) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val title = stringResource(R.string.add_widget)
    Button(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
        Text("+  $title")
    }

    if (open) Dialog(onDismissRequest = { open = false }) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(title, fontSize = 20.sp, fontWeight = FontWeight.Medium)
                Text(stringResource(R.string.catalog_description), fontSize = 14.sp)
                for (kind in WidgetKind.entries) {
                    val label = stringResource(R.string.catalog_widget_option, stringResource(kind.label), if (kind.wide) "2×1" else "1×1")
                    Button(
                        onClick = {
                            onAdd(kind)
                            open = false
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(label, fontSize = 16.sp) }
                }
            }
        }
    }
}
