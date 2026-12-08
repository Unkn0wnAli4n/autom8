package dev.autom8.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.UUID

data class Chat(val id:String,val alias:String,val app:String,val title:String,val sender:String,val senderId:String,val group:Boolean,val notificationKey:String,val canReply:Boolean,val updated:Long)
data class Message(val id:String,val chatId:String,val sender:String,val text:String,val time:Long,val direction:String,val notificationKey:String)
data class AiProfile(val id:String,val name:String,val kind:String,val url:String,val model:String,val secret:String,val enabled:Boolean=true)
data class MemoryEntry(val id:Long,val owner:String,val key:String,val role:String,val text:String,val time:Long)
class IntegrationStore(context:Context,name:String="integrations.db"):SQLiteOpenHelper(context,name,null,1) {
    override fun onCreate(db:SQLiteDatabase) {
        db.execSQL("CREATE TABLE app_capture(package TEXT PRIMARY KEY,enabled INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE chats(id TEXT PRIMARY KEY,alias TEXT NOT NULL UNIQUE,app TEXT NOT NULL,title TEXT NOT NULL,sender TEXT NOT NULL,sender_id TEXT NOT NULL,is_group INTEGER NOT NULL,notification_key TEXT NOT NULL,can_reply INTEGER NOT NULL,updated INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE messages(id TEXT PRIMARY KEY,chat_id TEXT NOT NULL,sender TEXT NOT NULL,text TEXT NOT NULL,time INTEGER NOT NULL,direction TEXT NOT NULL,notification_key TEXT NOT NULL)")
        db.execSQL("CREATE INDEX messages_chat ON messages(chat_id,time)")
        db.execSQL("CREATE TABLE targets(automation_id TEXT NOT NULL,chat_id TEXT NOT NULL,PRIMARY KEY(automation_id,chat_id))")
        db.execSQL("CREATE TABLE ai_profiles(id TEXT PRIMARY KEY,name TEXT NOT NULL UNIQUE,kind TEXT NOT NULL,url TEXT NOT NULL,model TEXT NOT NULL,secret TEXT NOT NULL,enabled INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE memory(id INTEGER PRIMARY KEY AUTOINCREMENT,owner TEXT NOT NULL,key TEXT NOT NULL,role TEXT NOT NULL,text TEXT NOT NULL,time INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX memory_key ON memory(owner,key,id)")
        db.execSQL("CREATE TABLE outbox(message_id TEXT PRIMARY KEY,automation_id TEXT NOT NULL,text TEXT NOT NULL,state TEXT NOT NULL,updated INTEGER NOT NULL,error TEXT NOT NULL)")
    }
    override fun onUpgrade(db:SQLiteDatabase,old:Int,new:Int) {error("No non-destructive integration migration from $old to $new")}
    fun captureApps():Set<String> = readableDatabase.rawQuery("SELECT package FROM app_capture WHERE enabled=1",null).use {c->buildSet {while(c.moveToNext())add(c.getString(0))}}
    fun setCapture(pkg:String,enabled:Boolean) {require(pkg.matches(Regex("[A-Za-z][A-Za-z0-9_.]+")));writableDatabase.insertWithOnConflict("app_capture",null,ContentValues().apply {put("package",pkg);put("enabled",if(enabled)1 else 0)},SQLiteDatabase.CONFLICT_REPLACE)}
    fun chats():List<Chat> = readableDatabase.rawQuery("SELECT * FROM chats ORDER BY updated DESC",null).use {c->buildList {while(c.moveToNext())add(Chat(c.getString(0),c.getString(1),c.getString(2),c.getString(3),c.getString(4),c.getString(5),c.getInt(6)==1,c.getString(7),c.getInt(8)==1,c.getLong(9)))}}
    fun chat(id:String)=chats().find {it.id==id} ?: error("Conversation is unavailable. Capture a new notification in Integrations.")
    @Synchronized fun observeChat(id:String,app:String,title:String,sender:String,senderId:String,group:Boolean,key:String,reply:Boolean,time:Long):Chat {
        val old=chats().find {it.id==id}
        val base=(app.substringAfterLast('.')+"_"+title).replace(Regex("[^A-Za-z0-9_]"),"").take(52).ifEmpty {"Conversation"}.let {if(it.first().isDigit())"Chat_$it" else it}
        val alias=old?.alias ?: (if(chats().none {it.alias==base})base else base+"_"+id.take(8))
        val value=Chat(id,alias,app,title.take(200),sender.take(200),senderId.take(400),group,key,reply,time)
        writableDatabase.insertWithOnConflict("chats",null,ContentValues().apply {put("id",id);put("alias",alias);put("app",app);put("title",value.title);put("sender",value.sender);put("sender_id",value.senderId);put("is_group",if(group)1 else 0);put("notification_key",key);put("can_reply",if(reply)1 else 0);put("updated",time)},SQLiteDatabase.CONFLICT_REPLACE)
        return value
    }
    fun record(m:Message):Boolean {
        require(m.text.length<=16000)
        val inserted=writableDatabase.insertWithOnConflict("messages",null,ContentValues().apply {put("id",m.id);put("chat_id",m.chatId);put("sender",m.sender);put("text",m.text);put("time",m.time);put("direction",m.direction);put("notification_key",m.notificationKey)},SQLiteDatabase.CONFLICT_IGNORE)!=-1L
        writableDatabase.execSQL("DELETE FROM messages WHERE chat_id=? AND id NOT IN (SELECT id FROM messages WHERE chat_id=? ORDER BY time DESC LIMIT 500)",arrayOf(m.chatId,m.chatId))
        return inserted
    }
    fun messages(chat:String,limit:Int=50):List<Message> = readableDatabase.rawQuery("SELECT * FROM messages WHERE chat_id=? ORDER BY time DESC LIMIT ?",arrayOf(chat,limit.coerceIn(1,200).toString())).use {c->buildList {while(c.moveToNext())add(Message(c.getString(0),c.getString(1),c.getString(2),c.getString(3),c.getLong(4),c.getString(5),c.getString(6)))}}.reversed()
    fun message(id:String):Message = readableDatabase.rawQuery("SELECT * FROM messages WHERE id=?",arrayOf(id)).use {c->check(c.moveToFirst()) {"Message is no longer available"};Message(c.getString(0),c.getString(1),c.getString(2),c.getString(3),c.getLong(4),c.getString(5),c.getString(6))}
    fun targets(automation:String):Set<String> = readableDatabase.rawQuery("SELECT chat_id FROM targets WHERE automation_id=?",arrayOf(automation)).use {c->buildSet {while(c.moveToNext())add(c.getString(0))}}
    fun setTargets(automation:String,ids:Set<String>) {val db=writableDatabase;db.beginTransaction();try {db.delete("targets","automation_id=?",arrayOf(automation));ids.forEach {chat(it);db.insertOrThrow("targets",null,ContentValues().apply {put("automation_id",automation);put("chat_id",it)})};db.setTransactionSuccessful()} finally {db.endTransaction()}}
    fun requireTarget(automation:String,chat:String) {require(chat in targets(automation)) {"This conversation is not approved for this automation. Choose contacts in Integrations or the editor's Access settings."}}
    fun profiles():List<AiProfile> = readableDatabase.rawQuery("SELECT * FROM ai_profiles ORDER BY name",null).use {c->buildList {while(c.moveToNext())add(AiProfile(c.getString(0),c.getString(1),c.getString(2),c.getString(3),c.getString(4),c.getString(5),c.getInt(6)==1))}}
    fun profile(id:String)=profiles().find {it.id==id} ?: error("AI profile is unavailable. Configure it in Integrations → AI.")
    /** The profile to use when nothing was chosen: Gemini first (fast, cheap, works with every feature), then any other enabled one. */
    fun preferredProfile():AiProfile? = profiles().filter {it.enabled}.let {all -> all.firstOrNull {it.url.contains("generativelanguage") || it.model.contains("gemini",true)} ?: all.firstOrNull()}
    fun saveProfile(p:AiProfile) {require(p.name.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,63}")));require(dev.autom8.ai.LocalModels.catalog.none {it.name==p.name}) {"${p.name} is the name of an on-device model; pick another"};require(profiles().none {it.id!=p.id && it.name==p.name}) {"Profile name already exists"};require(p.kind=="openai" || p.kind=="anthropic") {"Use the built-in LocalSmall provider for local inference"};require(p.model.length in 1..200);writableDatabase.insertWithOnConflict("ai_profiles",null,ContentValues().apply {put("id",p.id);put("name",p.name);put("kind",p.kind);put("url",p.url);put("model",p.model);put("secret",p.secret);put("enabled",if(p.enabled)1 else 0)},SQLiteDatabase.CONFLICT_REPLACE)}
    fun deleteProfile(id:String) {writableDatabase.delete("ai_profiles","id=?",arrayOf(id))}
    fun remember(owner:String,key:String,role:String,text:String) {require(role in setOf("system","user","assistant"));require(key.length in 1..200 && text.length in 1..16000);writableDatabase.insertOrThrow("memory",null,ContentValues().apply {put("owner",owner);put("key",key);put("role",role);put("text",text);put("time",System.currentTimeMillis())});writableDatabase.execSQL("DELETE FROM memory WHERE owner=? AND key=? AND id NOT IN (SELECT id FROM memory WHERE owner=? AND key=? ORDER BY id DESC LIMIT 200)",arrayOf(owner,key,owner,key))}
    fun history(owner:String,key:String,limit:Int=20):List<MemoryEntry> = readableDatabase.rawQuery("SELECT * FROM memory WHERE owner=? AND key=? ORDER BY id DESC LIMIT ?",arrayOf(owner,key,limit.coerceIn(1,100).toString())).use {c->buildList {while(c.moveToNext())add(MemoryEntry(c.getLong(0),c.getString(1),c.getString(2),c.getString(3),c.getString(4),c.getLong(5)))}}.reversed()
    fun memoryKeys():List<Pair<String,String>> = readableDatabase.rawQuery("SELECT DISTINCT owner,key FROM memory ORDER BY owner,key",null).use {c->buildList {while(c.moveToNext())add(c.getString(0) to c.getString(1))}}
    fun clearMemory(owner:String,key:String) {writableDatabase.delete("memory","owner=? AND key=?",arrayOf(owner,key))}
    fun deleteAutomation(id:String) {writableDatabase.delete("targets","automation_id=?",arrayOf(id));writableDatabase.delete("memory","owner=?",arrayOf("automation:$id"))}
    fun claimReply(message:String,automation:String,text:String):Boolean = writableDatabase.insertWithOnConflict("outbox",null,ContentValues().apply {put("message_id",message);put("automation_id",automation);put("text",text);put("state","sending");put("updated",System.currentTimeMillis());put("error","")},SQLiteDatabase.CONFLICT_IGNORE)!=-1L
    fun hasReplyAttempt(message:String):Boolean = readableDatabase.rawQuery("SELECT 1 FROM outbox WHERE message_id=?",arrayOf(message)).use {it.moveToFirst()}
    fun finishReply(message:String,state:String,error:String="") {writableDatabase.update("outbox",ContentValues().apply {put("state",state);put("updated",System.currentTimeMillis());put("error",error.take(1000))},"message_id=?",arrayOf(message))}
    fun clearConversation(id:String) {val db=writableDatabase;db.beginTransaction();try {db.delete("messages","chat_id=?",arrayOf(id));db.delete("targets","chat_id=?",arrayOf(id));db.delete("chats","id=?",arrayOf(id));db.setTransactionSuccessful()} finally {db.endTransaction()}}
}
