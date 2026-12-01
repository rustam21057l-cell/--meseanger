package com.orel.messenger

import android.os.Bundle
import android.app.DownloadManager
import android.database.Cursor
import android.os.Environment
import android.content.pm.PackageManager
import android.net.Uri
import android.content.Intent
import android.provider.OpenableColumns
import android.content.ContentValues
import android.provider.MediaStore
import android.media.MediaRecorder
import android.media.MediaPlayer
import android.widget.VideoView
import android.widget.MediaController
import coil.compose.AsyncImage
import java.io.File
import android.app.NotificationChannel
import android.app.PendingIntent
import android.app.NotificationManager
import android.os.Build
import androidx.core.app.NotificationCompat
import org.unifiedpush.android.connector.PushService
import org.unifiedpush.android.connector.UnifiedPush
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.PushMessage
import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.runtime.DisposableEffect
import androidx.core.content.ContextCompat
import org.webrtc.IceCandidate
import org.webrtc.VideoTrack
import org.webrtc.SessionDescription
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import kotlinx.coroutines.delay
import java.util.UUID

private const val BASE = "https://soojqhqehcsvlqgchynp.supabase.co"
private const val API_KEY = "sb_publishable_FO37XDPRuW4p-l5nDjQPUw_NfT9n2G3"
private val JSON = "application/json; charset=utf-8".toMediaType()

data class Person(val id:String, val username:String, val displayName:String)
data class Chat(val id:String, val title:String, val isGroup:Boolean=false)
data class Message(val id:String, val sender:String, val body:String, val time:String, val type:String="text", val attachmentPath:String?=null, val attachmentName:String?=null, val attachmentMime:String?=null, val attachmentSize:Long=0, val read:Boolean=false, val reactions:String="", val replyToId:String?=null, val forwardedFromId:String?=null, val editedAt:String?=null)
data class CallSignal(val id:String,val callId:String,val senderId:String,val type:String,val payload:JSONObject)
data class RemoteSection(val title:String, val body:String)
data class RemoteConfig(
    val appName:String = "ОРЁЛ",
    val announcement:String = "",
    val primaryColor:String = "#69B7FF",
    val backgroundColor:String = "#101820",
    val surfaceColor:String = "#17232D",
    val loginTitle:String = "Войти",
    val registerTitle:String = "Создать аккаунт",
    val userSearch:Boolean = true,
    val privateChats:Boolean = true,
    val remoteSections:Boolean = true,
    val sections:List<RemoteSection> = emptyList()
) {
    fun color(value:String, fallback:Int): androidx.compose.ui.graphics.Color =
        try { androidx.compose.ui.graphics.Color(android.graphics.Color.parseColor(value)) }
        catch (_:Exception) { androidx.compose.ui.graphics.Color(fallback) }
}

class Api(context: Context) {
    private val client = OkHttpClient.Builder()
        .callTimeout(25, java.util.concurrent.TimeUnit.SECONDS)
        .build()
    private val securePrefs = EncryptedSharedPreferences.create(
        context,
        "orel_secure_session",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )
    var accessToken: String? = null
    var userId: String? = null
    private fun persistSession(j: JSONObject) {
        accessToken = j.optString("access_token").takeIf { it.isNotBlank() }
        userId = j.optJSONObject("user")?.optString("id")?.takeIf { !it.isNullOrBlank() } ?: userId
        securePrefs.edit()
            .putString("refresh_token", j.optString("refresh_token").takeIf { it.isNotBlank() })
            .putString("user_id", userId)
            .apply()
    }
    fun restoreSession(): Boolean {
        val refresh = securePrefs.getString("refresh_token", null) ?: return false
        userId = securePrefs.getString("user_id", null)
        return try {
            val j = JSONObject(request("/auth/v1/token?grant_type=refresh_token", "POST", JSONObject().put("refresh_token", refresh).toString(), false))
            persistSession(j)
            accessToken != null && userId != null
        } catch (_: Exception) {
            securePrefs.edit().clear().apply()
            accessToken = null; userId = null
            false
        }
    }
    fun signOut() {
        try { request("/auth/v1/logout", "POST", "{}", true) } catch (_: Exception) {}
        securePrefs.edit().clear().apply()
        accessToken = null; userId = null
    }
    private fun request(path:String, method:String="GET", body:String?=null, auth:Boolean=true): String {
        val b = Request.Builder().url(BASE + path).header("apikey", API_KEY).header("Accept","application/json")
        if (auth && accessToken != null) b.header("Authorization","Bearer $accessToken")
        if (body != null) b.header("Content-Type","application/json").method(method, body.toRequestBody(JSON))
        else b.method(method, if(method=="GET") null else ByteArray(0).toRequestBody(null))
        client.newCall(b.build()).execute().use { r ->
            val s = r.body?.string().orEmpty()
            if (!r.isSuccessful) {
                val msg = try { JSONObject(s).optString("msg", JSONObject(s).optString("message", s)) } catch (_:Exception) { s }
                throw IOException(msg.ifBlank { "HTTP ${r.code}" })
            }
            return s
        }
    }
    private val configPrefs = context.getSharedPreferences("orel_remote_config", Context.MODE_PRIVATE)
    private fun parseRemoteConfig(raw:String):RemoteConfig {
        val root = JSONObject(raw)
        val features = root.optJSONObject("features") ?: JSONObject()
        val arr = root.optJSONArray("sections") ?: JSONArray()
        val sections = (0 until arr.length()).mapNotNull { i ->
            val item = arr.optJSONObject(i) ?: return@mapNotNull null
            val title = item.optString("title").trim()
            val body = item.optString("body").trim()
            if (title.isBlank() && body.isBlank()) null else RemoteSection(title, body)
        }.take(20)
        return RemoteConfig(
            appName=root.optString("app_name","ОРЁЛ"),
            announcement=root.optString("announcement",""),
            primaryColor=root.optString("primary_color","#69B7FF"),
            backgroundColor=root.optString("background_color","#101820"),
            surfaceColor=root.optString("surface_color","#17232D"),
            loginTitle=root.optString("login_title","Войти"),
            registerTitle=root.optString("register_title","Создать аккаунт"),
            userSearch=features.optBoolean("user_search",true),
            privateChats=features.optBoolean("private_chats",true),
            remoteSections=features.optBoolean("remote_sections",true),
            sections=sections
        )
    }
    fun loadRemoteConfig():RemoteConfig {
        val cached = configPrefs.getString("json", null)
        return try {
            val response = request("/rest/v1/app_config?select=version,config&key=eq.main&limit=1", "GET", null, false)
            val rows = JSONArray(response)
            if (rows.length() == 0) throw IOException("Удалённые настройки пока не опубликованы")
            val row = rows.getJSONObject(0)
            val raw = row.getJSONObject("config").toString()
            configPrefs.edit().putString("json", raw).putLong("version", row.optLong("version",1)).apply()
            parseRemoteConfig(raw)
        } catch (e:Exception) {
            if (cached != null) parseRemoteConfig(cached) else throw e
        }
    }

