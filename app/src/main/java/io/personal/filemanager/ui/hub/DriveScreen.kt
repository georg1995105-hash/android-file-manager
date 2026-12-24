package io.personal.filemanager.ui.hub

import io.personal.filemanager.ui.components.tvFocusOutline

import android.app.Activity
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import io.personal.filemanager.ui.theme.AppColors
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import io.personal.filemanager.BuildConfig
import io.personal.filemanager.core.formatSize
import io.personal.filemanager.data.FileEntry
import io.personal.filemanager.data.drive.*
import io.personal.filemanager.ui.*
import io.personal.filemanager.ui.components.ScreenTopBar
import kotlinx.coroutines.*

@Composable
internal fun DriveScreen(shared:List<Uri>,onSharedConsumed:()->Unit) {
    val context=LocalContext.current
    val nav=LocalNavigator.current
    val container=appContainer()
    // Keep the previous Google authorization mode when only the UI gains TV support.
    val tv=isStandardTelevisionUi()
    val scope=rememberCoroutineScope()
    val auth=remember{TvDriveAuth(context.applicationContext)}
    val prefs=remember{context.getSharedPreferences("pfm-drive-ui",0)}
    val enabled=BuildConfig.PFM_DRIVE_ENABLED && (!tv || (BuildConfig.PFM_DRIVE_TV_CLIENT_ID.isNotBlank() && BuildConfig.PFM_DRIVE_TV_CLIENT_SECRET.isNotBlank()))
    var token by remember{mutableStateOf<String?>(null)}
    var account by remember{mutableStateOf("")}
    var files by remember{mutableStateOf<List<DriveFile>>(emptyList())}
    var deleteTarget by remember{mutableStateOf<DriveFile?>(null)}
    var busy by remember{mutableStateOf(false)}
    var message by remember{mutableStateOf("")}
    var progress by remember{mutableStateOf<Float?>(null)}
    var code by remember{mutableStateOf<TvCode?>(null)}
    var job by remember{mutableStateOf<Job?>(null)}
    var shareDialog by remember(shared){mutableStateOf(shared.isNotEmpty())}
    fun task(label:String,block:suspend()->Unit) {
        if(busy)return
        busy=true;message=label;progress=null
        job=scope.launch {
            try{block()}catch(e:CancellationException){message="Остановлено";throw e}
            catch(e:Exception){message=e.message?.take(180)?:"Ошибка Google Диска"}
            finally{busy=false;progress=null;code=null}
        }
    }
    suspend fun refresh(t:String) {
        val result=withContext(Dispatchers.IO){val api=DriveApi(t);api.account() to api.list()}
        account=result.first;files=result.second;token=t;message=""
        prefs.edit().putBoolean("connected",true).apply()
    }
    fun report(done:Long,total:Long) { progress=if(total>0)(done.toDouble()/total).toFloat().coerceIn(0f,1f) else 1f;message=formatSize(done)+" / "+formatSize(total) }
    val client=remember{if(!tv && enabled)runCatching{Identity.getAuthorizationClient(context)}.getOrNull() else null}
    val consent=rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()){result->
        if(result.resultCode==Activity.RESULT_OK) {
            runCatching{client?.getAuthorizationResultFromIntent(result.data)?.accessToken}.onSuccess{t->if(t!=null)task("Подключение…"){refresh(t)}}
                .onFailure{message="Не удалось подключить Google Диск"}
        }else message="Подключение отменено"
    }
    fun connectPhone(interactive:Boolean) {
        val c=client ?: run{message="Сервисы Google недоступны";return}
        val request=AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(DRIVE_SCOPE))).build()
        c.authorize(request).addOnSuccessListener { result->
            if(result.hasResolution()) {
                if(interactive) result.pendingIntent?.let{consent.launch(IntentSenderRequest.Builder(it).build())}
                else message="Подключите Google Диск"
            }else result.accessToken?.let{t->task("Подключение…"){refresh(t)}}
        }.addOnFailureListener{message="Google Диск недоступен: "+(it.message?:"ошибка авторизации").take(120)}
    }
    fun connectTv()=task("Подключение…") {
        val grant=withContext(Dispatchers.IO){auth.begin()}
        code=grant;message="Подтвердите доступ на телефоне"
        var interval=grant.interval
        while(android.os.SystemClock.elapsedRealtime()<grant.expires) {
            delay(interval*1000)
            val result=withContext(Dispatchers.IO){auth.poll(grant)}
            when(val error=result.optString("error")) {
                ""->{val t=withContext(Dispatchers.IO){auth.accept(result)};refresh(t);return@task}
                "authorization_pending"->Unit
                "slow_down"->interval+=5
                else->error("Google: $error")
            }
        }
        message="Код истёк. Подключитесь снова."
    }
    suspend fun freshToken():String {
        val t=if(tv) withContext(Dispatchers.IO){auth.refresh()}?:error("Подключите аккаунт")
        else kotlinx.coroutines.suspendCancellableCoroutine<String> { continuation ->
            val c=client
            if(c==null) continuation.resumeWith(Result.failure(IllegalStateException("Сервисы Google недоступны")))
            else c.authorize(AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(DRIVE_SCOPE))).build())
                .addOnSuccessListener { result ->
                    if(continuation.isActive) {
                        val value=result.accessToken
                        if(result.hasResolution() || value==null) continuation.resumeWith(Result.failure(IllegalStateException("Обновите подключение Google Диска")))
                        else continuation.resumeWith(Result.success(value))
                    }
                }.addOnFailureListener { if(continuation.isActive) continuation.resumeWith(Result.failure(it)) }
        }
        val owner=withContext(Dispatchers.IO){DriveApi(t).account()}
        check(account==owner) { "Аккаунт изменился. Подключитесь заново." }
        token=t
        return t
    }
    fun upload(uris:List<Uri>) {
        if(token==null)return
        task("Подготовка…") {
            for(uri in uris.take(100)) {
                val t=freshToken()
                withContext(Dispatchers.IO){DriveApi(t).upload(context,uri,::report)}
            }
            refresh(freshToken());message="Отправлено в Google Диск"
        }
    }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){upload(it)}
    LaunchedEffect(enabled) {
        if(enabled) {
            if(tv)task("Подключение…"){withContext(Dispatchers.IO){auth.refresh()}?.let{refresh(it)}?:run{message=""}}
            else if(prefs.getBoolean("connected",false))connectPhone(false)
        }
    }
    Column(Modifier.fillMaxSize()) {
        ScreenTopBar(title="Личное облако",onBack={nav.back()})
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.fillMaxWidth().background(AppColors.MatteCard, RoundedCornerShape(18.dp))
                .border(1.dp, AppColors.CardBorder, RoundedCornerShape(18.dp)).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Google Диск", style = MaterialTheme.typography.titleLarge)
                Text("Файлы хранятся в вашем аккаунте Google. На других устройствах используйте тот же аккаунт.", color = AppColors.TextSecondary)
            }
            if(!enabled) {
                Text("Google Диск недоступен до регистрации приложения в Google. Используйте передачу по Wi-Fi.")
                Button(onClick={onSharedConsumed();nav.openSection(io.personal.filemanager.core.SectionId.TRANSFER)}){Text("Передача по Wi-Fi")}
            }else if(token==null) {
                if(!busy)Button(onClick={if(tv)connectTv()else connectPhone(true)}){Text("Подключить Google Диск")}
                code?.let{grant->
                    Text("Откройте адрес на телефоне и введите код",style=MaterialTheme.typography.titleMedium)
                    val qr=remember(grant.url){val m=MultiFormatWriter().encode(grant.url,BarcodeFormat.QR_CODE,256,256)
                        Bitmap.createBitmap(IntArray(256*256){i->if(m[i%256,i/256])android.graphics.Color.BLACK else android.graphics.Color.WHITE},256,256,Bitmap.Config.ARGB_8888).asImageBitmap()}
                    Image(qr,"QR входа Google",modifier=Modifier.size(200.dp))
                    Text(grant.url);Text(grant.user,style=MaterialTheme.typography.headlineMedium)
                }
            }else {
                Text(account,style=MaterialTheme.typography.bodyMedium)
                DriveActionGroup {
                    if(!tv)Button(enabled=!busy,onClick={picker.launch(arrayOf("*/*"))}){Text("Отправить файл")}
                    OutlinedButton(enabled=!busy,onClick={if(tv)task("Обновление…"){val t=withContext(Dispatchers.IO){auth.refresh()}?:error("Подключите аккаунт");refresh(t)}else connectPhone(true)}){Text("Обновить")}
                }
                Text("Файлы · ${files.size}",style=MaterialTheme.typography.titleMedium)
                if(files.isEmpty())Text("Здесь будут файлы, отправленные с ваших устройств.")
                files.forEach{file->
                    key(file.id) {
                        Surface(modifier = Modifier.fillMaxWidth().background(AppColors.MatteCard, RoundedCornerShape(16.dp))
                .border(1.dp, AppColors.CardBorder, RoundedCornerShape(16.dp)), shape = RoundedCornerShape(16.dp), color = Color.Transparent) {
                            Column(Modifier.fillMaxWidth().padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                                Text(file.name,maxLines=2,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.titleMedium)
                                Text(formatSize(file.size),style=MaterialTheme.typography.bodySmall)
                                DriveActionGroup {
                                    DriveAction("Скачать",!busy) { task("Скачивание…"){
                                        val t=freshToken()
                                        val f=withContext(Dispatchers.IO){DriveApi(t).download(file,container.transfer.receivedDirectory,::report)}
                                        container.transfer.rescan(f.absolutePath);message="Получено";nav.openFile(FileEntry.from(f))
                                    } }
                                    DriveAction("Удалить",!busy) { deleteTarget=file }
                                }
                            }
                        }
                    }
                }
                TextButton(enabled=!busy,onClick={auth.disconnect();prefs.edit().remove("connected").apply();token=null;account="";files=emptyList();message="Аккаунт отключён на этом устройстве"}){Text("Отключить")}
            }
            if(busy){progress?.let{LinearProgressIndicator(progress={it},modifier=Modifier.fillMaxWidth())}?:LinearProgressIndicator(Modifier.fillMaxWidth())
                TextButton(onClick={job?.cancel()}){Text("Остановить")}}
            if(message.isNotBlank())Text(message)
        }
    }
    deleteTarget?.let { file ->
        AlertDialog(onDismissRequest={deleteTarget=null},title={Text("Удалить из Google Диска?")},
            text={Text("«${file.name}» будет перемещён в корзину Google Диска. Скачанные копии на устройствах останутся.")},
            confirmButton={DriveAction("В корзину",!busy){
                deleteTarget=null
                task("Удаление…"){
                    val current=freshToken()
                    withContext(Dispatchers.IO){DriveApi(current).trash(file)}
                    token=current
                    files=files.filterNot{it.id==file.id}
                    message="Перемещено в корзину Google Диска"
                }
            }},
            dismissButton={DriveAction("Отмена",true){deleteTarget=null}})
    }
    if(shareDialog && shared.isNotEmpty() && token!=null && !busy) AlertDialog(onDismissRequest={shareDialog=false;onSharedConsumed()},
        title={Text("Отправить в Google Диск?")},text={Text("Файлов: ${shared.size}")},
        confirmButton={TextButton(onClick={shareDialog=false;upload(shared);onSharedConsumed()}){Text("Отправить")}},
        dismissButton={TextButton(onClick={shareDialog=false;onSharedConsumed()}){Text("Отмена")}})
}

@Composable
private fun DriveAction(label:String,enabled:Boolean,onClick:()->Unit) {
    var focused by remember { mutableStateOf(false) }
    OutlinedButton(onClick=onClick,enabled=enabled,
        modifier=Modifier.onFocusChanged { focused=it.isFocused }
            .tvFocusOutline(focused, RoundedCornerShape(24.dp), MaterialTheme.colorScheme.primary)) {
        Text(label)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DriveActionGroup(content: @Composable () -> Unit) {
    FlowRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) { content() }
}
