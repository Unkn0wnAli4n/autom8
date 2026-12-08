package dev.autom8.system

import android.content.*
import android.content.pm.PackageManager
import android.os.*
import dev.autom8.BuildConfig
import dev.autom8.data.Json
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object ShizukuClient {
    fun status(): Map<String,Any?> = try {
        val running=Shizuku.pingBinder()
        mapOf("running" to running,"authorized" to (running && Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED),"uid" to if(running)Shizuku.getUid() else null)
    } catch(e: Exception) {mapOf("running" to false,"authorized" to false,"error" to e.message)}
    fun requestPermission() {check(Shizuku.pingBinder()) {"Start Shizuku first, then return here"};Shizuku.requestPermission(204)}
    fun call(context: Context,operation: String,args: Map<String,Any?> = emptyMap()): Any? {
        check(Looper.myLooper()!=Looper.getMainLooper()) {"Privileged operations must run off the UI thread"}
        check(Shizuku.pingBinder()) {"Shizuku is not running. Open Connections → Shizuku."}
        check(Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED) {"Shizuku permission required. Authorize Autom8 in Connections."}
        check(Shizuku.getUid()==2000) {"Use non-root Shizuku mode"}
        val ready=CountDownLatch(1);var service: IPrivileged?=null;var failure: String?=null
        val parameters=Shizuku.UserServiceArgs(ComponentName(context,PrivilegedService::class.java)).daemon(false).processNameSuffix("system").debuggable(BuildConfig.DEBUG).version(19)
        val connection=object: ServiceConnection {
            override fun onServiceConnected(name: ComponentName,binder: IBinder) {service=IPrivileged.Stub.asInterface(binder);ready.countDown()}
            override fun onServiceDisconnected(name: ComponentName) {failure="Shizuku disconnected";ready.countDown()}
        }
        val main=Handler(Looper.getMainLooper())
        main.post {try {Shizuku.bindUserService(parameters,connection)} catch(e: Exception) {failure=e.message;ready.countDown()}}
        try {
            check(ready.await(12,TimeUnit.SECONDS)) {"Shizuku service connection timed out"}
            check(failure==null) {failure.orEmpty()}
            val remote=service ?: error("Shizuku service unavailable")
            val response=JSONObject(remote.perform(operation,Json.encode(args)))
            check(!response.has("error")) {response.optString("error")}
            return Json.unwrap(response.opt("value"))
        } finally {main.post {try {Shizuku.unbindUserService(parameters,connection,false)} catch(_: Exception) {}}}
    }
    /**
     * Several privileged operations over one connection (for things that poll, like the clipboard watcher): [block] gets a
     * `call(operation, args)` function and the connection is closed when it returns.
     */
    fun <T> session(context: Context,block: ((String,Map<String,Any?>)->Any?)->T): T {
        check(Looper.myLooper()!=Looper.getMainLooper()) {"Privileged operations must run off the UI thread"}
        check(Shizuku.pingBinder()) {"Shizuku is not running. Open Connections → Shizuku."}
        check(Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED) {"Shizuku permission required. Authorize Autom8 in Connections."}
        val ready=CountDownLatch(1);var service: IPrivileged?=null;var failure: String?=null
        val parameters=Shizuku.UserServiceArgs(ComponentName(context,PrivilegedService::class.java)).daemon(false).processNameSuffix("system").debuggable(BuildConfig.DEBUG).version(19)
        val connection=object: ServiceConnection {
            override fun onServiceConnected(name: ComponentName,binder: IBinder) {service=IPrivileged.Stub.asInterface(binder);ready.countDown()}
            override fun onServiceDisconnected(name: ComponentName) {service=null;failure="Shizuku disconnected";ready.countDown()}
        }
        val main=Handler(Looper.getMainLooper())
        main.post {try {Shizuku.bindUserService(parameters,connection)} catch(e: Exception) {failure=e.message;ready.countDown()}}
        try {
            check(ready.await(12,TimeUnit.SECONDS)) {"Shizuku service connection timed out"}
            check(failure==null) {failure.orEmpty()}
            return block {operation,args->
                val remote=service ?: error("Shizuku disconnected")
                val response=JSONObject(remote.perform(operation,Json.encode(args)))
                check(!response.has("error")) {response.optString("error")}
                Json.unwrap(response.opt("value"))
            }
        } finally {main.post {try {Shizuku.unbindUserService(parameters,connection,false)} catch(_: Exception) {}}}
    }
}
