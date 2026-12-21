package dev.autom8.workflow

import java.util.UUID

/** Lossless block projection: anything outside the recognised grammar stays editable Lua. */
enum class BlockKind { Action, Event, Condition, Loop, Function, Section, Variable, Lua, Comment }
data class Block(val id:String=UUID.randomUUID().toString(),val kind:BlockKind=BlockKind.Lua,val code:String="",val header:String="",val footer:String="",val children:List<Block>?=null,val elseHeader:String="",val otherwise:List<Block> = emptyList()) {
    fun source():String = if(children==null)code else header+Workflow.join(children)+elseHeader+Workflow.join(otherwise)+footer
    fun title():String=when(kind) {
        BlockKind.Action->Regex("([A-Za-z_][\\w.]*)\\s*\\(").find(code)?.groupValues?.get(1) ?: "Action"
        BlockKind.Event->Regex("events\\.types\\.[\\w]+").find(header)?.value?.substringAfterLast('.') ?: "Event handler"
        BlockKind.Condition->header.trim().removePrefix("if ").removeSuffix("then").trim()
        BlockKind.Loop->header.trim()
        BlockKind.Section->Sections.name(header)
        BlockKind.Function->Functions.parse(header)?.let {"${it.name}(${it.params.joinToString(", ")})"} ?: header.trim()
        BlockKind.Variable->code.trim().lineSequence().firstOrNull().orEmpty()
        BlockKind.Lua->"Lua code"
        BlockKind.Comment->code.lineSequence().map {it.trim().removePrefix("--").trim()}.filter {it.isNotEmpty()}.joinToString(" ")
    }
}
/** Named groups of steps: `-- #region Name` … `-- #endregion`. Only comments, so the script runs the same. */
object Sections {
    private val start=Regex("^\\s*--\\s*#region\\b[ \\t]*(.*)$")
    fun isStart(code:String)=code.trim().lines().size==1 && start.matches(code.trim())
    fun isEnd(code:String)=code.trim().lines().size==1 && Regex("^\\s*--\\s*#endregion\\b.*$").matches(code.trim())
    fun name(header:String)=start.find(header.trim())?.groupValues?.get(1)?.trim()?.ifEmpty {null} ?: "Section"
    fun wrap(name:String,inner:List<Block>,indent:String="")=Block(kind=BlockKind.Section,header="$indent-- #region ${name.trim().ifEmpty {"Section"}}\n",children=inner,footer="$indent-- #endregion\n")
}

