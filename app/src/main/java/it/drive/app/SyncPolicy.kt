package it.drive.app

/** Pure rules shared by the offline synchronizer and local JVM tests. */
internal object SyncPolicy {
    const val GB=1024L*1024*1024
    const val RESERVE=2L*GB
    private val mimePattern=Regex("^[A-Za-z0-9!#&^_.+-]+/[A-Za-z0-9!#&^_.+-]+$")
    fun validMime(mime:String)=mimePattern.matches(mime)
    fun remaining(limit:Long,used:Long,replaced:Long=0):Long=
        (limit-(used.coerceAtLeast(0)-replaced.coerceIn(0,used.coerceAtLeast(0)))).coerceAtLeast(0)
    fun hasSpace(free:Long,next:Long):Boolean=free>=RESERVE && next>=0 && next<=free-RESERVE
    fun unchanged(base:String,remote:String,trashed:Boolean):Boolean=
        base.isNotBlank() && base==remote && !trashed
    fun nativeExportMime(mime:String):String?=when(mime){
        "application/vnd.google-apps.document"->"application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "application/vnd.google-apps.spreadsheet"->"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "application/vnd.google-apps.presentation"->"application/vnd.openxmlformats-officedocument.presentationml.presentation"
        else->null
    }
    fun mayReplace(base:String,remote:String,trashed:Boolean,editable:Boolean,sourceMime:String,mediaMime:String,nativeConsent:Boolean):Boolean {
        if(!unchanged(base,remote,trashed) || !editable || !validMime(mediaMime))return false
        return if(sourceMime.startsWith("application/vnd.google-apps.")){
            nativeConsent && nativeExportMime(sourceMime)==mediaMime
        }else sourceMime==mediaMime
    }
}
