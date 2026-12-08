package dev.autom8.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DragIndicator
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import dev.autom8.workflow.*

internal class BlockDrag {
    var blocks:List<Block> = emptyList()
    var id by mutableStateOf<String?>(null)
    var point by mutableStateOf(Offset.Zero)
    var target by mutableStateOf<BlockMoves.Slot?>(null)
    val zones=mutableMapOf<String,Pair<BlockMoves.Slot,Rect>>()
    var commit:(List<Block>)->Unit={}
    fun update() {target=zones.values.filter {BlockMoves.allows(blocks,id ?: return,it.first)}.filter {(_,r)->point.x in r.left-24..r.right+24 && point.y in r.top-35..r.bottom+35}.minByOrNull {(_,r)->kotlin.math.abs(point.y-r.center.y)+r.width*.001f}?.first}
    fun end() {val moving=id;val destination=target;id=null;target=null;if(moving!=null && destination!=null && BlockMoves.allows(blocks,moving,destination))commit(BlockMoves.move(blocks,moving,destination))}
}
internal val LocalBlockDrag=staticCompositionLocalOf<BlockDrag> {error("No block canvas")}
internal val SnapBlockShape=GenericShape {size,_->
    val r=10f;val notch=7f;val x=32f
    moveTo(r,0f);lineTo(x,0f);lineTo(x+6,notch);lineTo(x+30,notch);lineTo(x+36,0f);lineTo(size.width-r,0f);quadraticTo(size.width,0f,size.width,r)
    lineTo(size.width,size.height-r-notch);quadraticTo(size.width,size.height-notch,size.width-r,size.height-notch)
    lineTo(x+36,size.height-notch);lineTo(x+30,size.height);lineTo(x+6,size.height);lineTo(x,size.height-notch);lineTo(r,size.height-notch);quadraticTo(0f,size.height-notch,0f,size.height-r-notch);lineTo(0f,r);quadraticTo(0f,0f,r,0f);close()
}
@Composable internal fun SnapSlot(parent:String?,otherwise:Boolean,index:Int) {
    val host=LocalBlockDrag.current;val slot=remember(parent,otherwise,index) {BlockMoves.Slot(parent,otherwise,index)};val key="${parent ?: "root"}:$otherwise:$index"
    val active=host.id!=null;val chosen=host.target==slot
    DisposableEffect(key) {onDispose {host.zones.remove(key)}}
    Box(Modifier.fillMaxWidth().height(if(active)24.dp else 8.dp).testTag("snap_$key").onGloballyPositioned {host.zones[key]=slot to it.boundsInRoot()},contentAlignment=Alignment.Center) {
        if(active)Box(Modifier.fillMaxWidth().height(if(chosen)8.dp else 2.dp).background(if(chosen)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,RoundedCornerShape(6.dp)))
    }
}
@Composable internal fun DragHandle(block:Block) {
    val host=LocalBlockDrag.current;var origin by remember {mutableStateOf(Offset.Zero)}
    Icon(Icons.Outlined.DragIndicator,"Drag ${block.kind.name.lowercase()} block",Modifier.size(40.dp).padding(8.dp).testTag("drag_${block.id}").onGloballyPositioned {origin=it.positionInRoot()}.pointerInput(block.id) {
        detectDragGesturesAfterLongPress(onDragStart={host.id=block.id;host.point=origin+it;host.update()},onDragCancel={host.id=null;host.target=null},onDragEnd={host.end()},onDrag={change,delta->change.consume();host.point+=delta;host.update()})
    },tint=MaterialTheme.colorScheme.onSurfaceVariant)
}
