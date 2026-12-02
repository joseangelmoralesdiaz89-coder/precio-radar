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
            val urlIngresada = etUrl.text.toString().trim()

            if (urlIngresada.isEmpty() || !urlIngresada.startsWith("http")) {
                tvEstado.text = "Pon un enlace completo (https://...) de una publicación o página."
                return@setOnClickListener
            }

            tvEstado.text = "Escaneando enlace..."
            executor.execute {
                try {
                    val html = descargarHtml(urlIngresada)
                    val textoPlano = Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY).toString()
                    val candidatos = extraerOfertasReales(textoPlano, filtroProd)
                    val fecha = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())

                    var guardados = 0
                    var simbolicosOmitidos = 0
                    val alertas = mutableListOf<String>()

                    for (item in candidatos.take(30)) {
                        val alerta = dbHelper.insertarOfertaConAlerta(
                            prov,
                            mun,
                            item.first,
                            item.second,
                            item.third,
                            urlIngresada,
                            fecha,
                            ignorarSimbolico = true
                        )
                        when {
                            alerta.startsWith("IGNORADO") -> simbolicosOmitidos++
                            alerta.startsWith("DUPLICADO") -> Unit
                            else -> {
                                guardados++
                                if (alerta.startsWith("BAJÓ") || alerta.startsWith("SUBIÓ")) {
                                    alertas.add("${item.first}: $alerta")
                                }
                            }
                        }
                    }

                    runOnUiThread {
                        val extraAlertas = if (alertas.isEmpty()) "" else " | ${alertas.joinToString(" | ")}"
                        tvEstado.text = "Reales guardados: $guardados | Simbólicos (1 USD/etc.) omitidos: $simbolicosOmitidos$extraAlertas"
                        mostrarListado(prov, mun, filtroProd, tvResultados)
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        tvEstado.text = "No se pudo leer la página (${e.message}). Guarda el precio real directo y su enlace."
                    }
                }
            }
        }

        btnGuardar.setOnClickListener {
            val prov = spProvincia.selectedItem?.toString() ?: "La Habana"
            val mun = spMunicipio.selectedItem?.toString() ?: "San Miguel del Padrón"
            val prod = etProducto.text.toString().trim()
            val precioStr = etPrecio.text.toString().trim().replace(",", ".")
            val moneda = etMoneda.text.toString().trim().uppercase().ifEmpty { "USD" }
            val url = etUrl.text.toString().trim()

            val precio = precioStr.toDoubleOrNull()
            if (prod.isEmpty() || precio == null || precio <= 0.0) {
                tvEstado.text = "Escribe el nombre del producto y un precio numérico mayor que 0."
                return@setOnClickListener
            }

            if (dbHelper.esPrecioSimbolico(precio, moneda)) {
                tvEstado.text = "Precio simbólico ($precio $moneda) ignorado: no sirve para comparar precios reales."
                return@setOnClickListener
            }

            val fecha = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
            val alerta = dbHelper.insertarOfertaConAlerta(
                prov,
                mun,
                prod,
                precio,
                moneda,
                url,
                fecha,
                ignorarSimbolico = true
            )

            etPrecio.setText("")
            tvEstado.text = "Guardado: ${prod.lowercase()} — ${"%.2f".format(precio)} $moneda ($prov / $mun) [$alerta]"
            mostrarListado(prov, mun, prod, tvResultados)
        }

        btnBuscar.setOnClickListener {
            val prov = spProvincia.selectedItem?.toString() ?: "La Habana"
            val mun = spMunicipio.selectedItem?.toString() ?: "San Miguel del Padrón"
            val prod = etProducto.text.toString().trim()
            mostrarListado(prov, mun, prod, tvResultados)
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
            connectTimeout = 9000
            readTimeout = 9000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36")
        }
        BufferedReader(InputStreamReader(conn.inputStream)).use { reader ->
            return reader.readText()
        }
    }

    private fun extraerOfertasReales(texto: String, filtroProducto: String): List<Triple<String, Double, String>> {
        val resultados = mutableListOf<Triple<String, Double, String>>()
        val lineas = texto.split("\n", "\r", "•", "|")
            .map { it.replace(Regex("\\s+"), " ").trim() }
            .filter { it.length in 5..140 }

        val regexPrecio = Regex(
            """(?i)(?:usd|mlc|eur|cup|\$)\s*(\d{1,7}(?:[.,]\d{1,2})?)|(\d{1,7}(?:[.,]\d{1,2})?)\s*(?:usd|mlc|eur|cup|\$|pesos|mn)"""
        )

        for (i in lineas.indices) {
            val linea = lineas[i]
            if (filtroProducto.isNotEmpty() && !linea.contains(filtroProducto, ignoreCase = true)) {
                continue
            }

            val match = regexPrecio.find(linea) ?: continue
            val rawNum = (match.groupValues[1].ifEmpty { match.groupValues[2] }).replace(",", ".")
            val precio = rawNum.toDoubleOrNull() ?: continue

            val upper = linea.uppercase()
            val moneda = when {
                "MLC" in upper -> "MLC"
                "EUR" in upper -> "EUR"
                "CUP" in upper || "MN" in upper || "PESOS" in upper -> "CUP"
                "USD" in upper || "$" in upper -> "USD"
                else -> "USD"
            }

            if (dbHelper.esPrecioSimbolico(precio, moneda)) continue

            val tituloLimpio = linea.replace(match.value, "")
                .replace(Regex("(?i)\\b(usd|mlc|eur|cup|pesos|mn)\\b"), "")
                .replace(Regex("[^\\p{L}\\p{N}\\s-]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()

            val fallbackTitulo = if (i > 0) {
                lineas[i - 1].replace(Regex("[^\\p{L}\\p{N}\\s-]"), " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
            } else {
                ""
            }

            val nombreFinal = when {
                filtroProducto.isNotEmpty() -> filtroProducto.lowercase()
                tituloLimpio.length >= 4 -> tituloLimpio.take(55).lowercase()
                fallbackTitulo.length >= 4 -> fallbackTitulo.take(55).lowercase()
                else -> continue
            }

            resultados.add(Triple(nombreFinal, precio, moneda))
        }

        return resultados
    }

    private fun mostrarListado(
        provincia: String,
        municipio: String,
        filtroProducto: String,
        tvResultados: TextView
    ) {
        var lista = dbHelper.buscarOfertas(provincia, municipio, filtroProducto, buscarEnTodaProvincia = false)
        var ambito = "$provincia - $municipio"

        if (lista.isEmpty() && filtroProducto.isNotEmpty()) {
            lista = dbHelper.buscarOfertas(provincia, municipio, filtroProducto, buscarEnTodaProvincia = true)
            if (lista.isNotEmpty()) {
                ambito = "$provincia (todos los municipios)"
            }
        }

        if (lista.isEmpty()) {
            tvResultados.text = "No hay precios reales guardados para \"$filtroProducto\" en $ambito."
            return
        }

        val monedaRef = lista.first().moneda
        val mismaMoneda = lista.filter { it.moneda == monedaRef }
        val precioBase = mismaMoneda.minOf { it.precio }
        val precioMax = mismaMoneda.maxOf { it.precio }

        val sb = StringBuilder()
        sb.append("Ámbito: $ambito\n")
        sb.append("Precio base real (mín): ${"%.2f".format(precioBase)} $monedaRef | Máx: ${"%.2f".format(precioMax)} $monedaRef\n")
        sb.append("Registros válidos: ${lista.size}\n\n")

        for (item in lista) {
            sb.append("• ${item.producto.uppercase()} — ${"%.2f".format(item.precio)} ${item.moneda} [${item.alerta}]\n")
            sb.append("  ${item.provincia} / ${item.municipio} (${item.fecha})\n")
            if (item.url.isNotEmpty()) {
                sb.append("  Enlace: ${item.url}\n")
            }
            sb.append("\n")
        }
        tvResultados.text = sb.toString().trim()
    }
}
