package dev.autom8.workflow

/** Stable IDs keep drag/drop independent of text. A destination identifies one concrete list boundary. */
object BlockMoves {
    data class Slot(val parent:String?=null,val otherwise:Boolean=false,val index:Int)
    fun find(blocks:List<Block>,id:String):Block? {
        for(b in blocks) {if(b.id==id)return b;find(b.children.orEmpty(),id)?.let {return it};find(b.otherwise,id)?.let {return it}}
        return null
    }
    fun allows(blocks:List<Block>,id:String,slot:Slot):Boolean {
        val moving=find(blocks,id) ?: return false
        if(slot.parent!=null && find(listOf(moving),slot.parent)!=null)return false
        val parent=slot.parent?.let {find(blocks,it) ?: return false}
        if(parent!=null && (parent.children==null || slot.otherwise && parent.elseHeader.isEmpty()))return false
        val target=if(parent==null)blocks else if(slot.otherwise)parent.otherwise else parent.children.orEmpty()
        return slot.index in 0..target.size
    }
    fun move(blocks:List<Block>,id:String,slot:Slot):List<Block> {
        require(allows(blocks,id,slot)) {"A block cannot be snapped into itself or an unavailable branch"}
        fun depth(list:List<Block>,target:String?,d:Int=0):Int? {if(target==null)return 0;list.forEach {b->if(b.id==target)return d+1;depth(b.children.orEmpty()+b.otherwise,target,d+1)?.let {return it}};return null}
        val moving=Workflow.reindent(find(blocks,id)!!,depth(blocks,slot.parent) ?: 0)
        fun location(list:List<Block>,parent:String?=null,otherwise:Boolean=false):Slot? {
            list.forEachIndexed {i,b->if(b.id==id)return Slot(parent,otherwise,i);location(b.children.orEmpty(),b.id)?.let {return it};location(b.otherwise,b.id,true)?.let {return it}}
            return null
        }
        val from=location(blocks)!!
        val index=slot.index-if(from.parent==slot.parent && from.otherwise==slot.otherwise && from.index<slot.index)1 else 0
        fun remove(list:List<Block>):List<Block> = list.filter {it.id!=id}.map {b->b.copy(children=b.children?.let {remove(it)},otherwise=remove(b.otherwise))}
        fun insert(list:List<Block>,parent:String?=null,otherwise:Boolean=false):List<Block> {
            var result=list.map {b->b.copy(children=b.children?.let {insert(it,b.id)},otherwise=insert(b.otherwise,b.id,true))}
            if(parent==slot.parent && otherwise==slot.otherwise)result=result.toMutableList().apply {add(index,moving)}
            // A formerly final statement may lack a trailing newline. Preserve its bytes and add a separator.
            return result.mapIndexed {i,b->if(i<result.lastIndex && !b.source().endsWith('\n')) {if(b.children==null)b.copy(code=b.code+"\n") else b.copy(footer=b.footer+"\n")} else b}
        }
        return insert(remove(blocks))
    }
    fun duplicate(block:Block):Block=block.copy(id=java.util.UUID.randomUUID().toString(),children=block.children?.map {duplicate(it)},otherwise=block.otherwise.map {duplicate(it)})
}