/** User-defined functions in a flow: definitions (`function name(a, b)`) and calls (`name(1, 2)`). */
object Functions {
    data class Signature(val name:String,val params:List<String>,val local:Boolean)
    private val header=Regex("^\\s*(local\\s+)?function\\s+([A-Za-z_][\\w.:]*)\\s*\\(([^)]*)\\)\\s*$")
    fun parse(h:String):Signature?=header.find(h.trimEnd())?.let {m->Signature(m.groupValues[2],m.groupValues[3].split(',').map {it.trim()}.filter {it.isNotEmpty()},m.groupValues[1].isNotBlank())}
    fun render(s:Signature)="${if(s.local)"local " else ""}function ${s.name}(${s.params.joinToString(", ")})\n"
    /** Functions defined anywhere in [source], with their parameters. */
    fun defined(source:String):List<Signature> = Regex("(?m)^\\s*(local\\s+)?function\\s+([A-Za-z_][\\w.:]*)\\s*\\(([^)]*)\\)").findAll(source)
        .map {m->Signature(m.groupValues[2],m.groupValues[3].split(',').map {it.trim()}.filter {it.isNotEmpty()},m.groupValues[1].isNotBlank())}.distinctBy {it.name}.toList()
    data class Call(val result:String?,val local:Boolean,val name:String,val args:List<String>)
    /** `name(args)` or `local x = name(args)` where name is one of [names]. */
    fun parseCall(code:String,names:Collection<String>):Call? {
        val m=Regex("^\\s*(?:(local\\s+)?([A-Za-z_]\\w*)\\s*=\\s*)?([A-Za-z_][\\w.:]*)\\s*\\(([\\s\\S]*)\\)\\s*;?\\s*$").matchEntire(code) ?: return null
        if(m.groupValues[3] !in names)return null
        return Call(m.groupValues[2].ifEmpty {null},m.groupValues[1].isNotBlank(),m.groupValues[3],LuaSyntax.split(m.groupValues[4]))
    }
    fun renderCall(c:Call)=(if(c.result!=null)"${if(c.local)"local " else ""}${c.result} = " else "")+"${c.name}(${c.args.joinToString(", ")})"
}
object LuaSyntax {
    data class Token(val text:String,val start:Int,val end:Int)
    /** Includes newlines; ignores comment/string contents, including Lua long brackets. */
    fun tokens(source:String):List<Token> {
        val out=mutableListOf<Token>();var i=0
        while(i<source.length) {
            val start=i;val c=source[i]
            if(c=='\n') {out+=Token("\n",i,i+1);i++;continue}
            if(c.isWhitespace()) {i++;continue}
            val comment=source.startsWith("--",i)
            if(comment)i+=2
            val bracketStart=i
            if(i<source.length && source[i]=='[') {
                var j=i+1;while(j<source.length && source[j]=='=')j++
                if(j<source.length && source[j]=='[') {
                    val close="]"+"=".repeat(j-i-1)+"]";val end=source.indexOf(close,j+1)
                    i=if(end<0)source.length else end+close.length
                    if(!comment)out+=Token("string",start,i)
                    continue
                }
            }
            if(comment) {while(i<source.length && source[i]!='\n')i++;continue}
            i=bracketStart
            if(source.startsWith("\"\"\"",i)) {   // Autom8 multi-line text
                val end=source.indexOf("\"\"\"",i+3);i=if(end<0)source.length else end+3;out+=Token("string",start,i);continue
            }
            if(c=='`') {   // Autom8 text with {values}: braces may nest
                i++;var depth=0
                while(i<source.length) {val ch=source[i];if(ch=='\\') {i+=2;continue};if(ch=='{')depth++ else if(ch=='}')depth-- else if(ch=='`' && depth<=0) {i++;break};i++}
                out+=Token("string",start,i.coerceAtMost(source.length));i=i.coerceAtMost(source.length);continue
            }
            if(c=='\'' || c=='"') {
                i++;while(i<source.length) {if(source[i]=='\\')i=(i+2).coerceAtMost(source.length) else if(source[i++]==c)break}
                out+=Token("string",start,i);continue
            }
            if(c.isLetter() || c=='_') {i++;while(i<source.length && (source[i].isLetterOrDigit() || source[i]=='_'))i++;out+=Token(source.substring(start,i),start,i);continue}
            i++;out+=Token(c.toString(),start,i)
        }
        return out
    }
    fun quote(s:String):String=buildString {
        append('"');s.forEach {c->when(c) {'"'->append("\\\"");'\\'->append("\\\\");'\n'->append("\\n");'\r'->append("\\r");'\t'->append("\\t");else->if(c.code<32)append("\\"+c.code.toString().padStart(3,'0')) else append(c)}};append('"')
    }
    /** Decode only fully understood literals; otherwise preserve the original as a Lua expression. */
    fun unquote(raw:String):String? {
        val token=tokens(raw).singleOrNull() ?: return null
        if(token.text!="string" || token.end!=raw.length || raw.length<2 || raw.first() !in listOf('\'','"'))return null
        val out=StringBuilder();var i=1
        while(i<raw.length-1) {
            val c=raw[i++]
            if(c!='\\') {out.append(c);continue}
            if(i>=raw.length-1)return null
            val e=raw[i++]
            val simple=when(e) {'n'->'\n';'r'->'\r';'t'->'\t';'a'->7.toChar();'b'->8.toChar();'f'->12.toChar();'v'->11.toChar();'\\'->'\\';'\''->'\'';'"'->'"';'\n'->'\n';else->null}
            if(simple!=null)out.append(simple)
            else if(e.isDigit()) {
                var digits=e.toString();while(digits.length<3 && i<raw.length-1 && raw[i].isDigit())digits+=raw[i++]
                val value=digits.toInt();if(value>255)return null;out.append(value.toChar())
            } else if(e=='z') {while(i<raw.length-1 && raw[i].isWhitespace())i++}
            else return null
        }
        return out.toString()
    }
    /** Split arguments/fields without splitting nested tables, calls, strings or comments. */
    fun split(source:String,delimiter:String=","):List<String> {
        val out=mutableListOf<String>();var start=0;var depth=0
        tokens(source).forEach {t->when(t.text) {"(","{","["->depth++; ")","}","]"->depth--;delimiter->if(depth==0) {out+=source.substring(start,t.start).trim();start=t.end}}}
        out+=source.substring(start).trim();return out.filter {it.isNotEmpty()}
    }
}
object Workflow {
    private data class Frame(val kind:String,var awaitingDo:Boolean=false)
    fun parse(source:String):List<Block> = parse(source,0)
    /** Folds `-- #region Name` … `-- #endregion` comment pairs into Section blocks (nested regions too). */
    private fun sections(input:List<Block>):List<Block> {
        // Consecutive comment lines arrive as one block: give region markers their own blocks (text kept exactly).
        val blocks=input.flatMap {b->
            if(b.kind!=BlockKind.Comment || !b.code.contains("#region") && !b.code.contains("#endregion"))listOf(b)
            else {
                val pieces=mutableListOf<String>();val cur=StringBuilder()
                b.code.split("\n").forEachIndexed {i,line->
                    val withNl=if(i<b.code.count {it=='\n'})line+"\n" else line
                    if(Sections.isStart(line) || Sections.isEnd(line)) {if(cur.isNotEmpty()) {pieces+=cur.toString();cur.clear()};pieces+=withNl} else cur.append(withNl)
                }
                if(cur.isNotEmpty())pieces+=cur.toString()
                pieces.filter {it.isNotEmpty()}.map {Block(kind=BlockKind.Comment,code=it)}
            }
        }
        val out=mutableListOf<Block>();var i=0
        while(i<blocks.size) {
            val b=blocks[i]
            if(b.kind==BlockKind.Comment && Sections.isStart(b.code)) {
                var depth=0;var j=i+1;var end=-1
                while(j<blocks.size) { val c=blocks[j]; if(c.kind==BlockKind.Comment) { if(Sections.isStart(c.code))depth++ else if(Sections.isEnd(c.code)) { if(depth==0) {end=j;break};depth-- } }; j++ }
                if(end>0) { out+=Block(kind=BlockKind.Section,header=b.code,children=sections(blocks.subList(i+1,end)),footer=blocks[end].code); i=end+1; continue }
            }
            out+=b;i++
        }
        return out
    }
    private fun parse(source:String,depth:Int):List<Block> {
        if(depth>=24)return listOf(Block(code=source))
        if(source.isEmpty())return emptyList()
        val tokens=LuaSyntax.tokens(source);val parts=mutableListOf<String>();val stack=mutableListOf<Frame>()
        var brackets=0;var start=0;var seen=false;var last=""
        for(t in tokens) {
            when(t.text) {
                "(","{","["->{brackets++;seen=true}
                ")","}","]"->brackets--
                "if","function","repeat"->{stack+=Frame(t.text);seen=true}
                "for","while"->{stack+=Frame(t.text,true);seen=true}
                "do"->{if(stack.lastOrNull()?.awaitingDo==true)stack.last().awaitingDo=false else stack+=Frame("do");seen=true}
                "end","until"->{if(stack.isNotEmpty())stack.removeAt(stack.lastIndex)}
                "\n"->{
                    if(seen && brackets==0 && stack.isEmpty() && last !in setOf("=",",",".","+","-","*","/","and","or","not","then","do")) {
                        parts+=source.substring(start,t.end);start=t.end;seen=false
                    } else if(!seen && brackets==0 && stack.isEmpty() && source.substring(start,t.end).isNotBlank() && !continuesComment(source.substring(start,t.end),source.substring(t.end))) {
                        // A run of comment-only lines becomes its own Note block.
                        parts+=source.substring(start,t.end);start=t.end
                    }
                }
                else->seen=true
            }
            if(t.text!="\n")last=t.text
        }
        if(start<source.length)parts+=source.substring(start)
        return sections(parts.map {classify(it,depth)})
    }
    private fun classify(code:String,depth:Int):Block {
        val tokens=LuaSyntax.tokens(code).filter {it.text!="\n"}
        if(tokens.isEmpty())return Block(kind=if(code.contains("--"))BlockKind.Comment else BlockKind.Lua,code=code)
        val first=tokens.first().text
        // Event wrappers and simple structured control flow are recursive, preserving exact source slices.
        val event=Regex("^\\s*events\\.on\\s*\\(\\s*events\\.types\\.\\w+\\s*,\\s*function\\s*\\([^)]*\\)[ \\t]*\\r?\\n").find(code)
        if(event!=null) {
            val tail=Regex("end\\s*\\)\\s*;?\\s*$").find(code)
            if(tail!=null && tail.range.first>=event.range.last+1)return Block(kind=BlockKind.Event,header=code.substring(0,event.range.last+1),children=parse(code.substring(event.range.last+1,tail.range.first),depth+1),footer=code.substring(tail.range.first))
        }
        // function name(a, b) … end  (also local function, Module.name and Module:method)
        val fn=Regex("^\\s*(local\\s+)?function\\s+[A-Za-z_][\\w.:]*\\s*\\([^)]*\\)[ \\t]*\\r?\\n").find(code)
        if(fn!=null && tokens.last().text=="end") {
            val close=tokens.last()
            if(close.start>=fn.range.last+1)return Block(kind=BlockKind.Function,header=code.substring(0,fn.range.last+1),children=parse(code.substring(fn.range.last+1,close.start),depth+1),footer=code.substring(close.start))
        }
        if(first=="if" || first=="for" || first=="while" || first=="do" || first=="repeat") {
            val opener=when(first) {"if"->"then";"repeat","do"->first;else->"do"}
            val open=tokens.firstOrNull {it.text==opener}
            val close=tokens.lastOrNull {it.text==if(first=="repeat")"until" else "end"}
            if(open!=null && close!=null && close.start>open.end) {
                var depth=0;var pending=0;var elseToken:LuaSyntax.Token?=null;var complex=false
                tokens.filter {it.start>open.start && it.start<close.start}.forEach {t->when(t.text) {
                    "if","function","repeat"->depth++
                    "for","while"->{depth++;pending++}
                    "do"->if(pending>0)pending-- else depth++
                    "end","until"->depth--
                    "else"->if(depth==0)elseToken=t
                    "elseif"->if(depth==0)complex=true
                }}
                if(!complex) {
                    val bodyStart=if(code.getOrNull(open.end)=='\n')open.end+1 else open.end
                    val bodyEnd=elseToken?.start ?: close.start
                    // The line break after "else" belongs to it, as the one after "then" belongs to the header.
                    fun elseEnd(e:Int)=if(code.getOrNull(e)=='\n' && e+1<=close.start)e+1 else e
                    return Block(kind=if(first=="if")BlockKind.Condition else BlockKind.Loop,header=code.substring(0,bodyStart),children=parse(code.substring(bodyStart,bodyEnd),depth+1),elseHeader=elseToken?.let {code.substring(it.start,elseEnd(it.end))}.orEmpty(),otherwise=elseToken?.let {parse(code.substring(elseEnd(it.end),close.start),depth+1)}.orEmpty(),footer=code.substring(close.start))
                }
            }
        }
        val trimmed=code.trim()
        val kind=when {
            Regex("^[A-Za-z_][\\w.]*\\s*\\([\\s\\S]*\\)\\s*;?$").matches(trimmed)->BlockKind.Action
            Regex("^(local\\s+)?[A-Za-z_][\\w]*\\s*=").containsMatchIn(trimmed)->BlockKind.Variable
            else->BlockKind.Lua
        }
        return Block(kind=kind,code=code)
    }
    fun source(blocks:List<Block>)=join(blocks)
    private fun note(b:Block)=b.kind==BlockKind.Comment && !isDisabled(b) && !Sections.isStart(b.code) && !Sections.isEnd(b.code)
    /** Joins steps; two notes in a row get a blank line between them so they read back as two notes. */
    fun join(blocks:List<Block>):String=buildString {
        blocks.forEachIndexed {i,b->
            val s=b.source()
            if(i>0 && note(b) && note(blocks[i-1]) && !endsWith("\n\n") && !s.startsWith("\n") && s.lineSequence().firstOrNull()?.isNotBlank()==true)append('\n')
            append(s)
        }
    }

