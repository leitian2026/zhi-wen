package com.example.multiaccount

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.mozilla.geckoview.Autocomplete
import org.mozilla.geckoview.GeckoResult
import java.net.URI
import java.security.KeyStore
import java.util.UUID
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class SavedLogin(val id:String,val accountId:String,val origin:String,val formActionOrigin:String?,val httpRealm:String?,val username:String,val password:String,val guid:String,val updatedAt:Long=0L)

/** 按浏览器账号隔离的本地密码库；密码字段使用 Android Keystore AES-GCM 加密。 */
object PasswordVault {
    @Volatile var activeAccountId:String? = null
    /** 由主界面设置：除给定账号外，是否还有别的账号的会话处于活跃状态。只在主线程调用。 */
    var otherAccountActive:((String)->Boolean)? = null
    /** 内核取密码时不说明是哪个标签在请求：别的账号也有活跃会话时，一律不给。 */
    private fun mayFill(accountId:String)=otherAccountActive?.invoke(accountId)!=true
    @Volatile private var appContext:Context? = null
    private val pendingSaveAccounts=ConcurrentHashMap<String,String>()
    @Volatile private var cachedKey:SecretKey?=null
    private val keyLock=Any()
    fun associateSaveAccount(login:Autocomplete.LoginEntry,accountId:String){
        if(accountId.isBlank())return
        pendingSaveAccounts[pendingKey(login)]=accountId
    }
    fun hasGuid(context:Context,accountId:String,guid:String?):Boolean {
        if(accountId.isBlank()||guid.isNullOrBlank())return false
        val helper=helper(context)
        return try {
            helper.readableDatabase.query("logins",arrayOf("id"),"account_id=? AND guid=?",arrayOf(accountId,guid),null,null,null).use{it.moveToFirst()}
        } finally {  }
    }
    private fun pendingKey(login:Autocomplete.LoginEntry):String {
        login.guid?.takeIf{it.isNotBlank()}?.let{return "guid:"+it}
        val raw=login.origin+"\u0000"+login.username+"\u0000"+login.password
        return "hash:"+Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8)),Base64.NO_WRAP)
    }
    fun initialize(context:Context) { appContext=context.applicationContext }
    private const val ALIAS="zhiwen.passwords.aes"
    private const val DB="passwords.db"
    @Volatile private var databaseHelper:Helper?=null
    private val databaseLock=Any()
    private fun helper(context:Context):Helper {
        databaseHelper?.let{return it}
        synchronized(databaseLock) {
            databaseHelper?.let{return it}
            return Helper(context.applicationContext).also{databaseHelper=it}
        }
    }

    private class Helper(c:Context):SQLiteOpenHelper(c,DB,null,1) {
        override fun onCreate(db:SQLiteDatabase) {
            db.execSQL("CREATE TABLE logins(id TEXT PRIMARY KEY,account_id TEXT NOT NULL,origin TEXT NOT NULL,form_action_origin TEXT,http_realm TEXT,username TEXT NOT NULL,password TEXT NOT NULL,guid TEXT NOT NULL,created_at INTEGER NOT NULL,updated_at INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX login_account_origin ON logins(account_id,origin)")
            db.execSQL("CREATE UNIQUE INDEX login_account_guid ON logins(account_id,guid)")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int) {}
    }
    private fun key():SecretKey {
        cachedKey?.let{return it}
        synchronized(keyLock) {
            cachedKey?.let{return it}
            val ks=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (ks.getKey(ALIAS,null) as? SecretKey)?.let { cachedKey=it; return it }
            val gen=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore")
            gen.init(KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build())
            return gen.generateKey().also{cachedKey=it}
        }
    }
    private fun encrypt(s:String):String {
        val c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,key())
        return Base64.encodeToString(c.iv+c.doFinal(s.toByteArray(Charsets.UTF_8)),Base64.NO_WRAP)
    }
    private fun decrypt(s:String):String {
        val b=Base64.decode(s,Base64.NO_WRAP);require(b.size>12)
        val c=Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,b.copyOfRange(0,12)))
        return String(c.doFinal(b.copyOfRange(12,b.size)),Charsets.UTF_8)
    }
    private fun origin(value:String):String?=try {
        val u=URI(if(value.contains("://"))value else "https://"+value)
        val scheme=u.scheme?.lowercase();val host=u.host?.lowercase()
        if((scheme!="http"&&scheme!="https")||host.isNullOrBlank())null
        else scheme+"://"+host+(if(u.port>=0)":"+u.port else "")
    }catch(_:Exception){null}
    private fun host(value:String):String?=try {
        val raw=value.trim()
        val parsed=URI(if(raw.contains("://")) raw else "https://"+raw)
        parsed.host?.lowercase(Locale.ROOT)?.trimEnd('.')?.takeIf{it.isNotBlank()}
    }catch(_:Exception){null}
    /** GeckoView 传入的 domain 可能是主机名，也可能带 scheme / 端口；只按规范化后的精确主机匹配。 */
    private fun domainHost(value:String):String?=host(value)
    fun list(context:Context,accountId:String):List<SavedLogin> = listWithIntegrity(context,accountId).first

    /** 一次数据库扫描同时取得可解密记录和异常数量，避免管理页重复解密。 */
    fun listWithIntegrity(context:Context,accountId:String):Pair<List<SavedLogin>,Int> {
        val out=ArrayList<SavedLogin>()
        var failed=0
        val helper=helper(context)
        try {
            helper.readableDatabase.query("logins",arrayOf("id","account_id","origin","form_action_origin","http_realm","username","password","guid","updated_at"),
                "account_id=?",arrayOf(accountId),null,null,"updated_at DESC").use{c->
                while(c.moveToNext()) {
                    try {
                        out.add(SavedLogin(c.getString(0),c.getString(1),c.getString(2),c.getString(3),c.getString(4),c.getString(5),decrypt(c.getString(6)),c.getString(7),c.getLong(8)))
                    } catch(_:Exception) { failed++ }
                }
            }
        } finally {  }
        return out to failed
    }
    /** 事务回滚快照使用：读取全部可解密记录，包括任何暂时孤立的账号记录。 */
    fun listAll(context:Context):List<SavedLogin> {
        val out=ArrayList<SavedLogin>()
        helper(context).readableDatabase.query(
            "logins",
            arrayOf("id","account_id","origin","form_action_origin","http_realm","username","password","guid","updated_at"),
            null,null,null,null,"updated_at DESC"
        ).use { c ->
            while(c.moveToNext()) {
                out.add(SavedLogin(c.getString(0),c.getString(1),c.getString(2),c.getString(3),c.getString(4),
                    c.getString(5),decrypt(c.getString(6)),c.getString(7),c.getLong(8)))
            }
        }
        return out
    }

    fun unreadableCount(context:Context,accountId:String?=null):Int {
        if(!accountId.isNullOrBlank()) return listWithIntegrity(context,accountId).second
        val helper=helper(context)
        var failed=0
        try {
            helper.readableDatabase.query("logins",arrayOf("password"),null,null,null,null,null).use{cursor->
                while(cursor.moveToNext()) try { decrypt(cursor.getString(0)) } catch(_:Exception) { failed++ }
            }
        } finally {  }
        return failed
    }
    fun save(context:Context,accountId:String,site:String,user:String,pass:String,guid:String=UUID.randomUUID().toString(),action:String?=null,realm:String?=null){
        require(accountId.isNotBlank()&&user.isNotBlank()&&pass.isNotEmpty())
        val normalized=origin(site)?:throw IllegalArgumentException("Invalid website origin")
        val now=System.currentTimeMillis()
        val v=ContentValues().apply{put("id",UUID.randomUUID().toString());put("account_id",accountId);put("origin",normalized);put("form_action_origin",action);put("http_realm",realm);put("username",user);put("password",encrypt(pass));put("guid",guid);put("created_at",now);put("updated_at",now)}
        val helper=helper(context)
        val db=helper.writableDatabase
        db.beginTransaction()
        try{db.delete("logins","account_id=? AND guid=?",arrayOf(accountId,guid));db.insertOrThrow("logins",null,v);db.setTransactionSuccessful()}
        finally{db.endTransaction();}
    }
    /** 同一账号里是否已有同网站、同用户名的另一条记录。 */
    fun hasSameLogin(context:Context,accountId:String,site:String,user:String,exceptId:String?):Boolean {
        val normalized=origin(site)?:return false
        return helper(context).readableDatabase.query("logins",arrayOf("id"),"account_id=? AND origin=? AND username=?",arrayOf(accountId,normalized,user),null,null,null).use{c->
            var found=false
            while(!found&&c.moveToNext()) found=c.getString(0)!=exceptId
            found
        }
    }
    fun delete(context:Context,accountId:String,id:String){
        val helper=helper(context)
        try{helper.writableDatabase.delete("logins","account_id=? AND id=?",arrayOf(accountId,id))}finally{}
    }
    fun removeAccount(context:Context,accountId:String){
        val helper=helper(context)
        try{helper.writableDatabase.delete("logins","account_id=?",arrayOf(accountId))}finally{}
    }
    /** 只从 SQLite 读取当前账号、当前 origin 的记录，再解密匹配结果。 */
    fun listForDomain(context:Context,accountId:String,domain:String):List<SavedLogin> {
        val raw=domain.trim()
        val parsed=try{URI(if(raw.contains("://"))raw else "https://"+raw)}catch(_:Exception){return emptyList()}
        val hostName=parsed.host?.lowercase(Locale.ROOT)?.trimEnd('.')?.takeIf{it.isNotBlank()} ?: return emptyList()
        val port=parsed.port
        val hasExplicitScheme=raw.contains("://")
        val schemes=if(hasExplicitScheme) listOf(parsed.scheme.lowercase(Locale.ROOT)) else listOf("https","http")
        val origins=schemes.flatMap{scheme->
            val base=scheme+"://"+hostName
            if(port>=0) listOf(base+":"+port)
            else listOf(base,base+(if(scheme=="https") ":443" else ":80"))
        }
        val helper=helper(context)
        val out=ArrayList<SavedLogin>()
        try {
            val placeholders=origins.joinToString(","){"?"}
            val args=arrayOf(accountId,*origins.toTypedArray())
            helper.readableDatabase.query("logins",arrayOf("id","account_id","origin","form_action_origin","http_realm","username","password","guid","updated_at"),
                "account_id=? AND origin IN ($placeholders)",args,null,null,"updated_at DESC").use{c->
                while(c.moveToNext())try{out.add(SavedLogin(c.getString(0),c.getString(1),c.getString(2),c.getString(3),c.getString(4),c.getString(5),decrypt(c.getString(6)),c.getString(7),c.getLong(8)))}catch(_:Exception){}
            }
        } finally {}
        return out
    }

    /** 恢复前验证全部记录；任何无效项都拒绝整个恢复，不能清库后静默跳过。 */
    fun validateForRestore(entries:List<SavedLogin>, accountIds:Set<String>) {
        val seen = HashSet<String>()
        for (x in entries) {
            require(x.accountId.isNotBlank() && x.accountId in accountIds) { "密码记录关联了不存在的浏览器账号" }
            require(x.username.isNotBlank() && x.password.isNotEmpty()) { "密码记录缺少用户名或密码" }
            require(origin(x.origin) != null) { "密码记录包含无效的网站地址" }
            require(x.formActionOrigin.isNullOrBlank() || origin(x.formActionOrigin) != null) { "密码记录包含无效的表单地址" }
            if (x.guid.isNotBlank()) {
                require(seen.add(x.accountId + "\u0000" + x.guid)) { "备份中存在重复的密码记录标识" }
            }
        }
    }

    /** 导入恢复：验证完成后在 SQLite 事务中整体替换，并用新设备 Keystore 重新加密。 */
    fun replaceAll(context:Context, entries:List<SavedLogin>) {
        val helper=helper(context)
        val db=helper.writableDatabase
        db.beginTransaction()
        try {
            db.delete("logins",null,null)
            val now=System.currentTimeMillis()
            for (x in entries) {
                val normalized=origin(x.origin) ?: error("密码记录包含无效的网站地址")
                require(x.accountId.isNotBlank() && x.username.isNotBlank() && x.password.isNotEmpty()) {
                    "密码记录不完整"
                }
                val values=ContentValues().apply {
                    put("id",UUID.randomUUID().toString())
                    put("account_id",x.accountId)
                    put("origin",normalized)
                    put("form_action_origin",x.formActionOrigin)
                    put("http_realm",x.httpRealm)
                    put("username",x.username)
                    put("password",encrypt(x.password))
                    put("guid",x.guid.ifBlank { UUID.randomUUID().toString() })
                    put("created_at",now)
                    put("updated_at",now)
                }
                db.insertOrThrow("logins",null,values)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun toGecko(x:SavedLogin)=Autocomplete.LoginEntry.Builder().guid(x.guid).origin(x.origin).formActionOrigin(x.formActionOrigin).httpRealm(x.httpRealm).username(x.username).password(x.password).build()
    /** 读库和解密放在一次性后台线程；回到主线程时账号已经换了 / 应用已离开前台，就什么都不给。须在主线程调用。 */
    private fun fetchInBackground(accountId:String,load:()->List<SavedLogin>):GeckoResult<Array<Autocomplete.LoginEntry>>{
        val result=GeckoResult<Array<Autocomplete.LoginEntry>>()
        val main=Handler(Looper.getMainLooper())
        Thread {
            val entries:Array<Autocomplete.LoginEntry> =
                try { load().map{toGecko(it)}.toTypedArray() } catch(_:Exception) { emptyArray() }
            main.post { result.complete(if(activeAccountId==accountId && mayFill(accountId)) entries else emptyArray()) }
        }.start()
        return result
    }
    val storageDelegate=object:Autocomplete.StorageDelegate{
        override fun onLoginFetch(domain:String):GeckoResult<Array<Autocomplete.LoginEntry>>{
            val id=activeAccountId;val ctx=appContext
            if(id.isNullOrBlank()||ctx==null||!mayFill(id))return GeckoResult.fromValue(emptyArray())
            val hostName=domainHost(domain) ?: return GeckoResult.fromValue(emptyArray())
            // 同一网站可保存多组账号；全部返回给 GeckoView，由 onLoginSelect 让用户选择。
            // 只匹配完全相同的主机名，不向相邻子域名泄露凭据。
            return fetchInBackground(id) { listForDomain(ctx,id,domain) }
        }
        override fun onLoginFetch():GeckoResult<Array<Autocomplete.LoginEntry>>{
            val id=activeAccountId;val ctx=appContext
            if(id.isNullOrBlank()||ctx==null||!mayFill(id))return GeckoResult.fromValue(emptyArray())
            return fetchInBackground(id) { list(ctx,id) }
        }
        override fun onLoginSave(login:Autocomplete.LoginEntry){
            val guid=login.guid?:UUID.randomUUID().toString()
            // 只接受对应标签在用户确认弹窗时绑定的账号；禁止回退到当前活动账号，避免切换标签后的错存。
            val id=pendingSaveAccounts.remove(pendingKey(login))?:return
            val ctx=appContext?:return
            try{save(ctx,id,login.origin,login.username,login.password,guid,login.formActionOrigin,login.httpRealm)}catch(_:Exception){}
        }
    }
}
