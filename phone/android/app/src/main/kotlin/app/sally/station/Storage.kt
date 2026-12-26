package app.sally.station

import android.content.Context
import android.database.sqlite.SQLiteCursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteProgram
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import app.sally.core.Db
import app.sally.core.Vault
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Android's SQLite, in the app's private folder. */
class PhoneDb(private val context: Context) : Db {
    private val db: SQLiteDatabase = context.openOrCreateDatabase("sally.db", Context.MODE_PRIVATE, null)

    override fun run(sql: String, vararg args: Any?): Int =
        db.compileStatement(sql).use { it.fill(args).run { executeUpdateDelete() } }

    override fun insert(sql: String, vararg args: Any?): Long =
        db.compileStatement(sql).use { it.fill(args).run { executeInsert() } }

    override fun rows(sql: String, vararg args: Any?): List<Map<String, Any?>> {
        val typed = SQLiteDatabase.CursorFactory { _, driver, table, query ->
            query.fill(args)
            SQLiteCursor(driver, table, query)
        }
        return db.rawQueryWithFactory(typed, sql, null, "").use { found ->
            buildList {
                while (found.moveToNext()) {
                    add(found.columnNames.withIndex().associate { (at, name) ->
                        name to when (found.getType(at)) {
                            android.database.Cursor.FIELD_TYPE_NULL -> null
                            android.database.Cursor.FIELD_TYPE_INTEGER -> found.getLong(at)
                            else -> found.getString(at)
                        }
                    })
                }
            }
        }
    }

    override fun <T> whole(work: () -> T): T {
        db.beginTransaction()
        try {
            return work().also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
    }

    /** Only the newest copy of each kind is kept, in the app's private folder. */
    override fun copy(name: String) {
        db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
        val kind = name.trimEnd { it.isDigit() }
        val folder = context.filesDir.resolve("copies").apply { mkdirs() }
        folder.listFiles { file -> file.name.startsWith(kind) }?.forEach { it.delete() }
        context.getDatabasePath("sally.db").copyTo(folder.resolve("$name.db"), overwrite = true)
    }

    private fun <T : SQLiteProgram> T.fill(args: Array<out Any?>): T = apply {
        args.forEachIndexed { at, value ->
            when (value) {
                null -> bindNull(at + 1)
                is Int -> bindLong(at + 1, value.toLong())
                is Long -> bindLong(at + 1, value)
                else -> bindString(at + 1, value.toString())
            }
        }
    }
}

/**
 * Mika's key, locked with a key that Android's Keystore makes and never gives
 * out. Only the locked text is written down, and it's left out of backups.
 */
class KeyVault(context: Context) : Vault {
    private val store = context.getSharedPreferences("vault", Context.MODE_PRIVATE)
    @Volatile private var open: String? = null

    override fun save(key: String) {
        val cipher = Cipher.getInstance(LOCK).apply { init(Cipher.ENCRYPT_MODE, secret()) }
        val locked = cipher.iv + cipher.doFinal(key.toByteArray())
        store.edit().putString(NAME, Base64.encodeToString(locked, Base64.NO_WRAP)).apply()
        open = key
    }

    override fun read(): String? {
        open?.let { return it }
        val locked = store.getString(NAME, null)?.let { Base64.decode(it, Base64.NO_WRAP) } ?: return null
        // If Android lost its key, Mika simply counts as not connected.
        return runCatching {
            val cipher = Cipher.getInstance(LOCK)
            cipher.init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, locked, 0, IV))
            String(cipher.doFinal(locked, IV, locked.size - IV))
        }.getOrNull()?.also { open = it }
    }

    override fun clear() {
        open = null
        store.edit().remove(NAME).apply()
        KeyStore.getInstance(ANDROID).apply { load(null) }.deleteEntry(NAME)
    }

    private fun secret(): SecretKey {
        val keys = KeyStore.getInstance(ANDROID).apply { load(null) }
        (keys.getKey(NAME, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID).run {
            init(
                KeyGenParameterSpec.Builder(NAME, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
    }

    private companion object {
        const val ANDROID = "AndroidKeyStore"
        const val NAME = "mika"
        const val LOCK = "AES/GCM/NoPadding"
        const val IV = 12
    }
}