    /** Re-indents a block to `depth` levels (two spaces each). Blocks containing long strings are left untouched. */
    fun reindent(block:Block,depth:Int):Block {
        if(block.source().contains(Regex("\\[=*\\[")))return block
        val pad="  ".repeat(depth)
        fun shift(text:String,min:Int):String=text.split('\n').joinToString("\n") {line->if(line.isBlank())line.trim(' ','\t') else pad+line.drop(min)}
        val lines=block.source().lines().filter {it.isNotBlank()}
        val min=lines.minOfOrNull {l->l.takeWhile {it==' ' || it=='\t'}.length} ?: 0
        if(block.children==null)return block.copy(code=shift(block.code,min))
        return block.copy(header=shift(block.header,min),elseHeader=shift(block.elseHeader,min),footer=shift(block.footer,min),
            children=block.children.map {reindent(it,depth+1)},otherwise=block.otherwise.map {reindent(it,depth+1)})
    }
    fun terminated(b:Block):Block=if(b.source().endsWith('\n'))b else if(b.children==null)b.copy(code=b.code+"\n") else b.copy(footer=b.footer+"\n")
    /** Inserts `block` at `index`, keeping statement separation and indentation for that nesting depth. */
    fun insert(blocks:List<Block>,index:Int,block:Block,depth:Int):List<Block> {
        val prepared=reindent(block,depth).let {if(it.source().endsWith('\n'))it else if(it.children==null)it.copy(code=it.code+"\n") else it.copy(footer=it.footer+"\n")}
        val list=blocks.toMutableList()
        val i=index.coerceIn(0,list.size)
        if(i>0 && !list[i-1].source().endsWith('\n'))list[i-1]=list[i-1].let {if(it.children==null)it.copy(code=it.code+"\n") else it.copy(footer=it.footer+"\n")}
        list.add(i,prepared);return list
    }

