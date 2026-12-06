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
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/** Sdílená připojení k Samba serverům (SMB2/3 přes smbj). */
object SmbPool {
    data class Entry(val name: String, val isDir: Boolean, val size: Long, val mtime: Long)

    // klienta lze zahodit a vytvořit znovu – smbj si spojení se serverem pamatuje interně, takže po výpadku
    // (server zavřel nečinné spojení, telefon změnil síť / usnul) by connect() vracel pořád totéž mrtvé spojení
    // → „Broken pipe“
    private var clientRef: SMBClient? = null

    private fun client(): SMBClient = clientRef ?: SMBClient(
        SmbConfig.builder()
            .withSecurityProvider(BCSecurityProvider())
            .withTimeout(30, TimeUnit.SECONDS)
            .withSoTimeout(60, TimeUnit.SECONDS)
            .withMultiProtocolNegotiate(true)
            .build()
    ).also { clientRef = it }

    private val shares = HashMap<String, DiskShare>()

    private fun cacheKey(s: SmbSource) = "${s.host}|${s.share}|${s.user}|${s.password}|${s.domain}"

    @Synchronized
    fun share(s: SmbSource): DiskShare {
        val k = cacheKey(s)
        val cached = shares[k]
        if (cached != null) {
            val alive = try {
                cached.isConnected && cached.treeConnect.session.connection.isConnected
            } catch (t: Throwable) {
                false
            }
            if (alive) return cached
            shares.remove(k)
            try { cached.close() } catch (_: Throwable) {}
        }
        val conn = client().connect(s.host.trim().trim('/', '\\'))
        val auth = if (s.user.isBlank()) AuthenticationContext.guest()
        else AuthenticationContext(s.user.trim(), s.password.toCharArray(), s.domain.trim().ifBlank { null })
        val session = conn.authenticate(auth)
        val share = session.connectShare(s.share.trim().trim('/', '\\')) as DiskShare
        shares[k] = share
        return share
    }

    @Synchronized
    fun reset() {
        shares.values.forEach { try { it.close() } catch (_: Throwable) {} }
        shares.clear()
        try { clientRef?.close() } catch (_: Throwable) {}    // zavře i všechna (mrtvá) spojení
        clientRef = null
    }

    /** Chyba spojení (server spojení zavřel, výpadek sítě) – má smysl se znovu připojit. */
    fun isConnectionError(t: Throwable?): Boolean {
        var c = t
        var depth = 0
        while (c != null && depth < 8) {
            val n = c.javaClass.simpleName
            val m = c.message.orEmpty()
            if (n == "TransportException" || c is java.net.SocketException || c is java.io.EOFException ||
                c is java.net.SocketTimeoutException || m.contains("Broken pipe", true) ||
                m.contains("Connection reset", true) || m.contains("Connection is closed", true) ||
                m.contains("STATUS_NETWORK_NAME_DELETED") || m.contains("STATUS_USER_SESSION_DELETED") ||
                m.contains("STATUS_NETWORK_SESSION_EXPIRED")
            ) return true
            c = c.cause
            depth++
        }
        return false
    }

    /** Cesta uvnitř sdílení ve tvaru, který chce SMB (zpětná lomítka). */
    fun fullPath(s: SmbSource, rel: String): String =
        listOf(s.path.replace('\\', '/').trim('/'), rel.trim('/'))
            .filter { it.isNotEmpty() }.joinToString("/").replace('/', '\\')

    fun list(s: SmbSource, rel: String): List<Entry> = try {
        listOnce(s, rel)
    } catch (e: Exception) {
        if (!isConnectionError(e)) throw e
        reset()                                // mrtvé spojení → znovu připojit a zkusit jednou znovu
        listOnce(s, rel)
    }

