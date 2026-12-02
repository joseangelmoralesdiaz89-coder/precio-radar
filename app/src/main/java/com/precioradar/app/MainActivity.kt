package com.precioradar.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.Html
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var dbHelper: PrecioRadarDbHelper
    private val executor = Executors.newSingleThreadExecutor()

    private val ubicacionesCuba = mapOf(
        "La Habana" to listOf(
            "San Miguel del Padrón",
            "Plaza de la Revolución",
            "Centro Habana",
            "Habana Vieja",
            "Boyeros",
            "Arroyo Naranjo",
            "Diez de Octubre",
            "Playa",
            "Marianao",
            "Cerro",
            "Guanabacoa",
            "Regla",
            "Habana del Este",
            "La Lisa",
            "Cotorro"
        ),
        "Matanzas" to listOf("Matanzas", "Cárdenas", "Varadero", "Colón", "Jovellanos"),
        "Villa Clara" to listOf("Santa Clara", "Remedios", "Caibarién", "Camajuaní", "Placetas"),
        "Camagüey" to listOf("Camagüey", "Florida", "Nuevitas", "Guáimaro"),
        "Holguín" to listOf("Holguín", "Moa", "Banes", "Mayarí"),
        "Santiago de Cuba" to listOf("Santiago de Cuba", "Palma Soriano", "Contramaestre")
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        dbHelper = PrecioRadarDbHelper(this)

        val spProvincia = findViewById<Spinner>(R.id.spProvincia)
        val spMunicipio = findViewById<Spinner>(R.id.spMunicipio)
        val etProducto = findViewById<EditText>(R.id.etProducto)
        val etPrecio = findViewById<EditText>(R.id.etPrecio)
        val etMoneda = findViewById<EditText>(R.id.etMoneda)
        val etUrl = findViewById<EditText>(R.id.etUrl)
        val btnEscanearUrl = findViewById<Button>(R.id.btnEscanearUrl)
        val btnGuardar = findViewById<Button>(R.id.btnGuardar)
        val btnBuscar = findViewById<Button>(R.id.btnBuscar)
        val btnExportar = findViewById<Button>(R.id.btnExportar)
        val tvEstado = findViewById<TextView>(R.id.tvEstado)
        val tvResultados = findViewById<TextView>(R.id.tvResultados)

        val provincias = ubicacionesCuba.keys.toList()
        spProvincia.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, provincias)

        spProvincia.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val provSel = provincias[position]
                val municipios = ubicacionesCuba[provSel].orEmpty()
                spMunicipio.adapter = ArrayAdapter(
                    this@MainActivity,
                    android.R.layout.simple_spinner_dropdown_item,
                    municipios
                )
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        btnEscanearUrl.setOnClickListener {
            val prov = spProvincia.selectedItem?.toString() ?: "La Habana"
            val mun = spMunicipio.selectedItem?.toString() ?: "San Miguel del Padrón"
            val filtroProd = etProducto.text.toString().trim()
            val urlIngresada = etUrl.text.toString().trim().ifEmpty {
                "https://www.revolico.com/"
            }

            tvEstado.text = "Escaneando $urlIngresada..."
            executor.execute {
                try {
                    val html = descargarHtml(urlIngresada)
                    val textoPlano = Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY).toString()
                    val candidatos = extraerPreciosDeTexto(textoPlano, filtroProd)
                    val fecha = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())

                    var guardados = 0
                    val alertas = mutableListOf<String>()
                    for (item in candidatos.take(25)) {
                        val alerta = dbHelper.insertarOfertaConAlerta(
                            prov,
                            mun,
                            item.first,
                            item.second,
                            item.third,
                            urlIngresada,
                            fecha
                        )
                        guardados++
                        if (alerta.startsWith("BAJÓ") || alerta.startsWith("SUBIÓ")) {
                            alertas.add("${item.first}: $alerta")
                        }
                    }

                    runOnUiThread {
                        val resumenAlertas = if (alertas.isEmpty()) "Sin cambios vs anterior" else alertas.joinToString(" | ")
                        tvEstado.text = "Detectados/Guardados: $guardados | $resumenAlertas"
                        mostrarListado(prov, mun, filtroProd, tvResultados)
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        tvEstado.text = "No se pudo leer automáticamente la URL (${e.message}). Puedes guardar el precio directo o abrir el enlace."
                    }
                }
            }
        }

        btnGuardar.setOnClickListener {
            val prov = spProvincia.selectedItem?.toString() ?: "La Habana"
            val mun = spMunicipio.selectedItem?.toString() ?: "San Miguel del Padrón"
            val prod = etProducto.text.toString().trim()
            val precioStr = etPrecio.text.toString().trim().replace(",", ".")
            val moneda = etMoneda.text.toString().trim().ifEmpty { "CUP" }
            val url = etUrl.text.toString().trim().ifEmpty { "https://www.revolico.com/" }

            val precio = precioStr.toDoubleOrNull()
            if (prod.isEmpty() || precio == null || precio <= 0.0) {
                tvEstado.text = "Indica un producto y un precio válido."
                return@setOnClickListener
            }

            val fecha = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
            val alerta = dbHelper.insertarOfertaConAlerta(prov, mun, prod, precio, moneda, url, fecha)
            tvEstado.text = "Guardado ($prov - $mun) | Alerta: $alerta"
            mostrarListado(prov, mun, prod, tvResultados)
        }

        btnBuscar.setOnClickListener {
            val prov = spProvincia.selectedItem?.toString() ?: "La Habana"
            val mun = spMunicipio.selectedItem?.toString() ?: "San Miguel del Padrón"
            val prod = etProducto.text.toString().trim()
            mostrarListado(prov, mun, prod, tvResultados)
            tvEstado.text = "Mostrando resultados en $prov - $mun"
        }

        btnExportar.setOnClickListener {
            try {
                val msg = dbHelper.exportarBaseDatos()
                tvEstado.text = msg
            } catch (e: Exception) {
                tvEstado.text = "Error exportando base de datos: ${e.message}"
            }
        }

        tvResultados.setOnClickListener {
            val texto = tvResultados.text.toString()
            val match = Regex("https?://\\S+").find(texto)
            if (match != null) {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(match.value)))
            }
        }
    }

    private fun descargarHtml(urlStr: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8000
            readTimeout = 8000
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36")
        }
        BufferedReader(InputStreamReader(conn.inputStream)).use { reader ->
            return reader.readText()
        }
    }

    private fun extraerPreciosDeTexto(texto: String, filtroProducto: String): List<Triple<String, Double, String>> {
        val resultados = mutableListOf<Triple<String, Double, String>>()
        val lineas = texto.split("\n", ".", "•", "|").map { it.trim() }.filter { it.isNotEmpty() }
        val regexPrecio = Regex("""(?i)(?:usd|mlc|cup|\$)\s*(\d+(?:[.,]\d{1,2})?)|(\d+(?:[.,]\d{1,2})?)\s*(?:usd|mlc|cup|\$|pesos|mn)""")

        for (linea in lineas) {
            if (filtroProducto.isNotEmpty() && !linea.contains(filtroProducto, ignoreCase = true)) {
                continue
            }
            val match = regexPrecio.find(linea) ?: continue
            val rawNum = (match.groupValues[1].ifEmpty { match.groupValues[2] }).replace(",", ".")
            val precio = rawNum.toDoubleOrNull() ?: continue
            if (precio <= 0.0) continue

            val upper = linea.uppercase()
            val moneda = when {
                "MLC" in upper -> "MLC"
                "USD" in upper -> "USD"
                "CUP" in upper || "MN" in upper || "PESOS" in upper -> "CUP"
                "$" in upper -> "USD"
                else -> "CUP"
            }
            val nombreProd = if (filtroProducto.isNotEmpty()) {
                filtroProducto.lowercase()
            } else {
                linea.take(40).lowercase()
            }
            resultados.add(Triple(nombreProd, precio, moneda))
        }
        return resultados
    }

    private fun mostrarListado(
        provincia: String,
        municipio: String,
        filtroProducto: String,
        tvResultados: TextView
    ) {
        val lista = dbHelper.buscarOfertas(provincia, municipio, filtroProducto)
        if (lista.isEmpty()) {
            tvResultados.text = "No hay registros guardados para ese filtro."
            return
        }

        val precioBase = lista.minOf { it.precio }
        val precioMax = lista.maxOf { it.precio }
        val sb = StringBuilder()
        sb.append("Precio base (mín): ${"%.2f".format(precioBase)} | Máx: ${"%.2f".format(precioMax)} (${lista.first().moneda})\n")
        sb.append("Total publicaciones: ${lista.size}\n\n")

        for (item in lista) {
            sb.append("• ${item.producto.uppercase()} — ${"%.2f".format(item.precio)} ${item.moneda} [${item.alerta}]\n")
            sb.append("  ${item.provincia} / ${item.municipio} (${item.fecha})\n")
            sb.append("  Enlace: ${item.url}\n\n")
        }
        tvResultados.text = sb.toString().trim()
    }
}
