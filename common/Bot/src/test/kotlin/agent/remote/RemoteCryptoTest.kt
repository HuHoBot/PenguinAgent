package agent.remote
import com.alibaba.fastjson.JSON
import com.alibaba.fastjson.JSONObject
import java.nio.file.Files
import kotlin.test.*
class RemoteCryptoTest {
 @Test fun backupIsEncryptedAuthenticatedAndRestorable(){
  val dir=Files.createTempDirectory("huhobot-crypto").toFile()
  try{val crypto=RemoteCrypto(dir);val text="bot:\n  secret: do-not-publish\n";val encrypted=crypto.backup(text);assertFalse(encrypted.contains("do-not-publish"));assertEquals(text,crypto.restore(encrypted));assertNotEquals(encrypted,crypto.backup(text));assertFails {crypto.restore(encrypted.dropLast(5)+"AAAAA")}}finally{dir.deleteRecursively()}
 }
 @Test fun retainsExactlyTwoSuccessfulBackups(){
  val dir=Files.createTempDirectory("huhobot-backup").toFile()
  try{val store=RemoteBackups(dir);val backups=(1..3).map {store.prepare("version=$it")};backups.forEach(store::commit);assertEquals(2,store.read().size);assertEquals(listOf("version=2","version=3"),store.read().map {store.crypto.restore(it.getString("ciphertext"))});store.commit(backups.last());assertEquals(2,store.read().size)}finally{dir.deleteRecursively()}
 }
 @Test fun signingMatchesStandardCrossLanguageVector(){
  assertEquals("e24012dd02deab808fbe217aa4695cd40f252223a97eb33d419d1c35e5322587",RemoteCrypto.signature("test-key","POST","/api/remote/poll","1795937000000","00112233445566778899aabbccddeeff","{}"))
 }
}
