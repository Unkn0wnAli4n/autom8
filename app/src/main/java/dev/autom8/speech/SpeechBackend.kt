package dev.autom8.speech

import android.content.Context
import dev.autom8.autom8
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import dev.autom8.ai.ModelFiles
import dev.autom8.speech.audio8.*
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import java.util.concurrent.Executors

object SpeechBackend {
    private val lock=ReentrantLock()
    private var androidTts:TextToSpeech?=null
    private var audio8:Audio8Tts?=null
    /** Loads (once) and returns the Audio8 engine; callers must hold [withAudio8]. */
    private fun audio8(context:Context):Audio8Tts {
        check(ModelFiles.ready(context,"audio8")) {"Download the Audio8 voice in Settings → Speech"}
        val root=File(ModelFiles.root(context),"audio8")
        audio8?.let {if(loadedThreads!=audio8Threads(context)) {it.close();audio8=null}}
        return audio8 ?: Audio8Tts.load(root,File(context.cacheDir,"audio8-gpu"),PromptConstants(context.assets.open("prompt_constants.json").bufferedReader().use {it.readText()}),threads=audio8Threads(context).also {loadedThreads=it},weightCacheDir=File(context.cacheDir,"audio8-weights"),codecMode="auto",files=Audio8Engine.Files(encoder="../audio8clone/${Audio8Engine.ENCODER}"),assets=context.assets).also {audio8=it}
    }
    @Volatile private var loadedThreads=0
    /** "fast" uses 6 CPU threads, "balanced" 4, "cool" 3; a phone that is already warm drops to at most 4. */
    fun audio8Threads(context:Context):Int {
        val mode=context.autom8.db.get("settings","audio8Performance") as? String ?: "balanced"
        val wanted=when(mode) {"fast"->(dev.autom8.ai.LocalChat.threads()-2).coerceIn(4,6);"cool"->3;else->4}
        return if(thermal(context)>=android.os.PowerManager.THERMAL_STATUS_MODERATE)minOf(wanted,3) else wanted
    }
    fun thermal(context:Context)=if(android.os.Build.VERSION.SDK_INT>=29)context.getSystemService(android.os.PowerManager::class.java).currentThermalStatus else 0
    /** Drops the loaded engine (e.g. after the performance setting changes); it reloads on next use. */
    fun unloadAudio8() {Thread {lock.lock();try {audio8?.close();audio8=null;mini?.close();mini=null} finally {lock.unlock()}}.start()}

    // ---------------- Audio8 0.1B (ONNX Runtime; codec in LiteRT) ----------------
    private var mini:dev.autom8.speech.audio8mini.Audio8Mini?=null
    @Volatile private var miniThreads=0
    /** The 0.1B is fastest with 2–3 threads (it spends its time on many small operations, not arithmetic). */
    fun miniThreadsFor(context:Context):Int {
        val mode=context.autom8.db.get("settings","audio8Performance") as? String ?: "balanced"
        val wanted=if(mode=="cool")2 else 3
        return if(thermal(context)>=android.os.PowerManager.THERMAL_STATUS_MODERATE)2 else wanted
    }
    private fun mini(context:Context):dev.autom8.speech.audio8mini.Audio8Mini {
        check(ModelFiles.ready(context,"audio8mini")) {"Download Audio8 0.1B in Settings → Speech"}
        val root=File(ModelFiles.root(context),"audio8mini")
        val threads=miniThreadsFor(context)
        mini?.let {if(miniThreads!=threads) {it.close();mini=null}}
        mini?.let {return it}
        val reference=runCatching {Audio8Tts.readCheckReference(context.assets)}.getOrNull()
        val codec=dev.autom8.speech.audio8mini.LiteRtCodec(File(root,dev.autom8.speech.audio8mini.LiteRtCodec.FILE),File(context.cacheDir,"audio8mini-gpu"),threads,reference)
        return dev.autom8.speech.audio8mini.Audio8Mini(root,threads,codec).also {mini=it;miniThreads=threads}
    }
    /** Which Audio8 model tts.Engine.Audio8 uses: "0.6b" (default) or "0.1b". */
    fun audio8Model(context:Context)=context.autom8.db.get("settings","audio8Model") as? String ?: "0.6b"
    /** "audio8" follows the chosen model (or whichever one is downloaded); "audio8mini" is always the 0.1B. */
    fun resolveAudio8(context:Context,engine:String):String {
        if(engine=="audio8mini")return engine
        val big=ModelFiles.ready(context,"audio8");val small=ModelFiles.ready(context,"audio8mini")
        return if(small && (audio8Model(context)=="0.1b" || !big))"audio8mini" else "audio8"
    }
    /** A reference voice for the 0.1B: its own folder first, then the 0.6B's (bundled and cloned voices share the codec). */
    private fun miniVoice(context:Context,name:String):dev.autom8.speech.audio8mini.Audio8Mini.Voice {
        val roots=listOf(File(ModelFiles.root(context),"audio8mini"),File(ModelFiles.root(context),"audio8"))
        val root=roots.firstOrNull {Audio8Tts.hasVoice(it,name)} ?: error("Voice $name isn't available for Audio8 0.1B")
        val v=Audio8Tts.loadVoice(root,name)
        return dev.autom8.speech.audio8mini.Audio8Mini.Voice(name,v.transcript,v.codes)
    }

