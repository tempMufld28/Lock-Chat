package com.lockchat.app.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.lockchat.app.data.local.dao.ContactoDao
import com.lockchat.app.data.local.dao.MensajeDao
import com.lockchat.app.data.local.dao.SolicitudDao
import com.lockchat.app.data.local.entity.ContactoEntity
import com.lockchat.app.data.local.entity.MensajeEntity
import com.lockchat.app.data.local.entity.SolicitudEntity

/**
 * Base de datos Room de Lock-Chat — versión 4.
 *
 * v1 → v2: rediseño de esquema para fase BLE (content en plaintext,
 *           eliminación de ciphertext/nonce/firma, contactos simplificados).
 * v2 → v3: tabla `solicitudes` para mensajes de nodos desconocidos (buzón).
 * v3 → v4: columnas `publicKey`/`verified` en `contactos` y `transportChannel` en `mensajes`.
 *
 * Fase LoRa futura: añadir SQLCipher como openHelperFactory.
 */
@Database(
    entities = [
        ContactoEntity::class,
        MensajeEntity::class,
        SolicitudEntity::class
    ],
    version = 4,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun contactoDao(): ContactoDao
    abstract fun mensajeDao(): MensajeDao
    abstract fun solicitudDao(): SolicitudDao

    companion object {
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE contactos ADD COLUMN publicKey TEXT")
                db.execSQL("ALTER TABLE contactos ADD COLUMN verified INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE mensajes ADD COLUMN transportChannel TEXT NOT NULL DEFAULT 'BLE'")
            }
        }
    }
}