    enum class SliceMode { Only, From, UpTo }
    /**
     * Source for testing part of a flow. Only: the step alone. From: the step, then everything that would run after it
     * (ignoring the conditions and loops around it). UpTo: the flow from the start until this step, keeping the
     * structure around it so the step runs where it normally would.
     */
    fun slice(blocks:List<Block>,id:String,mode:SliceMode):String? {
        data class Step(val list:List<Block>,val index:Int,val otherwise:Boolean)
        fun path(list:List<Block>,otherwise:Boolean=false):List<Step>? {
            list.forEachIndexed {i,b->
                if(b.id==id)return listOf(Step(list,i,otherwise))
                path(b.children.orEmpty())?.let {return listOf(Step(list,i,otherwise))+it}
                path(b.otherwise,true)?.let {return listOf(Step(list,i,otherwise))+it}
            }
            return null
        }
        val steps=path(blocks) ?: return null
        fun src(b:Block)=terminated(b).source()
        return when(mode) {
            SliceMode.Only->src(steps.last().let {it.list[it.index]})
            SliceMode.From->buildString {steps.asReversed().forEachIndexed {k,s->s.list.drop(s.index+if(k==0)0 else 1).forEach {append(src(it))}}}
            SliceMode.UpTo->{
                fun build(k:Int):String {
                    val s=steps[k]
                    val before=s.list.take(s.index).joinToString("") {src(it)}
                    if(k==steps.lastIndex)return before+src(s.list[s.index])
                    val b=s.list[s.index]
                    val inner=if(steps[k+1].otherwise)b.children.orEmpty().joinToString("") {src(it)}+b.elseHeader+build(k+1) else build(k+1)
                    return before+b.header+inner+terminatedFooter(b.footer)
                }
                build(0)
            }
        }
    }
    private fun terminatedFooter(f:String)=if(f.endsWith('\n'))f else f+"\n"

