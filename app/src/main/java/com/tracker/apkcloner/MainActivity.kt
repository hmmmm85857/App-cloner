package com.tracker.apkcloner

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import com.android.apksig.ApkSigner
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.Security
import java.security.cert.X509Certificate
import java.util.Date
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class MainActivity : Activity() {

    private lateinit var listContainer: LinearLayout
    private val downloads: File
        get() = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "APK Cloner"

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
        }

        val refreshBtn = Button(this).apply {
            text = "Refresh Daftar APK"
            setOnClickListener { ensurePermissionThenLoad() }
        }
        root.addView(refreshBtn)

        listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scroll = ScrollView(this)
        scroll.addView(listContainer)
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        setContentView(root)
        ensurePermissionThenLoad()
    }

    override fun onResume() {
        super.onResume()
        if (::listContainer.isInitialized) loadApks()
    }

    private fun ensurePermissionThenLoad() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (!Environment.isExternalStorageManager()) {
                Toast.makeText(this, "Beri izin All files access dulu", Toast.LENGTH_LONG).show()
                startActivity(Intent(
                    Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:$packageName")
                ))
            }
        } else {
            requestPermissions(arrayOf(
                android.Manifest.permission.READ_EXTERNAL_STORAGE,
                android.Manifest.permission.WRITE_EXTERNAL_STORAGE), 100)
        }
        loadApks()
    }

    private fun loadApks() {
        listContainer.removeAllViews()
        val files = downloads.listFiles { f -> f.isFile && f.name.endsWith(".apk", true) }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()

        if (files.isEmpty()) {
            listContainer.addView(TextView(this).apply {
                text = "Tidak ada APK di folder Downloads"
                setPadding(0, 32, 0, 0)
            })
            return
        }

        for (f in files) {
            val tv = TextView(this).apply {
                text = "${f.name}\n${String.format("%.2f MB", f.length() / 1024.0 / 1024.0)}"
                textSize = 15f
                setPadding(16, 28, 16, 28)
                setBackgroundColor(Color.parseColor("#F0F0F0"))
                setOnClickListener { onApkClicked(f) }
            }
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.setMargins(0, 0, 0, 12)
            listContainer.addView(tv, lp)
        }
    }

    private fun onApkClicked(file: File) {
        val items = arrayOf("Clone (salin file)", "Edit package name", "Hapus")
        AlertDialog.Builder(this)
            .setTitle(file.name)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> doClone(file)
                    1 -> doEditPackage(file)
                    2 -> { file.delete(); loadApks() }
                }
            }.show()
    }

    private fun doClone(file: File) {
        try {
            val out = cloneApk(file)
            Toast.makeText(this, "Clone: ${out.absolutePath}", Toast.LENGTH_LONG).show()
            loadApks()
        } catch (e: Exception) {
            Toast.makeText(this, "Gagal clone: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun doEditPackage(file: File) {
        val input = EditText(this).apply { hint = "com.new.package.name" }
        AlertDialog.Builder(this)
            .setTitle("Package name baru")
            .setView(input)
            .setPositiveButton("Edit") { _, _ ->
                val newPkg = input.text.toString().trim()
                if (newPkg.count { it == '.' } < 1 || newPkg.contains(" ")) {
                    Toast.makeText(this, "Package tidak valid", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                try {
                    val out = editPackageName(file, newPkg)
                    Toast.makeText(this, "Edited: ${out.absolutePath}", Toast.LENGTH_LONG).show()
                    installApk(out)
                    loadApks()
                } catch (e: Exception) {
                    Toast.makeText(this, "Gagal edit: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun installApk(file: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !packageManager.canRequestPackageInstalls()) {
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:$packageName")))
            Toast.makeText(this, "Izinkan install lalu ulangi", Toast.LENGTH_LONG).show()
            return
        }
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(intent)
    }

    private fun cloneApk(src: File): File {
        val outDir = File(getExternalFilesDir(null), "clones").apply { mkdirs() }
        val out = File(outDir, "${src.nameWithoutExtension}_clone_${System.currentTimeMillis()}.apk")
        src.inputStream().use { input ->
            out.outputStream().use { output -> input.copyTo(output) }
        }
        return out
    }

    private fun editPackageName(src: File, newPackage: String): File {
        val tmpDir = File(cacheDir, "apk_edit").apply { deleteRecursively(); mkdirs() }
        val patchedApk = File(tmpDir, "patched.apk")

        var manifest: ByteArray? = null
        ZipInputStream(src.inputStream()).use { zis ->
            var e: ZipEntry? = zis.nextEntry
            while (e != null) {
                if (e.name == "AndroidManifest.xml") {
                    manifest = zis.readBytes()
                    break
                }
                e = zis.nextEntry
            }
        }
        val original = manifest ?: error("AndroidManifest.xml tidak ada")
        val patched = AxmlPatcher.replacePackageName(original, newPackage)
            ?: error("Gagal patch package name di manifest")

        ZipOutputStream(FileOutputStream(patchedApk)).use { zos ->
            ZipInputStream(src.inputStream()).use { zis ->
                var e: ZipEntry? = zis.nextEntry
                while (e != null) {
                    if (!e.name.startsWith("META-INF/")) {
                        val data = if (e.name == "AndroidManifest.xml") patched else zis.readBytes()
                        zos.putNextEntry(ZipEntry(e.name))
                        zos.write(data)
                        zos.closeEntry()
                    }
                    e = zis.nextEntry
                }
            }
        }

        val outDir = File(getExternalFilesDir(null), "edited").apply { mkdirs() }
        val out = File(outDir, "${src.nameWithoutExtension}_edited_${System.currentTimeMillis()}.apk")
        ApkSignerUtil.sign(patchedApk, out)
        return out
    }
}

object AxmlPatcher {

    fun replacePackageName(axml: ByteArray, newPackage: String): ByteArray? = try {
        val buf = ByteBuffer.wrap(axml).order(ByteOrder.LITTLE_ENDIAN)
        val spStart = 8
        if ((buf.getShort(spStart).toInt() and 0xFFFF) != 0x0001) return null

        val headerSize = buf.getShort(spStart + 2).toInt() and 0xFFFF
        val chunkSize = buf.getInt(spStart + 4)
        val stringCount = buf.getInt(spStart + 8)
        val styleCount = buf.getInt(spStart + 12)
        val flags = buf.getInt(spStart + 16)
        val stringsStart = buf.getInt(spStart + 20)
        val stylesStart = buf.getInt(spStart + 24)
        val isUtf8 = (flags and 0x100) != 0

        val offsetsBase = spStart + headerSize
        val stringDataBase = spStart + stringsStart

        val strings = Array(stringCount) { i ->
            val off = buf.getInt(offsetsBase + i * 4)
            readString(buf, stringDataBase + off, isUtf8)
        }

        val pkgAttrIdx = strings.indexOf("package")
        var targetIdx = -1
        var pos = spStart + chunkSize
        while (pos + 8 <= axml.size) {
            val cType = buf.getShort(pos).toInt() and 0xFFFF
            val cHeader = buf.getShort(pos + 2).toInt() and 0xFFFF
            val cSize = buf.getInt(pos + 4)
            if (cSize <= 0 || pos + cSize > axml.size) break
            if (cType == 0x0102) {
                val ext = pos + cHeader
                val nameIdx = buf.getInt(ext + 4)
                if (strings.getOrNull(nameIdx) == "manifest") {
                    val attrStart = buf.getShort(ext + 8).toInt() and 0xFFFF
                    val attrSize = buf.getShort(ext + 10).toInt() and 0xFFFF
                    val attrCount = buf.getShort(ext + 12).toInt() and 0xFFFF
                    val attrsBase = ext + attrStart
                    for (a in 0 until attrCount) {
                        val ab = attrsBase + a * attrSize
                        val aName = buf.getInt(ab + 4)
                        val rawVal = buf.getInt(ab + 8)
                        if (aName == pkgAttrIdx && rawVal in 0 until stringCount) {
                            targetIdx = rawVal
                            break
                        }
                    }
                    break
                }
            }
            pos += cSize
        }

        if (targetIdx < 0) {
            val pkgRe = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")
            targetIdx = strings.indexOfFirst { pkgRe.matches(it) && it.count { c -> c == '.' } >= 2 }
        }
        if (targetIdx < 0) return null

        strings[targetIdx] = newPackage

        val dataOut = ByteArrayOutputStream()
        val newOffsets = IntArray(stringCount)
        for (i in 0 until stringCount) {
            newOffsets[i] = dataOut.size()
            writeString(dataOut, strings[i], isUtf8)
        }
        while (dataOut.size() % 4 != 0) dataOut.write(0)
        val stringData = dataOut.toByteArray()

        val stylesData = if (styleCount > 0 && stylesStart > 0) {
            axml.copyOfRange(spStart + stylesStart, spStart + chunkSize)
        } else ByteArray(0)

        val newStringsStart = headerSize + stringCount * 4 + styleCount * 4
        val newSize = newStringsStart + stringData.size + stylesData.size

        val chunk = ByteArrayOutputStream()
        fun wShort(v: Int) { chunk.write(v and 0xFF); chunk.write((v ushr 8) and 0xFF) }
        fun wInt(v: Int) { wShort(v); wShort(v ushr 16) }

        wShort(0x0001)
        wShort(headerSize)
        wInt(newSize)
        wInt(stringCount)
        wInt(styleCount)
        wInt(if (isUtf8) 0x100 else 0)
        wInt(newStringsStart)
        wInt(if (stylesData.isNotEmpty()) newStringsStart + stringData.size else 0)

        for (o in newOffsets) wInt(o)
        if (styleCount > 0) {
            val origStyleBase = spStart + headerSize + stringCount * 4
            for (i in 0 until styleCount) wInt(buf.getInt(origStyleBase + i * 4))
        }
        chunk.write(stringData)
        chunk.write(stylesData)

        val out = ByteArrayOutputStream()
        out.write(axml, 0, spStart)
        out.write(chunk.toByteArray())
        out.write(axml, spStart + chunkSize, axml.size - spStart - chunkSize)
        val result = out.toByteArray()
        ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN).putInt(4, result.size)
        result
    } catch (e: Exception) {
        null
    }

    private fun readString(buf: ByteBuffer, off: Int, utf8: Boolean): String {
        return if (utf8) {
            var p = off
            var b0 = buf.get(p++).toInt() and 0xFF
            val charLen = if ((b0 and 0x80) != 0) {
                val b1 = buf.get(p++).toInt() and 0xFF
                ((b0 and 0x7F) shl 8) or b1
            } else b0
            b0 = buf.get(p++).toInt() and 0xFF
            val byteLen = if ((b0 and 0x80) != 0) {
                val b1 = buf.get(p++).toInt() and 0xFF
                ((b0 and 0x7F) shl 8) or b1
            } else b0
            val arr = ByteArray(byteLen)
            buf.get(p, arr)
            String(arr, Charsets.UTF_8)
        } else {
            val len = buf.getShort(off).toInt() and 0xFFFF
            val arr = ByteArray(len * 2)
            buf.get(off + 2, arr)
            String(arr, Charsets.UTF_16LE)
        }
    }

    private fun writeString(out: ByteArrayOutputStream, s: String, utf8: Boolean) {
        if (utf8) {
            val b = s.toByteArray(Charsets.UTF_8)
            val cl = s.length
            if (cl > 0x7F) {
                out.write(((cl ushr 8) or 0x80) and 0xFF)
                out.write(cl and 0xFF)
            } else out.write(cl)
            if (b.size > 0x7F) {
                out.write(((b.size ushr 8) or 0x80) and 0xFF)
                out.write(b.size and 0xFF)
            } else out.write(b.size)
            out.write(b)
            out.write(0)
        } else {
            val b = s.toByteArray(Charsets.UTF_16LE)
            val len = s.length
            out.write(len and 0xFF)
            out.write((len ushr 8) and 0xFF)
            out.write(b)
            out.write(0)
            out.write(0)
        }
    }
}

object ApkSignerUtil {
    private val keyPair by lazy {
        if (Security.getProvider("BC") == null) Security.addProvider(BouncyCastleProvider())
        val kpg = KeyPairGenerator.getInstance("RSA", "BC")
        kpg.initialize(2048)
        kpg.generateKeyPair()
    }

    private val cert: X509Certificate by lazy {
        val name = X500Name("CN=APK Cloner, O=TrackerMethod")
        val builder = JcaX509v3CertificateBuilder(
            name,
            BigInteger.valueOf(System.currentTimeMillis()),
            Date(System.currentTimeMillis() - 86_400_000L),
            Date(System.currentTimeMillis() + 10L * 365 * 86_400_000L),
            name,
            keyPair.public
        )
        val signer = JcaContentSignerBuilder("SHA256withRSA").build(keyPair.private)
        JcaX509CertificateConverter().setProvider("BC").getCertificate(builder.build(signer))
    }

    fun sign(input: File, output: File) {
        val signer = ApkSigner.Builder(listOf(keyPair.private), listOf(cert))
            .setInputApk(input)
            .setOutputApk(output)
            .setV1SigningEnabled(true)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(true)
            .build()
        signer.sign()
    }
}