    fun checkForUpdate(currentVersion:String):Pair<String,String>? {
        val request = Request.Builder()
            .url("https://api.github.com/repos/rustam21057l-cell/--meseanger/releases/latest")
            .header("Accept","application/vnd.github+json")
            .header("User-Agent","OREL-Android")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val release = JSONObject(response.body?.string().orEmpty())
            val version = release.optString("tag_name").removePrefix("v")
            fun parts(v:String)=Regex("\\d+").findAll(v).map { it.value.toIntOrNull() ?: 0 }.toList()
            val remote=parts(version); val local=parts(currentVersion)
            var newer=false
            for (i in 0 until maxOf(remote.size,local.size)) {
                val a=remote.getOrElse(i){0}; val b=local.getOrElse(i){0}
                if (a>b) { newer=true; break }; if (a<b) break
            }
            if (!newer) return null
            val assets=release.optJSONArray("assets") ?: return null
            for (i in 0 until assets.length()) {
                val asset=assets.getJSONObject(i)
                val name=asset.optString("name")
                val url=asset.optString("browser_download_url")
                if (name.endsWith(".apk",true) && url.startsWith("https://")) return version to url
            }
            return null
        }
    }

    fun register(username:String,password:String,display:String) {
        request("/functions/v1/orel-register","POST", JSONObject().put("username",username).put("password",password).put("display_name",display).toString(),false)
        login(username,password)
    }
    fun login(username:String,password:String) {
        val email = username.trim().lowercase() + "@login.orel.invalid"
        val j = JSONObject(request("/auth/v1/token?grant_type=password","POST",JSONObject().put("email",email).put("password",password).toString(),false))
        persistSession(j)
    }
    fun search(q:String):List<Person> {
        val normalized = q.trim().removePrefix("@").trim()
        if (normalized.isBlank()) return emptyList()
        val enc = java.net.URLEncoder.encode(normalized,"UTF-8").replace("+", "%20")
        val a=JSONArray(request("/rest/v1/profiles?select=id,username,display_name&username=ilike.*$enc*&limit=30"))
        val blocked=JSONArray(request("/rest/v1/user_blocks?select=blocked_id&blocker_id=eq.$userId"))
        val blockedIds=(0 until blocked.length()).map{blocked.getJSONObject(it).getString("blocked_id")}.toSet()
        return (0 until a.length()).map { val x=a.getJSONObject(it); Person(x.getString("id"),x.getString("username"),x.optString("display_name")) }.filter { it.id != userId && it.id !in blockedIds }
    }
    fun openChat(other:String):String = request("/rest/v1/rpc/create_direct_conversation","POST",JSONObject().put("p_other_user_id",other).toString()).let { it.trim().removeSurrounding("\"") }
    fun createGroup(title:String,memberIds:Set<String>):String {
        val ids=JSONArray().apply { memberIds.forEach { put(it) } }
        val rows=JSONArray(request("/rest/v1/rpc/create_group_conversation","POST",JSONObject().put("p_title",title).put("p_member_ids",ids).toString()))
        if(rows.length()==0) throw IOException("Не удалось создать группу")
        return rows.getJSONObject(0).getString("conversation_id")
    }
    fun chats():List<Chat> {
        val uid=userId ?: return emptyList()
        val m=JSONArray(request("/rest/v1/conversation_members?select=conversation_id&user_id=eq.$uid"))
        val ids=(0 until m.length()).map { m.getJSONObject(it).getString("conversation_id") }.distinct()
        if(ids.isEmpty()) return emptyList()
        val filter=ids.joinToString(",","(",")")
        val a=JSONArray(request("/rest/v1/conversations?select=id,title,is_group&id=in.$filter&order=created_at.desc"))
        return (0 until a.length()).map { val x=a.getJSONObject(it); Chat(x.getString("id"),x.optString("title","Чат"),x.optBoolean("is_group",false)) }
    }
    fun messages(chat:String):List<Message> {
        val a=JSONArray(request("/rest/v1/messages?select=id,sender_id,body,created_at,message_type,attachment_path,attachment_name,attachment_mime,attachment_size,reply_to_id,forwarded_from_id,edited_at&conversation_id=eq.$chat&order=created_at.asc&limit=200"))
        return (0 until a.length()).map { val x=a.getJSONObject(it); Message(
            x.getString("id"),x.getString("sender_id"),x.optString("body"),x.optString("created_at"),
            x.optString("message_type","text"),x.optString("attachment_path").takeIf{v->v.isNotBlank()},
            x.optString("attachment_name").takeIf{v->v.isNotBlank()},x.optString("attachment_mime").takeIf{v->v.isNotBlank()},
            x.optLong("attachment_size",0),
            replyToId=x.optString("reply_to_id").takeIf{v->v.isNotBlank() && v!="null"},
            forwardedFromId=x.optString("forwarded_from_id").takeIf{v->v.isNotBlank() && v!="null"},
            editedAt=x.optString("edited_at").takeIf{v->v.isNotBlank() && v!="null"}
        ) }
    }
    fun send(chat:String,body:String,replyTo:String?=null,forwardedFrom:String?=null) {
        val payload=JSONObject().put("conversation_id",chat).put("sender_id",userId).put("body",body)
        if(replyTo!=null) payload.put("reply_to_id",replyTo)
        if(forwardedFrom!=null) payload.put("forwarded_from_id",forwardedFrom)
        request("/rest/v1/messages","POST",payload.toString())
    }
    fun editMessage(messageId:String,body:String) {
        request("/rest/v1/messages?id=eq.$messageId","PATCH",JSONObject().put("body",body).put("edited_at",java.time.Instant.now().toString()).toString())
    }
    fun deleteMessage(messageId:String) {
        val rows=JSONArray(request("/rest/v1/messages?select=attachment_path&id=eq.$messageId"))
        val path=if(rows.length()>0) rows.getJSONObject(0).optString("attachment_path").takeIf{it.isNotBlank()} else null
        if(path!=null) try {
            val safe=path.split("/").joinToString("/"){java.net.URLEncoder.encode(it,"UTF-8").replace("+","%20")}
            request("/storage/v1/object/orel-chat-media/$safe","DELETE")
        } catch (_:Exception) {}
        request("/rest/v1/messages?id=eq.$messageId","DELETE")
    }
    fun toggleReaction(messageId:String,emoji:String) {
        val em=java.net.URLEncoder.encode(emoji,"UTF-8")
        val rows=JSONArray(request("/rest/v1/message_reactions?select=id&message_id=eq.$messageId&user_id=eq.$userId&emoji=eq.$em"))
        if(rows.length()>0) request("/rest/v1/message_reactions?message_id=eq.$messageId&user_id=eq.$userId&emoji=eq.$em","DELETE")
        else request("/rest/v1/message_reactions","POST",JSONObject().put("message_id",messageId).put("user_id",userId).put("emoji",emoji).toString())
    }
    fun reactionSummaries(ids:List<String>):Map<String,String> {
        if(ids.isEmpty()) return emptyMap()
        val filter=ids.joinToString(",","(",")")
        val rows=JSONArray(request("/rest/v1/message_reactions?select=message_id,emoji&message_id=in.$filter"))
        val counts=mutableMapOf<String,MutableMap<String,Int>>()
        for(i in 0 until rows.length()) {
            val row=rows.getJSONObject(i); val id=row.getString("message_id"); val emoji=row.getString("emoji")
            val map=counts.getOrPut(id){mutableMapOf()}; map[emoji]=(map[emoji]?:0)+1
        }
        return counts.mapValues{(_,map)->map.entries.joinToString(" "){it.key+" "+it.value}}
    }
    fun markRead(messageId:String) {
        try { request("/rest/v1/message_reads","POST",JSONObject().put("message_id",messageId).put("user_id",userId).toString()) } catch (_:Exception) {}
    }
    fun readByOthers(ids:List<String>):Set<String> {
        if(ids.isEmpty()) return emptySet()
        val filter=ids.joinToString(",","(",")")
        val rows=JSONArray(request("/rest/v1/message_reads?select=message_id&message_id=in.$filter&user_id=neq.$userId"))
        return (0 until rows.length()).map{rows.getJSONObject(it).getString("message_id")}.toSet()
    }
    fun blockUser(user:String) {
        request("/rest/v1/user_blocks","POST",JSONObject().put("blocker_id",userId).put("blocked_id",user).toString())
    }
    fun unblockUser(user:String) { request("/rest/v1/user_blocks?blocker_id=eq.$userId&blocked_id=eq.$user","DELETE") }
    fun blockedUsers():List<Person> {
        val rows=JSONArray(request("/rest/v1/user_blocks?select=blocked_id&blocker_id=eq.$userId"))
        val ids=(0 until rows.length()).map{rows.getJSONObject(it).getString("blocked_id")}
        if(ids.isEmpty()) return emptyList()
        val filter=ids.joinToString(",","(",")")
        val profiles=JSONArray(request("/rest/v1/profiles?select=id,username,display_name&id=in.$filter"))
        return (0 until profiles.length()).map{val x=profiles.getJSONObject(it);Person(x.getString("id"),x.getString("username"),x.optString("display_name"))}
    }
    fun loadProfile():Pair<String,String?> {
        val rows=JSONArray(request("/rest/v1/profiles?select=display_name,avatar_url&id=eq.$userId&limit=1"))
        if(rows.length()==0) return Pair("",null)
        val row=rows.getJSONObject(0)
        return Pair(row.optString("display_name"),row.optString("avatar_url").takeIf{it.isNotBlank()})
    }
    fun updateProfile(display:String,avatarUrl:String?=null) {
        val data=JSONObject().put("display_name",display.trim().take(40))
        if(avatarUrl!=null) data.put("avatar_url",avatarUrl)
        request("/rest/v1/profiles?id=eq.$userId","PATCH",data.toString())
    }
    fun uploadAvatar(uri:Uri,context:Context):String {
        val mime=context.contentResolver.getType(uri) ?: "image/jpeg"
        if(mime !in listOf("image/jpeg","image/png","image/webp")) throw IOException("Поддерживаются JPG, PNG и WebP")
        val bytes=context.contentResolver.openInputStream(uri)?.use{it.readBytes()} ?: throw IOException("Не удалось прочитать фото")
        if(bytes.size>5*1024*1024) throw IOException("Фото больше 5 МБ")
        val ext=when(mime){"image/png"->"png";"image/webp"->"webp";else->"jpg"}
        val path="$userId/avatar_"+UUID.randomUUID()+"."+ext
        val req=Request.Builder().url("$BASE/storage/v1/object/orel-avatars/$path").header("apikey",API_KEY)
            .header("Authorization","Bearer ${accessToken ?: throw IOException("Нет авторизации")}")
            .header("Content-Type",mime).post(bytes.toRequestBody(mime.toMediaType())).build()
        client.newCall(req).execute().use{if(!it.isSuccessful) throw IOException("Не удалось загрузить аватар: HTTP ${it.code}")}
        return "$BASE/storage/v1/object/public/orel-avatars/$path"
    }
    fun savePushEndpoint(endpoint:String) {
        val uid=userId ?: throw IOException("Нет сессии")
        val encoded=java.net.URLEncoder.encode(endpoint,"UTF-8")
        val existing=JSONArray(request("/rest/v1/push_subscriptions?select=id&user_id=eq.$uid&endpoint=eq.$encoded"))
        if(existing.length()==0) request("/rest/v1/push_subscriptions","POST",JSONObject().put("user_id",uid).put("endpoint",endpoint).put("instance","android").toString())
        else request("/rest/v1/push_subscriptions?user_id=eq.$uid&endpoint=eq.$encoded","PATCH",JSONObject().put("updated_at",java.time.Instant.now().toString()).toString())
    }
    fun conversationMembers(chat:String):List<String> {
        val a=JSONArray(request("/rest/v1/conversation_members?select=user_id&conversation_id=eq.$chat"))
        return (0 until a.length()).map{a.getJSONObject(it).getString("user_id")}
    }
    fun turnIceServers():List<org.webrtc.PeerConnection.IceServer> {
        val root=JSONObject(request("/functions/v1/orel-turn-credentials","POST","{}",true))
        val rows=root.optJSONArray("iceServers") ?: throw IOException("TURN не вернул ICE-серверы")
        return (0 until rows.length()).mapNotNull { i ->
            val item=rows.optJSONObject(i) ?: return@mapNotNull null
            val urlsValue=item.opt("urls")
            val urls=when(urlsValue) {
                is JSONArray -> (0 until urlsValue.length()).mapNotNull { urlsValue.optString(it).takeIf{v->v.isNotBlank()} }
                is String -> listOf(urlsValue)
                else -> emptyList()
            }
            if(urls.isEmpty()) return@mapNotNull null
            val builder=org.webrtc.PeerConnection.IceServer.builder(urls)
            val username=item.optString("username")
            val credential=item.optString("credential")
            if(username.isNotBlank()) builder.setUsername(username)
            if(credential.isNotBlank()) builder.setPassword(credential)
            builder.createIceServer()
        }
    }
    fun startCall(chat:String,media:String):String {
        val uid=userId ?: throw IOException("Нет сессии")
        request("/rest/v1/call_sessions","POST",JSONObject().put("conversation_id",chat).put("created_by",uid).put("media_type",media).toString())
        val rows=JSONArray(request("/rest/v1/call_sessions?select=id&conversation_id=eq.$chat&created_by=eq.$uid&order=created_at.desc&limit=1"))
        if(rows.length()==0) throw IOException("Не удалось создать звонок")
        return rows.getJSONObject(0).getString("id")
    }
    fun sendSignal(callId:String,recipient:String,type:String,payload:JSONObject) {
        request("/rest/v1/call_signals","POST",JSONObject().put("call_id",callId).put("sender_id",userId).put("recipient_id",recipient).put("signal_type",type).put("payload",payload).toString())
    }
    fun pendingSignals():List<CallSignal> {
        val uid=userId ?: return emptyList()
        val rows=JSONArray(request("/rest/v1/call_signals?select=id,call_id,sender_id,signal_type,payload&recipient_id=eq.$uid&delivered_at=is.null&order=created_at.asc&limit=100"))
        return (0 until rows.length()).map { val x=rows.getJSONObject(it); CallSignal(x.getString("id"),x.getString("call_id"),x.getString("sender_id"),x.getString("signal_type"),x.optJSONObject("payload") ?: JSONObject()) }
    }
    fun markSignalDelivered(signalId:String) { request("/rest/v1/call_signals?id=eq.$signalId","PATCH",JSONObject().put("delivered_at",java.time.Instant.now().toString()).toString()) }
    fun setCallStatus(callId:String,status:String) {
        request("/rest/v1/call_sessions?id=eq.$callId","PATCH",JSONObject().put("status",status).put("ended_at",if(status in listOf("ended","rejected","missed")) java.time.Instant.now().toString() else JSONObject.NULL).toString())
    }
    fun joinCall(callId:String) {
        val uid=userId ?: throw IOException("Нет сессии")
        val path="/rest/v1/call_participants?select=status&call_id=eq.$callId&user_id=eq.$uid"
        val rows=JSONArray(request(path))
        val now=java.time.Instant.now().toString()
        if(rows.length()==0) {
            request("/rest/v1/call_participants","POST",JSONObject().put("call_id",callId).put("user_id",uid).put("status","joined").put("joined_at",now).toString())
        } else {
            request("/rest/v1/call_participants?call_id=eq.$callId&user_id=eq.$uid","PATCH",JSONObject().put("status","joined").put("joined_at",now).put("left_at",JSONObject.NULL).toString())
        }
    }
    fun leaveCall(callId:String) {
        val uid=userId ?: return
        request("/rest/v1/call_participants?call_id=eq.$callId&user_id=eq.$uid","PATCH",JSONObject().put("status","left").put("left_at",java.time.Instant.now().toString()).toString())
    }
    fun callParticipants(callId:String):List<String> {
        val rows=JSONArray(request("/rest/v1/call_participants?select=user_id&call_id=eq.$callId&status=eq.joined"))
        return (0 until rows.length()).map{rows.getJSONObject(it).getString("user_id")}
    }
    fun callSessionStatus(callId:String):String {
        val rows=JSONArray(request("/rest/v1/call_sessions?select=status&id=eq.$callId&limit=1"))
        return if(rows.length()==0) "ended" else rows.getJSONObject(0).optString("status","ended")
    }
    fun sendAttachment(chat:String,uri:Uri,context:Context,forcedType:String?=null) {
        val resolver=context.contentResolver
        val mime=resolver.getType(uri) ?: "application/octet-stream"
        var name="file"
        resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use { cur ->
            if(cur.moveToFirst()) name=cur.getString(0) ?: name
        }
        name=name.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"),"_").take(90).ifBlank{"file"}
        val bytes=resolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IOException("Не удалось прочитать файл")
        if(bytes.size>50*1024*1024) throw IOException("Файл больше 50 МБ")
        val uid=userId ?: throw IOException("Сессия завершена")
        val path="$chat/$uid/${UUID.randomUUID()}_$name"
        val req=Request.Builder().url("$BASE/storage/v1/object/orel-chat-media/$path")
            .header("apikey",API_KEY).header("Authorization","Bearer ${accessToken ?: throw IOException("Нет авторизации")}")
            .header("Content-Type",mime).post(bytes.toRequestBody(mime.toMediaType())).build()
        client.newCall(req).execute().use { response ->
            if(!response.isSuccessful) throw IOException("Не удалось загрузить файл: HTTP ${response.code}")
        }
        val kind=forcedType ?: when {
            mime.startsWith("image/")->"image"
            mime.startsWith("video/")->"video"
            mime.startsWith("audio/")->"voice"
            else->"file"
        }
        val payload=JSONObject().put("conversation_id",chat).put("sender_id",uid)
            .put("body",name).put("message_type",kind).put("attachment_path",path)
            .put("attachment_name",name).put("attachment_mime",mime).put("attachment_size",bytes.size)
        request("/rest/v1/messages","POST",payload.toString())
    }
    fun signedAttachmentUrl(path:String):String {
        val safe=path.split("/").joinToString("/") { java.net.URLEncoder.encode(it,"UTF-8").replace("+","%20") }
        val result=JSONObject(request("/storage/v1/object/sign/orel-chat-media/$safe","POST",JSONObject().put("expiresIn",3600).toString()))
        val signed=result.optString("signedURL")
        if(signed.isBlank()) throw IOException("Не удалось получить ссылку на файл")
        return if(signed.startsWith("http")) signed else BASE+signed
    }
}


