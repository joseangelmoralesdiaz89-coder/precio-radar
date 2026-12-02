package com.precioradar.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Environment
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

data class OfertaItem(
    val id: Long,
    val provincia: String,
    val municipio: String,
    val producto: String,
    val precio: Double,
    val moneda: String,
    val url: String,
    val fecha: String,
    val alerta: String
)

class PrecioRadarDbHelper(private val context: Context) :
    SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    companion object {
        const val DB_NAME = "precio_radar.db"
        const val DB_VERSION = 1
        const val TABLE_OFERTAS = "ofertas"
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE_OFERTAS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                provincia TEXT NOT NULL,
                municipio TEXT NOT NULL,
                producto TEXT NOT NULL,
                precio REAL NOT NULL,
                moneda TEXT NOT NULL,
                url TEXT NOT NULL,
                fecha TEXT NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE_OFERTAS")
        onCreate(db)
    }

    fun insertarOfertaConAlerta(
        provincia: String,
        municipio: String,
        producto: String,
        precio: Double,
        moneda: String,
        url: String,
        fechaIso: String
    ): String {
        val provClean = provincia.trim()
        val munClean = municipio.trim()
        val prodClean = producto.trim().lowercase()
        val monClean = moneda.trim().uppercase()

        val db = writableDatabase
        var alerta = "NUEVO"

        db.rawQuery(
            """
            SELECT precio FROM $TABLE_OFERTAS
            WHERE lower(provincia) = lower(?)
              AND lower(municipio) = lower(?)
              AND lower(producto) = ?
              AND upper(moneda) = ?
            ORDER BY id DESC LIMIT 1
            """.trimIndent(),
            arrayOf(provClean, munClean, prodClean, monClean)
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                val anterior = cursor.getDouble(0)
                alerta = when {
                    precio < anterior -> "BAJÓ (${"%.2f".format(anterior)} -> ${"%.2f".format(precio)})"
                    precio > anterior -> "SUBIÓ (${"%.2f".format(anterior)} -> ${"%.2f".format(precio)})"
                    else -> "SIN CAMBIO"
                }
            }
        }

        val values = ContentValues().apply {
            put("provincia", provClean)
            put("municipio", munClean)
            put("producto", prodClean)
            put("precio", precio)
            put("moneda", monClean)
            put("url", url.trim())
            put("fecha", fechaIso)
        }
        db.insert(TABLE_OFERTAS, null, values)
        return alerta
    }

    fun buscarOfertas(
        provincia: String,
        municipio: String,
        filtroProducto: String
    ): List<OfertaItem> {
        val db = readableDatabase
        val prodQuery = filtroProducto.trim().lowercase()
        val prevPorProducto = mutableMapOf<String, Double>()
        val historial = mutableListOf<OfertaItem>()

        db.rawQuery(
            """
            SELECT id, provincia, municipio, producto, precio, moneda, url, fecha
            FROM $TABLE_OFERTAS
            WHERE lower(provincia) = lower(?)
              AND lower(municipio) = lower(?)
              AND (? = '' OR lower(producto) LIKE '%' || lower(?) || '%')
            ORDER BY id ASC
            """.trimIndent(),
            arrayOf(provincia.trim(), municipio.trim(), prodQuery, prodQuery)
        ).use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val prov = c.getString(1)
                val mun = c.getString(2)
                val prod = c.getString(3)
                val precio = c.getDouble(4)
                val mon = c.getString(5)
                val url = c.getString(6)
                val fecha = c.getString(7)

                val key = "$prod|$mon"
                val prev = prevPorProducto[key]
                val alerta = when {
                    prev == null -> "BASE/INICIAL"
                    precio < prev -> "BAJÓ de $prev"
                    precio > prev -> "SUBIÓ de $prev"
                    else -> "IGUAL"
                }
                prevPorProducto[key] = precio

                historial.add(OfertaItem(id, prov, mun, prod, precio, mon, url, fecha, alerta))
            }
        }

        return historial.sortedBy { it.precio }
    }

    fun exportarBaseDatos(): String {
        val exportDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "PrecioRadar"
        )
        if (!exportDir.exists()) {
            exportDir.mkdirs()
        }

        val dbFile = context.getDatabasePath(DB_NAME)
        val outDb = File(exportDir, DB_NAME)
        FileInputStream(dbFile).use { input ->
            FileOutputStream(outDb).use { output ->
                input.copyTo(output)
            }
        }

        val jsonArray = JSONArray()
        readableDatabase.rawQuery(
            "SELECT id, provincia, municipio, producto, precio, moneda, url, fecha FROM $TABLE_OFERTAS ORDER BY id DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val obj = JSONObject().apply {
                    put("id", c.getLong(0))
                    put("provincia", c.getString(1))
                    put("municipio", c.getString(2))
                    put("producto", c.getString(3))
                    put("precio", c.getDouble(4))
                    put("moneda", c.getString(5))
                    put("url", c.getString(6))
                    put("fecha", c.getString(7))
                }
                jsonArray.put(obj)
            }
        }

        val outJson = File(exportDir, "respaldo_precio_radar.json")
        outJson.writeText(jsonArray.toString(2), Charsets.UTF_8)

        return "Exportado en:\n${outDb.absolutePath}\n${outJson.absolutePath}"
    }
}