    /** Loads Audio8 in the background so the first sentence doesn't wait for the model (about 10 s). */
    fun preload(context:Context) {Thread {runCatching {
        val which=resolveAudio8(context,"audio8")
        if((which=="audio8mini" || ModelFiles.ready(context,"audio8")) && lock.tryLock())try {if(which=="audio8mini")mini(context) else audio8(context)} finally {lock.unlock()}
    }}.apply {name="audio8-preload";priority=Thread.MIN_PRIORITY}.start()}

    /** Removes what shouldn't be read aloud: markdown, emoji, code fences and links. */
    fun speakable(text:String):String=text
        .replace(Regex("```[\\s\\S]*?```")," ")
        .replace(Regex("!?\\[([^\\]]*)]\\([^)]*\\)"),"$1")
        .replace(Regex("https?://\\S+"),"a link")
        .replace(Regex("(?m)^\\s{0,3}(#{1,6}|[-*+>]|\\d+[.)])\\s+"),"")
        .replace(Regex("[*_`~|#<>]+")," ")
        .replace(Regex("[\\p{So}\\p{Cs}\\x{FE0F}\\x{200D}]")," ")
        .replace(Regex("[ \\t]+")," ").trim()

    /** Splits a piece until Audio8 accepts every part (it takes at most ~49 tokens per call): at commas, then between words. */
    private fun fit(tts:Audio8Tts,piece:String):List<String> {
        val t=piece.trim();if(t.isEmpty())return emptyList()
        when(tts.checkText(t)) {is Audio8Tts.TextCheck.Ok->return listOf(t);is Audio8Tts.TextCheck.Empty->return emptyList();else->{}}
        val byClause=Regex("(?<=[,;:—–])\\s+").split(t).filter {it.isNotBlank()}
        val parts=if(byClause.size>1)byClause else t.split(Regex("\\s+"))
        val out=mutableListOf<String>();var cur=""
        for(p in parts) {
            val next=if(cur.isEmpty())p else "$cur $p"
            if(tts.checkText(next) is Audio8Tts.TextCheck.Ok)cur=next
            else {if(cur.isNotEmpty())out+=cur;cur=p}
        }
        if(cur.isNotEmpty())out+=cur
        return out.flatMap {p->if(tts.checkText(p) is Audio8Tts.TextCheck.Ok)listOf(p) else if(p.contains(' '))fit(tts,p) else p.chunked(12)}
    }

    /** Splits text into sentences of a size Audio8 handles well; short pieces join their neighbour. */
    fun sentences(text:String):List<String> {
        val raw=Regex("(?<=[.!?…。！？])\\s+|\\n+").split(text.trim()).map {it.trim()}.filter {it.isNotEmpty()}
        val out=mutableListOf<String>()
        for(piece in raw.flatMap {p->if(p.length<=240)listOf(p) else Regex("(?<=[,;:])\\s+").split(p).flatMap {it.chunked(240)}}) {
            if(out.isNotEmpty() && (out.last().length<24 || piece.length<12) && out.last().length+piece.length<240)out[out.lastIndex]=out.last()+" "+piece else out+=piece
        }
        return out
    }

