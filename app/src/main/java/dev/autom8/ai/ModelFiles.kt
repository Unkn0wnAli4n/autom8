package dev.autom8.ai

import android.content.Context
import androidx.work.*
import dev.autom8.autom8
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

object ModelFiles {
    fun root(context:Context)=File(context.filesDir,"models").apply {mkdirs()}
    fun ready(context:Context,bundle:String):Boolean {
        val specs=specifications(context,bundle);val marker=File(root(context),"$bundle/.verified")
        return specs.isNotEmpty() && marker.isFile && marker.readText()==specs.joinToString("\n") {it.getString("sha256")} && specs.all {val f=File(root(context),"$bundle/${it.getString("path")}");f.isFile && f.length()==it.getLong("bytes")}
    }
    fun specifications(context:Context,bundle:String):List<JSONObject> = allSpecifications(context).filter {it.getString("bundle")==bundle}
    /** models.json plus the local models the person added from Hugging Face (pinned to the SHA-256 it reported). */
    @Volatile private var catalogue:List<JSONObject>?=null
    /** The built-in catalogue, read and parsed once (screens ask for it many times a second while a download runs). */
    private fun builtIn(context:Context):List<JSONObject> = catalogue ?: run {
        val a=JSONObject(context.assets.open("models.json").bufferedReader().use {it.readText()}).getJSONArray("artifacts")
        (0 until a.length()).map {a.getJSONObject(it)}.also {catalogue=it}
    }
    fun allSpecifications(context:Context):List<JSONObject> {
        return builtIn(context) + LocalModels.customSpecs(context).map {m->JSONObject().put("bundle",m["bundle"]).put("path",m["path"]).put("url",m["url"]).put("bytes",(m["bytes"] as Number).toLong()).put("sha256",m["sha256"])}
    }
    /** Bytes on disk for a bundle (0 when nothing is downloaded). */
    fun diskBytes(context:Context,bundle:String):Long=File(root(context),bundle).walkTopDown().filter {it.isFile}.sumOf {it.length()}
    /**
     * Deletes a downloaded bundle: cancels its download, unloads anything using it and removes its folder.
     * A model added from Hugging Face is also removed from the list when [forget] is true.
     */
    fun delete(context:Context,bundle:String,forget:Boolean=false) {
        require(bundle.matches(Regex("[A-Za-z0-9._-]+")))
        WorkManager.getInstance(context).cancelUniqueWork("models.$bundle")
        when {
            bundle=="chat" || bundle.startsWith("llm-") -> LocalChat.reset()
            bundle.startsWith("audio8") -> dev.autom8.speech.SpeechBackend.unloadAudio8()
        }
        val dir=File(root(context),bundle)
        // Cloned voices live in the 0.6B's voices folder (both Audio8 models use them): keep those.
        if(bundle=="audio8")dir.listFiles().orEmpty().forEach {f->if(f.name=="voices")f.listFiles().orEmpty().filter {!it.name.startsWith(dev.autom8.speech.VoiceClone.PREFIX)}.forEach {it.deleteRecursively()} else f.deleteRecursively()}
        else dir.deleteRecursively()
        context.autom8.db.set("model_errors",bundle,null)
        if(forget && bundle.startsWith("llm-custom-"))LocalModels.removeCustom(context,bundle)
        context.autom8.refreshRegistry()
    }
    fun bytes(context:Context,bundle:String)=specifications(context,bundle).sumOf {it.getLong("bytes")}
    fun install(context:Context,bundle:String,cancelled:()->Boolean={false},progress:(Long,Long)->Unit={_,_->}) {
        val specs=specifications(context,bundle);require(specs.isNotEmpty());val total=specs.sumOf {it.getLong("bytes")};var done=0L
        var lastProgress=0L
        for(s in specs) {
            check(!cancelled()) {"Model download cancelled"}
            val path=s.getString("path");require(!path.contains("..") && !path.startsWith('/'))
            val file=File(root(context),"$bundle/$path").apply {parentFile!!.mkdirs()}
            fun verified(f:File):Boolean=f.isFile && f.length()==s.getLong("bytes") && hash(f)==s.getString("sha256")
            // The same file in another bundle (the 0.1B and 0.6B voices share their codec): link or copy it, no download.
            if(!verified(file))reusable(context,bundle,s)?.let {src->runCatching {file.delete();java.nio.file.Files.createLink(file.toPath(),src.toPath())}.recoverCatching {src.copyTo(file,overwrite=true)};if(!verified(file))file.delete()}
            if(!verified(file)) {
                val temp=File(file.path+".download")
                try {
                    val connection=URL(s.getString("url")).openConnection().apply {connectTimeout=30000;readTimeout=30000}
                    connection.getInputStream().use {input->temp.outputStream().use {out->val buffer=ByteArray(262144);var read:Long=0;while(true) {check(!cancelled()) {"Model download cancelled"};val n=input.read(buffer);if(n<0)break;read+=n;require(read<=s.getLong("bytes")) {"Model exceeds published size"};out.write(buffer,0,n)
                        // Progress at most twice a second: every report is a database write, and one per 256 KB chunk froze the app.
                        val now=System.nanoTime();if(now-lastProgress>500_000_000L) {lastProgress=now;progress(done+read,total)}}}}
                    check(verified(temp)) {"Model checksum mismatch: $path"};check(temp.renameTo(file)) {"Cannot atomically install model"}
                } finally {temp.delete()}
            }
            done+=s.getLong("bytes");progress(done,total)
        }
        File(root(context),"$bundle/.verified").writeText(specs.joinToString("\n") {it.getString("sha256")})
        // Leftovers from an older version of the bundle (files no longer in its list) only take space. Cloned voices stay.
        val dir=File(root(context),bundle);val keep=specs.map {File(dir,it.getString("path")).canonicalPath}.toSet()
        dir.walkBottomUp().forEach {f->
            val rel=f.relativeTo(dir).path
            if(f.isFile && f.canonicalPath !in keep && rel!=".verified" && !rel.startsWith("voices/"+dev.autom8.speech.VoiceClone.PREFIX))f.delete()
            else if(f.isDirectory && f!=dir && f.listFiles().isNullOrEmpty())f.delete()
        }
    }
    /** A verified copy of [spec]'s file (same SHA-256 and size) in another installed bundle, or null. */
    private fun reusable(context:Context,bundle:String,spec:JSONObject):File? {
        return allSpecifications(context).filter {it.getString("bundle")!=bundle && it.getString("sha256")==spec.getString("sha256") && ready(context,it.getString("bundle"))}
            .map {File(root(context),"${it.getString("bundle")}/${it.getString("path")}")}.firstOrNull {it.isFile && it.length()==spec.getLong("bytes")}
    }
    /**
     * Installs a bundle from a file the person already has (copied to the phone from a computer, say), instead of
     * downloading it. Accepted only when it is byte for byte the bundle's pinned file (same size and SHA-256).
     */
    fun installFrom(context:Context,bundle:String,input:java.io.InputStream,cancelled:()->Boolean={false},progress:(Long,Long)->Unit={_,_->}) {
        val specs=specifications(context,bundle);require(specs.size==1) {"This model can only be downloaded"}
        val s=specs.single();val path=s.getString("path");require(!path.contains("..") && !path.startsWith('/'))
        val file=File(root(context),"$bundle/$path").apply {parentFile!!.mkdirs()}
        val temp=File(file.path+".copy");val total=s.getLong("bytes")
        require(root(context).usableSpace>total+200_000_000L) {"Not enough free space: it needs ${total/1_000_000} MB"}
        try {
            val md=MessageDigest.getInstance("SHA-256");var read=0L;var last=0L
            input.use {inp->temp.outputStream().use {out->val buffer=ByteArray(262144);while(true) {check(!cancelled()) {"Cancelled"};val n=inp.read(buffer);if(n<0)break;read+=n
                require(read<=total) {"That isn't the right file: it's bigger than this model"};md.update(buffer,0,n);out.write(buffer,0,n)
                val now=System.nanoTime();if(now-last>500_000_000L) {last=now;progress(read,total)}}}}
            require(read==total) {"That isn't the right file: it's ${read/1_000_000} MB, this model is ${total/1_000_000} MB"}
            require(md.digest().joinToString("") {"%02x".format(it)}==s.getString("sha256")) {"That file isn't this model (its contents don't match). Pick the exact file this model downloads: $path"}
            check(temp.renameTo(file)) {"Couldn't move the file into place"}
        } finally {temp.delete()}
        File(root(context),"$bundle/.verified").writeText(s.getString("sha256"))
        context.autom8.db.set("model_errors",bundle,null)
        context.autom8.refreshRegistry()
    }
    /** The file name a bundle's single file has (to say which file to pick), or null for bundles of several files. */
    fun fileName(context:Context,bundle:String):String? = specifications(context,bundle).singleOrNull()?.getString("path")?.substringAfterLast('/')
    fun hash(file:File):String {val md=MessageDigest.getInstance("SHA-256");file.inputStream().use {input->val bytes=ByteArray(262144);while(true) {val n=input.read(bytes);if(n<0)break;md.update(bytes,0,n)}};return md.digest().joinToString("") {"%02x".format(it)}}
    fun request(context:Context,bundle:String) {
        val work=OneTimeWorkRequestBuilder<ModelDownloadWorker>().setInputData(workDataOf("bundle" to bundle)).addTag("models").build()
        WorkManager.getInstance(context).enqueueUniqueWork("models.$bundle",ExistingWorkPolicy.KEEP,work)
    }
}
class ModelDownloadWorker(context:Context,params:WorkerParameters):Worker(context,params) {
    private fun foreground():ForegroundInfo {
        val manager=applicationContext.getSystemService(android.app.NotificationManager::class.java)
        manager.createNotificationChannel(android.app.NotificationChannel("model_downloads","Model downloads",android.app.NotificationManager.IMPORTANCE_LOW))
        val notification=androidx.core.app.NotificationCompat.Builder(applicationContext,"model_downloads").setSmallIcon(dev.autom8.R.drawable.ic_autom8).setContentTitle("Downloading on-device models").setContentText("Autom8 is verifying model files. You can close the app.").setOngoing(true).addAction(0,"Cancel",WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)).build()
        return if(android.os.Build.VERSION.SDK_INT>=29)ForegroundInfo(304,notification,android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(304,notification)
    }
    override fun doWork():Result {
        val bundle=inputData.getString("bundle") ?: return Result.failure()
        return try {setForegroundAsync(foreground()).get();applicationContext.autom8.db.set("model_errors",bundle,null);ModelFiles.install(applicationContext,bundle,{isStopped}) {done,total->setProgressAsync(workDataOf("done" to done,"total" to total))};applicationContext.autom8.refreshRegistry();Result.success()} catch(e:Exception) {applicationContext.autom8.db.set("model_errors",bundle,e.message);Result.failure(workDataOf("error" to e.message.orEmpty().take(200)))}
    }
}