    /** A comment run continues onto the next line only if that line is the same kind (note vs disabled step). */
    private fun continuesComment(current:String,rest:String):Boolean {
        val next=rest.trimStart(' ','\t')
        if(!next.startsWith("--"))return false
        // A long comment (`--[[ … ]]`) is always a step of its own.
        if(LONG_OPEN.containsMatchIn(next.substringBefore('\n')) || current.contains(LONG_ANY))return false
        val last=current.trimEnd('\n').substringAfterLast('\n').trim()
        return last.startsWith(DISABLED)==next.startsWith(DISABLED)
    }
    const val DISABLED="--~ "
    private val LONG_OPEN=Regex("^--\\[=*\\[")
    private val LONG_ANY=Regex("--\\[=*\\[")
    /** A step switched off: `--[[~` … `]]` (any level of `=`), or the older `--~ ` prefix on every line. */
    private val OFF=Regex("^([ \\t]*)--\\[(=*)\\[~[^\\n]*\\n([\\s\\S]*?)\\n?[ \\t]*\\]\\2\\][ \\t]*\\n?$")
    fun isDisabled(b:Block)=b.kind==BlockKind.Comment && (OFF.matches(b.code.trim('\n')+"\n") || b.code.lines().filter {it.isNotBlank()}.let {l->l.isNotEmpty() && l.all {it.trimStart().startsWith(DISABLED.trim())}})
    /** Turns a step into one long comment, keeping its text exactly so enabling restores it. */
    fun disable(b:Block):Block {
        val src=terminated(b).source()
        val pad=src.lines().firstOrNull {it.isNotBlank()}?.takeWhile {it==' ' || it=='\t'}.orEmpty()
        var level=0
        while(src.contains("]"+"=".repeat(level)+"]") || src.contains("--[" + "=".repeat(level) + "[")) level++
        val eq="=".repeat(level)
        return Block(kind=BlockKind.Comment,code="$pad--[$eq[~ off\n$src$pad]$eq]\n")
    }
    fun enable(b:Block):List<Block> {
        OFF.matchEntire(b.code.trim('\n')+"\n")?.let {m->return parse(m.groupValues[3].let {if(it.isEmpty() || it.endsWith('\n'))it else it+"\n"})}
        return parse(b.code.lines().joinToString("\n") {line->val pad=line.takeWhile {it==' ' || it=='\t'};val rest=line.drop(pad.length);pad+if(rest.startsWith(DISABLED))rest.drop(DISABLED.length) else rest.removePrefix(DISABLED.trim())})
    }
    /** Replaces one block anywhere in the tree. */
    fun replace(blocks:List<Block>,id:String,with:List<Block>):List<Block> =blocks.flatMap {b->if(b.id==id)with else listOf(b.copy(children=b.children?.let {replace(it,id,with)},otherwise=replace(b.otherwise,id,with)))}
    fun all(blocks:List<Block>):List<Block> =blocks.flatMap {listOf(it)+all(it.children.orEmpty())+all(it.otherwise)}
    /** Renames a variable: identifier tokens only, not fields (`x.name`), method calls or table keys (`{name = 1}`). */
    fun rename(source:String,from:String,to:String):String {
        val tokens=LuaSyntax.tokens(source);val out=StringBuilder();var last=0;var braces=0
        tokens.forEachIndexed {i,t->
            when(t.text) {"{"->braces++;"}"->braces--}
            if(t.text!=from)return@forEachIndexed
            val prev=source.substring(0,t.start).trimEnd(' ','\t').lastOrNull()
            val after=source.substring(t.end).trimStart(' ','\t')
            val isKey=braces>0 && after.startsWith("=") && !after.startsWith("==")
            if(prev=='.' || prev==':' || isKey)return@forEachIndexed
            out.append(source,last,t.start).append(to);last=t.end
        }
        return out.append(source.substring(last)).toString()
    }
}