class OrelPushService : PushService() {
    override fun onNewEndpoint(endpoint: PushEndpoint, instance: String) {
        getSharedPreferences("orel_push", Context.MODE_PRIVATE).edit()
            .putString("endpoint", endpoint.url).apply()
    }
    override fun onMessage(message: PushMessage, instance: String) {
        val raw = message.content.toString(Charsets.UTF_8)
        val data = try { JSONObject(raw) } catch (_: Exception) { JSONObject().put("body", raw) }
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel("orel_messages", "Сообщения ОРЁЛ", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val title = data.optString("title", "ОРЁЛ")
        val body = data.optString("body", "Новое сообщение")
        val openApp=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(this, "orel_messages")
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle(title).setContentText(body)
            .setContentIntent(openApp)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT).setAutoCancel(true).build()
        manager.notify((System.currentTimeMillis() % Int.MAX_VALUE).toInt(), notification)
    }
    override fun onRegistrationFailed(reason: org.unifiedpush.android.connector.FailedReason, instance: String) {
        getSharedPreferences("orel_push", Context.MODE_PRIVATE).edit().putString("error", reason.name).apply()
    }
    override fun onUnregistered(instance: String) {
        getSharedPreferences("orel_push", Context.MODE_PRIVATE).edit().remove("endpoint").apply()
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState:Bundle?) { super.onCreate(savedInstanceState); setContent { OrelApp() } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OrelApp() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val api= remember { Api(context.applicationContext) }
    val scope= rememberCoroutineScope()
    var username by remember { mutableStateOf("") }; var password by remember { mutableStateOf("") }; var display by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }; var draft by remember { mutableStateOf("") }
    var groupTitle by remember { mutableStateOf("Новая группа") }
    var selectedPeople by remember { mutableStateOf(setOf<String>()) }
    var logged by remember { mutableStateOf(false) }; var register by remember { mutableStateOf(false) }
    var sessionChecked by remember { mutableStateOf(false) }
    var remote by remember { mutableStateOf(RemoteConfig()) }
    var remoteLoaded by remember { mutableStateOf(false) }
    var updateAvailable by remember { mutableStateOf<Pair<String,String>?>(null) }
    var downloadingUpdate by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }; var error by remember { mutableStateOf("") }
    var people by remember { mutableStateOf(listOf<Person>()) }; var chats by remember { mutableStateOf(listOf<Chat>()) }
    var active by remember { mutableStateOf<Chat?>(null) }; var messages by remember { mutableStateOf(listOf<Message>()) }
    var readMarkedIds by remember { mutableStateOf(setOf<String>()) }
    var replyTo by remember { mutableStateOf<Message?>(null) }
    var editingMessage by remember { mutableStateOf<Message?>(null) }
    var forwardingMessage by remember { mutableStateOf<Message?>(null) }
    var callEngine by remember { mutableStateOf<OrelRtcEngine?>(null) }
    val groupEngines=remember { mutableStateMapOf<String,OrelRtcEngine>() }
    var groupCall by remember { mutableStateOf(false) }
    var groupChatId by remember { mutableStateOf<String?>(null) }
    var groupHostId by remember { mutableStateOf<String?>(null) }
    var groupIceServers by remember { mutableStateOf(emptyList<org.webrtc.PeerConnection.IceServer>()) }
    var pendingGroupCall by remember { mutableStateOf(false) }
    var currentCallId by remember { mutableStateOf<String?>(null) }
    var currentPeerId by remember { mutableStateOf<String?>(null) }
    var callStatus by remember { mutableStateOf("") }
    var callVideo by remember { mutableStateOf(false) }
    var micMuted by remember { mutableStateOf(false) }
    var cameraMuted by remember { mutableStateOf(false) }
    var remoteVideoTrack by remember { mutableStateOf<VideoTrack?>(null) }
    var localVideoTrack by remember { mutableStateOf<VideoTrack?>(null) }
    var incomingCall by remember { mutableStateOf<CallSignal?>(null) }
    var seenSignalIds by remember { mutableStateOf(setOf<String>()) }
    var pendingCallMode by remember { mutableStateOf<Boolean?>(null) }
    var pendingIncomingCall by remember { mutableStateOf<CallSignal?>(null) }
    var profileName by remember { mutableStateOf("") }
    var profileAvatarUrl by remember { mutableStateOf<String?>(null) }
    var showProfileEditor by remember { mutableStateOf(false) }
    var showBlockedUsers by remember { mutableStateOf(false) }
    var blockedPeople by remember { mutableStateOf(listOf<Person>()) }
    fun launch(block:suspend ()->Unit) { scope.launch { busy=true; error=""; try { block() } catch(e:Exception){ error=e.message ?: "Ошибка" } finally { busy=false } } }
    fun makeRtc(callId:String,peerId:String,video:Boolean,iceServers:List<org.webrtc.PeerConnection.IceServer>):OrelRtcEngine {
        val engine=OrelRtcEngine(context,
            onIce={ ice -> scope.launch { try { withContext(Dispatchers.IO) { api.sendSignal(callId,peerId,"ice",JSONObject().put("mid",ice.sdpMid).put("line",ice.sdpMLineIndex).put("candidate",ice.sdp)) } } catch(e:Exception) { error=e.message ?: "Ошибка ICE" } } },
            onRemoteVideo={ track -> remoteVideoTrack=track },
            onState={ state -> callStatus=state },
            extraIceServers=iceServers
        )
        if(video) engine.enableVideo(context)
        callEngine=engine; localVideoTrack=engine.localVideo
        return engine
    }
    fun makeGroupRtc(callId:String,peerId:String):OrelRtcEngine {
        val engine=OrelRtcEngine(context,
            onIce={ ice -> scope.launch { try { withContext(Dispatchers.IO) { api.sendSignal(callId,peerId,"group_peer_ice",JSONObject().put("mid",ice.sdpMid).put("line",ice.sdpMLineIndex).put("candidate",ice.sdp)) } } catch(e:Exception) { error=e.message ?: "Ошибка ICE" } } },
            onRemoteVideo={},
            onState={ state -> if(state=="connected") callStatus="Подключено" },
            extraIceServers=groupIceServers
        )
        if(micMuted) engine.setMicrophoneEnabled(false)
        groupEngines[peerId]=engine
        return engine
    }
    fun startCall(video:Boolean) {
        val chat=active ?: return
        launch {
            val peerId=withContext(Dispatchers.IO) { api.conversationMembers(chat.id).firstOrNull{it!=api.userId} ?: throw IOException("В чате нет собеседника") }
            val iceServers=withContext(Dispatchers.IO) { api.turnIceServers() }
            val callId=withContext(Dispatchers.IO) { api.startCall(chat.id,if(video) "video" else "audio") }
            groupIceServers=iceServers
            currentCallId=callId; currentPeerId=peerId; callVideo=video; groupCall=false; callStatus="Звоним…"
            val engine=makeRtc(callId,peerId,video,iceServers)
            val offer=engine.createOffer()
            withContext(Dispatchers.IO) { api.sendSignal(callId,peerId,"offer",JSONObject().put("sdp",offer).put("video",video)) }
        }
    }
    fun enablePush() {
        UnifiedPush.tryUseCurrentOrDefaultDistributor(context) { success ->
            if (success) UnifiedPush.register(context, messageForDistributor = "ОРЁЛ Messenger")
            else error = "Не найден распределитель UnifiedPush. Установи ntfy или другой совместимый распределитель."
        }
    }
    val avatarPicker=rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if(uri!=null) launch {
            val url=withContext(Dispatchers.IO) { api.uploadAvatar(uri,context) }
            withContext(Dispatchers.IO) { api.updateProfile(profileName,url) }
            profileAvatarUrl=url
        }
    }
    val notificationPermission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if(granted) enablePush() else error="Разреши уведомления, чтобы получать сообщения"
    }
    val filePicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val chatId=active?.id
        if(uri!=null && chatId!=null) launch {
            withContext(Dispatchers.IO) { api.sendAttachment(chatId,uri,context) }
            messages=withContext(Dispatchers.IO) { api.messages(chatId) }
        }
    }
    fun acceptGroupIncoming(signal:CallSignal) {
        launch {
            val chatId=signal.payload.optString("conversation_id")
            val iceServers=withContext(Dispatchers.IO) { api.turnIceServers() }
            val joinedChat=chats.firstOrNull{it.id==chatId} ?: withContext(Dispatchers.IO) { api.chats().firstOrNull{it.id==chatId} }
            if(joinedChat!=null) active=joinedChat
            withContext(Dispatchers.IO) { api.joinCall(signal.callId) }
            groupIceServers=iceServers
            currentCallId=signal.callId; currentPeerId=null; callVideo=false; groupCall=true
            groupChatId=chatId; groupHostId=signal.senderId; callStatus="Подключаемся к комнате…"
        }
    }
    fun acceptIncoming(signal:CallSignal) {
        if(signal.type=="group_invite") { acceptGroupIncoming(signal); return }
        launch {
            val video=signal.payload.optBoolean("video")
            val iceServers=withContext(Dispatchers.IO) { api.turnIceServers() }
            groupIceServers=iceServers
            val engine=makeRtc(signal.callId,signal.senderId,video,iceServers)
            currentCallId=signal.callId; currentPeerId=signal.senderId; callVideo=video; groupCall=false; callStatus="Подключаемся…"
            engine.setRemote(SessionDescription.Type.OFFER,signal.payload.optString("sdp"))
            val answer=engine.createAnswer()
            withContext(Dispatchers.IO) { api.sendSignal(signal.callId,signal.senderId,"answer",JSONObject().put("sdp",answer)); api.setCallStatus(signal.callId,"accepted") }
        }
    }
    fun startGroupCall() {
        val chat=active ?: return
        launch {
            if(!chat.isGroup) throw IOException("Групповой звонок доступен только в группе")
            val members=withContext(Dispatchers.IO) { api.conversationMembers(chat.id) }
            if(members.size<2) throw IOException("В группе пока нет других участников")
            if(members.size>6) throw IOException("Пока поддерживается до 6 участников в одном голосовом звонке")
            val iceServers=withContext(Dispatchers.IO) { api.turnIceServers() }
            val callId=withContext(Dispatchers.IO) { api.startCall(chat.id,"group_audio") }
            withContext(Dispatchers.IO) { api.joinCall(callId); api.setCallStatus(callId,"accepted") }
            groupIceServers=iceServers
            currentCallId=callId; currentPeerId=null; callVideo=false; groupCall=true
            groupChatId=chat.id; groupHostId=api.userId; callStatus="Ожидаем участников"
            withContext(Dispatchers.IO) {
                members.filter{it!=api.userId}.forEach { peer ->
                    api.sendSignal(callId,peer,"group_invite",JSONObject().put("conversation_id",chat.id).put("title",chat.title))
                }
            }
        }
    }
    suspend fun syncGroupCall() {
        val id=currentCallId ?: return
        if(!groupCall) return
        val me=api.userId ?: return
        val participants=withContext(Dispatchers.IO) { api.callParticipants(id) }
        val sessionStatus=withContext(Dispatchers.IO) { api.callSessionStatus(id) }
        if(sessionStatus in listOf("ended","rejected","missed")) {
            groupEngines.values.toList().forEach{it.close()}; groupEngines.clear()
            currentCallId=null; currentPeerId=null; groupCall=false; groupChatId=null; groupHostId=null
            callStatus="Групповой звонок завершён"
            return
        }
        val peers=participants.filter{it!=me}.toSet()
        groupEngines.keys.filter{it !in peers}.toList().forEach { peer -> groupEngines.remove(peer)?.close() }
        for(peer in peers.sorted()) {
            if(me < peer && !groupEngines.containsKey(peer)) {
                val engine=makeGroupRtc(id,peer)
                val offer=engine.createOffer()
                withContext(Dispatchers.IO) { api.sendSignal(id,peer,"group_peer_offer",JSONObject().put("sdp",offer)) }
            }
        }
        callStatus=if(peers.isEmpty()) "Ожидаем участников" else "Участников: ${peers.size+1}"
    }
    val callPermissionLauncher=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val mode=pendingCallMode; pendingCallMode=null
        val incoming=pendingIncomingCall; pendingIncomingCall=null
        val group=pendingGroupCall; pendingGroupCall=false
        if(result.values.all{it}) {
            if(incoming!=null) acceptIncoming(incoming) else if(group) startGroupCall() else if(mode!=null) startCall(mode)
        } else if(mode!=null || incoming!=null || group) error="Для звонка нужен доступ к микрофону"
    }
    fun requestCall(video:Boolean) {
        val needed=if(video) arrayOf(android.Manifest.permission.RECORD_AUDIO,android.Manifest.permission.CAMERA) else arrayOf(android.Manifest.permission.RECORD_AUDIO)
        if(needed.all{ContextCompat.checkSelfPermission(context,it)==PackageManager.PERMISSION_GRANTED}) startCall(video)
        else { pendingCallMode=video; callPermissionLauncher.launch(needed) }
    }
    fun requestGroupCall() {
        val needed=arrayOf(android.Manifest.permission.RECORD_AUDIO)
        if(needed.all{ContextCompat.checkSelfPermission(context,it)==PackageManager.PERMISSION_GRANTED}) startGroupCall()
        else { pendingGroupCall=true; callPermissionLauncher.launch(needed) }
    }
    val photoUri=remember { mutableStateOf<Uri?>(null) }
    val photoPicker=rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri=photoUri.value; val chatId=active?.id
        if(ok && uri!=null && chatId!=null) launch {
            withContext(Dispatchers.IO) { api.sendAttachment(chatId,uri,context,"image") }
            messages=withContext(Dispatchers.IO) { api.messages(chatId) }
        }
    }
    val videoUri=remember { mutableStateOf<Uri?>(null) }
    val videoPicker=rememberLauncherForActivityResult(ActivityResultContracts.CaptureVideo()) { ok ->
        val uri=videoUri.value; val chatId=active?.id
        if(ok && uri!=null && chatId!=null) launch {
            withContext(Dispatchers.IO) { api.sendAttachment(chatId,uri,context,"video_note") }
            messages=withContext(Dispatchers.IO) { api.messages(chatId) }
        }
    }
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var voiceFile by remember { mutableStateOf<File?>(null) }
    var isRecording by remember { mutableStateOf(false) }
    val micPermission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if(granted) {
            try {
                val file=File(context.cacheDir,"voice_"+UUID.randomUUID()+".m4a")
                val rec=MediaRecorder(context).apply {
                    setAudioSource(MediaRecorder.AudioSource.MIC)
                    setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                    setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    setOutputFile(file.absolutePath)
                    prepare()
                    start()
                }
                voiceFile=file; recorder=rec; isRecording=true
            } catch(e:Exception) { error=e.message ?: "Не удалось начать запись" }
        } else error="Нужно разрешение на микрофон"
    }
    fun createMediaUri(video:Boolean):Uri? {
        val values=ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME,"orel_"+UUID.randomUUID()+(if(video) ".mp4" else ".jpg"))
            put(MediaStore.MediaColumns.MIME_TYPE,if(video) "video/mp4" else "image/jpeg")
        }
        return context.contentResolver.insert(if(video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values)
    }
    LaunchedEffect(Unit) {
        updateAvailable = withContext(Dispatchers.IO) {
            try {
                val current = context.packageManager.getPackageInfo(context.packageName,0).versionName ?: "0.0.0"
                api.checkForUpdate(current)
            } catch (_:Exception) { null }
        }
    }
    LaunchedEffect(Unit) {
        launch {
            remote = withContext(Dispatchers.IO) { api.loadRemoteConfig() }
            remoteLoaded = true
        }
        launch { logged = withContext(Dispatchers.IO) { api.restoreSession() }; sessionChecked = true }
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000)
            try {
                val fresh = withContext(Dispatchers.IO) { api.loadRemoteConfig() }
                remote = fresh
                remoteLoaded = true
            } catch (_:Exception) { /* keep cached config */ }
        }
    }
    LaunchedEffect(logged) { if(logged) {
        launch { chats=withContext(Dispatchers.IO) { api.chats() } }
        launch { val profile=withContext(Dispatchers.IO) { api.loadProfile() }; profileName=profile.first; profileAvatarUrl=profile.second }
        while(isActive) {
            val prefs=context.getSharedPreferences("orel_push",Context.MODE_PRIVATE)
            val endpoint=prefs.getString("endpoint",null)
            val synced=prefs.getString("synced_endpoint",null)
            if(!endpoint.isNullOrBlank() && endpoint!=synced) {
                try {
                    withContext(Dispatchers.IO) { api.savePushEndpoint(endpoint) }
                    prefs.edit().putString("synced_endpoint",endpoint).apply()
                } catch (_:Exception) {}
            }
            delay(2500)
        }
    } }
    LaunchedEffect(logged) {
        if(logged) while(true) {
            try {
                val signals=withContext(Dispatchers.IO){api.pendingSignals()}
                for(signal in signals.filter{it.id !in seenSignalIds}) {
                    seenSignalIds=seenSignalIds+signal.id
                    if(signal.type=="group_invite") {
                        if(currentCallId==null) incomingCall=signal
                    } else if(signal.type=="offer") {
                        if(currentCallId==null) incomingCall=signal
                        else withContext(Dispatchers.IO) { api.sendSignal(signal.callId,signal.senderId,"busy",JSONObject()); api.setCallStatus(signal.callId,"missed") }
                    } else if(signal.callId==currentCallId && groupCall) when(signal.type) {
                        "group_peer_offer" -> {
                            val engine=groupEngines[signal.senderId] ?: makeGroupRtc(signal.callId,signal.senderId)
                            engine.setRemote(SessionDescription.Type.OFFER,signal.payload.optString("sdp"))
                            val answer=engine.createAnswer()
                            withContext(Dispatchers.IO) { api.sendSignal(signal.callId,signal.senderId,"group_peer_answer",JSONObject().put("sdp",answer)) }
                        }
                        "group_peer_answer" -> groupEngines[signal.senderId]?.setRemote(SessionDescription.Type.ANSWER,signal.payload.optString("sdp"))
                        "group_peer_ice" -> groupEngines[signal.senderId]?.addRemoteIce(signal.payload.optString("mid").takeIf{it!="null"},signal.payload.optInt("line"),signal.payload.optString("candidate"))
                        "group_peer_leave" -> groupEngines.remove(signal.senderId)?.close()
                        "group_end" -> {
                            groupEngines.values.toList().forEach{it.close()}; groupEngines.clear()
                            currentCallId=null; currentPeerId=null; groupCall=false; groupChatId=null; groupHostId=null
                            callStatus="Групповой звонок завершён"
                        }
                    } else if(signal.callId==currentCallId) when(signal.type) {
                        "answer" -> callEngine?.setRemote(SessionDescription.Type.ANSWER,signal.payload.optString("sdp"))
                        "ice" -> callEngine?.addRemoteIce(signal.payload.optString("mid").takeIf{it!="null"},signal.payload.optInt("line"),signal.payload.optString("candidate"))
                        "hangup","busy" -> { callEngine?.close(); callEngine=null; currentCallId=null; currentPeerId=null; callStatus="Звонок завершён"; remoteVideoTrack=null; localVideoTrack=null }
                    }
                    withContext(Dispatchers.IO) { api.markSignalDelivered(signal.id) }
                }
                if(groupCall && currentCallId!=null) syncGroupCall()
            } catch (_:Exception) {}
            delay(1500)
        }
    }
    LaunchedEffect(active?.id) {
        val id=active?.id ?: return@LaunchedEffect
        while(true) {
            try {
                val fresh=withContext(Dispatchers.IO){api.messages(id)}
                val read=withContext(Dispatchers.IO){api.readByOthers(fresh.filter{it.sender==api.userId}.map{it.id})}
                val reactions=withContext(Dispatchers.IO){api.reactionSummaries(fresh.map{it.id})}
                messages=fresh.map{it.copy(read=it.id in read,reactions=reactions[it.id]?:"")}
                val newlyRead=fresh.filter{it.sender!=api.userId && it.id !in readMarkedIds}
                withContext(Dispatchers.IO) { newlyRead.forEach{api.markRead(it.id)} }
                readMarkedIds=readMarkedIds+newlyRead.map{it.id}
            } catch(e:Exception){ error=e.message ?: "Ошибка" }
            delay(3000)
        }
    }
    MaterialTheme(
        colorScheme=darkColorScheme(
            primary=remote.color(remote.primaryColor,0xFF69B7FF.toInt()),
            onPrimary=androidx.compose.ui.graphics.Color(0xFF071522),
            primaryContainer=androidx.compose.ui.graphics.Color(0xFF173B58),
            onPrimaryContainer=androidx.compose.ui.graphics.Color(0xFFD9F1FF),
            secondary=androidx.compose.ui.graphics.Color(0xFF9BB4C9),
            onSecondary=androidx.compose.ui.graphics.Color(0xFF10202D),
            background=remote.color(remote.backgroundColor,0xFF0A111B.toInt()),
            onBackground=androidx.compose.ui.graphics.Color(0xFFEAF2FA),
            surface=remote.color(remote.surfaceColor,0xFF121E2B.toInt()),
            onSurface=androidx.compose.ui.graphics.Color(0xFFEAF2FA),
            surfaceVariant=androidx.compose.ui.graphics.Color(0xFF1D2B3A),
            onSurfaceVariant=androidx.compose.ui.graphics.Color(0xFFA7B8C9),
            outline=androidx.compose.ui.graphics.Color(0xFF34485B),
            surfaceTint=remote.color(remote.primaryColor,0xFF69B7FF.toInt())
        ),
        typography=Typography(
            headlineLarge=MaterialTheme.typography.headlineLarge.copy(fontWeight=androidx.compose.ui.text.font.FontWeight.Bold),
            headlineMedium=MaterialTheme.typography.headlineMedium.copy(fontWeight=androidx.compose.ui.text.font.FontWeight.Bold),
            titleLarge=MaterialTheme.typography.titleLarge.copy(fontWeight=androidx.compose.ui.text.font.FontWeight.SemiBold),
            titleMedium=MaterialTheme.typography.titleMedium.copy(fontWeight=androidx.compose.ui.text.font.FontWeight.SemiBold)
        )
    ) {
        if(showBlockedUsers) AlertDialog(
            onDismissRequest={showBlockedUsers=false},title={Text("Заблокированные")},
            text={Column { if(blockedPeople.isEmpty()) Text("Список пуст") else blockedPeople.forEach{p->Row(verticalAlignment=Alignment.CenterVertically){Text("@"+p.username,modifier=Modifier.weight(1f));TextButton(onClick={launch { withContext(Dispatchers.IO){api.unblockUser(p.id)}; blockedPeople=blockedPeople.filter{it.id!=p.id} }}){Text("Разблокировать")}}} }},
            confirmButton={TextButton(onClick={showBlockedUsers=false}){Text("Закрыть")}}
        )
        if(showProfileEditor) AlertDialog(
            onDismissRequest={showProfileEditor=false},
            title={Text("Мой профиль")},
            text={Column {
                if(profileAvatarUrl!=null) AsyncImage(model=profileAvatarUrl,contentDescription="Аватар",modifier=Modifier.size(84.dp))
                TextButton(onClick={avatarPicker.launch("image/*")}) { Text("Изменить фото") }
                OutlinedTextField(profileName,{profileName=it},label={Text("Имя")},singleLine=true)
            }},
            confirmButton={TextButton(onClick={launch { withContext(Dispatchers.IO) { api.updateProfile(profileName) }; showProfileEditor=false }}) { Text("Сохранить") }},
            dismissButton={TextButton(onClick={showProfileEditor=false}) { Text("Закрыть") }}
        )
        if(incomingCall!=null) AlertDialog(
            onDismissRequest={}, title={Text("Входящий звонок")},
            text={Text(if(incomingCall!!.type=="group_invite") "Групповой голосовой звонок: "+incomingCall!!.payload.optString("title","Группа") else if(incomingCall!!.payload.optBoolean("video")) "Видеозвонок" else "Голосовой звонок")},
            confirmButton={TextButton(onClick={
                val signal=incomingCall!!; incomingCall=null
                val video=signal.payload.optBoolean("video")
                val needed=if(video) arrayOf(android.Manifest.permission.RECORD_AUDIO,android.Manifest.permission.CAMERA) else arrayOf(android.Manifest.permission.RECORD_AUDIO)
                if(needed.all{ContextCompat.checkSelfPermission(context,it)==PackageManager.PERMISSION_GRANTED}) acceptIncoming(signal)
                else { pendingIncomingCall=signal; callPermissionLauncher.launch(needed) }
            }) { Text("Принять") }},
            dismissButton={TextButton(onClick={
                val signal=incomingCall!!; incomingCall=null
                launch { withContext(Dispatchers.IO) { api.sendSignal(signal.callId,signal.senderId,if(signal.type=="group_invite") "group_decline" else "hangup",JSONObject()); if(signal.type!="group_invite") api.setCallStatus(signal.callId,"rejected") } }
            }) { Text("Отклонить") }}
        )
        if(forwardingMessage!=null) AlertDialog(
            onDismissRequest={forwardingMessage=null},
            title={Text("Переслать сообщение")},
            text={Column { chats.filter{it.id!=active?.id}.forEach { destination -> TextButton(onClick={
                val message=forwardingMessage!!; forwardingMessage=null
                launch { withContext(Dispatchers.IO) { api.send(destination.id,message.body,forwardedFrom=message.id) }; chats=withContext(Dispatchers.IO){api.chats()} }
            }) { Text(destination.title) } } }},
            confirmButton={TextButton(onClick={forwardingMessage=null}) { Text("Отмена") }}
        )
        Scaffold(
            containerColor=MaterialTheme.colorScheme.background,
            topBar={
                TopAppBar(
                    title={
                        Column {
                            Text(if(active!=null) active!!.title else remote.appName, color=MaterialTheme.colorScheme.onSurface, style=MaterialTheme.typography.titleLarge)
                            if(active==null && logged) Text("Сообщения",color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.labelSmall)
                        }
                    },
                    navigationIcon={ if(active!=null) IconButton(onClick={active=null}) { Icon(Icons.Default.ArrowBack,"Назад") } },
                    actions={
                        if(active==null && updateAvailable!=null) {
                            TextButton(
                                enabled=!downloadingUpdate,
                                onClick={
                                    val update=updateAvailable!!
                                    downloadingUpdate=true
                                    scope.launch {
                                        try {
                                            val manager=context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                                            val request=DownloadManager.Request(Uri.parse(update.second))
                                                .setTitle("Обновление ОРЁЛ")
                                                .setDescription("Загрузка версии ${update.first}")
                                                .setMimeType("application/vnd.android.package-archive")
                                                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                                                .setDestinationInExternalFilesDir(context,Environment.DIRECTORY_DOWNLOADS,"orel-update.apk")
                                            val id=manager.enqueue(request)
                                            val uri=withContext(Dispatchers.IO) {
                                                var result:Uri?=null
                                                repeat(360) {
                                                    val cursor=manager.query(DownloadManager.Query().setFilterById(id))
                                                    var status=DownloadManager.STATUS_FAILED
                                                    cursor?.use { c ->
                                                        if(c.moveToFirst()) {
                                                            status=c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                                                            if(status==DownloadManager.STATUS_SUCCESSFUL) result=manager.getUriForDownloadedFile(id)
                                                        }
                                                    }
                                                    if(result!=null || status==DownloadManager.STATUS_FAILED) return@withContext result
                                                    delay(500)
                                                }
                                                result
                                            }
                                            if(uri==null) throw IOException("Не удалось загрузить обновление")
                                            context.startActivity(
                                                Intent(Intent.ACTION_VIEW)
                                                    .setDataAndType(uri,"application/vnd.android.package-archive")
                                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                                            )
                                        } catch(e:Exception) {
                                            error="Обновление: ${e.message ?: "ошибка загрузки"}"
                                        } finally { downloadingUpdate=false }
                                    }
                                }
                            ) { Text(if(downloadingUpdate) "Загрузка…" else "Обновить") }
                        }
                    },
                    colors=TopAppBarDefaults.topAppBarColors(
                        containerColor=MaterialTheme.colorScheme.background,
                        scrolledContainerColor=MaterialTheme.colorScheme.surface
                    )
                )
            }
        ) { pad ->
            Column(Modifier.fillMaxSize().padding(pad).padding(horizontal=18.dp, vertical=14.dp)) {
                if(!sessionChecked) {
                    Box(Modifier.fillMaxSize(), contentAlignment=Alignment.Center) { CircularProgressIndicator() }
                } else if(!logged) {
                    Box(Modifier.fillMaxSize(), contentAlignment=Alignment.Center) {
                        Surface(
                            modifier=Modifier.fillMaxWidth().padding(horizontal=4.dp),
                            color=MaterialTheme.colorScheme.surface,
                            shape=MaterialTheme.shapes.extraLarge,
                            tonalElevation=4.dp
                        ) {
                            Column(Modifier.padding(24.dp), verticalArrangement=Arrangement.spacedBy(14.dp)) {
                                Text("🦅", style=MaterialTheme.typography.displayMedium)
                                Text(if(register) remote.registerTitle else "С возвращением", style=MaterialTheme.typography.headlineLarge)
                                Text("ОРЁЛ · мессенджер для своих", color=MaterialTheme.colorScheme.onSurfaceVariant)
                                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                                    if(register) {
                                        Button(onClick={register=true; error=""},modifier=Modifier.weight(1f).height(48.dp),shape=MaterialTheme.shapes.large) { Text("Создать аккаунт") }
                                        OutlinedButton(onClick={register=false; error=""},modifier=Modifier.weight(1f).height(48.dp),shape=MaterialTheme.shapes.large) { Text("Войти") }
                                    } else {
                                        OutlinedButton(onClick={register=true; error=""},modifier=Modifier.weight(1f).height(48.dp),shape=MaterialTheme.shapes.large) { Text("Создать аккаунт") }
                                        Button(onClick={register=false; error=""},modifier=Modifier.weight(1f).height(48.dp),shape=MaterialTheme.shapes.large) { Text("Войти") }
                                    }
                                }
                                if(register) OutlinedTextField(display,{display=it},label={Text("Как тебя называть")},singleLine=true,modifier=Modifier.fillMaxWidth())
                                OutlinedTextField(username,{username=it},label={Text("Логин")},placeholder={Text("Твой логин")},singleLine=true,modifier=Modifier.fillMaxWidth())
                                OutlinedTextField(password,{password=it},label={Text("Пароль")},placeholder={Text("Минимум 8 символов")},visualTransformation=PasswordVisualTransformation(),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),singleLine=true,modifier=Modifier.fillMaxWidth())
                                Button(
                                    enabled=!busy && username.trim().length>=3 && password.length>=8,
                                    onClick={launch { withContext(Dispatchers.IO) { if(register) api.register(username.trim().lowercase(),password,display.ifBlank{username}) else api.login(username.trim().lowercase(),password) }; logged=true }},
                                    modifier=Modifier.fillMaxWidth().height(54.dp),
                                    shape=MaterialTheme.shapes.extraLarge
                                ) { Text(if(register) "Создать аккаунт" else "Войти", style=MaterialTheme.typography.titleMedium) }
                                Text("Вход по логину и паролю. Номер телефона не нужен.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                } else if(active==null) {
                    LazyColumn(
                        modifier=Modifier.fillMaxSize(),
                        verticalArrangement=Arrangement.spacedBy(10.dp),
                        contentPadding=PaddingValues(bottom=20.dp)
                    ) {
                        item {
                            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("Твои чаты",style=MaterialTheme.typography.headlineMedium)
                                    Text("Все важные разговоры рядом",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                FilledTonalButton(onClick={showProfileEditor=true}) { Text("Профиль") }
                            }
                        }
                        item {
                            OutlinedTextField(
                                value=query,onValueChange={query=it},
                                modifier=Modifier.fillMaxWidth(),
                                placeholder={Text("Найти человека по @username")},
                                leadingIcon={Text("⌕",style=MaterialTheme.typography.headlineSmall)},
                                trailingIcon={IconButton(enabled=query.isNotBlank()&&!busy,onClick={launch { people=withContext(Dispatchers.IO){api.search(query)} }}) { Text("Найти") }},
                                singleLine=true,
                                shape=androidx.compose.foundation.shape.RoundedCornerShape(22.dp),
                                colors=OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor=MaterialTheme.colorScheme.primary,
                                    unfocusedBorderColor=MaterialTheme.colorScheme.outline.copy(alpha=0.45f),
                                    focusedContainerColor=MaterialTheme.colorScheme.surfaceVariant,
                                    unfocusedContainerColor=MaterialTheme.colorScheme.surfaceVariant
                                )
                            )
                        }
                        item {
                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    modifier=Modifier.weight(1f),
                                    onClick={
                                        if(Build.VERSION.SDK_INT>=33 && ContextCompat.checkSelfPermission(context,android.Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)
                                            notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                                        else enablePush()
                                    }
                                ) { Text("Уведомления") }
                                OutlinedButton(modifier=Modifier.weight(1f),onClick={launch { blockedPeople=withContext(Dispatchers.IO){api.blockedUsers()}; showBlockedUsers=true }}) { Text("Блок-лист") }
                            }
                        }
                        if(remote.announcement.isNotBlank()) item {
                            Surface(color=MaterialTheme.colorScheme.primaryContainer,shape=MaterialTheme.shapes.large) {
                                Text(remote.announcement,modifier=Modifier.padding(14.dp),color=MaterialTheme.colorScheme.onPrimaryContainer)
                            }
                        }
                        if(people.isNotEmpty()) item {
                            Text("Найденные люди",style=MaterialTheme.typography.titleMedium)
                        }
                        items(people) { p ->
                            Card(
                                colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surface),
                                shape=MaterialTheme.shapes.large
                            ) {
                                ListItem(
                                    leadingContent={
                                        Surface(shape=MaterialTheme.shapes.extraLarge,color=MaterialTheme.colorScheme.primaryContainer,modifier=Modifier.size(48.dp)) {
                                            Box(contentAlignment=Alignment.Center) { Text(p.displayName.take(1).ifBlank{"@"}.uppercase(),style=MaterialTheme.typography.titleLarge,color=MaterialTheme.colorScheme.onPrimaryContainer) }
                                        }
                                    },
                                    headlineContent={Text(p.displayName.ifBlank{p.username})},
                                    supportingContent={Text("@"+p.username,color=MaterialTheme.colorScheme.onSurfaceVariant)},
                                    trailingContent={
                                        Row(verticalAlignment=Alignment.CenterVertically) {
                                            IconButton(onClick={launch { withContext(Dispatchers.IO){api.blockUser(p.id)}; people=people.filter{it.id!=p.id}; selectedPeople=selectedPeople-p.id }}) { Text("⊘") }
                                            Checkbox(checked=p.id in selectedPeople,onCheckedChange={checked->selectedPeople=if(checked) selectedPeople+p.id else selectedPeople-p.id})
                                        }
                                    },
                                    modifier=Modifier.clickable { launch { val id=withContext(Dispatchers.IO){api.openChat(p.id)}; chats=withContext(Dispatchers.IO){api.chats()}; active=chats.firstOrNull{it.id==id} ?: Chat(id,"Чат с @${p.username}") } }
                                )
                            }
                        }
                        if(selectedPeople.isNotEmpty()) item {
                            Card {
                                Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                                    Text("Новая группа · ${selectedPeople.size} участников",style=MaterialTheme.typography.titleMedium)
                                    OutlinedTextField(groupTitle,{groupTitle=it},label={Text("Название группы")},modifier=Modifier.fillMaxWidth(),singleLine=true)
                                    Button(enabled=!busy&&groupTitle.trim().length>=2,onClick={
                                        val title=groupTitle.trim(); val ids=selectedPeople.toSet()
                                        launch {
                                            val id=withContext(Dispatchers.IO){api.createGroup(title,ids)}
                                            chats=withContext(Dispatchers.IO){api.chats()}
                                            selectedPeople=emptySet()
                                            active=chats.firstOrNull{it.id==id} ?: Chat(id,title,true)
                                        }
                                    },modifier=Modifier.fillMaxWidth()) { Text("Создать группу") }
                                }
                            }
                        }
                        if(remote.remoteSections) items(remote.sections) { section ->
                            Card {
                                Column(Modifier.padding(14.dp)) {
                                    if(section.title.isNotBlank()) Text(section.title,style=MaterialTheme.typography.titleMedium)
                                    if(section.body.isNotBlank()) Text(section.body,modifier=Modifier.padding(top=4.dp))
                                }
                            }
                        }
                        item { Text("Все сообщения",style=MaterialTheme.typography.titleMedium,modifier=Modifier.padding(top=8.dp)) }
                        if(chats.isEmpty()) item {
                            Surface(color=MaterialTheme.colorScheme.surface,shape=MaterialTheme.shapes.extraLarge,modifier=Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(24.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(8.dp)) {
                                    Text("💬",style=MaterialTheme.typography.displaySmall)
                                    Text("Пока нет чатов",style=MaterialTheme.typography.titleLarge)
                                    Text("Найди человека выше и напиши первым",color=MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        items(chats) { c ->
                            Card(
                                colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surface),
                                shape=androidx.compose.foundation.shape.RoundedCornerShape(22.dp),
                                elevation=CardDefaults.cardElevation(defaultElevation=2.dp, pressedElevation=5.dp),
                                modifier=Modifier.fillMaxWidth().clickable { active=c }
                            ) {
                                ListItem(
                                    leadingContent={
                                        Surface(shape=MaterialTheme.shapes.extraLarge,color=MaterialTheme.colorScheme.primaryContainer,modifier=Modifier.size(52.dp)) {
                                            Box(contentAlignment=Alignment.Center) { Text(if(c.isGroup) "👥" else c.title.take(1).uppercase(),style=MaterialTheme.typography.titleLarge,color=MaterialTheme.colorScheme.onPrimaryContainer) }
                                        }
                                    },
                                    headlineContent={Text(c.title,style=MaterialTheme.typography.titleMedium)},
                                    supportingContent={Text(if(c.isGroup) "Групповой чат" else "Личная переписка",color=MaterialTheme.colorScheme.onSurfaceVariant)},
                                    trailingContent={Text("›",style=MaterialTheme.typography.headlineMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)}
                                )
                            }
                        }
                        item {
                            TextButton(onClick={launch { withContext(Dispatchers.IO){api.signOut()}; logged=false; chats=emptyList(); people=emptyList(); active=null }},modifier=Modifier.fillMaxWidth()) { Text("Выйти из аккаунта") }
                        }
                    }
                } else {
if(currentCallId!=null) Card(modifier=Modifier.fillMaxWidth().padding(bottom=8.dp)) {
                        Column(Modifier.padding(10.dp)) {
                            Text(if(groupCall) "Групповой голосовой звонок · $callStatus" else if(callVideo) "Видеозвонок: $callStatus" else "Голосовой звонок: $callStatus")
                            if(callVideo) {
                                if(remoteVideoTrack!=null) OrelVideoSurface(remoteVideoTrack,callEngine,Modifier.fillMaxWidth().height(180.dp))
                                if(localVideoTrack!=null) OrelVideoSurface(localVideoTrack,callEngine,Modifier.fillMaxWidth().height(100.dp))
                            }
                            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick={micMuted=!micMuted; callEngine?.setMicrophoneEnabled(!micMuted); groupEngines.values.forEach{it.setMicrophoneEnabled(!micMuted)}}) { Text(if(micMuted) "Включить микрофон" else "Выключить микрофон") }
                                if(callVideo) TextButton(onClick={cameraMuted=!cameraMuted; callEngine?.setCameraEnabled(!cameraMuted)}) { Text(if(cameraMuted) "Включить камеру" else "Выключить камеру") }
                            }
                            TextButton(onClick={
                                val id=currentCallId; val peer=currentPeerId
                                launch {
                                    if(id!=null && groupCall) {
                                        val participants=withContext(Dispatchers.IO) { api.callParticipants(id) }
                                        withContext(Dispatchers.IO) {
                                            if(api.userId==groupHostId) {
                                                participants.filter{it!=api.userId}.forEach{api.sendSignal(id,it,"group_end",JSONObject())}
                                                api.setCallStatus(id,"ended")
                                            } else {
                                                participants.filter{it!=api.userId}.forEach{api.sendSignal(id,it,"group_peer_leave",JSONObject())}
                                                api.leaveCall(id)
                                            }
                                        }
                                        groupEngines.values.toList().forEach{it.close()}; groupEngines.clear()
                                    } else if(id!=null && peer!=null) withContext(Dispatchers.IO) { api.sendSignal(id,peer,"hangup",JSONObject()); api.setCallStatus(id,"ended") }
                                    callEngine?.close(); callEngine=null; currentCallId=null; currentPeerId=null; groupCall=false; groupChatId=null; groupHostId=null; remoteVideoTrack=null; localVideoTrack=null; micMuted=false; cameraMuted=false; callStatus="Звонок завершён"
                                }
                            }) { Text("Завершить звонок") }
                        }
                    }
                    LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                        items(messages) { m ->
                            Row(Modifier.fillMaxWidth(),horizontalArrangement=if(m.sender==api.userId) Arrangement.End else Arrangement.Start) {
                                Surface(
                                    color=if(m.sender==api.userId) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                    shape=androidx.compose.foundation.shape.RoundedCornerShape(
                                        topStart=20.dp, topEnd=20.dp,
                                        bottomEnd=if(m.sender==api.userId) 7.dp else 20.dp,
                                        bottomStart=if(m.sender==api.userId) 20.dp else 7.dp
                                    ),
                                    tonalElevation=if(m.sender==api.userId) 2.dp else 0.dp,
                                    shadowElevation=if(m.sender==api.userId) 2.dp else 0.dp,
                                    modifier=Modifier.widthIn(max=320.dp).padding(vertical=4.dp)
                                ) {
                                    Column(Modifier.padding(horizontal=14.dp, vertical=10.dp)) {
                                        var attachmentUrl by remember(m.id) { mutableStateOf<String?>(null) }
                                        var audioPlayer by remember(m.id) { mutableStateOf<MediaPlayer?>(null) }
                                        LaunchedEffect(m.attachmentPath) {
                                            if(m.attachmentPath!=null) try { attachmentUrl=withContext(Dispatchers.IO) { api.signedAttachmentUrl(m.attachmentPath) } } catch (_:Exception) {}
                                        }
                                        DisposableEffect(m.id) { onDispose { try { audioPlayer?.release() } catch (_:Exception) {} } }
                                        if(m.attachmentPath!=null) {
                                            val url=attachmentUrl
                                            when {
                                                m.attachmentMime?.startsWith("image/")==true && url!=null -> AsyncImage(model=url,contentDescription=m.attachmentName,modifier=Modifier.widthIn(max=240.dp).heightIn(max=220.dp))
                                                m.attachmentMime?.startsWith("video/")==true && url!=null -> AndroidView(factory={ ctx -> VideoView(ctx).apply { setMediaController(MediaController(ctx)); setVideoURI(Uri.parse(url)) } },modifier=Modifier.widthIn(max=260.dp).height(180.dp))
                                                m.attachmentMime?.startsWith("audio/")==true && url!=null -> TextButton(onClick={
                                                    try {
                                                        audioPlayer?.release()
                                                        audioPlayer=MediaPlayer().apply { setDataSource(url); setOnPreparedListener{it.start()}; setOnCompletionListener{it.release();audioPlayer=null}; prepareAsync() }
                                                    } catch(e:Exception) { error=e.message ?: "Не удалось воспроизвести аудио" }
                                                }) { Text("▶ Воспроизвести ${m.attachmentName ?: "аудио"}") }
                                                else -> TextButton(onClick={ if(url!=null) context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url))) }) { Text("📎 ${m.attachmentName ?: "Открыть вложение"}") }
                                            }
                                        }
                                        if(m.replyToId!=null) {
                                            val replied=messages.firstOrNull{it.id==m.replyToId}
                                            Text("↳ "+(replied?.body ?: "Ответ на сообщение").take(70),style=MaterialTheme.typography.labelSmall)
                                        }
                                        if(m.forwardedFromId!=null) Text("Переслано",style=MaterialTheme.typography.labelSmall)
                                        if(m.body.isNotBlank() && m.attachmentPath==null) Text(m.body,style=MaterialTheme.typography.bodyLarge)
                                        else if(m.attachmentPath!=null) Text(m.body,style=MaterialTheme.typography.bodySmall)
                                        if(m.editedAt!=null) Text("изменено",style=MaterialTheme.typography.labelSmall)
                                        Row(horizontalArrangement=Arrangement.spacedBy(4.dp),verticalAlignment=Alignment.CenterVertically) {
                                            if(m.sender==api.userId) Text(if(m.read) "✓✓" else "✓",style=MaterialTheme.typography.labelSmall)
                                            TextButton(onClick={replyTo=m; editingMessage=null; draft=""}) { Text("Ответить") }
                                            TextButton(onClick={forwardingMessage=m}) { Text("Переслать") }
                                            TextButton(onClick={launch { withContext(Dispatchers.IO) { api.toggleReaction(m.id,"❤️") }; messages=withContext(Dispatchers.IO){api.messages(active!!.id)} }}) { Text("❤️") }
                                            if(m.reactions.isNotBlank()) Text(m.reactions,style=MaterialTheme.typography.labelSmall)
                                            if(m.sender==api.userId && m.attachmentPath==null) {
                                                TextButton(onClick={editingMessage=m; draft=m.body}) { Text("Изменить") }
                                                TextButton(onClick={launch { withContext(Dispatchers.IO){api.deleteMessage(m.id)}; messages=withContext(Dispatchers.IO){api.messages(active!!.id)} }}) { Text("Удалить") }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        if(active?.isGroup==true) {
                            OutlinedButton(enabled=currentCallId==null && !busy,onClick={requestGroupCall()}) { Text("Групповой звонок") }
                        } else {
                            OutlinedButton(enabled=currentCallId==null && !busy,onClick={requestCall(false)}) { Text("☎ Звонок") }
                            OutlinedButton(enabled=currentCallId==null && !busy,onClick={requestCall(true)}) { Text("Видеозвонок") }
                        }
                    }
                    if(replyTo!=null) Row(verticalAlignment=Alignment.CenterVertically) {
                        Text("Ответ: "+replyTo!!.body.take(45),modifier=Modifier.weight(1f),style=MaterialTheme.typography.bodySmall)
                        TextButton(onClick={replyTo=null}) { Text("Отмена") }
                    }
                    if(editingMessage!=null) Row(verticalAlignment=Alignment.CenterVertically) {
                        Text("Редактирование",modifier=Modifier.weight(1f),style=MaterialTheme.typography.bodySmall)
                        TextButton(onClick={editingMessage=null; draft=""}) { Text("Отмена") }
                    }
                    Surface(
                        color=MaterialTheme.colorScheme.surface,
                        shape=androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
                        tonalElevation=4.dp,
                        shadowElevation=3.dp,
                        border=androidx.compose.foundation.BorderStroke(1.dp,MaterialTheme.colorScheme.outline.copy(alpha=0.45f)),
                        modifier=Modifier.fillMaxWidth()
                    ) {
                    Row(verticalAlignment=Alignment.CenterVertically,modifier=Modifier.padding(horizontal=4.dp,vertical=4.dp)) {
                        IconButton(enabled=!busy,onClick={photoUri.value=createMediaUri(false); photoUri.value?.let{photoPicker.launch(it)}}) { Text("📷") }
                        IconButton(enabled=!busy,onClick={videoUri.value=createMediaUri(true); videoUri.value?.let{videoPicker.launch(it)}}) { Text("🎥") }
                        IconButton(enabled=!busy,onClick={
                            if(isRecording) {
                                try {
                                    recorder?.stop(); recorder?.release(); recorder=null; isRecording=false
                                    val file=voiceFile; val chatId=active!!.id
                                    if(file!=null) launch {
                                        withContext(Dispatchers.IO) { api.sendAttachment(chatId,Uri.fromFile(file),context,"voice") }
                                        messages=withContext(Dispatchers.IO) { api.messages(chatId) }
                                    }
                                } catch(e:Exception) { error=e.message ?: "Запись не сохранена"; recorder?.release(); recorder=null; isRecording=false }
                            } else micPermission.launch(android.Manifest.permission.RECORD_AUDIO)
                        }) { Text(if(isRecording) "■" else "🎙") }
                        IconButton(enabled=!busy,onClick={filePicker.launch(arrayOf("*/*"))}) { Text("＋") }
                        OutlinedTextField(draft,{draft=it},modifier=Modifier.weight(1f),placeholder={Text(if(editingMessage!=null) "Изменить сообщение…" else "Сообщение…")},maxLines=4)
                        IconButton(enabled=draft.isNotBlank()&&!busy,onClick={
                            val text=draft; val chatId=active!!.id; val edit=editingMessage; val reply=replyTo
                            draft=""; editingMessage=null; replyTo=null
                            launch { messages=withContext(Dispatchers.IO) {
                                if(edit!=null) api.editMessage(edit.id,text) else api.send(chatId,text,reply?.id)
                                api.messages(chatId)
                            } }
                        }) { Icon(Icons.Default.Send,if(editingMessage!=null) "Сохранить" else "Отправить") }
                    }
                    }
                }
                if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if(error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error,modifier=Modifier.padding(top=8.dp))
            }
        }
    }
}

@Composable
fun OrelVideoSurface(track:VideoTrack?,engine:OrelRtcEngine?,modifier:Modifier=Modifier) {
    val context=androidx.compose.ui.platform.LocalContext.current
    val renderer=remember(engine) { org.webrtc.SurfaceViewRenderer(context) }
    DisposableEffect(engine,renderer) {
        if(engine!=null) {
            renderer.init(engine.eglContext,null)
            renderer.setEnableHardwareScaler(true)
        }
        onDispose { renderer.release() }
    }
    DisposableEffect(track,renderer) {
        track?.addSink(renderer)
        onDispose { track?.removeSink(renderer) }
    }
    AndroidView(factory={renderer},modifier=modifier)
}