    private fun listOnce(s: SmbSource, rel: String): List<Entry> {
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

/** Statistika čtení pro diagnostiku v přehrávači (načteno, rychlost). */
object SmbStats {
    @Volatile var bytes = 0L
    @Volatile var rate = 0L               // B/s (klouzavý průměr)
    @Volatile var lastError: String? = null
    private var winStart = System.currentTimeMillis()
    private var winBytes = 0L

    @Synchronized
    fun add(n: Int) {
        bytes += n
        winBytes += n
        val now = System.currentTimeMillis()
        val dt = now - winStart
        if (dt >= 1000) {
            rate = (rate + winBytes * 1000 / dt) / 2
            winStart = now
            winBytes = 0
        }
    }

    fun reset() { bytes = 0; rate = 0; lastError = null }
}

/**
 * Media3 DataSource, který čte video přímo ze Samby.
 * Čte DOPŘEDU v několika blocích souběžně (pipelining) – přes Wi-Fi jinak každý blok čeká na odezvu
 * serveru a velké soubory (4K, H.265) se „pořád načítají“.
 */
@OptIn(UnstableApi::class)
class SmbDataSource(private val store: Store) : BaseDataSource(true) {
    companion object {
        private const val CHUNK = 512 * 1024        // velikost jednoho požadavku
        private const val AHEAD = 6                  // kolik bloků držet rozpracovaných (~3 MB)
        private val pool: ExecutorService = Executors.newFixedThreadPool(12) { r ->
            Thread(r, "smb-read").apply { isDaemon = true }
        }
    }

    private var file: com.hierynomus.smbj.share.File? = null
    private var uri: Uri? = null
    private var pos = 0L
    private var end = 0L
    private var nextFetch = 0L
    private val pending = ArrayDeque<Pair<Long, Future<ByteArray>>>()
    private var cur: ByteArray? = null
    private var curStart = 0L
    private var opened = false
    private var chunk = CHUNK
    private var src: SmbSource? = null
    private var rel = ""
    private var recoveries = 0

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val u = dataSpec.uri
        val src = store.source(u.authority) ?: throw IOException("Zdroj ${u.authority} neexistuje")
        val rel = PathCodec.decode(u.encodedPath ?: "")
        this.src = src
        this.rel = rel
        recoveries = 0
        val f = try {
            try {
                SmbPool.openRead(src, rel)
            } catch (e: Exception) {
                SmbPool.reset()               // spojení mohlo vypršet – zahodit VŠE a připojit znovu
                SmbPool.openRead(src, rel)
            }
        } catch (e: IOException) {
            SmbStats.lastError = e.message
            throw e
        } catch (t: Throwable) {              // přehrávač zvládne jen IOException – jinak by aplikace spadla
            SmbStats.lastError = "${t.javaClass.simpleName}: ${t.message}"
            throw IOException("Samba: ${t.javaClass.simpleName}: ${t.message} (soubor: $rel)", t)
        }
        file = f
        // blok nesmí být větší, než server dovolí (starší NAS se SMB 2.0 jen 64 kB)
        chunk = try {
            minOf(CHUNK, SmbPool.share(src).treeConnect.session.connection.negotiatedProtocol.maxReadSize)
                .coerceAtLeast(64 * 1024)
        } catch (t: Throwable) {
            64 * 1024
        }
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
        nextFetch = pos
        cur = null
        pending.clear()
        fill()
        opened = true
        transferStarted(dataSpec)
        return if (end == Long.MAX_VALUE) C.LENGTH_UNSET.toLong() else end - pos
    }

    /** Doplní frontu rozpracovaných bloků. */
    private fun fill() {
        val f = file ?: return
        val ahead = maxOf(AHEAD, (3 * 1024 * 1024) / chunk).coerceAtMost(24)    // ~3 MB dopředu
        while (pending.size < ahead && nextFetch < end) {
            val start = nextFetch
            val len = minOf(chunk.toLong(), end - start).toInt()
            nextFetch += len
            pending.addLast(start to pool.submit<ByteArray> {
                val b = ByteArray(len)
                var got = 0
                var tries = 0
                while (got < len) {
                    val r = try {
                        f.read(b, start + got, got, len - got)
                    } catch (e: RuntimeException) {
                        // server zatím nepřidělil dost „kreditů“ pro souběžné požadavky → chvíli počkat a zkusit znovu
                        if (tries++ < 40 && (e.message ?: "").contains("credit", ignoreCase = true)) {
                            Thread.sleep(50); continue
                        }
                        throw e
                    }
                    if (r <= 0) break
                    got += r
                }
                if (got < len) b.copyOf(got) else b
            })
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (pos >= end) return C.RESULT_END_OF_INPUT
        var c = cur
        if (c == null || pos >= curStart + c.size) {
            fill()
            val (start, fut) = pending.removeFirstOrNull() ?: return C.RESULT_END_OF_INPUT
            c = try {
                fut.get(90, TimeUnit.SECONDS)
            } catch (e: java.util.concurrent.ExecutionException) {
                val t = e.cause ?: e
                SmbStats.lastError = "${t.javaClass.simpleName}: ${t.message}"
                // spojení spadlo uprostřed přehrávání → znovu připojit a pokračovat od stejného místa
                if (recoveries < 3 && SmbPool.isConnectionError(t)) {
                    reconnect()
                    return read(buffer, offset, length)
                }
                throw if (t is IOException) t else IOException("Samba: ${t.javaClass.simpleName}: ${t.message}", t)
            } catch (e: java.util.concurrent.TimeoutException) {
                SmbStats.lastError = "Server neodpovídá (90 s)"
                throw IOException("Samba: server neodpovídá", e)
            }
            if (c.isEmpty()) return C.RESULT_END_OF_INPUT       // konec souboru (neznámá délka)
            cur = c
            curStart = start
            fill()
        }
        val off = (pos - curStart).toInt()
        val n = minOf(length, c.size - off)
        System.arraycopy(c, off, buffer, offset, n)
        pos += n
        bytesTransferred(n)
        SmbStats.add(n)
        return n
    }

    override fun getUri(): Uri? = uri

    /** Nové spojení a nový otevřený soubor; čtení pokračuje od aktuální pozice. */
    private fun reconnect() {
        recoveries++
        pending.forEach { (_, f) -> f.cancel(true) }
        pending.clear()
        cur = null
        try { file?.close() } catch (_: Throwable) {}
        file = null
        val s = src ?: throw IOException("Zdroj není znám")
        SmbPool.reset()
        Thread.sleep(300L * recoveries)
        file = try {
            SmbPool.openRead(s, rel)
        } catch (e: IOException) {
            throw e
        } catch (t: Throwable) {
            throw IOException("Samba (znovu připojení): ${t.javaClass.simpleName}: ${t.message}", t)
        }
        SmbStats.lastError = "Spojení obnoveno (${recoveries}×)"
        nextFetch = pos
        fill()
    }

    override fun close() {
        pending.forEach { (_, f) -> f.cancel(false) }
        pending.clear()
        cur = null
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
