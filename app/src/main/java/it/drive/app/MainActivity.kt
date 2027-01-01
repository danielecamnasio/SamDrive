package it.drive.app
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatTextView
import androidx.appcompat.widget.AppCompatEditText
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.GridLayoutManager
import com.google.android.material.bottomsheet.BottomSheetDialog
import android.os.Bundle
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.*

class MainActivity : AppCompatActivity() {
    @Volatile private var accessToken:String?=null
    private var accountLabel:String?=null
    private var connecting=false
    private var restoringSession=false
    private val sessionPrefs by lazy { getSharedPreferences("drive_session",MODE_PRIVATE) }
    override fun onResume(){
        super.onResume()
        if(accessToken==null && !connecting && Nextcloud.load(this)!=null)restoreSession()
    }
    override fun onDestroy(){
        loadGeneration++
        imagePool.shutdownNow();thumbnailPool.shutdownNow();thumbnails.evictAll();thumbnailWaiters.clear()
        transferState?.let{state->state.cancelled=true;state.connection?.let{conn->Thread{runCatching{conn.disconnect()}}.start()}}
        super.onDestroy()
    }
    private fun restoreSession(){
        val cfg=Nextcloud.load(this) ?: return
        if(connecting || accessToken!=null)return
        restoringSession=true
        connectNextcloud(cfg)
    }
    private fun connectionError(message:String){
        connecting=false
        if(restoringSession){
            restoringSession=false
            filesRetryPending=false;filesLoading=false;filesError="Sessione da ricollegare"
            accessToken=null;accountLabel=null
            if(!isFinishing && !isDestroyed){if(settingsOpen)settings() else render()}
            return
        }
        if(!isFinishing && !isDestroyed) AlertDialog.Builder(this).setTitle("Nextcloud").setMessage(message).setPositiveButton("OK",null).show()
    }
    private fun connectNextcloud(cfg:Nextcloud.Config){
        if(connecting)return
        connecting=true
        val previousConfig=Nextcloud.config
        Nextcloud.config=cfg
        Thread{
            try{
                val data=Nextcloud.ocs("GET","/ocs/v2.php/cloud/user").optJSONObject("data")
                    ?: throw java.io.IOException("Risposta Nextcloud non valida.")
                val quota=data.optJSONObject("quota")
                val used=quota?.optLong("used",-1L)?.takeIf{it>=0}
                val total=quota?.optLong("total",-1L)?.takeIf{it>0}
                runOnUiThread{
                    if(!isFinishing && !isDestroyed){
                        quotaText=if(used==null)"Spazio non disponibile" else formatSize(used)+(if(total!=null)" di "+formatSize(total) else "")+" utilizzati"
                        quotaPercent=if(used!=null && total!=null)(used.toDouble()/total*100).toInt().coerceIn(0,100) else 0
                        val wasRestoring=restoringSession
                        Nextcloud.save(this,cfg)
                        accessToken=cfg.basic;accountLabel=cfg.label;connecting=false;restoringSession=false
                        OfflineStore.schedule(this)
                        val retryFiles=filesRetryPending;filesRetryPending=false
                        loadRootFiles(retryFiles)
                        if(settingsOpen)settings() else render()
                        if(!wasRestoring)Toast.makeText(this,"Account Nextcloud collegato",Toast.LENGTH_SHORT).show()
                    }
                }
            }catch(e:Exception){
                Nextcloud.config=previousConfig
                runOnUiThread{if(!isFinishing && !isDestroyed)connectionError(e.message?:"Accesso a Nextcloud non riuscito. Riprova.")}
            }
        }.start()
    }
    private fun showLoginDialog(){
        if(connecting)return
        val saved=Nextcloud.load(this)
        val server=AppCompatEditText(this).apply{
            hint="Indirizzo server (es. https://cloud.esempio.it)";isSingleLine=true
            inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            setText(saved?.server.orEmpty())
        }
        val user=AppCompatEditText(this).apply{
            hint="Nome utente";isSingleLine=true;setText(saved?.user.orEmpty())
        }
        val password=AppCompatEditText(this).apply{
            hint="Password o password app";isSingleLine=true
            inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val body=col().apply{
            setPadding(dp(20),dp(8),dp(20),dp(12))
            addView(txt("Collega il tuo server Nextcloud. Consigliata una password app creata nelle impostazioni Nextcloud.",14f,false,muted))
            addView(server);addView(user)
            val passRow=row()
            passRow.addView(password,LinearLayout.LayoutParams(0,-2,1f))
            passRow.addView(navIcon(R.drawable.ic_password_show,muted).apply{setPadding(dp(12),dp(12),dp(12),dp(12));contentDescription="Mostra password"
                setOnClickListener{
                    val shown=(password.inputType and android.text.InputType.TYPE_MASK_VARIATION)==
                        android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    password.inputType=android.text.InputType.TYPE_CLASS_TEXT or
                        if(shown)android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD else android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    setImageResource(if(shown)R.drawable.ic_password_show else R.drawable.ic_password_hide)
                    contentDescription=if(shown)"Mostra password" else "Nascondi password"
                    password.setSelection(password.text?.length?:0)
                }},LinearLayout.LayoutParams(dp(48),dp(48)))
            addView(passRow)
        }
        val d=AlertDialog.Builder(this).setTitle("Account Nextcloud").setView(body)
            .setNegativeButton("Annulla",null).setPositiveButton("Collega",null).show()
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            val normalized=Nextcloud.normalizeServer(server.text.toString())
            val name=user.text.toString().trim()
            val secret=password.text.toString()
            when{
                normalized==null->server.error="Inserisci un indirizzo https valido"
                name.isBlank()->user.error="Inserisci il nome utente"
                secret.isBlank()->password.error="Inserisci la password"
                else->{d.dismiss();restoringSession=false;connectNextcloud(Nextcloud.Config(normalized,name,secret))}
            }
        }
    }
    private fun disconnectNextcloud(){
        if(connecting || operationBusy){operationMessage("Disconnessione","Attendi il completamento dell’operazione in corso.");return}
        val email=sessionPrefs.getString("account_email",null) ?: accountLabel ?: return
        if(OfflineStore.pending(this,email).isNotEmpty()){operationMessage("Disconnessione","Sincronizza o annulla le modifiche offline in attesa prima di scollegare l’account.");return}
        accessToken=null;accountLabel=null
        restoringSession=false;connecting=false
        Nextcloud.clear(this)
        listingPrefs.edit().clear().apply();currentListingKey=null;listingCached=false
        OfflineStore.cancel(this);OfflineStore.clear(this,email);java.io.File(cacheDir,"offline-open").deleteRecursively();thumbnailDisk().deleteRecursively()
        selecting=false;selected.clear()
        query="";folders.clear();globalSearch=false;quotaText="Spazio non disponibile";quotaPercent=0
        thumbnails.evictAll();folderCounts.clear();loadGeneration++;realEntries=emptyList();filesLoaded=false;filesLoading=false;filesError=null;filesRetryPending=false
        if(settingsOpen)settings() else render()
        Toast.makeText(this,"Account Nextcloud scollegato",Toast.LENGTH_SHORT).show()
    }
    private fun confirmDisconnect(){
        AlertDialog.Builder(this).setTitle("Disconnetti account")
            .setMessage("Vuoi scollegare l’account Nextcloud da Drive? Le copie offline locali verranno rimosse; i file sul server non verranno eliminati.")
            .setPositiveButton("Disconnetti"){_,_->disconnectNextcloud()}
            .setNegativeButton("Annulla",null).show()
    }
    private fun accountAction(){
        if(connecting)return
        if(accountLabel==null){
            val saved=Nextcloud.load(this)
            if(saved==null){showLoginDialog();return}
            AlertDialog.Builder(this).setTitle("Account Nextcloud").setMessage(saved.label+"\n"+saved.server)
                .setPositiveButton("Ricollega"){_,_->restoringSession=false;connectNextcloud(saved)}
                .setNeutralButton("Modifica"){_,_->showLoginDialog()}
                .setNegativeButton("Annulla",null).show()
            return
        }
        AlertDialog.Builder(this).setTitle("Account Nextcloud")
            .setMessage(accountLabel+"\n"+(Nextcloud.config?.server.orEmpty()))
            .setPositiveButton("Disconnetti"){_,_->confirmDisconnect()}
            .setNeutralButton("Modifica"){_,_->showLoginDialog()}
            .setNegativeButton("Annulla",null).show()
    }
    private val folders=mutableListOf<Entry>()
    private var folderOrigin=3
    private var selecting=false
    private val selected=linkedSetOf<Entry>()
    private var visibleEntries:List<Entry> = emptyList()
    private fun cancelSelection(){selecting=false;selected.clear();render()}
    private fun toggleSelection(e:Entry){selecting=true;if(!selected.add(e))selected.remove(e);render()}
    private fun tapEntry(e:Entry){if(selecting || tab==4)toggleSelection(e) else openEntry(e)}
    private fun selectionMark(e:Entry)=selectionCircle(e in selected)
    private fun selectionCircle(checked:Boolean):View=navIcon(if(checked)R.drawable.ic_check_on else R.drawable.ic_check_off,if(checked)accent else muted).apply{
        scaleType=ImageView.ScaleType.CENTER_INSIDE;setPadding(0,0,0,0)
        contentDescription=if(checked)"Selezionato" else "Non selezionato"
    }
    private fun actionIcon(index:Int):View=navIcon(when(index){
        0->if(tab==4)R.drawable.ic_restore else R.drawable.ic_move
        1->R.drawable.ic_copy
        2->R.drawable.ic_nav_trash
        else->R.drawable.ic_more
    },accent).apply{setPadding(0,0,0,0)}
    private fun selectionBar():View=row().apply{
        background=shape(if(dark)0xf0333333.toInt() else 0xf0e6e6e6.toInt(),32)
        gravity=Gravity.CENTER;setPadding(dp(8),0,dp(8),0)
        (if(tab==4)listOf(0 to "Ripristina",2 to "Elimina") else listOf(0 to "Sposta",1 to "Copia",2 to "Elimina",3 to "Altro")).forEach{(i,label)->
            addView(col().apply{
                gravity=Gravity.CENTER
                addView(actionIcon(i),LinearLayout.LayoutParams(dp(24),dp(24)).apply{gravity=Gravity.CENTER_HORIZONTAL})
                addView(txt(label,12f,false,accent).apply{gravity=Gravity.CENTER;includeFontPadding=false;isSingleLine=true},LinearLayout.LayoutParams(-1,dp(18)).apply{topMargin=dp(4)})
                alpha=if(selected.isEmpty())0.4f else 1f
                contentDescription=label;isEnabled=selected.isNotEmpty()
                setOnClickListener{if(selected.isNotEmpty())selectionAction(i)}
            },LinearLayout.LayoutParams(0,-1,1f))
        }
    }
    private fun selectionAction(i:Int){
        val entries=selected.toList()
        if(accessToken==null || accountLabel==null){operationMessage("Nextcloud",if(connecting)"Connessione in corso." else "Ricollega l’account Nextcloud.");return}
        if(entries.isEmpty() || entries.any{it.id==null}){operationMessage("Nextcloud","Seleziona file di un account collegato.");return}
        if(tab==4){
            when(i){
                0->confirmOperation("Ripristina","Ripristinare "+entries.size+" elementi dal cestino?"){setTrashed(entries,false)}
                1->operationMessage("Cestino","Ripristina i file prima di scaricarli.")
                2->confirmOperation("Elimina definitivamente","Eliminare definitivamente "+entries.size+" elementi? L'operazione non può essere annullata."){deleteEntries(entries)}
                else->sheet("Altro",listOf("Ripristina","Elimina definitivamente")){choice->selectionAction(if(choice==0)0 else 2)}
            }
            return
        }
        when(i){
            0->chooseDestination(entries,false)
            1->chooseDestination(entries,true)
            2->confirmOperation("Sposta nel cestino","Spostare "+entries.size+" elementi nel cestino?"){setTrashed(entries,true)}
            else->sheet("Altro",listOf("Condividi","Rinomina",if(entries.all{it.starred})"Rimuovi da Speciali" else "Aggiungi a Speciali","Gestisci accesso","Rendi disponibile offline","Scarica")){choice->
                when(choice){
                    0->shareEntries(entries)
                    1->renameEntry(entries)
                    2->setStarred(entries,!entries.all{it.starred})
                    3->manageAccess(entries)
                    4->makeOffline(entries)
                    5->startDownload(entries)
                    else->unavailable()
                }
            }
        }
    }
    private fun driveLink(e:Entry):String=Nextcloud.webLink(e.resourceKey)
    private fun shareEntries(entries:List<Entry>){
        if(entries.isEmpty() || entries.any{it.id==null}){operationMessage("Condividi","Seleziona file di Nextcloud.");return}
        sheet("Condividi",listOf("Copia link","Condividi tramite Android","Invita tramite email","Gestisci accesso")){choice->
            when(choice){
                0->{
                    val text=entries.joinToString("\n"){driveLink(it)}
                    val clipboard=getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Link Nextcloud",text))
                    Toast.makeText(this,"Link copiati. Le autorizzazioni non sono cambiate.",Toast.LENGTH_SHORT).show()
                }
                1->{
                    val text=entries.joinToString("\n\n"){it.name+"\n"+driveLink(it)}
                    val intent=android.content.Intent(android.content.Intent.ACTION_SEND).apply{
                        type="text/plain";putExtra(android.content.Intent.EXTRA_TEXT,text)
                    }
                    runCatching{startActivity(android.content.Intent.createChooser(intent,"Condividi link"))}
                        .onFailure{operationMessage("Condividi","Nessuna app disponibile.")}
                }
                2->invitePeople(entries)
                3->manageAccess(entries)
            }
        }
    }
    private val shareRoles=arrayOf("reader","commenter","writer")
    private val shareRoleLabels=arrayOf("Lettore","Commentatore","Editor")
    private fun roleLabel(role:String):String=when(role){
        "reader"->"Lettore";"commenter"->"Commentatore";"writer"->"Editor";"owner"->"Proprietario"
        "organizer"->"Gestore";"fileOrganizer"->"Gestore dei contenuti";else->role
    }
    private data class DrivePermission(val id:String,val type:String,val role:String,val label:String,val inherited:Boolean,val discoverable:Boolean,val deleted:Boolean,val url:String="")
    private fun sharePermissions(role:String,folder:Boolean):Int=when(role){
        "writer"->if(folder)15 else 3
        else->1
    }
    private fun listPermissions(token:String,e:Entry):List<DrivePermission>{
        val data=Nextcloud.ocs("GET","/ocs/v2.php/apps/files_sharing/api/v1/shares?path="+
            android.net.Uri.encode("/"+e.id!!.trim('/'))+"&reshares=true").optJSONArray("data")
            ?: return emptyList()
        val items=mutableListOf<DrivePermission>()
        for(i in 0 until data.length()){
            val p=data.optJSONObject(i) ?: continue
            val shareType=p.optInt("share_type",-1)
            val type=when(shareType){3->"anyone";1->"group";else->"user"}
            val permissions=p.optInt("permissions",1)
            val role=if(permissions and 2!=0)"writer" else "reader"
            val label=when(type){
                "anyone"->"Chiunque abbia il link"
                "group"->p.optString("share_with_displayname").ifBlank{p.optString("share_with")}.ifBlank{"Gruppo"}
                else->listOf(p.optString("share_with_displayname"),p.optString("share_with"))
                    .filter{it.isNotBlank()}.distinct().joinToString(" · ").ifBlank{"Utente"}
            }
            items.add(DrivePermission(p.optString("id"),type,role,label,false,false,false,p.optString("url")))
        }
        return items
    }
    private fun <T> sharingRequest(title:String,work:(String)->T,success:(T)->Unit){
        val token=accessToken
        val email=accountLabel
        if(token==null || email==null){operationMessage(title,"Collega un account Nextcloud.");return}
        if(operationBusy)return
        operationBusy=true
        val progress=AlertDialog.Builder(this).setTitle(title).setMessage("Operazione in corso…").setCancelable(false).show()
        Thread{
            val result=runCatching{work(token)}
            runOnUiThread{
                operationBusy=false
                if(!isFinishing && !isDestroyed){
                    progress.dismiss()
                    if(accountLabel==email)result.onSuccess{success(it)}.onFailure{operationMessage(title,it.message?:"Operazione non riuscita")}
                }
            }
        }.start()
    }
    private fun invitePeople(entries:List<Entry>,after:(()->Unit)?=null){
        val email=accountLabel ?: return
        val input=AppCompatEditText(this).apply{
            hint="Indirizzo email";inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS;isSingleLine=true
        }
        val roleIds=shareRoleLabels.map{View.generateViewId()}
        val roles=RadioGroup(this).apply{
            orientation=RadioGroup.VERTICAL
            shareRoleLabels.forEachIndexed{i,label->addView(RadioButton(this@MainActivity).apply{id=roleIds[i];text=label;setTextColor(ink)})}
            check(roleIds.first())
        }
        val notify=CheckBox(this).apply{text="Invia notifica via email";isChecked=true;setTextColor(ink)}
        val body=col().apply{
            setPadding(dp(20),dp(8),dp(20),dp(12))
            addView(txt("Concedi l'accesso a "+entries.size+" elementi.",14f,false,muted))
            addView(input);addView(roles);addView(notify)
        }
        val d=AlertDialog.Builder(this).setTitle("Invita persone").setView(body).setNegativeButton("Annulla",null).setPositiveButton("Invita",null).show()
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            val recipient=input.text.toString().trim()
            if(!android.util.Patterns.EMAIL_ADDRESS.matcher(recipient).matches()){input.error="Inserisci un indirizzo email valido";return@setOnClickListener}
            val index=roleIds.indexOf(roles.checkedRadioButtonId).coerceAtLeast(0)
            val send=notify.isChecked
            d.dismiss()
            confirmOperation("Conferma condivisione","Concedere a $recipient il ruolo "+shareRoleLabels[index]+" su "+entries.size+" elementi?"){
                if(accountLabel!=email){operationMessage("Condividi","Account cambiato.");return@confirmOperation}
                sharingRequest("Invita persone",{token->
                    var done=0
                    try{for(e in entries){
                        Nextcloud.ocs("POST","/ocs/v2.php/apps/files_sharing/api/v1/shares",mapOf(
                            "path" to "/"+e.id!!.trim('/'),
                            "shareType" to "4",
                            "shareWith" to recipient,
                            "permissions" to sharePermissions(shareRoles[index],e.kind=="folder").toString()
                        ));done++
                    }}catch(error:Exception){throw java.io.IOException("$done di "+entries.size+" elementi condivisi. "+(error.message?:"Errore"),error)}
                    done
                }){done->Toast.makeText(this,"$done elementi condivisi",Toast.LENGTH_SHORT).show();after?.invoke()}
            }
        }
    }
    private data class AccessSnapshot(val permissions:List<DrivePermission>,val canShare:Boolean)
    private fun manageAccess(entries:List<Entry>){
        if(entries.isEmpty() || entries.any{it.id==null})return
        if(entries.size!=1){operationMessage("Gestisci accesso","Seleziona un singolo file o cartella per gestire le autorizzazioni.");return}
        val e=entries.first()
        sharingRequest("Gestisci accesso",{token->
            AccessSnapshot(listPermissions(token,e),true)
        }){snapshot->showAccess(e,snapshot)}
    }
    private fun showAccess(e:Entry,snapshot:AccessSnapshot){
        val email=accountLabel ?: return
        val permissions=snapshot.permissions
        val body=col().apply{setPadding(dp(16),dp(8),dp(16),dp(16))}
        val scroll=ScrollView(this).apply{addView(body)}
        val d=AlertDialog.Builder(this).setTitle("Gestisci accesso").setView(scroll).setPositiveButton("Chiudi",null).create()
        fun reopen(){if(accountLabel==email)manageAccess(listOf(e))}
        body.addView(txt(e.name,18f,true))
        body.addView(txt(if(snapshot.canShare)"Persone con accesso" else "Persone con accesso · sola consultazione",15f,true,muted).apply{setPadding(0,dp(16),0,dp(8))})
        val people=permissions.filter{it.type!="anyone"}
        if(people.isEmpty())body.addView(txt("Nessuna persona elencata",14f,false,muted))
        for(p in people){
            val editable=snapshot.canShare && !p.inherited && !p.deleted && p.role in shareRoles
            val line=col().apply{
                setPadding(dp(4),dp(10),dp(4),dp(10))
                addView(txt(p.label,16f,true))
                addView(txt(roleLabel(p.role)+(if(p.inherited)" · Ereditato" else "")+(if(p.deleted)" · Account eliminato" else ""),14f,false,muted))
                if(editable)addView(button("Modifica accesso"){d.dismiss();editPermission(e,p,email){reopen()}})
            }
            body.addView(line);body.addView(menuSeparator(),LinearLayout.LayoutParams(-1,dp(8)))
        }
        if(snapshot.canShare)body.addView(button("+ Aggiungi persone"){d.dismiss();invitePeople(listOf(e)){reopen()}})
        body.addView(txt("Accesso generale",18f,true).apply{setPadding(0,dp(18),0,dp(8))})
        val public=permissions.filter{it.type=="anyone"}
        val domain=permissions.any{it.type=="domain"}
        body.addView(txt(if(public.isEmpty())(if(domain)"Accesso limitato al dominio e alle persone autorizzate" else "Limitato") else "Chiunque abbia il link",16f,true))
        body.addView(txt(if(public.isEmpty())"Il link non concede accesso a nuovi utenti." else public.joinToString(" · "){roleLabel(it.role)+(if(it.inherited)" (ereditato)" else "")+(if(it.discoverable)" · Ricercabile" else "")},14f,false,muted))
        if(snapshot.canShare){
            if(public.isEmpty())body.addView(button("Consenti accesso tramite link"){d.dismiss();changeGeneralAccess(e,emptyList(),email){reopen()}})
            else if(public.none{it.inherited}){
                body.addView(button("Modifica accesso tramite link"){d.dismiss();changeGeneralAccess(e,public,email){reopen()}})
                body.addView(button("Limita accesso"){d.dismiss();confirmOperation("Limita accesso","Rimuovere l'accesso a chiunque abbia il link? Gli accessi individuali restano invariati."){
                    if(accountLabel!=email){operationMessage("Nextcloud","Account cambiato.");return@confirmOperation}
                    sharingRequest("Limita accesso",{token->for(p in public)Nextcloud.ocs("DELETE","/ocs/v2.php/apps/files_sharing/api/v1/shares/"+android.net.Uri.encode(p.id));Unit}){reopen()}
                }})
            }else body.addView(txt("L'accesso pubblico è ereditato. Modificalo nella cartella di origine.",14f,false,muted))
        }
        body.addView(button("Copia link"){
            (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("Link Nextcloud",public.firstOrNull{it.url.isNotBlank()}?.url ?: driveLink(e)))
            Toast.makeText(this,"Link copiato",Toast.LENGTH_SHORT).show()
        })
        d.show()
    }
    private fun editPermission(e:Entry,p:DrivePermission,email:String,after:()->Unit){
        if(p.inherited || p.deleted || p.role !in shareRoles)return
        val options=shareRoleLabels.toList()+listOf("Rimuovi accesso")
        AlertDialog.Builder(this).setTitle(p.label).setItems(options.toTypedArray()){_,i->
            if(i==3)confirmOperation("Rimuovi accesso","Revocare l'accesso a "+p.label+"?"){
                if(accountLabel!=email){operationMessage("Nextcloud","Account cambiato.");return@confirmOperation}
                sharingRequest("Rimuovi accesso",{token->Nextcloud.ocs("DELETE","/ocs/v2.php/apps/files_sharing/api/v1/shares/"+android.net.Uri.encode(p.id))}){after()}
            }else if(shareRoles[i]!=p.role)confirmOperation("Modifica accesso","Assegnare a "+p.label+" il ruolo "+shareRoleLabels[i]+"?"){
                if(accountLabel!=email){operationMessage("Nextcloud","Account cambiato.");return@confirmOperation}
                sharingRequest("Modifica accesso",{token->Nextcloud.ocs("PUT","/ocs/v2.php/apps/files_sharing/api/v1/shares/"+android.net.Uri.encode(p.id),mapOf("permissions" to sharePermissions(shareRoles[i],e.kind=="folder").toString()))}){after()}
            }else after()
        }.setNegativeButton("Annulla"){_,_->after()}.show()
    }
    private fun changeGeneralAccess(e:Entry,public:List<DrivePermission>,email:String,after:()->Unit){
        if(public.any{it.inherited})return
        AlertDialog.Builder(this).setTitle("Chiunque abbia il link").setItems(shareRoleLabels){_,i->
            confirmOperation("Conferma accesso tramite link","Chiunque ottenga il link potrà accedere come "+shareRoleLabels[i]+", anche senza invito personale. Continuare?"){
                if(accountLabel!=email){operationMessage("Nextcloud","Account cambiato.");return@confirmOperation}
                sharingRequest("Accesso tramite link",{token->
                    val existing=listPermissions(token,e).filter{it.type=="anyone"}
                    val permissions=sharePermissions(shareRoles[i],e.kind=="folder").toString()
                    if(existing.isEmpty())Nextcloud.ocs("POST","/ocs/v2.php/apps/files_sharing/api/v1/shares",mapOf(
                        "path" to "/"+e.id!!.trim('/'),"shareType" to "3","permissions" to permissions))
                    else for(p in existing)Nextcloud.ocs("PUT","/ocs/v2.php/apps/files_sharing/api/v1/shares/"+
                        android.net.Uri.encode(p.id),mapOf("permissions" to permissions))
                    Unit
                }){after()}
            }
        }.setNegativeButton("Annulla"){_,_->after()}.show()
    }
    private fun confirmOperation(title:String,message:String,action:()->Unit){
        AlertDialog.Builder(this).setTitle(title).setMessage(message).setNegativeButton("Annulla",null).setPositiveButton("Conferma"){_,_->action()}.show()
    }
    private fun parentPath(path:String):String=path.trim('/').substringBeforeLast('/',"")
    private fun joinPath(parent:String,name:String):String=
        if(parent.isBlank() || parent=="root")name else parent.trim('/')+"/"+name
    private fun uniqueDriveName(token:String,parent:String,name:String,exclude:String?=null,folder:Boolean=false):String{
        val names=Nextcloud.listChildren(if(parent=="root")"" else parent)
            .filter{it.path!=exclude}.map{it.name}.toHashSet()
        if(name !in names)return name
        val dot=if(folder)-1 else (name.lastIndexOf('.').takeIf{it>0} ?: -1)
        val base=if(dot>0)name.substring(0,dot) else name
        val ext=if(dot>0)name.substring(dot) else ""
        var n=1
        while("$base ($n)$ext" in names)n++
        return "$base ($n)$ext"
    }
    private fun entryOf(item:Nextcloud.Item):Entry{
        val kind=when{
            item.folder->"folder"
            item.mime.startsWith("image/")->"image"
            item.mime.startsWith("video/")->"video"
            item.mime.startsWith("audio/")->"audio"
            item.mime.startsWith("text/")->"text"
            item.mime=="application/pdf"->"pdf"
            item.mime.contains("spreadsheet") || item.mime.contains("excel")->"sheet"
            else->"doc"
        }
        val detail=if(item.folder)"Cartella" else item.size?.let{formatSize(it)} ?: "File Nextcloud"
        val id=if(item.trashName.isNotBlank())"trash:"+item.trashName else item.path
        return Entry(item.name,detail,kind,item.modified,id,item.size,
            Nextcloud.webLink(item.fileId),
            if(item.fileId.isNotBlank() && kind=="image")Nextcloud.previewUrl(item.fileId) else "",
            item.mime,item.favorite,item.fileId)
    }
    private fun mutateEntries(title:String,entries:List<Entry>,work:(String,Entry)->Unit){
        runDriveOperation(title){token->
            var done=0
            try{for(entry in entries){work(token,entry);done++}}
            catch(e:Exception){throw java.io.IOException("$done di "+entries.size+" elementi elaborati. "+(e.message?:"Errore"),e)}
            "$done elementi elaborati"
        }
    }
    private fun setTrashed(entries:List<Entry>,trashed:Boolean)=mutateEntries(if(trashed)"Cestino" else "Ripristino",entries){token,e->
        val id=e.id!!
        if(trashed)Nextcloud.simple("DELETE",Nextcloud.davUrl(id))
        else Nextcloud.simple("MOVE",Nextcloud.trashUrl(id.removePrefix("trash:")),Nextcloud.trashRestoreUrl())
    }
    private fun deleteEntries(entries:List<Entry>)=mutateEntries("Eliminazione definitiva",entries){token,e->
        Nextcloud.simple("DELETE",Nextcloud.trashUrl(e.id!!.removePrefix("trash:")))
    }
    private fun emptyTrash(){
        confirmOperation("Svuota cestino","Eliminare definitivamente tutti i file nel cestino Nextcloud? L'operazione è irreversibile."){
            runDriveOperation("Svuota cestino",onSuccess={
                accountLabel?.let{email->saveListing(email,OfflineStore.key(email+"\n4\nroot\n"),emptyList())}
                if(tab==4 && !globalSearch){realEntries=emptyList();visibleEntries=emptyList();listingCached=false;filesLoaded=true;folderCounts.clear()}
            }){token->
                Nextcloud.simple("DELETE",Nextcloud.trashUrl())
                var remaining=Nextcloud.trashItems().size
                repeat(2){if(remaining>0){Thread.sleep(500);remaining=Nextcloud.trashItems().size}}
                if(remaining>0)throw java.io.IOException("Nextcloud segnala ancora $remaining elementi nel cestino. Aggiorna l’elenco e riprova.")
                "Cestino svuotato"
            }
        }
    }
    private fun setStarred(entries:List<Entry>,starred:Boolean)=mutateEntries("Speciali",entries){token,e->
        Nextcloud.setFavorite(e.id!!,starred)
    }
    private fun renameEntry(entries:List<Entry>){
        val e=entries.singleOrNull()
        if(e==null){operationMessage("Rinomina","Seleziona un solo elemento.");return}
        val input=AppCompatEditText(this).apply{setText(e.name);isSingleLine=true;selectAll()}
        val box=col().apply{setPadding(dp(24),0,dp(24),0);addView(input)}
        val dialog=AlertDialog.Builder(this).setTitle("Rinomina").setView(box).setNegativeButton("Annulla",null).setPositiveButton("Salva",null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            val name=input.text.toString().trim()
            if(name.isBlank() || name.contains('/')){input.error="Inserisci un nome valido";return@setOnClickListener}
            dialog.dismiss()
            if(name!=e.name)runDriveOperation("Rinomina"){token->
                val id=e.id!!
                val parent=parentPath(id)
                val chosen=uniqueDriveName(token,parent,name,id,e.kind=="folder")
                Nextcloud.simple("MOVE",Nextcloud.davUrl(id),Nextcloud.davUrl(joinPath(parent,chosen)))
                "Rinominato: $chosen"
            }
        }
    }
    private fun chooseDestination(entries:List<Entry>,copy:Boolean){
        val email=accountLabel
        if(email==null || accessToken==null){operationMessage("Nextcloud","Collega un account Nextcloud.");return}
        val chain=mutableListOf("root" to "I miei file")
        val box=col().apply{setPadding(dp(16),dp(8),dp(16),dp(8))}
        val heading=txt("I miei file",15f,true)
        val rows=col()
        val scroll=ScrollView(this).apply{addView(rows)}
        box.addView(heading);box.addView(scroll,LinearLayout.LayoutParams(-1,dp(320)))
        val dialog=AlertDialog.Builder(this).setTitle(if(copy)"Copia in" else "Sposta in").setView(box).setNegativeButton("Annulla",null).setPositiveButton("Scegli questa cartella",null).show()
        var generation=0
        val choose=dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        fun load(){
            val token=accessToken ?: return
            val parent=chain.last().first
            val gen=++generation
            heading.text=iconPath(chain.map{it.second})
            rows.removeAllViews();rows.addView(txt("Caricamento…",14f,false,muted));choose.isEnabled=false
            Thread{
                val result=runCatching{Nextcloud.listChildren(if(parent=="root")"" else parent).filter{it.folder}.sortedBy{it.name.lowercase()}}
                runOnUiThread{
                    if(dialog.isShowing && gen==generation && accountLabel==email){
                        rows.removeAllViews()
                        if(chain.size>1)rows.addView(iconRow(R.drawable.ic_nav_back,"Cartella superiore"){chain.removeAt(chain.lastIndex);load()})
                        result.onSuccess{items->
                            choose.isEnabled=true
                            for(item in items){
                                val id=item.path;val name=item.name
                                if(entries.none{it.id==id})rows.addView(iconRow(R.drawable.ic_nav_folder,name){chain.add(id to name);load()})
                            }
                            if(items.isEmpty())rows.addView(txt("Nessuna sottocartella",14f,false,muted))
                        }.onFailure{rows.addView(txt(it.message?:"Errore",14f,false,muted));rows.addView(button("Riprova"){load()})}
                    }
                }
            }.start()
        }
        choose.setOnClickListener{
            val parent=chain.last().first
            if(accountLabel!=email){dialog.dismiss();operationMessage("Nextcloud","Account cambiato.");return@setOnClickListener}
            dialog.dismiss()
            mutateEntries(if(copy)"Copia" else "Spostamento",entries){token,e->
                val id=e.id!!
                val destParent=if(parent=="root")"" else parent
                if(e.kind=="folder" && (destParent==id || destParent.startsWith(id.trim('/')+"/")))
                    throw java.io.IOException("La destinazione è interna alla cartella selezionata.")
                if(parentPath(id)==destParent && !copy)return@mutateEntries
                val name=uniqueDriveName(token,destParent,e.name,if(copy)null else id,e.kind=="folder")
                Nextcloud.simple(if(copy)"COPY" else "MOVE",Nextcloud.davUrl(id),
                    Nextcloud.davUrl(joinPath(destParent,name)))
            }
        }
        load()
    }
    private fun unavailable(){Toast.makeText(this,"Operazione non disponibile per questo elemento",Toast.LENGTH_SHORT).show()}
    private class TransferState{
        @Volatile var cancelled=false
        @Volatile var connection:java.net.HttpURLConnection?=null
        var lastUpdate=0L
        var update:((String,Int)->Unit)?=null
    }
    @Volatile private var transferState:TransferState?=null
    private fun checkTransfer(){
        if(transferState?.cancelled==true)throw java.io.InterruptedIOException("Trasferimento annullato")
    }
    private fun transferProgress(message:String,percent:Int,force:Boolean=false){
        val state=transferState ?: return
        val now=android.os.SystemClock.elapsedRealtime()
        if(force || now-state.lastUpdate>=150){
            state.lastUpdate=now
            runOnUiThread{if(transferState===state && !state.cancelled)state.update?.invoke(message,percent)}
        }
    }
    private fun transferBytes(input:java.io.InputStream,output:java.io.OutputStream,name:String,total:Long?){
        val buffer=ByteArray(65536)
        var count=0L
        transferProgress(name+" · 0 B",if(total!=null && total>0)0 else -1,true)
        while(true){
            checkTransfer()
            val n=input.read(buffer)
            if(n<0)break
            checkTransfer()
            output.write(buffer,0,n);count+=n
            val pct=if(total!=null && total>0)(count.toDouble()/total*100).toInt().coerceIn(0,100) else -1
            transferProgress(name+" · "+formatSize(count)+(if(total!=null)" / "+formatSize(total) else ""),pct)
        }
        checkTransfer()
        transferProgress(name+" · "+formatSize(count),100,true)
    }
    @Volatile private var operationBusy=false
    private var uploadParent:String?=null
    private var uploadAccount:String?=null
    private var downloadEntry:Entry?=null
    private var downloadAccount:String?=null
    private val voiceSearch=registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()){result->
        val spoken=result.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim().orEmpty()
        if(spoken.isNotBlank()){query=spoken;tab=3;folders.clear();globalSearch=true;loadRootFiles();render()}
    }
    private val uploadPicker=registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()){uris->
        val parent=uploadParent
        val email=uploadAccount
        uploadParent=null;uploadAccount=null
        if(uris.isNotEmpty()){
            if(parent==null || email==null || accountLabel!=email){operationMessage("Caricamento","Account o destinazione non più disponibili. Seleziona nuovamente i file.")}
            else runDriveOperation("Caricamento file",transfer=true){token->
                var done=0
                try{for(uri in uris){checkTransfer();uploadDocument(token,parent,uri);done++}}
                catch(e:Exception){throw java.io.IOException("$done di ${uris.size} file caricati. "+(e.message?:"Errore di caricamento"),e)}
                "$done file caricati"
            }
        }
    }
    private val downloadPicker=registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/octet-stream")){uri->
        val entry=downloadEntry
        val email=downloadAccount
        downloadEntry=null;downloadAccount=null
        if(uri!=null){
            if(entry==null || email==null || accountLabel!=email){operationMessage("Download","Sessione non disponibile. Riprova.")}
            else runDriveOperation("Download",false,transfer=true){token->
                val spec=downloadSpec(entry.name,entry.mime)
                val temp=java.io.File.createTempFile("drive-download-",".tmp",cacheDir)
                try{
                    temp.outputStream().use{out->downloadMedia(token,entry.id!!,spec,out)}
                    checkTransfer()
                    transferProgress("Salvataggio nel dispositivo…",-1,true)
                    val output=contentResolver.openOutputStream(uri,"w") ?: throw java.io.IOException("Impossibile scrivere il file")
                    output.use{out->temp.inputStream().use{input->input.copyTo(out)}}
                }finally{temp.delete()}
                "File scaricato"
            }
        }
    }
    private fun operationMessage(title:String,message:String){
        if(!isFinishing && !isDestroyed)AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton("OK",null).show()
    }
    private fun ncConnection(url:String,method:String="GET"):java.net.HttpURLConnection{
        checkTransfer()
        return Nextcloud.connection(url,method).also{
            transferState?.connection=it
            checkTransfer()
        }
    }
    private fun runDriveOperation(title:String,refresh:Boolean=true,transfer:Boolean=false,onSuccess:(()->Unit)?=null,work:(String)->String){
        val token=accessToken
        val email=accountLabel
        if(token==null || email==null){operationMessage(title,"Collega un account Nextcloud.");return}
        if(operationBusy)return
        operationBusy=true
        val state=if(transfer)TransferState() else null
        transferState=state
        val bar=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{max=100;isIndeterminate=true;progressTintList=android.content.res.ColorStateList.valueOf(accent)}
        val status=txt("Operazione in corso…",14f,false,muted).apply{gravity=Gravity.CENTER;setPadding(0,dp(12),0,0)}
        val box=col().apply{
            setPadding(dp(24),dp(16),dp(24),dp(20))
            addView(bar,LinearLayout.LayoutParams(-1,dp(8)))
            addView(status)
        }
        val builder=AlertDialog.Builder(this).setTitle(title).setView(box).setCancelable(false)
        if(transfer)builder.setNegativeButton("Annulla",null)
        val progress=builder.show()
        state?.update={message,percent->status.text=message;bar.isIndeterminate=percent<0;if(percent>=0)bar.progress=percent
            if(message=="Salvataggio nel dispositivo…")progress.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled=false
        }
        if(state!=null)progress.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener{
            state.cancelled=true
            status.text="Annullamento… I file già completati vengono conservati."
            it.isEnabled=false
            val connection=state.connection
            if(connection!=null)Thread{runCatching{connection.disconnect()}}.start()
        }
        Thread{
            val result=runCatching{work(token)}
            runOnUiThread{
                operationBusy=false
                transferState=null
                if(!isFinishing && !isDestroyed){
                    progress.dismiss()
                    if(accountLabel==email){
                        if(result.isSuccess)onSuccess?.invoke()
                        if(refresh){selecting=false;selected.clear();loadRootFiles();render()}
                        result.onSuccess{Toast.makeText(this,it,Toast.LENGTH_SHORT).show()}
                            .onFailure{operationMessage(title,if(state?.cancelled==true)"Trasferimento annullato. I file già completati sono conservati." else it.message?:"Operazione non riuscita")}
                    }
                }
            }
        }.start()
    }
    private fun createFolder(){
        if(accessToken==null){operationMessage("Nuova cartella","Collega un account Nextcloud.");return}
        val parent=folders.lastOrNull()?.id ?: "root"
        val input=AppCompatEditText(this).apply{hint="Nome cartella";isSingleLine=true}
        val box=col().apply{setPadding(dp(24),0,dp(24),0);addView(input)}
        val dialog=AlertDialog.Builder(this).setTitle("Nuova cartella").setView(box).setNegativeButton("Annulla",null).setPositiveButton("Crea",null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            val name=input.text.toString().trim()
            if(name.isEmpty() || name.contains('/')){input.error="Inserisci un nome valido";return@setOnClickListener}
            dialog.dismiss()
            runDriveOperation("Nuova cartella"){token->
                val chosen=uniqueDriveName(token,parent,name,folder=true)
                Nextcloud.simple("MKCOL",Nextcloud.davUrl(joinPath(parent,chosen)))
                "Cartella creata"
            }
        }
    }
    private var scanParent:String?=null
    private var scanAccount:String?=null
    private val scanLauncher=registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult()){result->
        val parent=scanParent;val email=scanAccount
        scanParent=null;scanAccount=null
        if(result.resultCode==RESULT_OK){
            val pdf=com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult.fromActivityResultIntent(result.data)?.pdf
            if(pdf==null)operationMessage("Scansiona","Nessun PDF ricevuto.")
            else if(parent==null || email==null || email!=accountLabel)operationMessage("Scansiona","Account o destinazione non disponibili.")
            else{
                val name="Scansione "+java.text.SimpleDateFormat("yyyy-MM-dd HH-mm-ss",java.util.Locale.ITALY).format(java.util.Date())+".pdf"
                runDriveOperation("Caricamento scansione",transfer=true){token->
                    uploadDocument(token,parent,pdf.uri,name,"application/pdf")
                    "Scansione salvata su Nextcloud"
                }
            }
        }
    }
    private fun startScan(){
        val email=accountLabel
        if(email==null || accessToken==null){operationMessage("Scansiona","Collega un account Nextcloud.");return}
        if(operationBusy)return
        scanAccount=email;scanParent=folders.lastOrNull()?.id ?: "root"
        val options=com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setPageLimit(20)
            .setResultFormats(com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions.RESULT_FORMAT_PDF)
            .setScannerMode(com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .build()
        com.google.mlkit.vision.documentscanner.GmsDocumentScanning.getClient(options).getStartScanIntent(this)
            .addOnSuccessListener(this){sender->
                if(!isFinishing && !isDestroyed)runCatching{scanLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(sender).build())}
                    .onFailure{scanParent=null;scanAccount=null;operationMessage("Scansiona","Impossibile avviare lo scanner.")}
            }
            .addOnFailureListener(this){scanParent=null;scanAccount=null;operationMessage("Scansiona","Scanner non disponibile. Verifica Google Play Services e la connessione.")}
    }
    private fun startUpload(){
        val email=accountLabel
        if(accessToken==null || email==null){operationMessage("Caricamento","Collega un account Nextcloud.");return}
        if(operationBusy)return
        uploadParent=folders.lastOrNull()?.id ?: "root";uploadAccount=email
        uploadPicker.launch(arrayOf("*/*"))
    }
    private fun uploadDocument(token:String,parent:String,uri:android.net.Uri,forcedName:String?=null,forcedMime:String?=null){
        var name="File"
        var size:Long?=null
        contentResolver.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME,android.provider.OpenableColumns.SIZE),null,null,null)?.use{c->
            if(c.moveToFirst()){
                if(!c.isNull(0))name=c.getString(0)
                if(!c.isNull(1))size=c.getLong(1).takeIf{it>=0}
            }
        }
        name=(forcedName ?: name).replace('/','_')
        val mime=(forcedMime ?: contentResolver.getType(uri) ?: "application/octet-stream").takeIf{!it.contains('\r') && !it.contains('\n')} ?: "application/octet-stream"
        val chosen=uniqueDriveName(token,parent,name)
        // The server needs the exact length up front. When the source app does not
        // declare it, copy the file to disk first instead of holding it in memory.
        var temp:java.io.File?=null
        var conn:java.net.HttpURLConnection?=null
        try{
            var total=size?.takeIf{it>0}
            if(total==null){
                val copy=java.io.File.createTempFile("drive-upload-",".tmp",cacheDir);temp=copy
                (contentResolver.openInputStream(uri) ?: throw java.io.IOException("Impossibile leggere $name")).use{source->
                    copy.outputStream().use{out->transferBytes(source,out,"Preparazione di "+name,null)}
                }
                total=copy.length()
            }
            val length=total
            conn=ncConnection(Nextcloud.davUrl(joinPath(parent,chosen)),"PUT")
            conn.doOutput=true;conn.setRequestProperty("Content-Type",mime)
            val input=temp?.inputStream() ?: contentResolver.openInputStream(uri) ?: throw java.io.IOException("Impossibile leggere $name")
            input.use{source->Nextcloud.send(conn,length){out->transferBytes(source,out,name,length)}}
            Nextcloud.check(conn);runCatching{conn.inputStream.use{it.readBytes()}}
        }finally{conn?.disconnect();temp?.delete()}
    }
    private data class DownloadSpec(val name:String,val mime:String)
    private fun downloadSpec(name:String,mime:String):DownloadSpec=
        DownloadSpec(name,mime.ifBlank{"application/octet-stream"})
    private fun downloadMedia(token:String,id:String,spec:DownloadSpec,output:java.io.OutputStream){
        val conn=ncConnection(Nextcloud.davUrl(id))
        try{
            Nextcloud.check(conn)
            conn.inputStream.use{input->transferBytes(input,output,spec.name,conn.contentLengthLong.takeIf{it>=0})}
        }finally{conn.disconnect()}
    }
    private var treeEntries:List<Entry> = emptyList()
    private var treeAccount:String?=null
    private val treePicker=registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()){uri->
        val entries=treeEntries
        val email=treeAccount
        treeEntries=emptyList();treeAccount=null
        if(uri!=null){
            if(entries.isEmpty() || email==null || accountLabel!=email){operationMessage("Download","Sessione non disponibile. Riprova.")}
            else runDriveOperation("Download",false,transfer=true){token->
                val parent=android.provider.DocumentsContract.buildDocumentUriUsingTree(uri,android.provider.DocumentsContract.getTreeDocumentId(uri))
                var done=0
                try{for(entry in entries){checkTransfer();downloadTreeItem(token,uri,parent,entry.id!!);done++}}
                catch(e:Exception){throw java.io.IOException("$done di "+entries.size+" elementi completati. "+(e.message?:"Errore"),e)}
                "$done elementi scaricati"
            }
        }
    }
    private fun localDocumentName(tree:android.net.Uri,parent:android.net.Uri,name:String,folder:Boolean):String{
        val childUri=android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(tree,android.provider.DocumentsContract.getDocumentId(parent))
        val names=hashSetOf<String>()
        val cursor=contentResolver.query(childUri,arrayOf(android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME),null,null,null)
            ?: throw java.io.IOException("Impossibile leggere la destinazione.")
        cursor.use{while(it.moveToNext())names.add(it.getString(0))}
        val safe=name.replace('/','_').replace('\\','_').trim().ifBlank{"File"}.let{if(it=="." || it=="..")"File" else it}
        if(safe !in names)return safe
        val dot=if(folder)-1 else (safe.lastIndexOf('.').takeIf{it>0} ?: -1)
        val base=if(dot>0)safe.substring(0,dot) else safe
        val ext=if(dot>0)safe.substring(dot) else ""
        var n=1
        while("$base ($n)$ext" in names)n++
        return "$base ($n)$ext"
    }
    private fun downloadTreeItem(token:String,tree:android.net.Uri,parent:android.net.Uri,id:String){
        checkTransfer()
        val item=Nextcloud.propfind(id,0).firstOrNull() ?: throw java.io.IOException("Elemento non disponibile.")
        val spec=if(item.folder)DownloadSpec(item.name,android.provider.DocumentsContract.Document.MIME_TYPE_DIR)
            else downloadSpec(item.name,item.mime)
        val chosen=localDocumentName(tree,parent,spec.name,item.folder)
        val dest=android.provider.DocumentsContract.createDocument(contentResolver,parent,spec.mime,chosen)
            ?: throw java.io.IOException("Impossibile creare $chosen")
        if(item.folder){
            for(child in Nextcloud.listChildren(id))downloadTreeItem(token,tree,dest,child.path)
        }else{
            try{
                val output=contentResolver.openOutputStream(dest,"w") ?: throw java.io.IOException("Impossibile scrivere $chosen")
                output.use{downloadMedia(token,id,spec,it)}
            }catch(e:Exception){
                runCatching{android.provider.DocumentsContract.deleteDocument(contentResolver,dest)}
                throw e
            }
        }
    }
    private fun offlineAccount()=sessionPrefs.getString("account_email",null)
    private fun offlineItems():List<OfflineStore.Saved> = offlineAccount()?.let{OfflineStore.list(this,it)} ?: emptyList()
    private fun makeOffline(entries:List<Entry>){
        val email=accountLabel
        if(email==null || accessToken==null){operationMessage("Offline","Collega un account Nextcloud.");return}
        if(entries.isEmpty() || entries.any{it.id==null}){operationMessage("Offline","Seleziona uno o più file o cartelle.");return}
        if(!OfflineStore.allowed(this)){operationMessage("Offline","La rete attuale non è consentita dalle preferenze di sincronizzazione. Modificale in Impostazioni Nextcloud.");return}
        confirmOperation("Disponibilità offline","Salvare "+entries.size+" elementi, incluse le sottocartelle? Le copie si aggiornano dal cloud; puoi importare modifiche locali da Disponibili offline."){
            runDriveOperation("Salvataggio offline",refresh=true,transfer=true){token->
                var done=0
                try{for(e in entries){checkTransfer();transferProgress(e.name,-1,true);OfflineStore.saveTree(this,email,e.id!!,token,cancelled={transferState?.cancelled==true});done++}}
                catch(error:Exception){OfflineStore.schedule(this);throw java.io.IOException("$done di "+entries.size+" elementi completati. "+(error.message?:"Errore"),error)}
                OfflineStore.schedule(this)
                "$done elementi disponibili offline"
            }
        }
    }
    private fun syncOfflineNow(){
        val email=accountLabel
        if(email==null || accessToken==null){operationMessage("Sincronizza","Collega un account Nextcloud.");return}
        if(!OfflineStore.allowed(this)){operationMessage("Sincronizza","Rete non consentita dalle preferenze di sincronizzazione.");return}
        if(offlineItems().isEmpty() && OfflineStore.pending(this,email).isEmpty()){operationMessage("Sincronizza","Nessun file disponibile offline.");return}
        runDriveOperation("Sincronizzazione offline",refresh=false,transfer=true){token->
            val result=OfflineStore.sync(this,email,token){transferState?.cancelled==true}
            if(transferState?.cancelled==true)throw java.io.InterruptedIOException("Sincronizzazione annullata")
            OfflineStore.schedule(this)
            "File aggiornati: "+result.first+" · Non aggiornati: "+result.second
        }
    }
    private fun openSaved(item:OfflineStore.Saved){
        if(item.folder){showOffline(item.id);return}
        val email=offlineAccount() ?: return
        val current=OfflineStore.get(this,email,item.id)
        if(current==null){operationMessage("Offline","Copia non disponibile.");return}
        if(operationBusy)return
        operationBusy=true
        val progress=AlertDialog.Builder(this).setTitle("Offline").setMessage("Apertura copia locale…").setCancelable(false).show()
        Thread{
            val result=runCatching{
                val safe=current.name.replace('/','_').replace('\\','_').take(180).let{if(it.isBlank() || it=="." || it=="..")"File" else it}
                val dir=java.io.File(java.io.File(cacheDir,"offline-open"),java.util.UUID.randomUUID().toString()).apply{mkdirs()}
                val target=java.io.File(dir,safe)
                current.file.copyTo(target)
                androidx.core.content.FileProvider.getUriForFile(this,"it.drive.app.offlinefiles",target)
            }
            runOnUiThread{
                operationBusy=false
                if(!isFinishing && !isDestroyed){
                    progress.dismiss()
                    if(offlineAccount()==email)result.onSuccess{uri->
                        val intent=android.content.Intent(android.content.Intent.ACTION_VIEW).apply{
                            setDataAndType(uri,current.mime);addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        runCatching{startActivity(intent)}.onFailure{operationMessage("Offline","Nessuna app in grado di aprire questo formato.")}
                    }.onFailure{operationMessage("Offline",it.message?:"Copia non disponibile")}
                }
            }
        }.start()
    }
    private var editOfflineId:String?=null
    private var editOfflineEmail:String?=null
    private var editOfflineBase:String?=null
    private var editNativeReplace=false
    private val offlineEditPicker=registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()){uri->
        val id=editOfflineId;val email=editOfflineEmail;val base=editOfflineBase;val replaceNative=editNativeReplace
        editOfflineId=null;editOfflineEmail=null;editOfflineBase=null;editNativeReplace=false
        if(uri!=null && id!=null && email!=null && base!=null && email==offlineAccount()){
            val d=AlertDialog.Builder(this).setTitle("Modifica offline").setMessage("Salvataggio locale…").setCancelable(false).show()
            operationBusy=true
            Thread{
                val result=runCatching{OfflineStore.stageEdit(this,email,id,base,uri,replaceNative);OfflineStore.schedule(this)}
                runOnUiThread{
                    operationBusy=false
                    if(!isFinishing && !isDestroyed){
                        d.dismiss()
                        result.onSuccess{operationMessage("Modifica offline","Modifica conservata. Alla prossima sincronizzazione verrà aggiornato il file originale se compatibile e invariato; in caso di conflitto verrà creata una copia separata.")}
                            .onFailure{operationMessage("Modifica offline",it.message?:"Errore")}
                    }
                }
            }.start()
        }
    }
    private fun importOfflineEdit(item:OfflineStore.Saved){
        val email=offlineAccount() ?: return
        if(operationBusy || item.folder)return
        if(OfflineStore.pending(this,email).any{it.id==item.id}){operationMessage("Modifica offline","Esiste già una modifica in attesa.");return}
        fun launch(replace:Boolean){
            editOfflineId=item.id;editOfflineEmail=email;editOfflineBase=item.modified;editNativeReplace=replace
            offlineEditPicker.launch(arrayOf(item.mime))
        }
        launch(false)
    }
    private fun showOffline(parent:String?=null){
        val email=offlineAccount()
        if(email==null){operationMessage("Offline","Nessun account collegato.");return}
        val all=OfflineStore.list(this,email)
        val pending=OfflineStore.pending(this,email)
        val ids=all.map{it.id}.toHashSet()
        val items=all.filter{if(parent==null)it.parent !in ids else it.parent==parent}.sortedWith(compareBy<OfflineStore.Saved>{!it.folder}.thenBy{it.name.lowercase()})
        val current=all.firstOrNull{it.id==parent}
        val p=col().apply{setPadding(dp(16),dp(8),dp(16),dp(16))}
        val scroll=ScrollView(this).apply{addView(p)}
        val d=AlertDialog.Builder(this).setTitle(current?.name ?: "Disponibili offline").setView(scroll).setPositiveButton("Chiudi",null).create()
        if(parent!=null)p.addView(iconRow(R.drawable.ic_nav_back,"Cartella superiore"){d.dismiss();showOffline(current?.parent?.takeIf{it in ids})})
        p.addView(txt(formatSize(all.sumOf{it.file.length()}+pending.sumOf{it.file.length()})+" / "+OfflineStore.limitLabel(this)+" · "+pending.size+" modifiche in attesa",14f,false,muted))
        if(items.isEmpty())p.addView(txt("Nessun elemento in questa cartella.",16f))
        for(item in items){
            val edit=pending.firstOrNull{it.id==item.id}
            p.addView(row().apply{
                if(item.folder)addView(navIcon(R.drawable.ic_nav_folder,ink).apply{setPadding(0,dp(12),dp(12),dp(12))},LinearLayout.LayoutParams(dp(36),dp(48)))
                addView(col().apply{
                    setPadding(0,dp(8),0,dp(8))
                    addView(txt(item.name,16f,true))
                    addView(txt(if(item.folder)all.count{it.parent==item.id}.toString()+" elementi" else formatSize(item.file.length())+(if(edit!=null)" · Modifica in attesa" else ""),13f,false,muted))
                    setOnClickListener{if(item.folder){d.dismiss();showOffline(item.id)}else openSaved(item)}
                },LinearLayout.LayoutParams(0,-2,1f))
                addView(button("Altro"){
                    val options=if(item.folder)listOf("Rimuovi cartella offline") else if(edit==null)listOf("Importa modifica","Rimuovi copia offline") else listOf("Annulla modifica in attesa","Rimuovi copia offline")
                    AlertDialog.Builder(this@MainActivity).setTitle(item.name).setItems(options.toTypedArray()){_,i->
                        when{
                            !item.folder && i==0 && edit==null->{d.dismiss();importOfflineEdit(item)}
                            !item.folder && i==0 && edit!=null->confirmOperation("Annulla modifica","Eliminare la modifica locale in attesa?"){
                                runCatching{OfflineStore.discardEdit(this@MainActivity,email,item.id)}.onSuccess{d.dismiss();showOffline(parent)}.onFailure{operationMessage("Offline",it.message?:"Errore")}
                            }
                            else->confirmOperation("Rimuovi copia offline","Eliminare solo le copie locali selezionate? Gli originali su Drive non verranno modificati."){
                                if(offlineAccount()==email)runCatching{OfflineStore.remove(this@MainActivity,email,item.id);OfflineStore.schedule(this@MainActivity)}.onSuccess{d.dismiss();showOffline(parent)}.onFailure{operationMessage("Offline",it.message?:"Errore")}
                            }
                        }
                    }.setNegativeButton("Annulla",null).show()
                })
            })
            p.addView(menuSeparator(),LinearLayout.LayoutParams(-1,dp(8)))
        }
        d.show()
    }
    private fun clearOffline(){
        val email=offlineAccount() ?: return
        if(OfflineStore.pending(this,email).isNotEmpty()){operationMessage("Offline","Sono presenti modifiche in attesa. Sincronizzale o annullale prima di cancellare le copie.");return}
        confirmOperation("Cancella file offline","Rimuovere tutte le copie locali? I file originali su Nextcloud non verranno modificati."){
            if(offlineAccount()==email){
                OfflineStore.cancel(this);OfflineStore.clear(this,email)
                java.io.File(cacheDir,"offline-open").deleteRecursively()
                if(settingsOpen)settings()
            }
        }
    }
    private fun startDownload(entries:List<Entry>){
        val email=accountLabel
        if(accessToken==null || email==null){operationMessage("Download","Collega un account Nextcloud.");return}
        if(operationBusy)return
        if(entries.isEmpty() || entries.any{it.id==null}){operationMessage("Download","Seleziona file di Nextcloud.");return}
        val entry=entries.singleOrNull()
        if(entry==null || entry.kind=="folder"){
            treeEntries=entries;treeAccount=email;treePicker.launch(null);return
        }
        val spec=try{downloadSpec(entry.name,entry.mime)}catch(e:Exception){operationMessage("Download",e.message?:"Formato non disponibile");return}
        downloadEntry=entry;downloadAccount=email;downloadPicker.launch(spec.name)
    }
    private var quotaText="Spazio non disponibile"
    private var quotaPercent=0
    private var globalSearch=false
    private var realEntries:List<Entry> = emptyList()
    private var filesLoading=false
    private var filesError:String?=null
    private var filesLoaded=false
    @Volatile private var loadGeneration=0
    private val folderCounts=mutableMapOf<String,Int>()
    private fun fetchFolderCounts(token:String,email:String,generation:Int,entries:List<Entry>){
        val ids=entries.filter{it.kind=="folder"}.mapNotNull{it.id}.filter{!it.startsWith("trash:")}.distinct()
        if(ids.isEmpty())return
        Thread{
            for(id in ids){
                if(generation!=loadGeneration || Thread.currentThread().isInterrupted)break
                val count=runCatching{Nextcloud.listChildren(id).size}.getOrNull() ?: continue
                runOnUiThread{
                    if(!isDestroyed && !isFinishing && generation==loadGeneration && accountLabel==email){
                        folderCounts[id]=count
                        if(!settingsOpen)updateFolderCountLabels()
                    }
                }
            }
        }.start()
    }
    private val countLabels=mutableListOf<Pair<String,java.lang.ref.WeakReference<android.widget.TextView>>>()
    private fun folderCountText(e:Entry):String{
        val n=e.id?.let{folderCounts[it]}
        return if(n==null){if(e.id==null)e.detail else "Cartella"}else if(n==1)"1 elemento" else "$n elementi"
    }
    private fun countLabel(e:Entry):android.widget.TextView=txt(folderCountText(e),14f,false,muted).apply{
        e.id?.let{countLabels.add(it to java.lang.ref.WeakReference<android.widget.TextView>(this))}
    }
    private fun updateFolderCountLabels(){
        val iterator=countLabels.iterator()
        while(iterator.hasNext()){
            val (id,ref)=iterator.next()
            val label=ref.get()
            if(label==null)iterator.remove()
            else folderCounts[id]?.let{label.text=if(it==1)"1 elemento" else "$it elementi"}
        }
    }
    private val listingPrefs by lazy{getSharedPreferences("drive_listing_cache",MODE_PRIVATE)}
    private var currentListingKey:String?=null
    private var listingCached=false
    private fun listingKey(email:String):String=OfflineStore.key(email+"\n"+tab+"\n"+(folders.lastOrNull()?.id ?: "root")+"\n"+(if(globalSearch)query else ""))
    private fun prepareListing(){
        val email=sessionPrefs.getString("account_email",null) ?: accountLabel
        val key=email?.let{listingKey(it)}
        if(key==currentListingKey)return
        loadGeneration++
        currentListingKey=key;listingCached=false
        realEntries=emptyList();visibleEntries=emptyList();folderCounts.clear()
        filesLoaded=false;filesLoading=false;filesError=null
        if(key==null || globalSearch)return
        val raw=listingPrefs.getString("list_"+key,null) ?: return
        val restored=runCatching{
            val a=org.json.JSONArray(raw)
            (0 until a.length()).map{i->
                val j=a.getJSONObject(i)
                Entry(j.getString("name"),j.getString("detail"),j.getString("kind"),
                    j.optString("modified").toLongOrNull(),j.getString("id"),j.optString("size").toLongOrNull(),
                    "", "",j.optString("mime"),j.optBoolean("starred"))
            }
        }.getOrNull() ?: return
        realEntries=restored;filesLoaded=true;listingCached=true
    }
    private fun saveListing(email:String,key:String,entries:List<Entry>){
        if(sessionPrefs.getString("account_email",null)!=email)return
        val array=org.json.JSONArray()
        for(e in entries.take(200)){
            if(e.id==null)continue
            array.put(org.json.JSONObject().put("id",e.id).put("name",e.name).put("detail",e.detail)
                .put("kind",e.kind).put("modified",e.modified?.toString()?:"").put("size",e.size?.toString()?:"")
                .put("mime",e.mime).put("starred",e.starred))
        }
        val index=listingPrefs.getString("index","")?.split(",")?.filter{it.isNotBlank() && it!=key} ?: emptyList()
        val order=listOf(key)+index
        val edit=listingPrefs.edit().putString("list_"+key,array.toString()).putString("index",order.take(16).joinToString(","))
        for(old in order.drop(16))edit.remove("list_"+old)
        edit.apply()
    }
    private fun listingStatus(body:LinearLayout){
        if(filesError!=null){
            body.addView(txt(if(listingCached)"Ultimo elenco salvato · "+filesError else filesError.orEmpty(),13f,false,muted))
            body.addView(button(if(accessToken==null)"Ricollega account" else "Riprova"){
                if(accessToken==null)accountAction() else{loadRootFiles();render()}
            })
        }else if(listingCached || filesLoading || (accessToken==null && connecting)){
            body.addView(txt(if(accessToken==null && !connecting)"Ultimo elenco salvato" else "Aggiornamento…",12f,false,muted))
        }
    }
    private fun loadRootFiles(retried:Boolean=false){
        prepareListing()
        val token=accessToken ?: return
        val email=accountLabel ?: return
        val scopeKey=listingKey(email)
        val cacheable=!globalSearch
        val generation=++loadGeneration
        val currentTab=tab
        val parent=folders.lastOrNull()?.id ?: "root"
        val searchQuery=query
        val searching=globalSearch && searchQuery.isNotBlank()
        filesLoading=true;filesError=null
        Thread {
            try{
                val items=when{
                    searching->runCatching{Nextcloud.search(searchQuery,200,false)}
                        .getOrElse{recursiveSearch(searchQuery)}
                    currentTab==0->runCatching{Nextcloud.search("",50,true).filter{!it.folder}}
                        .getOrElse{Nextcloud.listChildren("").filter{!it.folder}}
                        .sortedByDescending{it.modified ?: 0L}.take(12)
                    currentTab==1->Nextcloud.favorites()
                    currentTab==2->sharedWithMe()
                    currentTab==4->Nextcloud.trashItems()
                    else->Nextcloud.listChildren(if(parent=="root")"" else parent)
                }
                if(generation!=loadGeneration)return@Thread
                val entries=items.map{entryOf(it)}
                runOnUiThread{
                    if(!isDestroyed && !isFinishing && generation==loadGeneration && accountLabel==email){
                        realEntries=entries;filesLoading=false;filesLoaded=true;listingCached=false
                        selected.retainAll(realEntries.toSet())
                        if(cacheable)saveListing(email,scopeKey,realEntries)
                        if(!settingsOpen)render()
                        if(currentTab!=4)fetchFolderCounts(token,email,generation,realEntries)
                    }
                }
            }catch(e:Exception){
                runOnUiThread{
                    if(!isDestroyed && !isFinishing && generation==loadGeneration && accountLabel==email){
                        filesLoading=false
                        filesError=e.message ?: "Impossibile recuperare i file. Riprova."
                        if(!settingsOpen)render()
                    }
                }
            }
        }.start()
    }
    private fun recursiveSearch(q:String):List<Nextcloud.Item>{
        val found=mutableListOf<Nextcloud.Item>()
        val queue=java.util.ArrayDeque<String>();queue.add("")
        var visited=0
        while(queue.isNotEmpty() && visited<3000 && found.size<200){
            val dir=queue.poll() ?: break
            for(item in Nextcloud.listChildren(dir)){
                visited++
                if(item.name.contains(q,true))found.add(item)
                if(item.folder)queue.add(item.path)
            }
        }
        return found
    }
    private fun sharedWithMe():List<Nextcloud.Item>{
        val data=Nextcloud.ocs("GET",
            "/ocs/v2.php/apps/files_sharing/api/v1/shares?shared_with_me=true").optJSONArray("data")
            ?: return emptyList()
        val items=mutableListOf<Nextcloud.Item>()
        for(i in 0 until data.length()){
            val share=data.optJSONObject(i) ?: continue
            val target=share.optString("file_target").trim('/')
            if(target.isBlank())continue
            val folder=share.optString("item_type")=="folder"
            val name=target.substringAfterLast('/')
            items.add(Nextcloud.Item(
                path=target,name=name,folder=folder,
                mime=if(folder)"httpd/unix-directory" else Nextcloud.guessMime(name),
                size=share.optLong("item_size",-1L).takeIf{it>=0},
                modified=share.optLong("stime",0L).takeIf{it>0}?.times(1000),
                etag="",favorite=false,fileId=share.optString("item_source"),
                permissions="",ownerId=share.optString("uid_owner")))
        }
        return items
    }
    private var filesRetryPending=false
    private fun realFiles(body:LinearLayout){
        listingStatus(body)
        when{
            realEntries.isNotEmpty()->files(body,realEntries)
            filesLoading || connecting->body.addView(txt("Caricamento file…",15f,false,muted))
            filesError!=null->Unit
            filesLoaded->body.addView(txt("Nessun file o cartella",15f,false,muted))
            accessToken==null->body.addView(button("Ricollega account"){accountAction()})
            else->body.addView(button("Aggiorna elenco"){loadRootFiles();render()})
        }
    }
    private var tab=0
    private var grid=false
    private var sortMode=0
    private var ascending=true
    private val sortLabels=listOf("Nome","Tipo","Dimensione","Data di modifica")
    private var query=""
    private val tabs=listOf("Home","Speciali","Condivisi","File","Cestino")
    private val dark get()=resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private val ink get()=if(dark) 0xffffffff.toInt() else 0xff111114.toInt()
    private val muted get()=if(dark) 0xffa7a7ad.toInt() else 0xff6e6e73.toInt()
    private val bg get()=if(dark) 0xff000000.toInt() else 0xfff4f4f6.toInt()
    private val card get()=if(dark) 0xff171719.toInt() else 0xffffffff.toInt()
    private val accent get()=if(dark) 0xffbd98f4.toInt() else 0xffa574eb.toInt()
    data class Entry(val name:String,val detail:String,val kind:String,val modified:Long?=null,val id:String?=null,val size:Long?=null,val web:String="",val thumbnail:String="",val mime:String="",val starred:Boolean=false,val resourceKey:String="")
    private fun dp(n:Int)=(n*resources.displayMetrics.density).toInt()
    private fun col()=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
    private fun row()=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
    private fun shape(c:Int,r:Int)=GradientDrawable().apply{setColor(c);cornerRadius=dp(r).toFloat()}
    private fun txt(s:String,z:Float=16f,b:Boolean=false,c:Int=ink)=AppCompatTextView(this).apply{text=s;textSize=z;setTextColor(c);if(b)typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL);gravity=Gravity.CENTER_VERTICAL}
    private fun button(s:String,run:()->Unit)=txt(s,16f,true,accent).apply{gravity=Gravity.CENTER;setPadding(dp(14),dp(12),dp(14),dp(12));isFocusable=true;setOnClickListener{run()}}
    private fun section(body:LinearLayout,s:String){body.addView(txt(s,20f,true).apply{setPadding(0,dp(22),0,dp(12))})}
    private fun panel()=col().apply{background=shape(card,24);setPadding(dp(16),dp(12),dp(16),dp(12))}
    private fun notice(){AlertDialog.Builder(this@MainActivity).setTitle("Nextcloud").setMessage("Funzione non disponibile per questo elemento.").setPositiveButton("OK",null).show()}
    override fun onCreate(state:Bundle?){super.onCreate(state);Thread{val cutoff=System.currentTimeMillis()-24*60*60*1000L;cacheDir.listFiles()?.filter{it.name.startsWith("drive-preview-") || it.name.startsWith("drive-download-") || it.name.startsWith("offline-stage-")}?.filter{it.lastModified()<cutoff}?.forEach{it.delete()};java.io.File(cacheDir,"offline-open").listFiles()?.filter{it.lastModified()<cutoff}?.forEach{it.deleteRecursively()}}.start();tab=state?.getInt("tab")?:0;grid=state?.getBoolean("grid")?:false;editOfflineId=state?.getString("offline_edit_id");editOfflineEmail=state?.getString("offline_edit_email");editOfflineBase=state?.getString("offline_edit_base");editNativeReplace=state?.getBoolean("offline_edit_native")?:false;prepareListing();restoreSession();render()}
    override fun onSaveInstanceState(out:Bundle){out.putInt("tab",tab);out.putBoolean("grid",grid);out.putString("offline_edit_id",editOfflineId);out.putString("offline_edit_email",editOfflineEmail);out.putString("offline_edit_base",editOfflineBase);out.putBoolean("offline_edit_native",editNativeReplace);super.onSaveInstanceState(out)}
    private fun switch(i:Int){selecting=false;selected.clear();tab=i;folders.clear();query="";globalSearch=false;loadRootFiles();render()}
    private fun fileTypeIcon(e:Entry):Int=when(e.kind){
        "image"->R.drawable.ic_file_image
        "video"->R.drawable.ic_file_video
        "audio"->R.drawable.ic_file_audio
        "pdf"->R.drawable.ic_file_adobe
        "sheet"->R.drawable.ic_file_excel
        else->when(e.name.substringAfterLast('.',"").lowercase()){
            "doc","docx","odt"->R.drawable.ic_file_word
            "xls","xlsx","ods","csv"->R.drawable.ic_file_excel
            "ppt","pptx","odp"->R.drawable.ic_file_ppt
            "pdf"->R.drawable.ic_file_adobe
            "zip","rar","7z","tar","gz"->R.drawable.ic_file_zip
            "apk"->R.drawable.ic_file_apk
            "htm","html"->R.drawable.ic_file_html
            else->if(e.kind=="text")R.drawable.ic_file_txt else R.drawable.ic_file_etc
        }
    }
    private fun fallbackIcon(e:Entry):View=ImageView(this).apply{
        setImageResource(fileTypeIcon(e));scaleType=ImageView.ScaleType.FIT_CENTER
        layoutParams=LinearLayout.LayoutParams(dp(42),dp(42))
    }
    private val thumbnails=object:android.util.LruCache<String,android.graphics.Bitmap>(16*1024*1024){override fun sizeOf(key:String,value:android.graphics.Bitmap)=value.byteCount}
    private val imagePool=java.util.concurrent.Executors.newFixedThreadPool(2)
    private val thumbnailPool=java.util.concurrent.Executors.newFixedThreadPool(2)
    private val thumbnailWaiters=mutableMapOf<String,MutableList<java.lang.ref.WeakReference<ImageView>>>()
    private fun thumbnailDisk()=java.io.File(cacheDir,"drive-thumbnails")
    private fun readThumbnail(key:String):android.graphics.Bitmap?{
        val f=java.io.File(thumbnailDisk(),OfflineStore.key(key)+".jpg")
        if(!f.isFile)return null
        return runCatching{android.graphics.BitmapFactory.decodeFile(f.absolutePath)?.also{f.setLastModified(System.currentTimeMillis())}}.getOrNull()
    }
    @Synchronized private fun writeThumbnail(key:String,bitmap:android.graphics.Bitmap){
        runCatching{
            val dir=thumbnailDisk().apply{mkdirs()}
            val f=java.io.File(dir,OfflineStore.key(key)+".jpg")
            val temp=java.io.File.createTempFile("thumb-",".tmp",dir)
            try{temp.outputStream().use{bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG,82,it)};temp.renameTo(f)}finally{temp.delete()}
            val files=dir.listFiles()?.filter{it.extension=="jpg"}?.sortedBy{it.lastModified()} ?: emptyList()
            var size=files.sumOf{it.length()}
            for(old in files){if(size<=48L*1024*1024)break;val length=old.length();if(old.delete())size-=length}
        }
    }
    override fun onTrimMemory(level:Int){
        super.onTrimMemory(level)
        if(level>=android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)thumbnails.trimToSize(4*1024*1024)
    }
    private fun imageBitmap(url:String,token:String,max:Int):android.graphics.Bitmap? {
        val server=Nextcloud.config?.server ?: return null
        if(!url.startsWith(server+"/"))return null
        val c=Nextcloud.connection(url)
        try{
            c.connectTimeout=15000;c.readTimeout=20000
            if(c.responseCode!=200)return null
            val bytes=c.inputStream.use{input->val out=java.io.ByteArrayOutputStream();val buffer=ByteArray(8192);var total=0;while(true){val n=input.read(buffer);if(n<0)break;total+=n;if(total>25*1024*1024)return null;out.write(buffer,0,n)};out.toByteArray()}
            val bounds=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true}
            android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
            var sample=1
            while(maxOf(bounds.outWidth,bounds.outHeight)/sample>max)sample*=2
            return android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size,android.graphics.BitmapFactory.Options().apply{inSampleSize=sample})
        }finally{c.disconnect()}
    }
    private fun formatSize(n:Long):String=when{n>=1073741824L->String.format(java.util.Locale.ITALY,"%.1f GB",n/1073741824.0);n>=1048576L->String.format(java.util.Locale.ITALY,"%.1f MB",n/1048576.0);n>=1024L->String.format(java.util.Locale.ITALY,"%.1f KB",n/1024.0);else->"$n B"}
    private fun folderArt()=object:View(this){
        override fun onDraw(canvas:android.graphics.Canvas){
            super.onDraw(canvas);canvas.save();canvas.scale(width/100f,height/100f)
            val p=android.graphics.Paint(3)
            val path=android.graphics.Path().apply{moveTo(0f,18f);quadTo(0f,5f,13f,5f);lineTo(29f,5f);quadTo(36f,5f,42f,11f);quadTo(46f,14f,53f,14f);lineTo(86f,14f);quadTo(100f,14f,100f,28f);lineTo(100f,84f);quadTo(100f,97f,87f,97f);lineTo(13f,97f);quadTo(0f,97f,0f,84f);close()}
            p.color=0xffefad00.toInt();canvas.drawPath(path,p)
            p.color=0xffffe6a0.toInt();canvas.drawRoundRect(8f,25f,92f,65f,4f,4f,p)
            p.shader=android.graphics.LinearGradient(0f,35f,0f,97f,intArrayOf(0xffffd400.toInt(),0xffffc400.toInt(),0xffd99b00.toInt()),null,android.graphics.Shader.TileMode.CLAMP)
            canvas.drawRoundRect(0f,36f,100f,97f,10f,10f,p);canvas.restore()
        }
    }
    private fun dateLabel(e:Entry)=e.modified?.let{java.text.SimpleDateFormat("d MMM HH:mm",java.util.Locale.ITALY).format(java.util.Date(it))} ?: ""
    private fun listEntry(e:Entry):View=col().apply{
        val line=row().apply{
            setPadding(dp(10),dp(10),dp(4),dp(10))
            if(selecting)addView(selectionMark(e),LinearLayout.LayoutParams(dp(42),dp(42)))
            addView(fileIcon(e))
            val labels=col().apply{
                setPadding(dp(18),0,0,0)
                addView(txt(e.name,19f).apply{
                    maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END
                    if(e.id!=null && offlineAccount()?.let{OfflineStore.get(this@MainActivity,it,e.id)}!=null){
                        setCompoundDrawablesRelative(null,null,glyph(R.drawable.ic_nav_offline,16,muted),null)
                        compoundDrawablePadding=dp(6);contentDescription=e.name+", disponibile offline"
                    }
                },LinearLayout.LayoutParams(-2,-2))
                addView(row().apply{addView(txt(dateLabel(e),14f,false,muted),LinearLayout.LayoutParams(0,-2,1f));addView(if(e.kind=="folder")countLabel(e) else txt(e.detail,14f,false,muted))})
            }
            addView(labels,LinearLayout.LayoutParams(0,-2,1f))
            setOnClickListener{tapEntry(e)};setOnLongClickListener{toggleSelection(e);true}
        }
        addView(line,LinearLayout.LayoutParams(-1,dp(72)))
        addView(View(this@MainActivity).apply{setBackgroundColor(if(dark)0xff383838.toInt() else 0xffdddddd.toInt())},LinearLayout.LayoutParams(-1,dp(1)).apply{leftMargin=dp(if(selecting)112 else 70)})
    }
    private fun gridEntry(e:Entry):View=FrameLayout(this).apply{
        val side=((resources.displayMetrics.widthPixels-dp(64))/4).coerceAtLeast(dp(48))
        layoutParams=LinearLayout.LayoutParams(-1,side)
        val art=if(e.kind=="folder")folderArt() else fileIcon(e)
        if(art is ImageView)art.apply{background=shape(card,9);setPadding(0,dp(4),0,dp(26))}
        addView(art,FrameLayout.LayoutParams(-1,-1))
        addView(txt(e.name,12f,true,Color.WHITE).apply{setSingleLine(true);ellipsize=android.text.TextUtils.TruncateAt.MIDDLE;setPadding(dp(5),0,dp(5),dp(4));if(e.kind!="folder")setBackgroundColor(0x99000000.toInt())},FrameLayout.LayoutParams(-1,dp(24),Gravity.BOTTOM))
        if(selecting)addView(selectionMark(e).apply{background=shape(card,20)},FrameLayout.LayoutParams(dp(28),dp(28),Gravity.TOP or Gravity.LEFT));contentDescription=e.name;setOnClickListener{tapEntry(e)};setOnLongClickListener{toggleSelection(e);true}
    }
    private fun fileIcon(e:Entry):View {
        if(e.kind=="folder")return folderArt().apply{layoutParams=LinearLayout.LayoutParams(dp(42),dp(42))}
        if(e.kind!="image")return fallbackIcon(e)
        val frame=FrameLayout(this).apply{layoutParams=LinearLayout.LayoutParams(dp(42),dp(42));background=shape(card,9);clipToOutline=true}
        val image=ImageView(this).apply{scaleType=ImageView.ScaleType.CENTER_CROP;setImageResource(R.drawable.ic_file_image)}
        frame.addView(image,FrameLayout.LayoutParams(-1,-1))
        val token=accessToken
        val id=e.id ?: return frame
        val email=accountLabel ?: offlineAccount() ?: return frame
        val key=email+":"+id+":"+e.modified
        thumbnails.get(key)?.let{image.setImageBitmap(it);return frame}
        val waiters=thumbnailWaiters[key]
        val ref=java.lang.ref.WeakReference<ImageView>(image)
        if(waiters!=null){waiters.add(ref);return frame}
        thumbnailWaiters[key]=mutableListOf(ref)
        thumbnailPool.execute{
            val bitmap=readThumbnail(key) ?: if(token==null)null else runCatching{
                (if(e.thumbnail.isBlank())null else imageBitmap(e.thumbnail,token,160))
                    ?: imageBitmap(Nextcloud.davUrl(id),token,160)
            }.getOrNull()?.also{if(OfflineStore.account(this)==email)writeThumbnail(key,it)}
            runOnUiThread{
                val targets=thumbnailWaiters.remove(key) ?: emptyList()
                if(bitmap!=null && (accountLabel ?: offlineAccount())==email && !isDestroyed){
                    thumbnails.put(key,bitmap);targets.forEach{it.get()?.setImageBitmap(bitmap)}
                }
            }
        }
        return frame
    }
    private fun openEntry(e:Entry){
        if(e.id==null){notice();return}
        val saved=offlineAccount()?.let{OfflineStore.get(this,it,e.id)}
        if(saved!=null && (accessToken==null || !OfflineStore.allowed(this))){openSaved(saved);return}
        if(e.kind=="folder"){
            if(folders.isEmpty())folderOrigin=tab
            folders.add(e);tab=3;query="";globalSearch=false;loadRootFiles();render();return
        }
        when{
            accessToken==null->operationMessage("Nextcloud",if(connecting)"Connessione in corso. Riprova tra poco." else "Ricollega l’account per aprire il file, oppure usa una copia offline.")
            OfficePreview.supports(e.name)->officeViewer(e)
            e.kind=="image"->imageViewer(e)
            e.mime=="application/pdf"->pdfViewer(e)
            e.mime.startsWith("video/") || e.mime.startsWith("audio/")->mediaViewer(e)
            e.mime.startsWith("text/") || e.mime=="application/json" || e.mime=="application/xml"->textViewer(e)
            else->AlertDialog.Builder(this).setTitle(e.name).setMessage("Anteprima interna non disponibile per questo formato. Puoi scaricare il file.").setPositiveButton("Scarica"){_,_->startDownload(listOf(e))}.setNegativeButton("Chiudi",null).show()
        }
    }
    private inner class ZoomImage:ImageView(this@MainActivity){
        private val transform=android.graphics.Matrix()
        private var fit=1f
        private var zoom=1f
        private var offsetX=0f
        private var offsetY=0f
        var onSwipe:((Int)->Unit)?=null
        private var downX=0f
        private var downY=0f
        private var lastX=0f
        private var lastY=0f
        private var pinched=false
        private val scaleDetector=android.view.ScaleGestureDetector(this@MainActivity,object:android.view.ScaleGestureDetector.SimpleOnScaleGestureListener(){
            override fun onScaleBegin(detector:android.view.ScaleGestureDetector):Boolean{pinched=true;return true}
            override fun onScale(detector:android.view.ScaleGestureDetector):Boolean{
                scaleAt((zoom*detector.scaleFactor).coerceIn(1f,5f),detector.focusX,detector.focusY);return true
            }
        })
        private val tapDetector=android.view.GestureDetector(this@MainActivity,object:android.view.GestureDetector.SimpleOnGestureListener(){
            override fun onDown(e:android.view.MotionEvent)=true
            override fun onDoubleTap(e:android.view.MotionEvent):Boolean{
                scaleAt(if(zoom>1.01f)1f else 2.5f,e.x,e.y);pinched=true;return true
            }
            override fun onSingleTapConfirmed(e:android.view.MotionEvent):Boolean{performClick();return true}
        })
        init{scaleType=ScaleType.MATRIX;isClickable=true;contentDescription="Immagine. Tocca due volte o usa due dita per ingrandire."}
        fun showBitmap(bitmap:android.graphics.Bitmap?){setImageBitmap(bitmap);resetZoom()}
        private fun resetZoom(){
            val d=drawable
            fit=if(d!=null && width>0 && height>0)minOf(width.toFloat()/d.intrinsicWidth.coerceAtLeast(1),height.toFloat()/d.intrinsicHeight.coerceAtLeast(1)) else 1f
            zoom=1f;offsetX=0f;offsetY=0f;applyTransform()
        }
        override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int){super.onSizeChanged(w,h,oldw,oldh);resetZoom()}
        private fun scaleAt(next:Float,x:Float,y:Float){
            val ratio=next/zoom
            offsetX=(offsetX-(x-width/2f))*ratio+(x-width/2f)
            offsetY=(offsetY-(y-height/2f))*ratio+(y-height/2f)
            zoom=next;applyTransform()
        }
        private fun applyTransform(){
            val d=drawable ?: return
            val w=d.intrinsicWidth*fit*zoom;val h=d.intrinsicHeight*fit*zoom
            val limitX=((w-width)/2f).coerceAtLeast(0f);val limitY=((h-height)/2f).coerceAtLeast(0f)
            offsetX=offsetX.coerceIn(-limitX,limitX);offsetY=offsetY.coerceIn(-limitY,limitY)
            transform.reset();transform.setScale(fit*zoom,fit*zoom);transform.postTranslate((width-w)/2f+offsetX,(height-h)/2f+offsetY)
            imageMatrix=transform
        }
        override fun performClick():Boolean{super.performClick();return true}
        override fun onTouchEvent(event:android.view.MotionEvent):Boolean{
            if(event.actionMasked==android.view.MotionEvent.ACTION_DOWN){
                pinched=false;downX=event.x;downY=event.y;lastX=event.x;lastY=event.y
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            if(event.pointerCount>1)pinched=true
            scaleDetector.onTouchEvent(event);tapDetector.onTouchEvent(event)
            when(event.actionMasked){
                android.view.MotionEvent.ACTION_MOVE->{
                    if(event.pointerCount==1 && !scaleDetector.isInProgress && !pinched && zoom>1.01f){
                        offsetX+=event.x-lastX;offsetY+=event.y-lastY;applyTransform()
                    }
                    lastX=event.x;lastY=event.y
                }
                android.view.MotionEvent.ACTION_UP->{
                    val dx=event.x-downX;val dy=event.y-downY
                    if(!pinched && zoom<=1.01f && kotlin.math.abs(dx)>dp(70) && kotlin.math.abs(dx)>kotlin.math.abs(dy)*1.5f)onSwipe?.invoke(if(dx<0)1 else -1)
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
                android.view.MotionEvent.ACTION_CANCEL->parent?.requestDisallowInterceptTouchEvent(false)
            }
            return true
        }
    }
    private fun imageViewer(initial:Entry){
        val email=accountLabel ?: return
        val list=visibleEntries.filter{it.kind=="image" && it.id!=null}.toMutableList()
        if(list.none{it.id==initial.id})list.add(initial)
        var index=list.indexOfFirst{it.id==initial.id}.coerceAtLeast(0)
        val d=android.app.Dialog(this)
        val box=col().apply{setBackgroundColor(bg);setPadding(dp(12),dp(8),dp(12),dp(8))}
        val top=row()
        top.addView(iconButton(R.drawable.ic_nav_back,"Indietro"){d.dismiss()},LinearLayout.LayoutParams(dp(48),dp(48)))
        val title=txt("",18f,true).apply{maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.MIDDLE}
        top.addView(title,LinearLayout.LayoutParams(0,dp(48),1f))
        box.addView(top)
        val frame=FrameLayout(this).apply{setBackgroundColor(Color.BLACK)}
        val image=ZoomImage()
        val status=txt("",15f,false,Color.WHITE).apply{gravity=Gravity.CENTER}
        frame.addView(image,FrameLayout.LayoutParams(-1,-1));frame.addView(status,FrameLayout.LayoutParams(-1,-1))
        box.addView(frame,LinearLayout.LayoutParams(-1,0,1f))
        val footer=row()
        val count=txt("",14f,false,muted).apply{gravity=Gravity.CENTER}
        var generation=0
        fun load(){
            val e=list[index];val token=accessToken ?: return
            val gen=++generation
            title.text=e.name;count.text=(index+1).toString()+" / "+list.size
            image.showBitmap(null);status.text="Caricamento…";status.visibility=View.VISIBLE
            imagePool.execute{
                val bitmap=runCatching{imageBitmap(Nextcloud.davUrl(e.id!!),token,2400)}.getOrNull()
                runOnUiThread{
                    if(d.isShowing && gen==generation && accountLabel==email){
                        if(bitmap!=null){image.showBitmap(bitmap);status.visibility=View.GONE}
                        else status.text="Anteprima non disponibile"
                    }
                }
            }
        }
        fun move(delta:Int){val next=index+delta;if(next in list.indices){index=next;load()}}
        footer.addView(iconButton(R.drawable.ic_nav_back,"Immagine precedente"){move(-1)},LinearLayout.LayoutParams(dp(48),dp(48)))
        footer.addView(count,LinearLayout.LayoutParams(0,dp(48),1f))
        footer.addView(iconButton(R.drawable.ic_chevron_right,"Immagine successiva"){move(1)},LinearLayout.LayoutParams(dp(48),dp(48)))
        box.addView(footer);image.onSwipe={move(it)}
        d.setContentView(box);d.show();d.window?.setLayout(-1,-1)
        load()
    }
    private fun previewFile(token:String,e:Entry,limit:Long):java.io.File{
        val conn=ncConnection(Nextcloud.davUrl(e.id!!))
        val temp=java.io.File.createTempFile("drive-preview-",".tmp",cacheDir)
        try{
            Nextcloud.check(conn)
            if(conn.contentLengthLong>limit)throw java.io.IOException("File troppo grande per l'anteprima interna.")
            conn.inputStream.use{input->temp.outputStream().use{output->
                val buffer=ByteArray(65536);var count=0L
                while(true){val n=input.read(buffer);if(n<0)break;count+=n
                    if(count>limit)throw java.io.IOException("File troppo grande per l'anteprima interna.")
                    output.write(buffer,0,n)
                }
            }}
            return temp
        }catch(e:Exception){temp.delete();throw e}finally{conn.disconnect()}
    }
    private fun previewDialog(e:Entry,body:View):android.app.Dialog{
        val d=android.app.Dialog(this)
        val box=col().apply{setBackgroundColor(bg);setPadding(dp(12),dp(8),dp(12),dp(8))}
        box.addView(row().apply{
            addView(iconButton(R.drawable.ic_nav_back,"Indietro"){d.dismiss()},LinearLayout.LayoutParams(dp(48),dp(48)))
            addView(txt(e.name,18f,true).apply{maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.MIDDLE},LinearLayout.LayoutParams(0,dp(48),1f))
        })
        box.addView(body,LinearLayout.LayoutParams(-1,0,1f))
        d.setContentView(box);d.show();d.window?.setLayout(-1,-1)
        return d
    }
    private fun officeViewer(e:Entry){
        val token=accessToken ?: return
        val email=accountLabel
        val content=txt("Caricamento…",16f).apply{gravity=Gravity.TOP;setPadding(dp(12),dp(12),dp(12),dp(12));setTextIsSelectable(true)}
        val body=col()
        body.addView(txt("Anteprima semplificata · sola lettura",14f,false,muted))
        body.addView(ScrollView(this).apply{addView(content)},LinearLayout.LayoutParams(-1,0,1f))
        val d=previewDialog(e,body)
        Thread{
            val result=runCatching{
                val temp=previewFile(token,e,25L*1024*1024)
                try{OfficePreview.extract(temp,e.name)}finally{temp.delete()}
            }
            runOnUiThread{if(d.isShowing && email==accountLabel)content.text=result.getOrElse{it.message?:"Anteprima non disponibile"}}
        }.start()
    }
    private fun textViewer(e:Entry){
        val token=accessToken ?: return
        val email=accountLabel
        val content=txt("Caricamento…",16f).apply{gravity=Gravity.TOP;setPadding(dp(12),dp(12),dp(12),dp(12));setTextIsSelectable(true)}
        val scroll=ScrollView(this).apply{addView(content)}
        val d=previewDialog(e,scroll)
        Thread{
            val result=runCatching{
                val temp=previewFile(token,e,2L*1024*1024)
                try{temp.readText(Charsets.UTF_8)}finally{temp.delete()}
            }
            runOnUiThread{if(d.isShowing && email==accountLabel)content.text=result.getOrElse{it.message?:"Anteprima non disponibile"}}
        }.start()
    }
    private fun pdfViewer(e:Entry){
        val token=accessToken ?: return
        val email=accountLabel
        val body=col()
        val image=ZoomImage()
        val status=txt("Caricamento PDF…",14f,false,muted).apply{gravity=Gravity.CENTER}
        body.addView(status,LinearLayout.LayoutParams(-1,dp(40)))
        body.addView(image,LinearLayout.LayoutParams(-1,0,1f))
        val controls=row()
        body.addView(controls,LinearLayout.LayoutParams(-1,dp(48)))
        val d=previewDialog(e,body)
        val worker=java.util.concurrent.Executors.newSingleThreadExecutor()
        var renderer:android.graphics.pdf.PdfRenderer?=null
        var temp:java.io.File?=null
        var page=0
        var pages=0
        var generation=0
        fun drawPage(){
            val target=page;val gen=++generation
            status.text="Pagina "+(page+1)+" / "+pages
            worker.execute{
                val result=runCatching{
                    val pdf=renderer ?: throw java.io.IOException("PDF non disponibile")
                    pdf.openPage(target).use{p->
                        val scale=minOf(2f,1800f/maxOf(p.width,p.height).coerceAtLeast(1))
                        val bitmap=android.graphics.Bitmap.createBitmap((p.width*scale).toInt().coerceAtLeast(1),(p.height*scale).toInt().coerceAtLeast(1),android.graphics.Bitmap.Config.ARGB_8888)
                        bitmap.eraseColor(Color.WHITE);p.render(bitmap,null,null,android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);bitmap
                    }
                }
                runOnUiThread{if(d.isShowing && gen==generation && email==accountLabel){result.onSuccess{image.showBitmap(it)}.onFailure{status.text=it.message?:"Errore PDF"}}}
            }
        }
        fun move(delta:Int){val next=page+delta;if(next in 0 until pages){page=next;drawPage()}}
        controls.gravity=Gravity.CENTER
        controls.addView(iconButton(R.drawable.ic_nav_back,"Pagina precedente"){move(-1)},LinearLayout.LayoutParams(0,-1,1f))
        controls.addView(iconButton(R.drawable.ic_chevron_right,"Pagina successiva"){move(1)},LinearLayout.LayoutParams(0,-1,1f))
        image.onSwipe={move(it)}
        d.setOnDismissListener{
            generation++
            worker.execute{runCatching{renderer?.close()};temp?.delete()}
            worker.shutdown()
        }
        worker.execute{
            val result=runCatching{
                val file=previewFile(token,e,100L*1024*1024);temp=file
                val fd=android.os.ParcelFileDescriptor.open(file,android.os.ParcelFileDescriptor.MODE_READ_ONLY)
                val pdf=try{android.graphics.pdf.PdfRenderer(fd)}catch(error:Exception){fd.close();throw error}
                renderer=pdf;pdf.pageCount
            }
            runOnUiThread{
                if(d.isShowing && email==accountLabel){
                    result.onSuccess{pages=it;if(pages>0)drawPage() else status.text="PDF vuoto"}.onFailure{status.text=it.message?:"PDF non disponibile"}
                }
            }
        }
    }
    private fun mediaViewer(e:Entry){
        val token=accessToken ?: return
        val email=accountLabel
        val body=col().apply{gravity=Gravity.CENTER}
        val status=txt("Caricamento…",16f,false,muted).apply{gravity=Gravity.CENTER}
        val video=VideoView(this)
        if(e.mime.startsWith("video/"))body.addView(video,LinearLayout.LayoutParams(-1,0,1f))
        body.addView(status,LinearLayout.LayoutParams(-1,dp(48)))
        val controls=row().apply{gravity=Gravity.CENTER}
        body.addView(controls)
        val d=previewDialog(e,body)
        var audio:android.media.MediaPlayer?=null
        var temp:java.io.File?=null
        d.setOnDismissListener{video.stopPlayback();audio?.release();audio=null;temp?.delete()}
        Thread{
            val result=runCatching{previewFile(token,e,200L*1024*1024)}
            runOnUiThread{
                if(!d.isShowing || email!=accountLabel){result.getOrNull()?.delete();return@runOnUiThread}
                result.onFailure{status.text=it.message?:"Riproduzione non disponibile"}.onSuccess{file->
                    temp=file
                    if(e.mime.startsWith("video/")){
                        val controller=MediaController(this)
                        controller.setAnchorView(video);video.setMediaController(controller)
                        video.setOnPreparedListener{status.text="";video.start()}
                        video.setOnErrorListener{_,_,_->status.text="Formato video non supportato";true}
                        video.setVideoPath(file.absolutePath)
                    }else{
                        val player=android.media.MediaPlayer();audio=player
                        runCatching{
                            player.setDataSource(file.absolutePath)
                            player.setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build())
                            player.setOnPreparedListener{p->
                                status.text="Pronto"
                                val play=iconButton(R.drawable.ic_play,"Riproduci"){}
                                fun showState(){
                                    play.setImageResource(if(p.isPlaying)R.drawable.ic_pause else R.drawable.ic_play)
                                    play.contentDescription=if(p.isPlaying)"Pausa" else "Riproduci"
                                }
                                play.setOnClickListener{if(p.isPlaying)p.pause() else p.start();showState()}
                                p.setOnCompletionListener{showState()}
                                controls.addView(button("−10 s"){p.seekTo((p.currentPosition-10000).coerceAtLeast(0))})
                                controls.addView(play,LinearLayout.LayoutParams(dp(56),dp(56)))
                                controls.addView(button("+10 s"){p.seekTo((p.currentPosition+10000).coerceAtMost(p.duration))})
                            }
                            player.setOnErrorListener{_,_,_->status.text="Formato audio non supportato";true}
                            player.prepareAsync()
                        }.onFailure{status.text="Riproduzione non disponibile"}
                    }
                }
            }
        }.start()
    }
    private fun sheet(title:String,options:List<String>,callback:(Int)->Unit){
        val d=android.app.Dialog(this);val p=panel();p.addView(txt("━━━━",16f,false,muted).apply{gravity=Gravity.CENTER});p.addView(txt(title,21f,true).apply{setPadding(dp(12),dp(12),0,dp(12))})
        options.forEachIndexed{i,s->
            if(title=="Nuovo"){
                p.addView(row().apply{
                    setPadding(dp(8),0,dp(8),0)
                    addView(navIcon(listOf(R.drawable.ic_new_folder,R.drawable.ic_upload,R.drawable.ic_scan)[i],ink),LinearLayout.LayoutParams(dp(44),dp(48)))
                    addView(txt(s,18f,true),LinearLayout.LayoutParams(0,dp(48),1f))
                    setOnClickListener{d.dismiss();callback(i)}
                })
            }else p.addView(button(s){d.dismiss();callback(i)}.apply{gravity=Gravity.START;setTextColor(if(s=="Elimina")0xffe34a50.toInt() else ink)})
        }
        p.background=shape(if(dark)0xe6333333.toInt() else 0xe6e6e6e6.toInt(),32)
        p.clipToOutline=true
        val wrapper=FrameLayout(this).apply{setBackgroundColor(Color.TRANSPARENT)}
        val margin=if(title=="Nuovo")16 else 12
        wrapper.addView(p,FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM).apply{setMargins(dp(margin),0,dp(margin),dp(8))})
        d.setContentView(wrapper)
        d.setCanceledOnTouchOutside(true)
        d.window?.apply{
            setBackgroundDrawableResource(android.R.color.transparent)
            clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0f)
            setGravity(Gravity.BOTTOM)
            androidx.core.view.WindowCompat.setDecorFitsSystemWindows(this,true)
            navigationBarColor=Color.TRANSPARENT
            if(android.os.Build.VERSION.SDK_INT>=29)isNavigationBarContrastEnforced=false
        }
        d.show()
        d.window?.apply{
            setLayout(-1,-2)
            setBackgroundDrawableResource(android.R.color.transparent)
            clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            decorView.setBackgroundColor(Color.TRANSPARENT)
        }
    }

    private fun fileMenu(e:Entry)=sheet(e.name,listOf("Condividi","Gestisci accesso",if(e.starred)"Rimuovi da Speciali" else "Aggiungi a Speciali","Rendi disponibile offline","Rinomina","Sposta","Copia","Elimina")){i->if(e.id==null){unavailable()}else when(i){0->shareEntries(listOf(e));1->manageAccess(listOf(e));2->setStarred(listOf(e),!e.starred);3->makeOffline(listOf(e));4->renameEntry(listOf(e));5->chooseDestination(listOf(e),false);6->chooseDestination(listOf(e),true);7->confirmOperation("Cestino","Spostare "+e.name+" nel cestino?"){setTrashed(listOf(e),true)};else->unavailable()}}
    private fun entry(e:Entry,compact:Boolean=false):LinearLayout{
        val r=if(compact)col() else row();r.setPadding(dp(8),dp(10),dp(8),dp(10));r.addView(fileIcon(e))
        val t=col().apply{setPadding(dp(12),0,0,0);addView(txt(e.name,15f,true));addView(txt(e.detail,13f,false,muted))}
        r.addView(t,if(compact)LinearLayout.LayoutParams(-1,-2) else LinearLayout.LayoutParams(0,-2,1f));if(selecting)r.addView(selectionMark(e),LinearLayout.LayoutParams(dp(28),dp(28)));r.setOnClickListener{tapEntry(e)};r.setOnLongClickListener{toggleSelection(e);true};return r
    }
    private fun empty(body:LinearLayout){val p=panel();p.addView(txt(accountLabel?:sessionPrefs.getString("account_email",null)?.let{if(connecting)"Connessione in corso…" else "$it · Da ricollegare"}?:"Nessun account collegato",19f,true));p.addView(txt(if(accountLabel==null)"Accedi a Nextcloud per visualizzare i tuoi file." else "Account collegato.",14f,false,muted));p.addView(button(if(accountLabel==null)"Collega account Nextcloud" else "Gestisci account Nextcloud"){accountAction()});body.addView(p)}
    private class EntryHolder(val frame:LinearLayout):RecyclerView.ViewHolder(frame)
    private fun files(body:LinearLayout,items:List<Entry>){
        val filtered=if(globalSearch)items else items.filter{it.name.contains(query,true)}
        val sorted=when(sortMode){
            1->filtered.sortedWith(compareBy<Entry>{it.kind}.thenBy{it.name.lowercase()})
            2->filtered.sortedBy{e->if(e.size!=null)return@sortedBy e.size/1024.0;val n=e.detail.substringBefore(" ").replace(',','.').toDoubleOrNull()?:0.0;when{e.detail.endsWith("GB")->n*1048576;e.detail.endsWith("MB")->n*1024;e.detail.endsWith("KB")->n;else->0.0}}
            3->filtered.sortedBy{it.modified?:0L}
            else->filtered.sortedBy{it.name.lowercase()}
        }
        val ordered=if(ascending)sorted else sorted.reversed()
        val list=ordered.sortedBy{if(it.kind=="folder")0 else 1};visibleEntries=list
        val recycler=RecyclerView(this).apply {
            layoutManager=if(grid) GridLayoutManager(this@MainActivity,4) else LinearLayoutManager(this@MainActivity)
            isNestedScrollingEnabled=false
            adapter=object:RecyclerView.Adapter<EntryHolder>() {
                override fun getItemCount()=list.size
                override fun onCreateViewHolder(parent:android.view.ViewGroup,viewType:Int):EntryHolder {
                    val frame=col().apply { layoutParams=RecyclerView.LayoutParams(-1,-2).apply{setMargins(if(grid)dp(4) else 0,dp(4),if(grid)dp(4) else 0,dp(4))} }
                    return EntryHolder(frame)
                }
                override fun onBindViewHolder(holder:EntryHolder,position:Int) {
                    holder.frame.removeAllViews()
                    holder.frame.addView(if(grid)gridEntry(list[position]) else listEntry(list[position]))
                }
            }
        }
        body.addView(recycler,LinearLayout.LayoutParams(-1,-2))

    }
    private fun navIcon(res:Int,tint:Int)=androidx.appcompat.widget.AppCompatImageView(this).apply{
        setImageResource(res)
        imageTintList=android.content.res.ColorStateList.valueOf(tint)
        scaleType=ImageView.ScaleType.FIT_CENTER
        setPadding(dp(9),dp(9),dp(9),dp(9))
    }
    private fun iconButton(res:Int,description:String,run:()->Unit)=navIcon(res,accent).apply{
        setPadding(dp(12),dp(12),dp(12),dp(12));contentDescription=description;isFocusable=true;setOnClickListener{run()}
    }
    private fun iconRow(res:Int,label:String,run:()->Unit)=row().apply{
        addView(navIcon(res,ink).apply{setPadding(0,dp(12),dp(12),dp(12))},LinearLayout.LayoutParams(dp(36),dp(48)))
        addView(txt(label,16f,true),LinearLayout.LayoutParams(0,-2,1f))
        isFocusable=true;setOnClickListener{run()}
    }
    private fun pathArrow()=navIcon(R.drawable.ic_chevron_right,accent).apply{setPadding(0,0,0,0)}
    private fun glyph(res:Int,size:Int,tint:Int)=androidx.appcompat.content.res.AppCompatResources.getDrawable(this,res)!!.mutate().apply{
        setTint(tint);setBounds(0,0,dp(size),dp(size))
    }
    // Icona One UI dentro un testo; description è ciò che legge TalkBack.
    private fun android.text.SpannableStringBuilder.icon(res:Int,size:Int,tint:Int,description:String)=append(description,
        android.text.style.ImageSpan(glyph(res,size,tint),android.text.style.ImageSpan.ALIGN_CENTER),android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    private fun iconPath(names:List<String>):CharSequence=android.text.SpannableStringBuilder().apply{
        names.forEachIndexed{i,name->if(i>0){append(" ");icon(R.drawable.ic_chevron_right,14,ink,">");append(" ")};append(name)}
    }
    private fun sortLabel(label:String,up:Boolean,tint:Int):CharSequence=android.text.SpannableStringBuilder(label+" ").apply{
        icon(if(up)R.drawable.ic_arrow_up else R.drawable.ic_arrow_down,16,tint,if(up)"crescente" else "decrescente")
    }
    private var settingsOpen=false
    override fun onBackPressed(){if(selecting){cancelSelection()}else if(settingsOpen){settingsOpen=false;render()}else if(globalSearch){switch(3)}else if(folders.isNotEmpty()){folders.removeAt(folders.lastIndex);if(folders.isEmpty())tab=folderOrigin;query="";loadRootFiles();render()}else super.onBackPressed()}
    private fun scrollingHeader(scroll:ScrollView,content:LinearLayout,label:String,icon:Int,description:String,expanded:Float,action:()->Unit){
        val header=FrameLayout(this)
        content.addView(header,LinearLayout.LayoutParams(-1,dp(192)))
        val nav=navIcon(icon,ink).apply{contentDescription=description;setOnClickListener{action()}}
        header.addView(nav,FrameLayout.LayoutParams(dp(48),dp(56)).apply{leftMargin=dp(16);topMargin=dp(136)})
        val title=txt(label,expanded,true).apply{gravity=Gravity.CENTER_VERTICAL;setSingleLine(true);pivotX=0f;pivotY=0f}
        header.addView(title,FrameLayout.LayoutParams(-2,dp(56)))
        fun position(y:Int){
            val t=(y.toFloat()/dp(136)).coerceIn(0f,1f)
            val compact=24f
            title.textSize=expanded+(compact-expanded)*t
            val textWidth=title.paint.measureText(label)
            val startX=((header.width-textWidth)/2f).coerceAtLeast(dp(8).toFloat())
            title.translationX=startX+(dp(64)-startX)*t
            title.translationY=dp(40)+(dp(136)-dp(40))*t
        }
        header.addOnLayoutChangeListener{_,_,_,_,_,_,_,_,_->position(scroll.scrollY)}
        scroll.setOnScrollChangeListener{_,_,y,_,_->position(y)}
    }
    private fun settings(){
        settingsOpen=true
        val prefs=getSharedPreferences("drive_settings",MODE_PRIVATE)
        val modes=arrayOf("Solo Wi-Fi","Solo dati mobili","Wi-Fi e dati mobili")
        val root=col().apply{setBackgroundColor(if(dark)Color.BLACK else 0xfff5f5f5.toInt())}
        root.setOnApplyWindowInsetsListener{v,i->val bars=i.getInsets(WindowInsets.Type.systemBars());v.setPadding(bars.left,bars.top,bars.right,bars.bottom);i}
        val scroll=ScrollView(this).apply{isFillViewport=true}
        val content=col()
        scrollingHeader(scroll,content,"Impostazioni Nextcloud",R.drawable.ic_nav_back,"Indietro",36f){settingsOpen=false;render()}
        val body=col().apply{setPadding(dp(12),dp(16),dp(12),dp(24))}
        content.addView(body)
        val spacer=View(this)
        content.addView(spacer,LinearLayout.LayoutParams(-1,0))
        scroll.addView(content)
        root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        scroll.addOnLayoutChangeListener{_,_,_,_,_,_,_,_,_->
            val minimumScroll=dp(136)
            val naturalHeight=content.height-spacer.height
            val extra=(scroll.height+minimumScroll-naturalHeight).coerceAtLeast(0)
            if(spacer.layoutParams.height!=extra)spacer.layoutParams=LinearLayout.LayoutParams(-1,extra)
        }
        fun heading(label:String){body.addView(txt(label,16f,true,muted).apply{setPadding(dp(20),dp(20),0,dp(10))})}
        fun group()=col().apply{background=shape(if(dark)0xff191919.toInt() else Color.WHITE,28);setPadding(dp(20),0,dp(20),0)}
        fun line(p:LinearLayout){p.addView(View(this).apply{setBackgroundColor(if(dark)0xff383838.toInt() else 0xffdddddd.toInt())},LinearLayout.LayoutParams(-1,dp(1)))}
        fun item(p:LinearLayout,label:String,detail:String?=null,action:()->Unit){
            p.addView(col().apply{setPadding(0,dp(18),0,dp(18));addView(txt(label,20f));if(detail!=null)addView(txt(detail,15f,false,accent));setOnClickListener{action()}})
        }
        heading("Sincronizza")
        val sync=group()
        item(sync,"Account Nextcloud",accountLabel?:"Nessun account collegato"){accountAction()}
        line(sync)
        item(sync,"Sincronizza usando",modes[prefs.getInt("sync_network",0).coerceIn(0,2)]){
            AlertDialog.Builder(this).setTitle("Sincronizza usando").setSingleChoiceItems(modes,prefs.getInt("sync_network",0)){d,i->prefs.edit().putInt("sync_network",i).apply();OfflineStore.cancel(this);OfflineStore.schedule(this);d.dismiss();settings()}.setNegativeButton("Annulla",null).show()
        }
        line(sync)
        item(sync,"Sincronizzazione automatica",if(prefs.getBoolean("offline_auto",true))"Attiva · circa ogni ora" else "Disattivata"){
            prefs.edit().putBoolean("offline_auto",!prefs.getBoolean("offline_auto",true)).apply()
            OfflineStore.schedule(this);settings()
        }
        line(sync)
        item(sync,"Sincronizza ora","Aggiorna le copie offline"){syncOfflineNow()}
        body.addView(sync)
        heading("Archiviazione locale")
        val local=group()
        val offlineUsed=offlineAccount()?.let{OfflineStore.usedBytes(this,it)} ?: 0L
        item(local,"Limite archiviazione offline",OfflineStore.limitLabel(this)+" · "+formatSize(OfflineStore.freeBytes(this))+" liberi sul dispositivo"){
            val choices=OfflineStore.limitOptions.map{if(it==0)"Illimitato (spazio disponibile)" else "$it GB"}.toTypedArray()
            val current=OfflineStore.limitOptions.indexOf(OfflineStore.limitGb(this))
            AlertDialog.Builder(this).setTitle("Limite archiviazione offline")
                .setSingleChoiceItems(choices,current){dialog,index->
                    val gb=OfflineStore.limitOptions[index]
                    OfflineStore.setLimit(this,gb)
                    dialog.dismiss()
                    if(gb!=0 && offlineUsed>gb*1024L*1024*1024){
                        operationMessage("Archiviazione offline","Lo spazio già occupato supera il nuovo limite. I file esistenti vengono conservati; i nuovi salvataggi sono limitati finché non liberi spazio o aumenti il limite.")
                    }
                    settings()
                }.setNegativeButton("Annulla",null).show()
        }
        line(local)
        item(local,"Riserva spazio dispositivo","Almeno 2 GB liberi · protezione automatica"){operationMessage("Riserva spazio","Drive controlla lo spazio libero prima e durante i salvataggi offline. Anche con il limite illimitato, la sincronizzazione si interrompe se lo spazio residuo scende sotto 2 GB.")}
        line(local)
        item(local,"File e cartelle offline",offlineItems().size.toString()+" elementi · "+formatSize(offlineUsed)+" / "+OfflineStore.limitLabel(this)){showOffline()}
        line(local)
        item(local,"Modifiche offline", (offlineAccount()?.let{OfflineStore.pending(this,it).size} ?: 0).toString()+" in attesa · sincronizzazione bidirezionale"){showOffline()}
        line(local)
        item(local,"Rimuovi copie offline","Non elimina gli originali su Nextcloud"){clearOffline()}
        line(local)
        item(local,"Svuota cache anteprime",formatSize(thumbnailDisk().listFiles()?.sumOf{it.length()} ?: 0L)){
            confirmOperation("Svuota cache","Eliminare le miniature memorizzate? I file offline saranno conservati."){
                thumbnails.evictAll();thumbnailDisk().deleteRecursively();settings()
            }
        }
        line(local)
        item(local,"Svuota cache elenco file","Il prossimo avvio richiederà un nuovo caricamento"){
            confirmOperation("Svuota cache elenco","Rimuovere gli elenchi salvati? Le copie offline e gli originali resteranno intatti."){
                listingPrefs.edit().clear().apply()
                listingCached=false
                settings()
            }
        }
        body.addView(local)
        heading("Informazioni")
        val info=group()
        item(info,"Informazioni su Drive"){val version=packageManager.getPackageInfo(packageName,0);AlertDialog.Builder(this).setTitle("Nextcloud").setMessage("Versione "+version.versionName+" · Build "+version.longVersionCode).setPositiveButton("OK",null).show()}
        line(info)
        item(info,"Privacy","Dati e autorizzazioni"){
            operationMessage("Privacy","Drive si collega al server Nextcloud che indichi tu, con nome utente e password o password app, per visualizzare e gestire file, cartelle e condivisioni. Le credenziali, gli elenchi, le miniature e le copie offline sono conservati nello spazio privato dell'app; usa una password app revocabile dal tuo Nextcloud. Le modifiche in attesa vengono sincronizzate con il server secondo le preferenze di rete; in caso di conflitto viene creata una copia separata. La scansione usa Google Play Services. Quando scegli un'app esterna, questa riceve solo il file o link condiviso. Drive non invia file a un proprio server. Puoi cancellare cache e copie locali oppure scollegare l'account dalle impostazioni. Le copie esportate verso altre app restano sotto il controllo di tali app.")
        }
        body.addView(info)
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window,false)
        setContentView(root)
        root.requestApplyInsets()
    }
    private fun menuSeparator():View=object:View(this){
        private val pen=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply{
            color=if(dark)0x66ffffff else 0x66000000
        }
        override fun onDraw(canvas:android.graphics.Canvas){
            super.onDraw(canvas)
            val radius=resources.displayMetrics.density*0.7f
            val step=resources.displayMetrics.density*4f
            var x=dp(8).toFloat()
            while(x<=width-dp(8)){canvas.drawCircle(x,height/2f,radius,pen);x+=step}
        }
    }
    private fun sideMenu(){
        val panelId=View.generateViewId()
        val d=object:android.app.Dialog(this){
            var closing=false
            override fun dismiss(){
                if(closing)return
                val panel=findViewById<View>(panelId)
                if(panel==null){super.dismiss();return}
                closing=true
                panel.animate().translationX(-panel.width.toFloat()).setDuration(220).withEndAction{super.dismiss()}.start()
            }
        }
        val p=col().apply{
            id=panelId
            background=shape(if(dark)0xe6333333.toInt() else 0xe6e6e6e6.toInt(),24)
            clipToOutline=true
            setPadding(dp(16),dp(16),dp(16),dp(24))
        }
        val header=row().apply{gravity=Gravity.END}
        header.addView(navIcon(R.drawable.ic_nav_settings,muted).apply{contentDescription="Impostazioni";setOnClickListener{d.dismiss();settings()}},LinearLayout.LayoutParams(dp(48),dp(48)))
        p.addView(header)
        p.addView(menuSeparator(),LinearLayout.LayoutParams(-1,dp(16)))
        val entries=listOf(Triple(0,R.drawable.ic_nav_home,"Home"),Triple(3,R.drawable.ic_nav_folder,"I miei file"),Triple(1,R.drawable.ic_nav_star,"Speciali"),Triple(2,R.drawable.ic_nav_share,"Condivisi"),Triple(4,R.drawable.ic_nav_trash,"Cestino"))
        entries.forEach{(id,icon,label)->
            val item=row().apply{
                setPadding(dp(14),0,dp(12),0)
                if(id==tab)background=shape(if(dark)0xcc505050.toInt() else 0xccd5d5d5.toInt(),12)
                addView(navIcon(icon,ink),LinearLayout.LayoutParams(dp(42),dp(56)))
                addView(txt(label,19f,id==tab,ink),LinearLayout.LayoutParams(0,dp(56),1f))
                setOnClickListener{d.dismiss();switch(id)}
            }
            p.addView(item)
        }
        p.addView(row().apply{
            setPadding(dp(14),0,dp(12),0)
            addView(navIcon(R.drawable.ic_nav_offline,ink),LinearLayout.LayoutParams(dp(42),dp(56)))
            addView(txt("Disponibili offline",19f),LinearLayout.LayoutParams(0,dp(56),1f))
            setOnClickListener{d.dismiss();showOffline()}
        })
        p.addView(menuSeparator(),LinearLayout.LayoutParams(-1,dp(16)))
        val bars=windowManager.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        p.setPadding(dp(16),bars.top+dp(8),dp(16),dp(16))
        val wrapper=FrameLayout(this)
        wrapper.addView(p,FrameLayout.LayoutParams(-1,-1).apply{bottomMargin=bars.bottom+dp(12)})
        d.setContentView(wrapper)
        d.window?.apply{
            setBackgroundDrawableResource(android.R.color.transparent)
            addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.10f)
            setGravity(Gravity.LEFT or Gravity.TOP)
            androidx.core.view.WindowCompat.setDecorFitsSystemWindows(this,false)
            addFlags(android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN)
            statusBarColor=Color.TRANSPARENT
            navigationBarColor=Color.TRANSPARENT
            attributes=attributes.apply{x=0;y=0;layoutInDisplayCutoutMode=android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS}
            setWindowAnimations(0)
        }
        d.show()
        p.translationX=-resources.displayMetrics.widthPixels.toFloat()*0.84f
        p.animate().translationX(0f).setDuration(240).start()
        val bounds=windowManager.currentWindowMetrics.bounds
        d.window?.setLayout((resources.displayMetrics.widthPixels*0.84f).toInt(),bounds.height())
    }
    private fun navigateBreadcrumb(depth:Int){
        selecting=false;selected.clear();globalSearch=false;query="";tab=3;folderOrigin=3
        while(folders.size>depth)folders.removeAt(folders.lastIndex)
        loadRootFiles()
        render()
    }
    private fun breadcrumb():View=HorizontalScrollView(this).apply{
        background=shape(if(dark)0xff403c59.toInt() else 0xffe5dcfa.toInt(),100)
        clipToOutline=true;isHorizontalScrollBarEnabled=false;isFillViewport=true
        val path=row().apply{
            setPadding(dp(8),0,dp(8),0)
            addView(navIcon(R.drawable.ic_nav_home,accent).apply{
                contentDescription="Torna a I miei file";setOnClickListener{navigateBreadcrumb(0)}
            },LinearLayout.LayoutParams(dp(42),dp(48)))
            addView(button("I miei file"){navigateBreadcrumb(0)}.apply{setPadding(dp(4),0,dp(8),0)},LinearLayout.LayoutParams(-2,dp(48)))
            if(globalSearch){
                addView(pathArrow(),LinearLayout.LayoutParams(dp(16),dp(48)))
                addView(txt("Ricerca: $query",14f,true,accent).apply{setPadding(dp(10),0,dp(10),0)},LinearLayout.LayoutParams(-2,dp(48)))
            }else folders.forEachIndexed{i,e->
                addView(pathArrow(),LinearLayout.LayoutParams(dp(16),dp(48)))
                addView(button(e.name){navigateBreadcrumb(i+1)}.apply{
                    setSingleLine(true);maxWidth=dp(240);ellipsize=android.text.TextUtils.TruncateAt.MIDDLE
                    setPadding(dp(10),0,dp(10),0)
                },LinearLayout.LayoutParams(-2,dp(48)))
            }
        }
        addView(path,FrameLayout.LayoutParams(-2,dp(48)))
        post{fullScroll(View.FOCUS_RIGHT)}
    }
    private var refreshScroll:ScrollView?=null
    private var pullX=0f
    private var pullY=0f
    private var pullEligible=false
    private var swipeEligible=false
    private var gestureDownTime=0L
    private fun insideHorizontalScroll(view:View?,rawX:Int,rawY:Int):Boolean{
        if(view==null || view.visibility!=View.VISIBLE)return false
        val bounds=android.graphics.Rect()
        if(view is HorizontalScrollView && view.getGlobalVisibleRect(bounds) && bounds.contains(rawX,rawY))return true
        if(view is android.view.ViewGroup)for(i in 0 until view.childCount)if(insideHorizontalScroll(view.getChildAt(i),rawX,rawY))return true
        return false
    }
    override fun dispatchTouchEvent(event:android.view.MotionEvent):Boolean{
        when(event.actionMasked){
            android.view.MotionEvent.ACTION_DOWN->{
                pullX=event.x;pullY=event.y;gestureDownTime=event.eventTime
                val view=refreshScroll
                val bounds=android.graphics.Rect()
                val inContent=view!=null && view.getGlobalVisibleRect(bounds) &&
                    bounds.contains(event.rawX.toInt(),event.rawY.toInt()) &&
                    event.rawY<bounds.bottom-dp(130)
                pullEligible=!settingsOpen && !selecting && !operationBusy && !filesLoading && accessToken!=null &&
                    inContent && view?.scrollY==0
                // Swipe orizzontale tra sezioni principali: niente selezione,
                // cartella aperta, ricerca, bordi (gesture di sistema) o
                // aree che scorrono già in orizzontale (Recenti, breadcrumb).
                swipeEligible=!settingsOpen && !selecting && !operationBusy &&
                    folders.isEmpty() && !globalSearch && inContent &&
                    event.rawX>bounds.left+dp(24) && event.rawX<bounds.right-dp(24) &&
                    !insideHorizontalScroll(view,event.rawX.toInt(),event.rawY.toInt())
            }
            android.view.MotionEvent.ACTION_POINTER_DOWN,android.view.MotionEvent.ACTION_CANCEL->{pullEligible=false;swipeEligible=false}
            android.view.MotionEvent.ACTION_UP->{
                val dy=event.y-pullY
                val dx=event.x-pullX
                val adx=kotlin.math.abs(dx)
                val ady=kotlin.math.abs(dy)
                val quick=event.eventTime-gestureDownTime<600
                val pullTrigger=pullEligible && dy>dp(90) && dy>adx*1.6f && refreshScroll?.scrollY==0
                val swipeOrder=listOf(0,3,1,2,4)
                val swipeIndex=swipeOrder.indexOf(tab)+(if(dx<0)1 else -1)
                val target=swipeOrder.getOrElse(swipeIndex){-1}
                val swipeTrigger=swipeEligible && quick && !selecting && adx>dp(90) && adx>ady*1.6f && target in tabs.indices
                pullEligible=false;swipeEligible=false
                if(pullTrigger || swipeTrigger){
                    val cancel=android.view.MotionEvent.obtain(event)
                    cancel.action=android.view.MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(cancel);cancel.recycle()
                    if(swipeTrigger)switch(target) else refreshFromGesture()
                    return true
                }
            }
        }
        return super.dispatchTouchEvent(event)
    }
    private fun refreshFromGesture(){
        if(accessToken==null || filesLoading || selecting || operationBusy || settingsOpen)return
        Toast.makeText(this,"Aggiornamento…",Toast.LENGTH_SHORT).show()
        loadRootFiles();render()
    }
    private fun render(){
        settingsOpen=false
        countLabels.clear()
        window.statusBarColor=bg;window.navigationBarColor=bg
        window.decorView.systemUiVisibility=if(dark)0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val root=FrameLayout(this).apply{setBackgroundColor(bg);isFocusableInTouchMode=true;requestFocus()}
        root.setOnApplyWindowInsetsListener{v,i->val bars=i.getInsets(WindowInsets.Type.systemBars());v.setPadding(bars.left,bars.top,bars.right,bars.bottom);i}
        val pageTitle=if(globalSearch)"Ricerca" else if(tab==0)"Drive" else if(tab==3)folders.lastOrNull()?.name ?: "I miei file" else tabs[tab]
        val scroll=ScrollView(this).apply{isFillViewport=true}
        refreshScroll=scroll
        val content=col()
        if(selecting){content.addView(row().apply{setPadding(dp(16),dp(12),dp(16),dp(12));addView(col().apply{gravity=Gravity.CENTER;addView(selectionCircle(visibleEntries.isNotEmpty() && selected.containsAll(visibleEntries)),LinearLayout.LayoutParams(dp(28),dp(28)));addView(txt("Tutto",12f));setOnClickListener{if(selected.containsAll(visibleEntries))selected.clear() else selected.addAll(visibleEntries);render()}},LinearLayout.LayoutParams(dp(56),dp(60)));addView(txt(if(selected.size==1)"1 selezionato" else "${selected.size} selezionati",23f,true),LinearLayout.LayoutParams(0,-2,1f));addView(button("Annulla"){cancelSelection()})})}else scrollingHeader(scroll,content,pageTitle,if(folders.isEmpty())R.drawable.ic_nav_menu else R.drawable.ic_nav_back,if(folders.isEmpty())"Apri menu" else "Indietro",42f){if(folders.isEmpty())sideMenu() else onBackPressed()}
        val body=col().apply{setPadding(dp(16),0,dp(16),dp(16))}
        content.addView(body)
        val spacer=View(this)
        content.addView(spacer,LinearLayout.LayoutParams(-1,0))
        scroll.addView(content)
        root.addView(scroll,FrameLayout.LayoutParams(-1,-1))
        scroll.addOnLayoutChangeListener{_,_,_,_,_,_,_,_,_->
            val minimumScroll=dp(136)
            val naturalHeight=content.height-spacer.height
            val extra=(scroll.height+minimumScroll-naturalHeight).coerceAtLeast(dp(148))
            if(spacer.layoutParams.height!=extra)spacer.layoutParams=LinearLayout.LayoutParams(-1,extra)
        }
        if(tab==0)visibleEntries=realEntries
        if(tab==0){
            section(body,"Recenti")
            if(accountLabel!=null || offlineAccount()!=null){if(realEntries.isEmpty())realFiles(body)else{listingStatus(body);val h=HorizontalScrollView(this);val r=row();realEntries.forEach{e->r.addView(entry(e,true).apply{background=shape(card,20)},LinearLayout.LayoutParams(dp(150),dp(168)).apply{setMargins(0,0,dp(8),0)})};h.addView(r);body.addView(h)}}else empty(body)
            section(body,"Accesso rapido");val quick=row();val quickColors=listOf(0xfff2b25c.toInt(),0xfff06a8a.toInt(),0xff9a8cff.toInt(),0xff4fd1b5.toInt());listOf("I miei file","Speciali","Condivisi","Cestino").forEachIndexed{i,s->quick.addView(col().apply{gravity=Gravity.CENTER;background=shape(card,22);setPadding(0,dp(14),0,dp(12));addView(navIcon(listOf(R.drawable.ic_nav_folder,R.drawable.ic_nav_star,R.drawable.ic_nav_share,R.drawable.ic_nav_trash)[i],quickColors[i]).apply{background=shape(if(dark)0xff524437.toInt() else 0xfff3e9dd.toInt(),28);setPadding(dp(13),dp(13),dp(13),dp(13))},LinearLayout.LayoutParams(dp(56),dp(56)));addView(txt(s,13f,true).apply{gravity=Gravity.CENTER;setPadding(0,dp(8),0,0)});setOnClickListener{when(i){0->switch(3);1->switch(1);2->switch(2);else->switch(4)}}},LinearLayout.LayoutParams(0,-2,1f).apply{setMargins(dp(3),0,dp(3),0)})};body.addView(quick)
            section(body,"Archiviazione");val p=panel();p.addView(txt(quotaText,15f,true));p.addView(ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{max=100;progress=quotaPercent;progressTintList=android.content.res.ColorStateList.valueOf(accent)});body.addView(p)
        }else{
            val controls=row()
            controls.addView(txt("",14f,false,muted).apply{
                text=sortLabel(sortLabels[sortMode],ascending,muted)
                contentDescription="Ordina per "+sortLabels[sortMode]+(if(ascending)", crescente" else ", decrescente")
                setPadding(dp(8),dp(12),0,dp(12))
                setOnClickListener{
                    val choices=sortLabels.flatMap{listOf(sortLabel(it,true,ink),sortLabel(it,false,ink))}.toTypedArray<CharSequence>()
                    AlertDialog.Builder(this@MainActivity).setTitle("Ordina per").setSingleChoiceItems(choices,sortMode*2+(if(ascending)0 else 1)){d,i->sortMode=i/2;ascending=i%2==0;d.dismiss();render()}.setNegativeButton("Annulla",null).show()
                }
            },LinearLayout.LayoutParams(0,-2,1f))
            controls.addView(navIcon(if(grid)R.drawable.ic_view_list else R.drawable.ic_view_grid,ink).apply{setPadding(dp(15),dp(15),dp(15),dp(15));contentDescription=if(grid)"Visualizza elenco" else "Visualizza griglia";setOnClickListener{grid=!grid;render()}},LinearLayout.LayoutParams(dp(48),dp(48)))
            if(tab==3)body.addView(breadcrumb(),LinearLayout.LayoutParams(-1,dp(48)).apply{bottomMargin=dp(4)})
            body.addView(controls)
            if(tab==4 && !selecting && realEntries.isNotEmpty())body.addView(button("Svuota cestino"){emptyTrash()})
            if(accountLabel!=null || offlineAccount()!=null)realFiles(body)else empty(body)
        }
        val fab=navIcon(R.drawable.ic_upload,accent).apply{
            background=shape(if(dark)0xff383838.toInt() else 0xffdddddd.toInt(),22)
            setPadding(dp(10),dp(10),dp(10),dp(10))
            elevation=dp(3).toFloat()
            contentDescription="Carica file"
            setOnClickListener{sheet("Nuovo",listOf("Cartella","Carica file","Scansiona")){i->when(i){0->createFolder();1->startUpload();else->startScan()}}}
        }
        if(!selecting && tab!=4)root.addView(fab,FrameLayout.LayoutParams(dp(44),dp(44),Gravity.BOTTOM or Gravity.RIGHT).apply{rightMargin=dp(20);bottomMargin=dp(92)})
        if(selecting){root.addView(selectionBar(),FrameLayout.LayoutParams(-1,dp(64),Gravity.BOTTOM).apply{setMargins(dp(24),0,dp(24),dp(16))})}else run {
            val search=row().apply{
                gravity=Gravity.CENTER_VERTICAL
                background=shape(if(dark)0xf2313131.toInt() else 0xf2e8e8e8.toInt(),36)
                setPadding(dp(24),0,dp(14),0)
                elevation=dp(2).toFloat()

                addView(navIcon(R.drawable.ic_search,if(dark)0xffc9a689.toInt() else muted).apply{setPadding(dp(4),dp(4),dp(4),dp(4))},LinearLayout.LayoutParams(dp(34),-1))
                addView(AppCompatEditText(this@MainActivity).apply {
                    hint="Cerca";setSingleLine(true);setTextColor(ink);setHintTextColor(muted)
                    textSize=20f;background=null;setPadding(dp(10),0,0,0)
                    imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
                    setOnEditorActionListener { _,action,_ ->
                        if(action==android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH){
                            query=text.toString()
                            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(windowToken,0)
                            tab=3;folders.clear();globalSearch=query.isNotBlank();loadRootFiles();render();true
                        }else false
                    }
                },LinearLayout.LayoutParams(0,-1,1f))
            }
            val searchWidth=(resources.displayMetrics.widthPixels*0.72f).toInt()
            root.addView(search,FrameLayout.LayoutParams(searchWidth,dp(64),Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply{bottomMargin=dp(20)})
        }
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window,false)
        setContentView(root)
        root.requestApplyInsets()
        
    }
}
