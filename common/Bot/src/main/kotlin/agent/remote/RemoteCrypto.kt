package agent.remote

import com.alibaba.fastjson.JSON
import com.alibaba.fastjson.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.MGF1ParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

/** End-to-end command encryption; private and backup keys never leave this server. */
class RemoteCrypto(private val directory: File) {
    private val random=SecureRandom()
    private val pair: KeyPair by lazy {
        val file=File(directory,"transport-key.json")
        if(!file.exists()) {
            val keys=KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            atomic(file,JSON.toJSONString(mapOf("public" to b64(keys.public.encoded),"private" to b64(keys.private.encoded))))
        }
        val value=JSON.parseObject(file.readText(Charsets.UTF_8));val factory=KeyFactory.getInstance("RSA")
        KeyPair(factory.generatePublic(X509EncodedKeySpec(unb64(value.getString("public")))),factory.generatePrivate(PKCS8EncodedKeySpec(unb64(value.getString("private")))))
    }
    fun publicKey(): String=b64(pair.public.encoded)
    fun decrypt(id: String,envelope: JSONObject): JSONObject {
        require(envelope.getIntValue("v")==1) { "不支持的加密协议" }
        val rsa=Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding")
        rsa.init(Cipher.DECRYPT_MODE,pair.private,OAEPParameterSpec("SHA-256","MGF1",MGF1ParameterSpec.SHA256,PSource.PSpecified.DEFAULT))
        val key=rsa.doFinal(unb64(envelope.getString("key")))
        val iv=unb64(envelope.getString("iv"));require(key.size==32&&iv.size==12)
        val aes=Cipher.getInstance("AES/GCM/NoPadding")
        aes.init(Cipher.DECRYPT_MODE,SecretKeySpec(key,"AES"),GCMParameterSpec(128,iv));aes.updateAAD(id.toByteArray(Charsets.UTF_8))
        val bytes=aes.doFinal(unb64(envelope.getString("data")));require(bytes.size<=1048576)
        return JSON.parseObject(String(bytes,Charsets.UTF_8)).also { require(it.getString("id")==id) }
    }
    fun backup(text: String): String {
        require(text.toByteArray(Charsets.UTF_8).size<=512*1024) { "配置超过备份安全上限" }
        val file=File(directory,"backup-key")
        if(!file.exists())atomic(file,b64(ByteArray(32).also(random::nextBytes)))
        val key=unb64(file.readText().trim());require(key.size==32)
        val iv=ByteArray(12).also(random::nextBytes);val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,SecretKeySpec(key,"AES"),GCMParameterSpec(128,iv))
        return "v1:${b64(iv)}:${b64(cipher.doFinal(text.toByteArray(Charsets.UTF_8)))}"
    }
    fun restore(text: String): String {
        val parts=text.split(':');require(parts.size==3&&parts[0]=="v1")
        val key=unb64(File(directory,"backup-key").readText().trim());val iv=unb64(parts[1]);require(key.size==32&&iv.size==12)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,SecretKeySpec(key,"AES"),GCMParameterSpec(128,iv))
        val bytes=cipher.doFinal(unb64(parts[2]));require(bytes.size<=512*1024)
        return String(bytes,Charsets.UTF_8)
    }
    fun credentials(service: RemoteService): JSONObject=JSONObject().apply {
        put("transportKey",publicKey())
        if(service.username.isNotBlank()&&service.password.length>=12){
            val file=File(directory,"credential-salt");if(!file.exists())atomic(file,nonce())
            val salt=file.readText().trim()
            put("user",sha256(service.username));put("salt",salt)
            put("password",hex(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(service.password.toCharArray(),salt.toByteArray(Charsets.UTF_8),100000,256)).encoded))
        }
    }
    companion object {
        fun b64(value: ByteArray): String=Base64.getEncoder().encodeToString(value)
        fun unb64(value: String): ByteArray=Base64.getDecoder().decode(value)
        fun hex(value: ByteArray): String=value.joinToString(""){"%02x".format(it.toInt()and 255)}
        fun sha256(value: String): String=hex(MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)))
        fun nonce(): String=hex(ByteArray(16).also(SecureRandom()::nextBytes))
        fun signature(key: String,method: String,path: String,time: String,nonce: String,body: String): String {
            val mac=Mac.getInstance("HmacSHA256");mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8),"HmacSHA256"))
            return hex(mac.doFinal(listOf(method,path,time,nonce,sha256(body)).joinToString("\n").toByteArray(Charsets.UTF_8)))
        }
        @Synchronized fun atomic(file: File,text: String){
            file.parentFile?.mkdirs();val temp=Files.createTempFile(file.parentFile.toPath(),file.name,".tmp")
            try{
                runCatching { Files.setPosixFilePermissions(temp,java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")) }
                Files.write(temp,text.toByteArray(Charsets.UTF_8))
                try{Files.move(temp,file.toPath(),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE)}
                catch(_:java.nio.file.AtomicMoveNotSupportedException){Files.move(temp,file.toPath(),StandardCopyOption.REPLACE_EXISTING)}
            }finally{Files.deleteIfExists(temp)}
        }
    }
}
