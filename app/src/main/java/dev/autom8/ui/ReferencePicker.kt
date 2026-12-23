@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package dev.autom8.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.graphics.drawable.toBitmap
import dev.autom8.Autom8App
import dev.autom8.core.*

@Composable internal fun ReferencePicker(app:Autom8App,initialTab:Int=0,namespace:String?=null,onDismiss:()->Unit,onSelect:(String)->Unit) {
    var tab by remember {mutableIntStateOf(initialTab)};var search by remember {mutableStateOf("")}
    var unavailable by remember {mutableStateOf(false)}
    val registry=remember {app.refreshRegistry()}
    Dialog(onDismissRequest=onDismiss,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Scaffold(topBar={TopAppBar(title={Text(if(namespace==null)"Insert reference" else "Choose ${namespace.substringAfterLast('.')}")},navigationIcon={IconButton(onClick=onDismiss) {Icon(Icons.Outlined.Close,"Close picker")}})}) {padding->
            Column(Modifier.padding(padding).fillMaxSize().padding(horizontal=16.dp)) {
                OutlinedTextField(search,{search=it},placeholder={Text(if(namespace=="apps" || tab==0)"Search installed app names" else "Search names and descriptions")},leadingIcon={Icon(Icons.Outlined.Search,null)},singleLine=true,modifier=Modifier.fillMaxWidth())
                if(namespace==null)Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {listOf("Apps","Data","Actions","Values").forEachIndexed {i,s->FilterChip(tab==i,{tab=i},label={Text(s)})}}
                val target=namespace ?: when(tab) {0->"apps";1->"data.keys";else->null}
                if(target=="apps")Row(verticalAlignment=Alignment.CenterVertically) {Checkbox(unavailable,{unavailable=it});Text("Include known apps not installed",style=MaterialTheme.typography.bodySmall)}
                val symbols=registry.symbols().filter {s->(target==null || s.path.substringBeforeLast('.')==target) && (target!="apps" || s.available || unavailable) && (s.path.contains(search,true)||s.description.contains(search,true)||s.canonical.contains(search,true))}.sortedWith(compareByDescending<Symbol> {it.available}.thenBy {it.description.lowercase()})
                LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(vertical=8.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    if(namespace==null && tab==2) {
                        items(registry.capabilities().filter {it.path.contains(search,true)||it.description.contains(search,true)},key={it.path}) {c->OutlinedCard(onClick={onSelect(c.path)},modifier=Modifier.fillMaxWidth()) {Column(Modifier.padding(14.dp)) {Text(c.path,style=MaterialTheme.typography.titleSmall);Text(c.description,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)}}}
                    } else {
                        if(symbols.isEmpty())item {Text(if(target=="data.keys")"Create a shared value in Data to reference it here." else "No matching references",modifier=Modifier.padding(vertical=24.dp),color=MaterialTheme.colorScheme.onSurfaceVariant)}
                        items(symbols,key={it.path}) {s->OutlinedCard(onClick={if(s.available)onSelect(s.path)},modifier=Modifier.fillMaxWidth()) {Row(Modifier.padding(14.dp),verticalAlignment=Alignment.CenterVertically) {
                            if(s.path.startsWith("apps.")) {
                                val icon=remember(s.canonical,dev.autom8.data.Looks.changes.intValue) {runCatching {(dev.autom8.data.Looks.appBitmap(app,s.canonical,48)?:app.packageManager.getApplicationIcon(s.canonical).toBitmap(48,48)).asImageBitmap()}.getOrNull()}
                                if(icon!=null)Image(icon,null,Modifier.size(32.dp)) else Icon(Icons.Outlined.Apps,null,Modifier.size(32.dp))
                            } else Icon(if(s.path.startsWith("data.keys."))Icons.Outlined.Storage else Icons.Outlined.Label,null)
                            Column(Modifier.padding(start=12.dp).weight(1f)) {Text(if(s.path.startsWith("apps."))s.description else s.path.substringAfterLast('.'),style=MaterialTheme.typography.titleSmall);Text(s.path,fontFamily=FontFamily.Monospace,style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.primary);if(!s.available)Text("Not installed",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)}
                        }}}
                    }
                }
            }
        }
    }
}
