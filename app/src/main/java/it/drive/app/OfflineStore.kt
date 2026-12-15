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
    private const val GB=SyncPolicy.GB
    private val storageLock=Any()
    val limitOptions=listOf(1,5,10,20,50,0)
    fun limitGb(c:Context):Int=c.getSharedPreferences("drive_settings",Context.MODE_PRIVATE)
        .getInt("offline_limit_gb",1).takeIf{it in limitOptions} ?: 1
    fun limitLabel(c:Context):String=limitGb(c).let{if(it==0)"Illimitato" else "$it GB"}
    fun setLimit(c:Context,gb:Int){
        require(gb in limitOptions)
        c.getSharedPreferences("drive_settings",Context.MODE_PRIVATE).edit().putInt("offline_limit_gb",gb).apply()
    }
    private fun limitBytes(c:Context):Long=limitGb(c).let{if(it==0)Long.MAX_VALUE else it*GB}
    fun usedBytes(c:Context,email:String):Long=synchronized(lock){
        list(c,email).sumOf{it.file.length()}+pending(c,email).sumOf{it.file.length()}
    }
    fun freeBytes(c:Context):Long=c.filesDir.usableSpace.coerceAtLeast(0)
    private fun logicalRemaining(c:Context,email:String,replaced:Long=0):Long=
        SyncPolicy.remaining(limitBytes(c),usedBytes(c,email),replaced)
    private fun checkSpace(c:Context,stage:File,next:Long=0){
        if(!SyncPolicy.hasSpace(stage.parentFile?.usableSpace ?: 0L,next))
            throw IOException("Spazio insufficiente: SamDrive mantiene almeno 2 GB liberi sul dispositivo.")
    }
    private fun checkQuota(c:Context,email:String,newBytes:Long,replaced:Long=0){
        if(newBytes>logicalRemaining(c,email,replaced))
            throw IOException("Limite offline raggiunto ("+limitLabel(c)+"). Modificalo in Impostazioni Drive.")
    }
    private fun commitStage(c:Context,stage:File,dest:File){
        checkSpace(c,stage)
        // Both paths are inside the private app storage. Never duplicate a large
        // staged file as a fallback without reserving the extra physical space.
        if(!stage.renameTo(dest)){
            checkSpace(c,stage,stage.length())
            try{
                stage.inputStream().use{input->dest.outputStream().use{out->
                    val bytes=ByteArray(65536)
                    while(true){val n=input.read(bytes);if(n<0)break;checkSpace(c,dest,n.toLong());out.write(bytes,0,n)}
                }}
                stage.delete()
            }catch(e:Exception){dest.delete();throw e}
        }
    }
    private val lock=Any()
    data class Saved(val id:String,val name:String,val mime:String,val modified:String,val file:File,val parent:String="",val folder:Boolean=false,val sourceMime:String="")
    data class Pending(val id:String,val name:String,val mime:String,val base:String,val file:File,val operation:String,val target:String="",val nativeReplace:Boolean=false)
    fun account(c:Context)=c.getSharedPreferences("drive_session",Context.MODE_PRIVATE).getString("account_email",null)
    fun key(value:String)=MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')}
    private fun root(c:Context,email:String)=File(File(c.filesDir,"offline"),key(email))
    private fun dir(c:Context,email:String,id:String)=File(root(c,email),key(id))
    private fun metadata(d:File)=android.util.AtomicFile(File(d,"metadata.json"))
    private fun read(d:File):Saved?=runCatching{
        val j=JSONObject(metadata(d).readFully().toString(Charsets.UTF_8))
        val f=File(d,j.getString("file"))
        if(f.canonicalFile.parentFile!=d.canonicalFile || !f.isFile)null else Saved(j.getString("id"),j.getString("name"),j.getString("mime"),j.getString("modified"),f,j.optString("parent"),j.optBoolean("folder"),j.optString("sourceMime"))
    }.getOrNull()
    fun list(c:Context,email:String):List<Saved> = synchronized(lock){root(c,email).listFiles()?.filter{it.isDirectory}?.mapNotNull{read(it)}?.sortedBy{it.name.lowercase()} ?: emptyList()}
    fun get(c:Context,email:String,id:String):Saved?=synchronized(lock){read(dir(c,email,id))}
    fun remove(c:Context,email:String,id:String){synchronized(lock){
        val all=list(c,email)
        val ids=hashSetOf(id)
        do{val before=ids.size;all.filter{it.parent in ids}.forEach{ids.add(it.id)}}while(ids.size>before)
        if(pending(c,email).any{it.id in ids})throw IOException("Sono presenti modifiche in attesa. Sincronizzale o annullale prima di rimuovere le copie.")
        ids.forEach{dir(c,email,it).deleteRecursively()}
    }}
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
        if(!c.getSharedPreferences("drive_settings",Context.MODE_PRIVATE).getBoolean("offline_auto",true) || email==null || (list(c,email).isEmpty() && pending(c,email).isEmpty())){scheduler.cancel(JOB);return}
        if(scheduler.getPendingJob(JOB)!=null)return
        val job=JobInfo.Builder(JOB,ComponentName(c,OfflineSyncService::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true)
            .setPeriodic(60*60*1000L).build()
        scheduler.schedule(job)
    }
    fun cancel(c:Context){c.getSystemService(JobScheduler::class.java).cancel(JOB)}
    private fun connection(token:String,path:String,upload:Boolean=false):HttpURLConnection{
        return (URL((if(upload)"https://www.googleapis.com/upload/drive/v3/" else "https://www.googleapis.com/drive/v3/")+path).openConnection() as HttpURLConnection).apply{
            connectTimeout=15000;readTimeout=45000;instanceFollowRedirects=false
            setRequestProperty("Authorization","Bearer $token")
        }
    }
    private class DriveHttpError(val code:Int):IOException("Google Drive: HTTP "+code)
    private fun info(token:String,id:String):JSONObject{
        val conn=connection(token,"files/"+Uri.encode(id)+"?fields=id,name,mimeType,modifiedTime,version,trashed,parents,headRevisionId,md5Checksum,appProperties,capabilities(canEdit)&supportsAllDrives=true")
        try{
            if(conn.responseCode!=200)throw DriveHttpError(conn.responseCode)
            return JSONObject(conn.inputStream.bufferedReader().use{it.readText()}).apply{conn.getHeaderField("ETag")?.let{put("_etag",it)}}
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
    fun save(c:Context,email:String,id:String,token:String,existingOnly:Boolean=false,cancelled:()->Boolean={false},parent:String?=null):Boolean=synchronized(storageLock){
        saveInternal(c,email,id,token,existingOnly,cancelled,parent)
    }
    private fun saveInternal(c:Context,email:String,id:String,token:String,existingOnly:Boolean,cancelled:()->Boolean,parent:String?):Boolean{
        fun guard(){if(cancelled() || account(c)!=email || !allowed(c))throw IOException("Sincronizzazione sospesa: account o rete non disponibili.")}
        guard()
        val previous=get(c,email,id)
        if(existingOnly && previous==null)return false
        val j=info(token,id)
        if(j.optBoolean("trashed"))throw IOException("Il file si trova nel cestino.")
        val version=j.optString("version").ifBlank{j.optString("modifiedTime")}
        val folder=j.getString("mimeType")=="application/vnd.google-apps.folder"
        val spec=if(folder)Triple(j.getString("name"),j.getString("mimeType"),false) else format(j.getString("name"),j.getString("mimeType"))
        val localParent=parent ?: previous?.parent.orEmpty()
        if(previous!=null && previous.modified==version && previous.name==spec.first && previous.mime==spec.second && previous.parent==localParent && previous.sourceMime==j.getString("mimeType"))return false
        val staging=File.createTempFile("offline-stage-",".tmp",c.cacheDir)
        try{
            if(!folder){
            val conn=connection(token,"files/"+Uri.encode(id)+(if(spec.third)"/export?mimeType="+Uri.encode(spec.second) else "?alt=media&supportsAllDrives=true"))
            try{
                if(conn.responseCode!=200)throw IOException("Download: HTTP "+conn.responseCode)
                val replaced=previous?.file?.length() ?: 0L
                val available=logicalRemaining(c,email,replaced)
                val known=conn.contentLengthLong
                if(known>=0){checkQuota(c,email,known,replaced);checkSpace(c,staging,known)}
                conn.inputStream.use{input->staging.outputStream().use{out->
                    val bytes=ByteArray(65536);var count=0L
                    while(true){guard();val n=input.read(bytes);if(n<0)break;count+=n
                        if(count>available)throw IOException("Limite offline raggiunto ("+limitLabel(c)+"). Modificalo in Impostazioni Drive.")
                        checkSpace(c,staging,n.toLong());out.write(bytes,0,n)
                    }
                }}
            }finally{conn.disconnect()}
                guard()
                val verified=info(token,id)
                if(!SyncPolicy.unchanged(version,versionOf(verified),verified.optBoolean("trashed")))throw IOException("File modificato durante il download: riprova la sincronizzazione.")
                val expected=verified.optString("md5Checksum")
                if(!spec.third && expected.isNotBlank() && !expected.equals(checksum(staging),true))throw IOException("Controllo integrità file non riuscito.")
            }
            synchronized(lock){
                guard()
                val current=get(c,email,id)
                if(existingOnly && current==null)return false
                if(current!=previous && (current?.file!=previous?.file))return false
                checkQuota(c,email,staging.length(),current?.file?.length() ?: 0L)
                checkSpace(c,staging)
                val d=dir(c,email,id);d.mkdirs()
                val name="content-"+java.util.UUID.randomUUID().toString()
                val dest=File(d,name)
                commitStage(c,staging,dest)
                val record=JSONObject().put("id",id).put("name",spec.first).put("mime",spec.second).put("modified",version).put("file",name).put("parent",localParent).put("folder",folder).put("sourceMime",j.getString("mimeType"))
                val atomic=metadata(d);val out=atomic.startWrite()
                try{out.write(record.toString().toByteArray(Charsets.UTF_8));atomic.finishWrite(out)}
                catch(e:Exception){atomic.failWrite(out);dest.delete();throw e}
                d.listFiles()?.filter{it.name.startsWith("content-") && it!=dest}?.forEach{it.delete()}
            }
            return true
        }finally{staging.delete()}
    }
    private fun childIds(token:String,parent:String):List<String>{
        val result=mutableListOf<String>()
        var page=""
        do{
            val q="'"+parent.replace("\\","\\\\").replace("'","\\'")+"' in parents and trashed = false"
            val conn=connection(token,"files?q="+Uri.encode(q)+"&fields=nextPageToken,files(id)&pageSize=1000"+(if(page.isBlank())"" else "&pageToken="+Uri.encode(page)))
            try{
                if(conn.responseCode!=200)throw IOException("Elenco cartella: HTTP "+conn.responseCode)
                val j=JSONObject(conn.inputStream.bufferedReader().use{it.readText()})
                val items=j.getJSONArray("files")
                for(i in 0 until items.length())result.add(items.getJSONObject(i).getString("id"))
                page=j.optString("nextPageToken")
            }finally{conn.disconnect()}
        }while(page.isNotBlank())
        return result
    }
    fun saveTree(c:Context,email:String,id:String,token:String,cancelled:()->Boolean={false},parent:String?=null,visited:MutableSet<String> = hashSetOf(),existingOnly:Boolean=false):Int{
        if(cancelled() || account(c)!=email || !allowed(c))throw IOException("Sincronizzazione sospesa.")
        if(!visited.add(id))return 0
        if(existingOnly && get(c,email,id)==null)return 0
        var count=if(save(c,email,id,token,existingOnly,cancelled,parent))1 else 0
        val item=get(c,email,id) ?: return count
        if(item.folder){
            var failures=0
            for(child in childIds(token,id)){
                if(cancelled() || account(c)!=email || !allowed(c) || get(c,email,id)==null)throw IOException("Sincronizzazione sospesa.")
                try{count+=saveTree(c,email,child,token,cancelled,id,visited)}catch(e:Exception){failures++}
            }
            if(failures>0)throw IOException("$failures elementi della cartella non salvati; quelli completati sono conservati.")
        }
        return count
    }
    private fun pendingMeta(d:File)=android.util.AtomicFile(File(d,"pending.json"))
    private fun readPending(d:File):Pending?=runCatching{
        val j=JSONObject(pendingMeta(d).readFully().toString(Charsets.UTF_8))
        val f=File(d,j.getString("file"))
        if(f.canonicalFile.parentFile!=d.canonicalFile || !f.isFile)null else Pending(j.getString("id"),j.getString("name"),j.getString("mime"),j.getString("base"),f,j.getString("operation"),j.optString("target"),j.optBoolean("nativeReplace"))
    }.getOrNull()
    fun pending(c:Context,email:String):List<Pending> = synchronized(lock){root(c,email).listFiles()?.filter{it.isDirectory}?.mapNotNull{readPending(it)} ?: emptyList()}
    private fun writePending(d:File,p:Pending){
        val atomic=pendingMeta(d);val out=atomic.startWrite()
        try{
            out.write(JSONObject().put("id",p.id).put("name",p.name).put("mime",p.mime).put("base",p.base).put("file",p.file.name).put("operation",p.operation).put("target",p.target).put("nativeReplace",p.nativeReplace).toString().toByteArray(Charsets.UTF_8))
            atomic.finishWrite(out)
        }catch(e:Exception){atomic.failWrite(out);throw e}
    }
    fun stageEdit(c:Context,email:String,id:String,base:String,uri:Uri,nativeReplace:Boolean=false)=synchronized(storageLock){
        stageEditInternal(c,email,id,base,uri,nativeReplace)
    }
    private fun stageEditInternal(c:Context,email:String,id:String,base:String,uri:Uri,nativeReplace:Boolean){
        if(uri.scheme!="content" || uri.authority=="it.drive.app.offlinefiles")throw IOException("Origine del file non consentita.")
        if(account(c)!=email)throw IOException("Account cambiato.")
        val item=get(c,email,id) ?: throw IOException("Copia offline non disponibile.")
        if(item.folder)throw IOException("Seleziona un file.")
        if(!safeMediaMime(item.mime))throw IOException("Formato file non valido.")
        val mime=c.contentResolver.getType(uri) ?: item.mime
        if(mime!=item.mime && mime!="application/octet-stream")throw IOException("Scegli un file dello stesso formato della copia offline.")
        val stage=File.createTempFile("offline-stage-",".tmp",c.cacheDir)
        try{
            val available=logicalRemaining(c,email)
            checkSpace(c,stage)
            val input=c.contentResolver.openInputStream(uri) ?: throw IOException("Impossibile leggere il file modificato.")
            input.use{source->stage.outputStream().use{out->
                var size=0L;val bytes=ByteArray(65536)
                while(true){if(account(c)!=email)throw IOException("Account cambiato.");val n=source.read(bytes);if(n<0)break;size+=n;if(size>available)throw IOException("Limite offline raggiunto ("+limitLabel(c)+"). Modificalo in Impostazioni Drive.");checkSpace(c,stage,n.toLong());out.write(bytes,0,n)}
            }}
            synchronized(lock){
                if(account(c)!=email || get(c,email,id)==null)throw IOException("Account o copia non disponibili.")
                val d=dir(c,email,id)
                if(readPending(d)!=null)throw IOException("Esiste già una modifica in attesa per questo file.")
                checkQuota(c,email,stage.length());checkSpace(c,stage)
                val operation=java.util.UUID.randomUUID().toString()
                val dest=File(d,"edit-"+operation)
                commitStage(c,stage,dest)
                try{writePending(d,Pending(id,item.name,item.mime,base,dest,operation,nativeReplace=nativeReplace))}catch(e:Exception){dest.delete();throw e}
            }
        }finally{stage.delete()}
    }
    private val activeEdits=hashSetOf<String>()
    fun discardEdit(c:Context,email:String,id:String){
        synchronized(lock){
            if(key(email+"\n"+id) in activeEdits)throw IOException("Sincronizzazione in corso: riprova al termine.")
            val d=dir(c,email,id);val p=readPending(d) ?: return
            if(p.target.isNotBlank())throw IOException("Invio già iniziato. Riprova la sincronizzazione per confermare il risultato.")
            pendingMeta(d).delete();p.file.delete()
        }
    }
    // Drive binary files can be updated by ID. Preserve the prior revision and
    // use a conditional header when available; the version check is best effort.
    private fun versionOf(j:JSONObject)=j.optString("version").ifBlank{j.optString("modifiedTime")}
    private fun checksum(file:File):String{
        val digest=MessageDigest.getInstance("MD5")
        file.inputStream().use{input->
            val bytes=ByteArray(65536)
            while(true){val n=input.read(bytes);if(n<0)break;digest.update(bytes,0,n)}
        }
        return digest.digest().joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')}
    }
    private fun pinRevision(token:String,id:String,revision:String):Boolean{
        val conn=connection(token,"files/"+Uri.encode(id)+"/revisions/"+Uri.encode(revision))
        try{
            conn.requestMethod="PATCH";conn.doOutput=true
            conn.setRequestProperty("Content-Type","application/json; charset=UTF-8")
            conn.outputStream.use{it.write("{\"keepForever\":true}".toByteArray(Charsets.UTF_8))}
            val code=conn.responseCode
            if(code==403 || code==404 || code==400)return false
            if(code !in 200..299)throw IOException("Protezione revisione: HTTP $code")
            return true
        }finally{conn.disconnect()}
    }
    private fun nativeExportMime(mime:String)=SyncPolicy.nativeExportMime(mime)
    private fun safeMediaMime(mime:String)=SyncPolicy.validMime(mime)
    private fun backupNative(token:String,p:Pending,remote:JSONObject):Boolean{
        val q="trashed = false and appProperties has { key='samdriveNativeBackup' and value='"+p.operation+"' }"
        val search=connection(token,"files?q="+Uri.encode(q)+"&fields=files(id,mimeType),nextPageToken&pageSize=10")
        try{
            if(search.responseCode!=200)throw IOException("Verifica copia di sicurezza: HTTP "+search.responseCode)
            val files=JSONObject(search.inputStream.bufferedReader().use{it.readText()}).getJSONArray("files")
            for(i in 0 until files.length())if(files.getJSONObject(i).optString("mimeType")==remote.optString("mimeType"))return true
        }finally{search.disconnect()}
        val body=JSONObject().put("name",remote.optString("name",p.name)+" (backup SamDrive "+p.operation.take(8)+")")
            .put("parents",org.json.JSONArray().put("root"))
            .put("appProperties",JSONObject().put("samdriveNativeBackup",p.operation))
        val conn=connection(token,"files/"+Uri.encode(p.id)+"/copy?supportsAllDrives=true&fields=id,mimeType")
        try{
            conn.requestMethod="POST";conn.doOutput=true;conn.setRequestProperty("Content-Type","application/json; charset=UTF-8")
            conn.outputStream.use{it.write(body.toString().toByteArray(Charsets.UTF_8))}
            val code=conn.responseCode
            if(code==403 || code==404 || code==400)return false
            if(code !in 200..299)throw IOException("Copia di sicurezza: HTTP $code")
            val result=JSONObject(conn.inputStream.bufferedReader().use{it.readText()})
            return result.optString("id").isNotBlank() && result.optString("id")!=p.id && result.optString("mimeType")==remote.optString("mimeType")
        }finally{conn.disconnect()}
    }
    private fun updateOriginal(token:String,p:Pending,remote:JSONObject,guard:()->Unit):Boolean{
        val mime=remote.optString("mimeType")
        val native=mime.startsWith("application/vnd.google-apps.")
        if(!SyncPolicy.mayReplace(p.base,versionOf(remote),remote.optBoolean("trashed"),remote.optJSONObject("capabilities")?.optBoolean("canEdit")==true,mime,p.mime,p.nativeReplace))return false
        val head=remote.optString("headRevisionId")
        guard()
        if(native){
            if(!backupNative(token,p,remote))return false
        }else{
            if(head.isBlank() || !pinRevision(token,p.id,head))return false
        }
        val latest=info(token,p.id)
        if(latest.optBoolean("trashed") || versionOf(latest)!=p.base || latest.optString("mimeType")!=mime ||
            (!native && latest.optString("headRevisionId")!=head) ||
            latest.optJSONObject("capabilities")?.optBoolean("canEdit")!=true)return false
        guard()
        val boundary="samdrive_"+java.util.UUID.randomUUID().toString()
        val metadata=JSONObject().put("appProperties",JSONObject().put("samdriveOfflineEdit",p.operation)).apply{if(native)put("mimeType",mime)}
        val prefix=("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$metadata\r\n--$boundary\r\nContent-Type: "+p.mime+"\r\n\r\n").toByteArray(Charsets.UTF_8)
        val tail="\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
        val conn=connection(token,"files/"+Uri.encode(p.id)+"?uploadType=multipart&supportsAllDrives=true&fields=id,mimeType,version,md5Checksum,appProperties",true)
        try{
            conn.requestMethod="PATCH";conn.doOutput=true
            conn.setRequestProperty("Content-Type","multipart/related; boundary=$boundary")
            latest.optString("_etag").takeIf{it.isNotBlank() && !it.startsWith("W/")}?.let{conn.setRequestProperty("If-Match",it)}
            conn.setFixedLengthStreamingMode(prefix.size.toLong()+p.file.length()+tail.size)
            p.file.inputStream().use{source->conn.outputStream.use{out->
                out.write(prefix);val bytes=ByteArray(65536)
                while(true){guard();val n=source.read(bytes);if(n<0)break;out.write(bytes,0,n)}
                out.write(tail)
            }}
            val code=conn.responseCode
            if(code==400 || code==409 || code==412 || code==403 || code==404)return false
            if(code !in 200..299)throw IOException("Aggiornamento originale: HTTP $code")
            val result=JSONObject(conn.inputStream.bufferedReader().use{it.readText()})
            if(result.optString("id")!=p.id || result.optJSONObject("appProperties")?.optString("samdriveOfflineEdit")!=p.operation ||
                (if(native)result.optString("mimeType")!=mime else !result.optString("md5Checksum").equals(checksum(p.file),true)))throw IOException("Aggiornamento da verificare alla prossima sincronizzazione.")
            return true
        }finally{conn.disconnect()}
    }
    private fun completeEdit(d:File,p:Pending){
        synchronized(lock){
            if(readPending(d)?.operation==p.operation){pendingMeta(d).delete();p.file.delete()}
        }
    }
    // A pre-generated ID makes separate conflict-copy retries safe.
    private val pushLock=Any()
    private fun pushEdit(c:Context,email:String,token:String,initial:Pending,cancelled:()->Boolean):Boolean=synchronized(pushLock){
        fun guard(){if(cancelled() || account(c)!=email || !allowed(c))throw IOException("Sincronizzazione sospesa.")}
        guard()
        val d=dir(c,email,initial.id)
        var p=synchronized(lock){readPending(d)} ?: return@synchronized false
        if(p.operation!=initial.operation)return@synchronized false
        val remote=try{info(token,p.id)}catch(e:DriveHttpError){if(e.code==404)null else throw e}
        val conflict=remote==null || !SyncPolicy.unchanged(p.base,versionOf(remote),remote.optBoolean("trashed"))
        if(p.target.isBlank() && remote!=null){
            // A previous upload may have succeeded before the connection dropped.
            if(remote.optJSONObject("appProperties")?.optString("samdriveOfflineEdit")==p.operation &&
                (if(p.nativeReplace && nativeExportMime(remote.optString("mimeType"))==p.mime)true else remote.optString("md5Checksum").equals(checksum(p.file),true)) && !remote.optBoolean("trashed")){
                completeEdit(d,p);return@synchronized true
            }
            if(!conflict && updateOriginal(token,p,remote,::guard)){
                completeEdit(d,p);return@synchronized true
            }
        }
        if(p.target.isBlank()){
            val conn=connection(token,"files/generateIds?count=1&space=drive&type=files")
            val generated=try{
                if(conn.responseCode!=200)throw IOException("Impossibile preparare la copia: HTTP "+conn.responseCode)
                JSONObject(conn.inputStream.bufferedReader().use{it.readText()}).getJSONArray("ids").getString(0)
            }finally{conn.disconnect()}
            synchronized(lock){
                guard()
                if(readPending(d)?.operation!=p.operation)throw IOException("Modifica non disponibile.")
                p=p.copy(target=generated);writePending(d,p)
            }
        }
        if(!safeMediaMime(p.mime))throw IOException("Formato file non valido.")
        val suffix=if(conflict)" (conflitto offline)" else " (modifica offline)"
        val dot=p.name.lastIndexOf('.').takeIf{it>0} ?: -1
        val name=if(dot>0)p.name.substring(0,dot)+suffix+p.name.substring(dot) else p.name+suffix
        val json=JSONObject().put("id",p.target).put("name",name).put("mimeType",p.mime).put("appProperties",JSONObject().put("samdriveOfflineEdit",p.operation))
        // Preserve the original and publish into My Drive; no inherited sharing changes.
        val boundary="samdrive_"+java.util.UUID.randomUUID().toString()
        val prefix=("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$json\r\n--$boundary\r\nContent-Type: "+p.mime+"\r\n\r\n").toByteArray(Charsets.UTF_8)
        val tail="\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
        val conn=connection(token,"files?uploadType=multipart&fields=id",true)
        try{
            conn.requestMethod="POST";conn.doOutput=true;conn.setRequestProperty("Content-Type","multipart/related; boundary=$boundary")
            conn.setFixedLengthStreamingMode(prefix.size.toLong()+p.file.length()+tail.size)
            p.file.inputStream().use{source->conn.outputStream.use{out->
                out.write(prefix);val bytes=ByteArray(65536)
                while(true){guard();val n=source.read(bytes);if(n<0)break;out.write(bytes,0,n)}
                out.write(tail)
            }}
            val code=conn.responseCode
            if(code==409){
                val verify=connection(token,"files/"+Uri.encode(p.target)+"?fields=appProperties,trashed")
                try{
                    if(verify.responseCode!=200)throw IOException("Impossibile verificare il caricamento precedente.")
                    val j=JSONObject(verify.inputStream.bufferedReader().use{it.readText()})
                    if(j.optBoolean("trashed") || j.optJSONObject("appProperties")?.optString("samdriveOfflineEdit")!=p.operation)throw IOException("Conflitto identificativo.")
                }finally{verify.disconnect()}
            }else if(code !in 200..299)throw IOException("Caricamento modifica: HTTP $code")
        }finally{conn.disconnect()}
        completeEdit(d,p)
        true
    }
    fun sync(c:Context,email:String,token:String,cancelled:()->Boolean={false}):Pair<Int,Int>{
        var updated=0;var failed=0
        for(edit in pending(c,email)){
            if(cancelled() || !allowed(c) || account(c)!=email)break
            val activeKey=key(email+"\n"+edit.id)
            if(!synchronized(lock){activeEdits.add(activeKey)})continue
            try{runCatching{pushEdit(c,email,token,edit,cancelled)}.onSuccess{if(it)updated++}.onFailure{failed++}}
            finally{synchronized(lock){activeEdits.remove(activeKey)}}
        }
        val visited=hashSetOf<String>()
        val snapshot=list(c,email)
        val ids=snapshot.map{it.id}.toHashSet()
        for(item in snapshot.filter{it.parent !in ids}+snapshot){
            if(cancelled() || !allowed(c) || account(c)!=email)break
            if(item.id in visited)continue
            runCatching{saveTree(c,email,item.id,token,cancelled,visited=visited,existingOnly=true)}.onSuccess{updated+=it}.onFailure{failed++}
        }
        return updated to failed
    }
}
class OfflineSyncService:JobService(){
    @Volatile private var generation=0
    override fun onStartJob(params:JobParameters):Boolean{
        val email=OfflineStore.account(this) ?: return false
        if(!getSharedPreferences("drive_settings",MODE_PRIVATE).getBoolean("offline_auto",true) || !OfflineStore.allowed(this) || (OfflineStore.list(this,email).isEmpty() && OfflineStore.pending(this,email).isEmpty()))return false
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