    /** Plays PCM chunks as they arrive, on its own thread, so synthesis of the next sentence continues meanwhile. */
    private class StreamPlayer(rate:Int) {
        private val queue=java.util.concurrent.LinkedBlockingQueue<ByteArray>()
        private val end=ByteArray(0);@Volatile private var stop=false;private var frames=0L
        private val track=android.media.AudioTrack.Builder()
            .setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_ASSISTANT).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(android.media.AudioFormat.Builder().setSampleRate(rate).setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT).setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(android.media.AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(android.media.AudioTrack.getMinBufferSize(rate,android.media.AudioFormat.CHANNEL_OUT_MONO,android.media.AudioFormat.ENCODING_PCM_16BIT)*4).build()
        private val writer=Thread {
            track.play()
            while(!stop) {val b=queue.take();if(b===end)break;var off=0;while(off<b.size && !stop) {val n=track.write(b,off,(b.size-off) and 1.inv());if(n<=0) {if(n<0 || b.size-off<2)break;Thread.sleep(5)};off+=maxOf(n,0)};frames+=b.size/2}
        }.apply {name="audio8-player";start()}
        @Volatile private var enqueued=0L
        fun enqueue(pcm:ByteArray) {enqueued+=pcm.size/2;queue.put(pcm)}
        /** Waits until everything queued has actually been heard. */
        fun finish(cancelled:()->Boolean) {
            // Silence the size of the buffer pushes the real audio through: AudioTrack only starts (and drains) a stream once its buffer has filled.
            val heard=enqueued
            queue.put(ByteArray(track.bufferSizeInFrames*2));queue.put(end)
            while(writer.isAlive) {check(!cancelled()) {"Speech playback cancelled or timed out"};writer.join(50)}
            runCatching {track.stop()}   // in stream mode, stop() plays what's still buffered
            var last=-1L;var still=0
            while(true) {
                val head=track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                if(head>=heard || track.playState==android.media.AudioTrack.PLAYSTATE_STOPPED && head==last)break
                check(!cancelled()) {"Speech playback cancelled or timed out"}
                if(head==last) {if(++still>100)break} else still=0   // no progress for 3 s: give up waiting rather than hang
                last=head;Thread.sleep(30)
            }
        }
        fun release() {stop=true;queue.offer(end);runCatching {track.stop()};track.release()}
    }

