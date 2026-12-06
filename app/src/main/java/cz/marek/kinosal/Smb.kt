package cz.marek.kinosal

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.security.bc.BCSecurityProvider
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.share.DiskShare
import java.io.IOException
import java.util.EnumSet
import java.util.concurrent.TimeUnit

/** Sdílená připojení k Samba serverům (SMB2/3 přes smbj). */
object SmbPool {
    data class Entry(val name: String, val isDir: Boolean, val size: Long, val mtime: Long)

    private val client: SMBClient by lazy {
        SMBClient(
            SmbConfig.builder()
                .withSecurityProvider(BCSecurityProvider())
                .withTimeout(30, TimeUnit.SECONDS)
                .withSoTimeout(60, TimeUnit.SECONDS)
                .withMultiProtocolNegotiate(true)
                .build()
        )
    }
    private val shares = HashMap<String, DiskShare>()

    private fun cacheKey(s: SmbSource) = "${s.host}|${s.share}|${s.user}|${s.password}|${s.domain}"

    @Synchronized
    fun share(s: SmbSource): DiskShare {
        val k = cacheKey(s)
        val cached = shares[k]
        if (cached != null) {
            if (cached.isConnected) return cached
            shares.remove(k)
        }
        val conn = client.connect(s.host.trim().trim('/', '\\'))
        val auth = if (s.user.isBlank()) AuthenticationContext.guest()
        else AuthenticationContext(s.user.trim(), s.password.toCharArray(), s.domain.trim().ifBlank { null })
        val session = conn.authenticate(auth)
        val share = session.connectShare(s.share.trim().trim('/', '\\')) as DiskShare
        shares[k] = share
        return share
    }

    @Synchronized
    fun reset() {
        shares.values.forEach { try { it.close() } catch (_: Exception) {} }
        shares.clear()
    }

    /** Cesta uvnitř sdílení ve tvaru, který chce SMB (zpětná lomítka). */
    fun fullPath(s: SmbSource, rel: String): String =
        listOf(s.path.replace('\\', '/').trim('/'), rel.trim('/'))
            .filter { it.isNotEmpty() }.joinToString("/").replace('/', '\\')

    fun list(s: SmbSource, rel: String): List<Entry> {
        val out = ArrayList<Entry>()
        for (f in share(s).list(fullPath(s, rel))) {
            val n = f.fileName
            if (n == "." || n == "..") continue
            val dir = (f.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L
            out += Entry(n, dir, f.endOfFile, f.lastWriteTime.toEpochMillis())
        }
        return out
    }

    fun openRead(s: SmbSource, rel: String): com.hierynomus.smbj.share.File {
        val sh = share(s)
        val path = fullPath(s, rel)
        return try {
            sh.openFile(path, EnumSet.of(AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN, null)
        } catch (e: com.hierynomus.mssmb2.SMBApiException) {
            // některé NAS/Windows nepovolí GENERIC_READ – zkusit jen čtení dat a atributů
            sh.openFile(path, EnumSet.of(AccessMask.FILE_READ_DATA, AccessMask.FILE_READ_ATTRIBUTES, AccessMask.SYNCHRONIZE),
                null, SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null)
        }
    }

    /** Pro tlačítko „Otestovat“: vrátí názvy v kořeni zdroje. */
    fun test(s: SmbSource): List<String> {
        reset()
        return list(s, "").map { if (it.isDir) it.name + "/" else it.name }.sorted()
    }

    /** smbsrc://<idZdroje>/<cesta> – adresa, kterou přehrávač předá SmbDataSource (cesta kódovaná po segmentech). */
    fun uri(sourceId: String, rel: String): Uri = Uri.parse(PathCodec.uriString(sourceId, rel))
}

/** Media3 DataSource, který čte video přímo ze Samby (pozicové čtení s 1MB bufferem → přetáčení). */
@OptIn(UnstableApi::class)
class SmbDataSource(private val store: Store) : BaseDataSource(true) {
    private var file: com.hierynomus.smbj.share.File? = null
    private var uri: Uri? = null
    private var pos = 0L
    private var end = 0L
    private val buf = ByteArray(1 shl 20)
    private var bufStart = 0L
    private var bufLen = 0
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val u = dataSpec.uri
        val src = store.source(u.authority) ?: throw IOException("Zdroj ${u.authority} neexistuje")
        val rel = PathCodec.decode(u.encodedPath ?: "")
        val f = try {
            try {
                SmbPool.openRead(src, rel)
            } catch (e: Exception) {
                SmbPool.reset()               // spojení mohlo vypršet – zkusit znovu
                SmbPool.openRead(src, rel)
            }
        } catch (e: IOException) {
            throw e
        } catch (t: Throwable) {              // přehrávač zvládne jen IOException – jinak by aplikace spadla
            throw IOException("Samba: ${t.javaClass.simpleName}: ${t.message}", t)
        }
        file = f
        // velikost: ze serveru, jinak z knihovny (ze seznamu složky); některé servery dotaz na atributy zamítnou
        val size = try {
            f.fileInformation.standardInformation.endOfFile
        } catch (t: Throwable) {
            store.mediaByPath(src.id, rel)?.size?.takeIf { it > 0 } ?: -1L
        }
        pos = dataSpec.position
        if (size >= 0 && pos > size) throw IOException("Pozice $pos je za koncem souboru ($size B)")
        val known = size >= 0
        end = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() -> if (known) minOf(size, pos + dataSpec.length) else pos + dataSpec.length
            known -> size
            else -> Long.MAX_VALUE                     // neznámá délka – číst až do konce souboru
        }
        bufLen = 0
        bufStart = 0
        opened = true
        transferStarted(dataSpec)
        return if (end == Long.MAX_VALUE) C.LENGTH_UNSET.toLong() else end - pos
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (pos >= end) return C.RESULT_END_OF_INPUT
        if (pos < bufStart || pos >= bufStart + bufLen) {
            val f = file ?: throw IOException("Soubor není otevřený")
            bufStart = pos
            val want = minOf(buf.size.toLong(), end - pos).toInt()
            var got = 0
            try {
                while (got < want) {
                    val r = f.read(buf, bufStart + got, got, want - got)
                    if (r <= 0) break
                    got += r
                }
            } catch (e: IOException) {
                throw e
            } catch (t: Throwable) {          // výpadek spojení apod. → řízená chyba přehrávání, ne pád
                bufLen = 0
                throw IOException("Samba: ${t.javaClass.simpleName}: ${t.message}", t)
            }
            bufLen = got
            if (got == 0) return C.RESULT_END_OF_INPUT
        }
        val avail = (bufStart + bufLen - pos).toInt()
        val n = minOf(length, avail)
        System.arraycopy(buf, (pos - bufStart).toInt(), buffer, offset, n)
        pos += n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        try {
            file?.close()
        } catch (_: Exception) {
        } finally {
            file = null
            uri = null
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }

    class Factory(private val store: Store) : DataSource.Factory {
        override fun createDataSource(): DataSource = SmbDataSource(store)
    }
}
