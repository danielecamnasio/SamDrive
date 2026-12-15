package it.drive.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.app.job.JobService
import android.app.job.JobParameters
import android.content.ComponentName
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope

internal object OfflineStore {
    private const val JOB=360
    private const val MAX_BYTES=1024L*1024*1024
    private val lock=Any()
    data class Saved(val id:String,val name:String,val mime:String,val modified:String,val file:File)
    fun account(c:Context)=c.getSharedPreferences("drive_session",Context.MODE_PRIVATE).getString("account_email",null)
    fun key(value:String)=MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')}
    private fun root(c:Context,email:String)=File(File(c.filesDir,"offline"),key(email))
    private fun dir(c:Context,email:String,id:String)=File(root(c,email),key(id))
    private fun metadata(d:File)=android.util.AtomicFile(File(d,"metadata.json"))
    private fun read(d:File):Saved?=runCatching{
        val j=JSONObject(metadata(d).readFully().toString(Charsets.UTF_8))
        val f=File(d,j.getString("file"))
        if(f.parentFile!=d || !f.isFile)null else Saved(j.getString("id"),j.getString("name"),j.getString("mime"),j.getString("modified"),f)
    }.getOrNull()
    fun list(c:Context,email:String):List<Saved> = synchronized(lock){root(c,email).listFiles()?.filter{it.isDirectory}?.mapNotNull{read(it)}?.sortedBy{it.name.lowercase()} ?: emptyList()}
    fun get(c:Context,email:String,id:String):Saved?=synchronized(lock){read(dir(c,email,id))}
    fun remove(c:Context,email:String,id:String){synchronized(lock){dir(c,email,id).deleteRecursively()}}
    fun clear(c:Context,email:String){synchronized(lock){root(c,email).deleteRecursively()}}
    fun allowed(c:Context):Boolean{
        val cm=c.getSystemService(ConnectivityManager::class.java)
        val caps=cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        if(!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))return false
        return when(c.getSharedPreferences("drive_settings",Context.MODE_PRIVATE).getInt("sync_network",0)){
            0->caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            1->caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
            else->true
        }
    }
    fun schedule(c:Context){
        val scheduler=c.getSystemService(JobScheduler::class.java)
        val email=account(c)
        if(!c.getSharedPreferences("drive_settings",Context.MODE_PRIVATE).getBoolean("offline_auto",true) || email==null || list(c,email).isEmpty()){scheduler.cancel(JOB);return}
        if(scheduler.getPendingJob(JOB)!=null)return
        val job=JobInfo.Builder(JOB,ComponentName(c,OfflineSyncService::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true)
            .setPeriodic(60*60*1000L).build()
        scheduler.schedule(job)
    }
    fun cancel(c:Context){c.getSystemService(JobScheduler::class.java).cancel(JOB)}
    private fun connection(token:String,path:String):HttpURLConnection{
        return (URL("https://www.googleapis.com/drive/v3/"+path).openConnection() as HttpURLConnection).apply{
            connectTimeout=15000;readTimeout=45000;instanceFollowRedirects=false
            setRequestProperty("Authorization","Bearer $token")
        }
    }
    private fun info(token:String,id:String):JSONObject{
        val conn=connection(token,"files/"+Uri.encode(id)+"?fields=id,name,mimeType,modifiedTime,version,trashed&supportsAllDrives=true")
        try{
            if(conn.responseCode!=200)throw IOException("Google Drive: HTTP "+conn.responseCode)
            return JSONObject(conn.inputStream.bufferedReader().use{it.readText()})
        }finally{conn.disconnect()}
    }
    private fun format(name:String,mime:String):Triple<String,String,Boolean>{
        val pair=when(mime){
            "application/vnd.google-apps.document"->"application/vnd.openxmlformats-officedocument.wordprocessingml.document" to ".docx"
            "application/vnd.google-apps.spreadsheet"->"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to ".xlsx"
            "application/vnd.google-apps.presentation"->"application/vnd.openxmlformats-officedocument.presentationml.presentation" to ".pptx"
            "application/vnd.google-apps.drawing"->"application/pdf" to ".pdf"
            else->null
        }
        if(pair!=null)return Triple(if(name.endsWith(pair.second,true))name else name+pair.second,pair.first,true)
        if(mime.startsWith("application/vnd.google-apps."))throw IOException("Formato non disponibile offline: $name")
        return Triple(name,mime.ifBlank{"application/octet-stream"},false)
    }
    fun save(c:Context,email:String,id:String,token:String,existingOnly:Boolean=false,cancelled:()->Boolean={false}):Boolean{
        fun guard(){if(cancelled() || account(c)!=email || !allowed(c))throw IOException("Sincronizzazione sospesa: account o rete non disponibili.")}
        guard()
        val previous=get(c,email,id)
        if(existingOnly && previous==null)return false
        val j=info(token,id)
        if(j.optBoolean("trashed"))throw IOException("Il file si trova nel cestino.")
        val version=j.optString("version").ifBlank{j.optString("modifiedTime")}
        val spec=format(j.getString("name"),j.getString("mimeType"))
        if(previous!=null && previous.modified==version && previous.name==spec.first && previous.mime==spec.second)return false
        val staging=File.createTempFile("offline-stage-",".tmp",c.cacheDir)
        try{
            val conn=connection(token,"files/"+Uri.encode(id)+(if(spec.third)"/export?mimeType="+Uri.encode(spec.second) else "?alt=media&supportsAllDrives=true"))
            try{
                if(conn.responseCode!=200)throw IOException("Download: HTTP "+conn.responseCode)
                val available=MAX_BYTES-list(c,email).sumOf{it.file.length()}+(previous?.file?.length() ?: 0L)
                if(available<=0 || conn.contentLengthLong>available)throw IOException("Limite offline di 1 GB raggiunto.")
                conn.inputStream.use{input->staging.outputStream().use{out->
                    val bytes=ByteArray(65536);var count=0L
                    while(true){guard();val n=input.read(bytes);if(n<0)break;count+=n
                        if(count>available)throw IOException("Limite offline di 1 GB raggiunto.")
                        out.write(bytes,0,n)
                    }
                }}
            }finally{conn.disconnect()}
            synchronized(lock){
                guard()
                val current=get(c,email,id)
                if(existingOnly && current==null)return false
                if(current!=previous && (current?.file!=previous?.file))return false
                if(list(c,email).sumOf{it.file.length()}-(current?.file?.length()?:0L)+staging.length()>MAX_BYTES)throw IOException("Limite offline di 1 GB raggiunto.")
                val d=dir(c,email,id);d.mkdirs()
                val name="content-"+java.util.UUID.randomUUID().toString()
                val dest=File(d,name)
                if(!staging.renameTo(dest)){staging.copyTo(dest);staging.delete()}
                val record=JSONObject().put("id",id).put("name",spec.first).put("mime",spec.second).put("modified",version).put("file",name)
                val atomic=metadata(d);val out=atomic.startWrite()
                try{out.write(record.toString().toByteArray(Charsets.UTF_8));atomic.finishWrite(out)}
                catch(e:Exception){atomic.failWrite(out);dest.delete();throw e}
                d.listFiles()?.filter{it.name.startsWith("content-") && it!=dest}?.forEach{it.delete()}
            }
            return true
        }finally{staging.delete()}
    }
    fun sync(c:Context,email:String,token:String,cancelled:()->Boolean={false}):Pair<Int,Int>{
        var updated=0;var failed=0
        for(item in list(c,email)){
            if(cancelled() || !allowed(c) || account(c)!=email)break
            runCatching{save(c,email,item.id,token,true,cancelled)}.onSuccess{if(it)updated++}.onFailure{failed++}
        }
        return updated to failed
    }
}
class OfflineSyncService:JobService(){
    @Volatile private var generation=0
    override fun onStartJob(params:JobParameters):Boolean{
        val email=OfflineStore.account(this) ?: return false
        if(!getSharedPreferences("drive_settings",MODE_PRIVATE).getBoolean("offline_auto",true) || !OfflineStore.allowed(this) || OfflineStore.list(this,email).isEmpty())return false
        val gen=++generation
        val request=AuthorizationRequest.builder().setAccount(android.accounts.Account(email,"com.google"))
            .setRequestedScopes(listOf(Scope("https://www.googleapis.com/auth/drive"))).build()
        Identity.getAuthorizationClient(applicationContext).authorize(request)
            .addOnSuccessListener{result->
                if(gen==generation){
                    val token=result.accessToken
                    if(result.hasResolution() || token.isNullOrBlank()){jobFinished(params,false)}
                    else Thread{
                        runCatching{OfflineStore.sync(this,email,token){gen!=generation || !getSharedPreferences("drive_settings",MODE_PRIVATE).getBoolean("offline_auto",true)}}
                        android.os.Handler(mainLooper).post{if(gen==generation)jobFinished(params,false)}
                    }.start()
                }
            }.addOnFailureListener{if(gen==generation)jobFinished(params,false)}
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean{generation++;return true}
}