    /** Runs [block] with exclusive use of the Audio8 engine. */
    fun <T> withAudio8(context:Context,block:(Audio8Tts)->T):T {lock.lock();try {return block(audio8(context))} finally {lock.unlock()}}
    private fun android(context:Context):TextToSpeech {
        androidTts?.let {return it}
        val ready=CountDownLatch(1);var status=TextToSpeech.ERROR
        Handler(Looper.getMainLooper()).post {androidTts=TextToSpeech(context.applicationContext) {s->status=s;ready.countDown()}}
        check(ready.await(20,TimeUnit.SECONDS) && status==TextToSpeech.SUCCESS) {"Android speech engine could not initialize. Install an offline voice in Android Text-to-speech settings."}
        return androidTts ?: error("Speech engine unavailable")
    }
    /** Audio8 only: when live, each sentence starts playing as soon as it's ready while the next is generated. */
    fun synthesize(context:Context,text:String,engine:String="android",voice:String?=null,rate:Double=1.0,cancelled:()->Boolean={false},deadline:Long=System.nanoTime()+180_000_000_000L,live:Boolean=false):Map<String,Any?> {
        require(text.isNotBlank()) {"There's nothing to say (the text is empty)"};require(text.length<=20000) {"That's too long to say in one go (${text.length} characters; 20,000 at most)"};require(rate.isFinite() && rate in 0.5..2.0) {"rate must be between 0.5 and 2"}
        while(!lock.tryLock(50,TimeUnit.MILLISECONDS))check(!cancelled() && System.nanoTime()<deadline) {"Speech cancelled while queued"}
        try {
            val directory=File(context.filesDir,"speech").apply {mkdirs()};val id=UUID.randomUUID().toString();val output=File(directory,"$id.wav")
            val result=if(engine=="audio8" || engine=="audio8mini") {
                val which=resolveAudio8(context,engine)
                val voiceName=voice?.takeIf {it.startsWith("audio8:")}?.substringAfter(':') ?: "en_librispeech_1272"
                val cancel=AtomicBoolean(false);val timer=Executors.newSingleThreadScheduledExecutor();val watcher=timer.scheduleWithFixedDelay({if(cancelled() || System.nanoTime()>=deadline)cancel.set(true)},50,50,TimeUnit.MILLISECONDS)
                try {
                    // One function per model: sentence → (16-bit PCM at 44.1 kHz, seconds spent making it).
                    val pieces:List<String>;val speakOne:(String)->Pair<ByteArray,Double>;val backend:String
                    if(which=="audio8mini") {
                        val m=mini(context);val v=miniVoice(context,voiceName)
                        pieces=sentences(speakable(text)).filter {dev.autom8.speech.audio8mini.Audio8Mini.cleanText(it).isNotEmpty()}
                        speakOne={sentence->val sp=m.speak(sentence,v,cancel=cancel);sp.pcm to sp.totalSeconds}
                        backend="Audio8 0.1B · ${m.threads} CPU threads · codec ${m.codecName}"
                    } else {
                        check(ModelFiles.ready(context,"audio8")) {"Download the Audio8 voice in Settings → Speech"}
                        val root=File(ModelFiles.root(context),"audio8")
                        val tts=audio8(context)
                        val reference=Audio8Tts.loadVoice(root,voiceName)
                        pieces=sentences(speakable(text)).flatMap {fit(tts,it)}
                        speakOne={sentence->val sp=tts.speak(sentence,reference,cancel=cancel);sp.pcm to sp.generateSeconds}
                        backend=tts.codecBackend
                    }
                    require(pieces.isNotEmpty()) {"There's nothing Audio8 can say in that text"}
                    val player=if(live)StreamPlayer(Audio8Engine.SR) else null
                    val pcm=java.io.ByteArrayOutputStream();var generation=0.0;var first:Double?=null;val t0=System.nanoTime()
                    try {
                        for(sentence in pieces) {
                            check(!cancel.get()) {"Speech cancelled or timed out"}
                            // A very hot phone gets a short breather between sentences.
                            if(thermal(context)>=android.os.PowerManager.THERMAL_STATUS_SEVERE)Thread.sleep(400)
                            val (audio,seconds)=try {speakOne(sentence)} catch(e:java.util.concurrent.CancellationException) {error("Speech cancelled or timed out")}
                            generation+=seconds;if(first==null)first=(System.nanoTime()-t0)/1e9
                            pcm.write(audio);player?.enqueue(audio)
                            val pause=ByteArray(Audio8Engine.SR/8*2)   // ~125 ms between sentences (whole 16-bit samples)
                            pcm.write(pause);player?.enqueue(pause)
                        }
                        player?.finish {cancelled() || System.nanoTime()>=deadline}
                    } finally {player?.release()}
                    output.writeBytes(Wav.mono16Bytes(pcm.toByteArray(),Audio8Engine.SR))
                    val seconds=pcm.size()/2.0/Audio8Engine.SR
                    mapOf("artifact" to id,"engine" to which,"backend" to backend,"seconds" to seconds,"generationSeconds" to generation,"firstAudioSeconds" to first,"realTimeFactor" to generation/seconds,"played" to live)
                } finally {watcher.cancel(false);timer.shutdownNow()}
            } else if(engine=="elevenlabs") {
                check(!cancelled()) {"Speech cancelled"}
                val seconds=ElevenLabs.toWav(context,text,voice?.substringAfter("elevenlabs:"),output)
                mapOf("artifact" to id,"engine" to "elevenlabs","voice" to (voice ?: ElevenLabs.voiceName(context)),"backend" to "ElevenLabs ${ElevenLabs.model(context)}","seconds" to seconds,"bytes" to output.length())
            } else {
                require(engine=="android")
                val tts=android(context)
                val voices=tts.voices.orEmpty().filter {!it.isNetworkConnectionRequired}
                val selected=if(voice!=null && voice.startsWith("android:") && voice!="android:default")voices.find {it.name==voice.substringAfter(':')} else voices.firstOrNull {it.locale.language==java.util.Locale.getDefault().language} ?: voices.firstOrNull()
                check(selected!=null) {"No installed offline Android voice is available"}
                check(tts.setVoice(selected)==TextToSpeech.SUCCESS);check(tts.setSpeechRate(rate.toFloat())==TextToSpeech.SUCCESS)
                val done=CountDownLatch(1);var failure:String?=null
                tts.setOnUtteranceProgressListener(object:UtteranceProgressListener() {
                    override fun onStart(utteranceId:String?) {}
                    override fun onDone(utteranceId:String?) {if(utteranceId==id)done.countDown()}
                    @Deprecated("Platform callback") override fun onError(utteranceId:String?) {if(utteranceId==id) {failure="Speech synthesis failed";done.countDown()}}
                    override fun onError(utteranceId:String?,errorCode:Int) {if(utteranceId==id) {failure="Speech synthesis failed ($errorCode)";done.countDown()}}
                })
                check(tts.synthesizeToFile(text,android.os.Bundle(),output,id)==TextToSpeech.SUCCESS) {"Android rejected speech synthesis"}
                while(!done.await(50,TimeUnit.MILLISECONDS))if(cancelled() || System.nanoTime()>=deadline) {tts.stop();output.delete();error("Speech cancelled or timed out")}
                check(failure==null) {failure.orEmpty()};check(output.isFile && output.length()>44) {"Speech engine produced no audio"}
                mapOf("artifact" to id,"engine" to "android","voice" to selected.name,"backend" to "installed offline Android TTS","bytes" to output.length())
            }
            check(!cancelled() && System.nanoTime()<deadline) {"Speech cancelled or timed out"}
            // Keep a bounded local artifact history; never delete files outside this private directory.
            directory.listFiles().orEmpty().filter {it.extension=="wav"}.sortedByDescending {it.lastModified()}.drop(30).forEach {it.delete()}
            return result
        } finally {lock.unlock()}
    }
    /** Copies a WAV file into the speech artifacts so tts.play can play it. */
    fun importArtifact(context:Context,wav:File):String {
        val id=java.util.UUID.randomUUID().toString();val dir=File(context.filesDir,"speech").apply {mkdirs()}
        wav.copyTo(File(dir,"$id.wav"),overwrite=true)
        dir.listFiles().orEmpty().filter {it.extension=="wav"}.sortedByDescending {it.lastModified()}.drop(30).forEach {it.delete()}
        return id
    }
    fun play(context:Context,artifact:String,cancelled:()->Boolean={false},deadline:Long=System.nanoTime()+180_000_000_000L):Map<String,Any?> {
        require(artifact.matches(Regex("[A-Fa-f0-9-]{36}"))) {"Invalid speech artifact"}
        val file=File(context.filesDir,"speech/$artifact.wav");require(file.isFile) {"Speech artifact is missing"}
        val player=MediaPlayer();val done=CountDownLatch(1);var completed=false;var failure:String?=null
        try {
            player.setOnCompletionListener {completed=true;done.countDown()};player.setOnErrorListener {_,what,extra->failure="Audio playback failed ($what/$extra)";done.countDown();true}
            player.setDataSource(file.absolutePath);player.prepare();val duration=player.duration;player.start()
            while(!done.await(50,TimeUnit.MILLISECONDS))check(!cancelled() && System.nanoTime()<deadline) {"Speech playback cancelled or timed out"}
            check(failure==null && completed) {failure ?: "Speech did not complete"}
            return mapOf("completed" to true,"milliseconds" to duration,"artifact" to artifact)
        } finally {player.release()}
    }
}
